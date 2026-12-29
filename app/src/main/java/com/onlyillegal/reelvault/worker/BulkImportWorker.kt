package com.onlyillegal.reelvault.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.onlyillegal.reelvault.MainActivity
import com.onlyillegal.reelvault.ReelVaultApp
import com.onlyillegal.reelvault.data.db.BulkPlatform
import com.onlyillegal.reelvault.data.db.BulkSourceEntity
import com.onlyillegal.reelvault.data.db.RedditSort
import com.onlyillegal.reelvault.data.db.VaultCategory
import com.onlyillegal.reelvault.data.extractor.BulkImportHelpers
import com.onlyillegal.reelvault.data.extractor.RedditFallbackHelpers
import com.onlyillegal.reelvault.data.extractor.RedditWebViewFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Strictly manual, on-demand worker that fetches posts from saved Reddit/YouTube sources
 * inside a Bulk Import Preset, deduplicates against existing vault items, and enqueues
 * new URLs immediately per source into DownloadScheduler using NetworkType.CONNECTED only
 * (no Wi-Fi-only rule, no periodic/scheduled syncing).
 */
class BulkImportWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val presetId = inputData.getLong(KEY_PRESET_ID, -1L)
        val sourceId = inputData.getLong(KEY_SOURCE_ID, -1L)
        if (presetId <= 0L) return@withContext Result.failure()

        val app = applicationContext as ReelVaultApp
        val presetDao = app.database.bulkPresetDao()
        val reelDao = app.database.reelDao()
        val taskDao = app.database.downloadTaskDao()
        val extractor = app.extractor
        val scheduler = app.downloadScheduler
        val storage = app.storageManager

        val preset = presetDao.getPresetById(presetId) ?: return@withContext Result.failure()
        val sources = if (sourceId > 0L) {
            listOfNotNull(presetDao.getSourceById(sourceId))
        } else {
            presetDao.getSourcesForPreset(presetId)
        }
        if (sources.isEmpty()) {
            val emptyMsg = "Add at least one source before loading ${preset.name}"
            return@withContext Result.success(
                workDataOf(
                    KEY_PRESET_ID to presetId,
                    KEY_SOURCE_ID to sourceId,
                    KEY_RESULT_SUMMARY to emptyMsg,
                    KEY_ADDED_COUNT to 0,
                    KEY_SKIPPED_COUNT to 0,
                    KEY_FAILED_SOURCES to 0
                )
            )
        }

        ensureChannel()
        val progressNotifId = (BULK_NOTIF_BASE_ID + presetId.toInt()).let {
            if (sourceId > 0L) it xor sourceId.toInt() else it
        }
        val summaryNotifId = progressNotifId xor 0x33CC
        val vaultLabel = BulkImportHelpers.targetVaultLabel(preset.targetCategory)
        val activeTitle = "Loading ${preset.name} → $vaultLabel"

        try {
            runCatching {
                setForeground(
                    createForegroundInfo(
                        notifId = progressNotifId,
                        title = activeTitle,
                        contentText = "Preparing ${sources.size} source${if (sources.size == 1) "" else "s"}...",
                        progress = 0,
                        indeterminate = true,
                        category = preset.targetCategory
                    )
                )
            }

            // Build canonical dedup set from saved vault items (reels) and currently active download tasks
            val seenKeys = HashSet<String>()
            reelDao.getAllSourceUrls().forEach { url ->
                val key = BulkImportHelpers.dedupKeyForUrl(url)
                if (key.isNotEmpty()) seenKeys.add(key)
            }
            taskDao.getActiveUrls().forEach { url ->
                val key = BulkImportHelpers.dedupKeyForUrl(url)
                if (key.isNotEmpty()) seenKeys.add(key)
            }

            val settings = runCatching { app.preferences.settingsFlow.first() }.getOrNull()
            val allowCookies = settings?.cookiesEnabled == true && app.secureCookieStore.hasCookies()
            // Reddit bulk import always reads saved reddit.com cookies by default (falling back to anonymous over18=1).
            val savedRedditCookiesText = runCatching { app.secureCookieStore.getCookies() }.getOrNull()

            var addedCount = 0
            var skippedCount = 0
            var failedSources = 0
            var totalRequestedCount = 0
            val sourceCounts = mutableListOf<Pair<String, Int>>()
            val failureDetails = mutableListOf<String>()

            suspend fun reportProgress(
                sourceLabel: String,
                stepIndex: Int,
                progressPercent: Int
            ) {
                val text = formatProgressText(
                    sourceLabel = sourceLabel,
                    currentIndex = stepIndex,
                    totalSources = sources.size,
                    queuedCount = addedCount
                )
                postNotificationSafe(
                    notifId = progressNotifId,
                    notification = buildProgressNotification(
                        notifId = progressNotifId,
                        title = activeTitle,
                        contentText = if (addedCount > 0) "($stepIndex/${sources.size}) $sourceLabel · $addedCount queued"
                        else "($stepIndex/${sources.size}) $sourceLabel",
                        progress = progressPercent.coerceIn(0, 99),
                        indeterminate = false,
                        category = preset.targetCategory
                    )
                )
                setProgress(
                    workDataOf(
                        KEY_PRESET_ID to presetId,
                        KEY_SOURCE_ID to sourceId,
                        KEY_QUEUED_COUNT to addedCount,
                        KEY_PROGRESS_TEXT to text
                    )
                )
            }

            for ((index, source) in sources.withIndex()) {
                if (isStopped) break

                val sourceLabel = source.displayName.ifBlank { source.handleOrUrl }
                val clampedTarget = source.itemCount.coerceIn(
                    BulkImportHelpers.MIN_ITEM_COUNT,
                    BulkImportHelpers.MAX_ITEM_COUNT
                )
                totalRequestedCount += clampedTarget

                reportProgress(
                    sourceLabel = sourceLabel,
                    stepIndex = index + 1,
                    progressPercent = (index * 100) / sources.size
                )

                val fetchedOutcome: kotlin.Result<SourceFetchResult> = when (source.platform) {
                    BulkPlatform.REDDIT -> fetchRedditSourceUrls(
                        source = source,
                        savedCookiesText = savedRedditCookiesText,
                        existingDedupKeys = seenKeys.toSet()
                    )
                    BulkPlatform.YOUTUBE -> fetchYouTubeSourceUrls(
                        app = app,
                        source = source,
                        allowCookies = allowCookies,
                        tempDir = storage.tempDir
                    ).map { SourceFetchResult(it, skippedDuplicates = 0) }
                }

                if (isStopped) break

                // Flush & enqueue this source's newly found items immediately so downloads start within seconds
                fetchedOutcome.fold(
                    onSuccess = { fetched ->
                        skippedCount += fetched.skippedDuplicates
                        var sourceAdded = 0
                        val capped = fetched.urls.take(clampedTarget)
                        for (candidateUrl in capped) {
                            if (isStopped) break
                            val key = BulkImportHelpers.dedupKeyForUrl(candidateUrl)
                            if (key.isNotEmpty() && key in seenKeys) {
                                skippedCount++
                                continue
                            }
                            val hint = fetched.mediaHints[candidateUrl]
                            val enqueued = scheduler.enqueueResolvedItem(
                                rawUrl = candidateUrl,
                                category = preset.targetCategory,
                                directMediaUrl = hint?.directMediaUrl,
                                mediaTitle = hint?.title,
                                isGif = hint?.isGif ?: false
                            )
                            if (enqueued) {
                                if (key.isNotEmpty()) seenKeys.add(key)
                                addedCount++
                                sourceAdded++
                            }
                        }
                        sourceCounts.add(sourceLabel to sourceAdded)
                        val loadedAt = System.currentTimeMillis()
                        presetDao.updateSourceLastLoaded(source.id, loadedAt)
                        presetDao.updatePresetLastLoaded(presetId, loadedAt)
                        reportProgress(
                            sourceLabel = sourceLabel,
                            stepIndex = index + 1,
                            progressPercent = ((index + 1) * 100) / sources.size
                        )
                    },
                    onFailure = { err ->
                        if (err is CancellationException) throw err
                        failedSources++
                        sourceCounts.add(sourceLabel to 0)
                        failureDetails.add("$sourceLabel: ${sanitizeErrorReason(err)}")
                    }
                )

                // Polite short delay between sources
                if (index < sources.lastIndex && !isStopped) {
                    delay(POLITE_SOURCE_DELAY_MS)
                }
            }

            if (isStopped) {
                val cancelledSummary = if (addedCount > 0) {
                    "Cancelled · $addedCount item${if (addedCount == 1) "" else "s"} already queued"
                } else {
                    "Bulk import cancelled"
                }
                return@withContext Result.success(
                    workDataOf(
                        KEY_PRESET_ID to presetId,
                        KEY_SOURCE_ID to sourceId,
                        KEY_RESULT_SUMMARY to cancelledSummary,
                        KEY_ADDED_COUNT to addedCount,
                        KEY_QUEUED_COUNT to addedCount,
                        KEY_SKIPPED_COUNT to skippedCount,
                        KEY_FAILED_SOURCES to failedSources,
                        KEY_REQUESTED_COUNT to totalRequestedCount,
                        KEY_SOURCE_BREAKDOWN to BulkImportHelpers.formatSourceBreakdown(
                            BulkImportHelpers.filterSourceCountsForBreakdown(sourceCounts, failureDetails)
                        ).take(600)
                    )
                )
            }

            val breakdownText = BulkImportHelpers.formatSourceBreakdown(
                BulkImportHelpers.filterSourceCountsForBreakdown(sourceCounts, failureDetails)
            ).take(600)
            val summary = BulkImportHelpers.buildSummaryMessage(
                addedCount = addedCount,
                skippedCount = skippedCount,
                targetCategory = preset.targetCategory,
                failedSources = failedSources,
                failureDetails = failureDetails,
                requestedCount = totalRequestedCount,
                sourceCounts = sourceCounts
            )

            postNotificationSafe(
                notifId = summaryNotifId,
                notification = buildSummaryNotification(
                    notifId = summaryNotifId,
                    title = preset.name,
                    contentText = summary,
                    isError = addedCount == 0 && failedSources > 0,
                    category = preset.targetCategory
                )
            )

            Result.success(
                workDataOf(
                    KEY_PRESET_ID to presetId,
                    KEY_SOURCE_ID to sourceId,
                    KEY_RESULT_SUMMARY to summary,
                    KEY_FAILURE_DETAILS to failureDetails.joinToString("; ").take(500),
                    KEY_ADDED_COUNT to addedCount,
                    KEY_QUEUED_COUNT to addedCount,
                    KEY_SKIPPED_COUNT to skippedCount,
                    KEY_FAILED_SOURCES to failedSources,
                    KEY_REQUESTED_COUNT to totalRequestedCount,
                    KEY_SOURCE_BREAKDOWN to breakdownText
                )
            )
        } finally {
            cancelNotificationSafe(progressNotifId)
        }
    }

    private sealed interface FetchOutcome {
        data class Ok(val body: String) : FetchOutcome
        data class Err(val reason: String) : FetchOutcome
    }

    private data class SourceFetchResult(
        val urls: List<String>,
        val skippedDuplicates: Int = 0,
        val mediaHints: Map<String, RedditWebViewFetcher.DirectMediaHint> = emptyMap()
    )

    private suspend fun fetchRedditSourceUrls(
        source: BulkSourceEntity,
        savedCookiesText: String?,
        existingDedupKeys: Set<String>
    ): kotlin.Result<SourceFetchResult> = runCatching {
        val sort = RedditSort.fromString(source.redditSort)
        val targetCount = source.itemCount.coerceIn(
            BulkImportHelpers.MIN_ITEM_COUNT,
            BulkImportHelpers.MAX_ITEM_COUNT
        )
        val collected = LinkedHashSet<String>()
        val mediaHints = LinkedHashMap<String, RedditWebViewFetcher.DirectMediaHint>()
        val seenKeysLocal = HashSet<String>(existingDedupKeys)
        val countedDuplicateKeys = HashSet<String>()
        var skippedDuplicates = 0
        var afterToken: String? = null
        var pagesFetched = 0
        var lastJsonError: String? = null

        // Steps (a) & (b): old.reddit.com/.json -> www.reddit.com/.json (with saved cookies, then anon over18=1 fallback)
        while (collected.size < targetCount && pagesFetched < MAX_REDDIT_PAGES) {
            val jsonOutcome = requestRedditListingJson(
                handleOrUrl = source.handleOrUrl,
                sort = sort,
                itemCount = targetCount,
                videosOnly = source.redditVideosOnly,
                afterToken = afterToken,
                savedCookiesText = savedCookiesText
            )

            val parsedPage = when (jsonOutcome) {
                is FetchOutcome.Ok -> parseRedditListingPage(
                    jsonBody = jsonOutcome.body,
                    videosOnly = source.redditVideosOnly
                )
                is FetchOutcome.Err -> {
                    lastJsonError = jsonOutcome.reason
                    null
                }
            }

            if (parsedPage == null) {
                if (jsonOutcome is FetchOutcome.Ok) {
                    lastJsonError = "JSON parse error"
                }
                break
            }

            for (permalink in parsedPage.permalinks) {
                if (collected.size >= targetCount) break
                val dedupKey = BulkImportHelpers.dedupKeyForUrl(permalink)
                if (dedupKey.isNotEmpty() && dedupKey in seenKeysLocal) {
                    if (dedupKey in existingDedupKeys && countedDuplicateKeys.add(dedupKey)) {
                        skippedDuplicates++
                    }
                    continue
                }
                if (dedupKey.isNotEmpty()) {
                    seenKeysLocal.add(dedupKey)
                }
                collected.add(permalink)
                parsedPage.mediaHints[permalink]?.let { mediaHints[permalink] = it }
            }

            pagesFetched++
            afterToken = parsedPage.afterToken
            if (afterToken.isNullOrBlank()) break
            if (collected.size < targetCount && pagesFetched < MAX_REDDIT_PAGES) {
                delay(REDDIT_PAGE_DELAY_MS)
            }
        }

        if (pagesFetched > 0) {
            return@runCatching SourceFetchResult(collected.toList(), skippedDuplicates, mediaHints)
        }

        // Steps (c) & (d): old.reddit.com/.rss -> www.reddit.com/.rss fallback
        val rssOutcome = requestRedditRssPermalinks(
            handleOrUrl = source.handleOrUrl,
            sort = sort,
            itemCount = targetCount,
            videosOnly = source.redditVideosOnly,
            savedCookiesText = savedCookiesText
        )
        val rssLinks = rssOutcome.getOrNull()
        if (!rssLinks.isNullOrEmpty()) {
            return@runCatching SourceFetchResult(rssLinks, skippedDuplicates = 0)
        }

        val rssReason = rssOutcome.exceptionOrNull()?.let(::sanitizeErrorReason)
        val okHttpReason = BulkImportHelpers.pickRedditListingError(
            errors = listOfNotNull(lastJsonError, rssReason),
            fallback = "Reddit listing unavailable"
        )

        // Step (e): Headless old.reddit.com WebView fallback on HTTP 403 / 429 / HTML block (paginates up to 8 pages)
        val shouldTryWebView = BulkImportHelpers.shouldTriggerRedditWebViewFallback(okHttpReason) ||
            BulkImportHelpers.shouldTriggerRedditWebViewFallback(lastJsonError) ||
            BulkImportHelpers.shouldTriggerRedditWebViewFallback(rssReason)
        if (shouldTryWebView) {
            val oldRedditHtmlUrl = BulkImportHelpers.buildOldRedditHtmlListingUrl(source.handleOrUrl, sort)
                ?: throw IllegalStateException(
                    BulkImportHelpers.formatRedditWebViewCombinedError(okHttpReason, "invalid subreddit")
                )
            if (RedditFallbackHelpers.isHttp429Error(okHttpReason)) {
                delay(LISTING_429_PAUSE_MS)
            }
            val rssFallbackUrl = BulkImportHelpers.buildRedditRssUrl(
                handleOrUrl = source.handleOrUrl,
                sort = sort,
                itemCount = targetCount,
                videosOnly = source.redditVideosOnly,
                host = RedditFallbackHelpers.OLD_REDDIT_HOST
            )
            val wvResult = try {
                RedditWebViewFetcher.fetchSubredditPermalinks(
                    context = applicationContext,
                    listingUrl = oldRedditHtmlUrl,
                    savedCookiesText = savedCookiesText,
                    itemCount = targetCount,
                    videosOnly = source.redditVideosOnly,
                    existingDedupKeys = existingDedupKeys,
                    rssFallbackUrl = rssFallbackUrl
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                RedditWebViewFetcher.ListingResult(emptyList(), sanitizeErrorReason(t))
            }
            if (wvResult.permalinks.isNotEmpty() || wvResult.skippedDuplicates > 0) {
                return@runCatching SourceFetchResult(
                    urls = wvResult.permalinks,
                    skippedDuplicates = wvResult.skippedDuplicates,
                    mediaHints = wvResult.mediaHints
                )
            }
            val wvErr = wvResult.error?.takeIf { it.isNotBlank() } ?: "0 posts"
            throw IllegalStateException(
                BulkImportHelpers.formatRedditWebViewCombinedError(okHttpReason, wvErr)
            )
        }

        throw IllegalStateException(okHttpReason)
    }

    private fun requestRedditListingJson(
        handleOrUrl: String,
        sort: RedditSort,
        itemCount: Int,
        videosOnly: Boolean,
        afterToken: String?,
        savedCookiesText: String?
    ): FetchOutcome {
        val hosts = listOf(RedditFallbackHelpers.OLD_REDDIT_HOST, "www.reddit.com")
        val errors = mutableListOf<String>()
        for (host in hosts) {
            val endpoint = BulkImportHelpers.buildRedditListingUrl(
                handleOrUrl = handleOrUrl,
                sort = sort,
                itemCount = itemCount,
                videosOnly = videosOnly,
                host = host,
                afterToken = afterToken
            ) ?: return FetchOutcome.Err("Invalid subreddit")

            val outcome = executeRedditGetWithCookieFallback(
                endpoint = endpoint,
                host = host,
                acceptHeader = "application/json",
                savedCookiesText = savedCookiesText,
                isRss = false
            )
            if (outcome is FetchOutcome.Ok) return outcome
            if (outcome is FetchOutcome.Err) errors.add(outcome.reason)
        }
        return FetchOutcome.Err(BulkImportHelpers.pickRedditListingError(errors, "JSON unavailable"))
    }

    private fun requestRedditRssPermalinks(
        handleOrUrl: String,
        sort: RedditSort,
        itemCount: Int,
        videosOnly: Boolean,
        savedCookiesText: String?
    ): kotlin.Result<List<String>> {
        val hosts = listOf(RedditFallbackHelpers.OLD_REDDIT_HOST, "www.reddit.com")
        val errors = mutableListOf<String>()
        for (host in hosts) {
            val endpoint = BulkImportHelpers.buildRedditRssUrl(
                handleOrUrl = handleOrUrl,
                sort = sort,
                itemCount = itemCount,
                videosOnly = videosOnly,
                host = host
            ) ?: return kotlin.Result.failure(IllegalArgumentException("Invalid subreddit"))

            val outcome = executeRedditGetWithCookieFallback(
                endpoint = endpoint,
                host = host,
                acceptHeader = "application/atom+xml, application/xml, text/xml;q=0.9, */*;q=0.8",
                savedCookiesText = savedCookiesText,
                isRss = true
            )
            when (outcome) {
                is FetchOutcome.Ok -> {
                    val links = BulkImportHelpers.parseRedditRssPermalinks(outcome.body, itemCount)
                    if (links.isNotEmpty()) {
                        return kotlin.Result.success(links)
                    }
                    errors.add("RSS parse error")
                }
                is FetchOutcome.Err -> {
                    errors.add(outcome.reason)
                }
            }
        }
        return kotlin.Result.failure(
            IllegalStateException(BulkImportHelpers.pickRedditListingError(errors, "RSS unavailable"))
        )
    }

    private fun executeRedditGetWithCookieFallback(
        endpoint: String,
        host: String,
        acceptHeader: String,
        savedCookiesText: String?,
        isRss: Boolean
    ): FetchOutcome {
        val hasSavedHostCookies = !savedCookiesText.isNullOrBlank() &&
            RedditFallbackHelpers.parseNetscapeCookiesForHost(savedCookiesText, host).isNotEmpty()

        if (hasSavedHostCookies) {
            val authCookieHeader = RedditFallbackHelpers.buildRedditCookieHeader(savedCookiesText, host)
            val authOutcome = executeRedditSingleGet(endpoint, acceptHeader, authCookieHeader, isRss)
            if (authOutcome is FetchOutcome.Ok) return authOutcome

            // Fall back once to anonymous with over18=1 if cookie-authenticated request returned 401/403 or failed
            val anonOutcome = executeRedditSingleGet(endpoint, acceptHeader, "over18=1", isRss)
            return if (anonOutcome is FetchOutcome.Ok) anonOutcome else authOutcome
        }

        return executeRedditSingleGet(endpoint, acceptHeader, "over18=1", isRss)
    }

    private fun executeRedditSingleGet(
        endpoint: String,
        acceptHeader: String,
        cookieHeader: String,
        isRss: Boolean
    ): FetchOutcome {
        val request = Request.Builder()
            .url(endpoint)
            .header("User-Agent", BulkImportHelpers.CHROME_MOBILE_USER_AGENT)
            .header("Accept", acceptHeader)
            .header("Cookie", cookieHeader)
            .build()

        return try {
            httpClient.newCall(request).execute().use { resp ->
                val code = resp.code
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@use FetchOutcome.Err("HTTP $code")
                }
                val lowerStart = text.take(1500).trimStart().lowercase()
                val looksLikeHtml = contentType.contains("text/html") ||
                    lowerStart.startsWith("<!doctype") ||
                    lowerStart.startsWith("<html") ||
                    lowerStart.contains("blocked by network security") ||
                    lowerStart.contains("whoa there, pardner") ||
                    lowerStart.contains("prove your humanity") ||
                    lowerStart.contains("unable to access")
                if (looksLikeHtml) {
                    return@use FetchOutcome.Err("HTML block")
                }
                if (isRss) {
                    val looksLikeXml = lowerStart.startsWith("<?xml") ||
                        lowerStart.contains("<feed") ||
                        lowerStart.contains("<entry")
                    if (looksLikeXml) FetchOutcome.Ok(text) else FetchOutcome.Err("RSS parse error")
                } else {
                    if (RedditFallbackHelpers.isRedditJsonPayload(text)) {
                        FetchOutcome.Ok(text)
                    } else {
                        FetchOutcome.Err("JSON parse error")
                    }
                }
            }
        } catch (t: Throwable) {
            FetchOutcome.Err(sanitizeErrorReason(t))
        }
    }

    private fun sanitizeErrorReason(err: Throwable?): String {
        if (err == null) return "Unknown error"
        val rawMsg = err.message.orEmpty()
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (rawMsg.isEmpty()) return err.javaClass.simpleName
        val lower = rawMsg.lowercase()
        if (lower.contains("<html") || lower.contains("<!doctype")) {
            return "HTML block"
        }
        val stripped = rawMsg.replace(Regex("""<[^>]*>"""), "").trim()
        val finalMsg = stripped.ifEmpty { err.javaClass.simpleName }
        // Keep concise messages (e.g. "HTTP 403", "OkHttp 403, WebView timeout", "HTML block") directly
        return if (finalMsg.startsWith("HTTP ", true) ||
            finalMsg.startsWith("OkHttp ", true) ||
            finalMsg == "HTML block" ||
            finalMsg == "JSON parse error" ||
            finalMsg == "RSS parse error" ||
            finalMsg == "Invalid subreddit"
        ) {
            finalMsg
        } else {
            val shortMsg = finalMsg.take(64)
            if (err is IllegalStateException || err is IllegalArgumentException) {
                shortMsg
            } else {
                "${err.javaClass.simpleName}: $shortMsg"
            }
        }
    }

    private data class RedditPage(
        val permalinks: List<String>,
        val afterToken: String?,
        val mediaHints: Map<String, RedditWebViewFetcher.DirectMediaHint> = emptyMap()
    )

    private fun parseRedditListingPage(jsonBody: String, videosOnly: Boolean): RedditPage? {
        val root = runCatching { JSONObject(jsonBody) }.getOrNull() ?: return null
        val dataObj = root.optJSONObject("data") ?: return null
        val afterToken = dataObj.optString("after")
            .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
        val children = dataObj.optJSONArray("children") ?: return RedditPage(emptyList(), afterToken)

        val out = LinkedHashSet<String>()
        val hints = LinkedHashMap<String, RedditWebViewFetcher.DirectMediaHint>()
        for (i in 0 until children.length()) {
            val post = children.optJSONObject(i)?.optJSONObject("data") ?: continue
            if (post.optBoolean("stickied", false) || post.optBoolean("pinned", false)) continue
            val removedBy = post.optString("removed_by_category")
            if (removedBy.isNotBlank() && !removedBy.equals("null", ignoreCase = true)) continue
            if (post.optBoolean("is_self", false)) continue

            val crosspost = post.optJSONArray("crosspost_parent_list")
                ?.takeIf { it.length() > 0 }
                ?.optJSONObject(0)

            val isVideoOrGif = matchesVideoOrGif(post) || (crosspost != null && matchesVideoOrGif(crosspost))
            val isImage = !videosOnly && (matchesImage(post) || (crosspost != null && matchesImage(crosspost)))

            if (!isVideoOrGif && !isImage) continue

            val permalink = BulkImportHelpers.normalizeRedditPermalink(post.optString("permalink"))
            if (permalink != null) {
                out.add(permalink)
                val title = post.optString("title").trim().take(120).takeIf { it.isNotEmpty() }
                val direct = extractDirectMediaHint(post, title)
                    ?: crosspost?.let { extractDirectMediaHint(it, title) }
                    ?: title?.let { RedditWebViewFetcher.DirectMediaHint(title = it) }
                if (direct != null) {
                    hints[permalink] = direct
                }
            }
        }
        return RedditPage(out.toList(), afterToken, hints)
    }

    private fun extractDirectMediaHint(
        post: JSONObject,
        title: String?
    ): RedditWebViewFetcher.DirectMediaHint? {
        // 1. preview.images[0].variants.mp4.source.url (real MP4 for GIFs & previews)
        val previewMp4Url = post.optJSONObject("preview")
            ?.optJSONArray("images")
            ?.takeIf { it.length() > 0 }
            ?.optJSONObject(0)
            ?.optJSONObject("variants")
            ?.optJSONObject("mp4")
            ?.optJSONObject("source")
            ?.optString("url")
            ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?.let(RedditFallbackHelpers::unescapeHtmlAndJson)
            ?.trim()
        if (!previewMp4Url.isNullOrBlank() && RedditFallbackHelpers.isDirectRedditCdnUrl(previewMp4Url)) {
            return RedditWebViewFetcher.DirectMediaHint(
                directMediaUrl = previewMp4Url,
                title = title,
                isGif = true
            )
        }

        // 2. preview.reddit_video_preview fallback_url
        val previewVideo = post.optJSONObject("preview")?.optJSONObject("reddit_video_preview")
        if (previewVideo != null) {
            val url = RedditFallbackHelpers.unescapeHtmlAndJson(previewVideo.optString("fallback_url")).trim()
            if (url.isNotBlank() && !url.equals("null", true) && RedditFallbackHelpers.isDirectRedditCdnUrl(url)) {
                return RedditWebViewFetcher.DirectMediaHint(
                    directMediaUrl = url,
                    title = title,
                    isGif = previewVideo.optBoolean("is_gif", false)
                )
            }
        }

        // 3. Hosted reddit_video (media / secure_media)
        val secureVid = post.optJSONObject("secure_media")?.optJSONObject("reddit_video")
        val plainVid = post.optJSONObject("media")?.optJSONObject("reddit_video")
        val redditVideo = listOfNotNull(secureVid, plainVid).firstOrNull {
            it.optString("fallback_url").let { u -> u.isNotBlank() && !u.equals("null", true) }
        }
        if (redditVideo != null) {
            val url = RedditFallbackHelpers.unescapeHtmlAndJson(redditVideo.optString("fallback_url")).trim()
            if (RedditFallbackHelpers.isDirectRedditCdnUrl(url)) {
                return RedditWebViewFetcher.DirectMediaHint(
                    directMediaUrl = url,
                    title = title,
                    isGif = redditVideo.optBoolean("is_gif", false)
                )
            }
        }

        // 4. media_metadata.<id>.s.mp4 (when e == "AnimatedImage") — fallback to s.gif only if no mp4 exists
        val mediaMetadata = post.optJSONObject("media_metadata")
        if (mediaMetadata != null) {
            val galleryItems = post.optJSONObject("gallery_data")?.optJSONArray("items")
            val totalEntries = galleryItems?.length() ?: mediaMetadata.length()
            if (totalEntries == 1) {
                val onlyId = galleryItems?.optJSONObject(0)?.optString("media_id").orEmpty()
                    .ifBlank { mediaMetadata.keys().takeIf { it.hasNext() }?.next().orEmpty() }
                val meta = mediaMetadata.optJSONObject(onlyId)
                val isAnimated = meta?.optString("e").equals("AnimatedImage", ignoreCase = true)
                val src = meta?.optJSONObject("s")
                val mp4 = src?.optString("mp4")?.let(RedditFallbackHelpers::unescapeHtmlAndJson)?.trim()
                    ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                val gif = src?.optString("gif")?.let(RedditFallbackHelpers::unescapeHtmlAndJson)?.trim()
                    ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                val animUrl = mp4 ?: if (isAnimated) gif else null
                if (animUrl != null && RedditFallbackHelpers.isDirectRedditCdnUrl(animUrl)) {
                    return RedditWebViewFetcher.DirectMediaHint(
                        directMediaUrl = animUrl,
                        title = title,
                        isGif = true
                    )
                }
            }
        }

        // 5. Direct destination URL — rewrite i.imgur.com/<id>.gifv or .gif -> .mp4; skip static preview.redd.it
        val rawUrl = post.optString("url_overridden_by_dest").ifBlank { post.optString("url") }
            .let(RedditFallbackHelpers::unescapeHtmlAndJson)
            .trim()
        val imgurMp4 = RedditFallbackHelpers.rewriteImgurGifToMp4(rawUrl)
        if (imgurMp4 != null) {
            return RedditWebViewFetcher.DirectMediaHint(
                directMediaUrl = imgurMp4,
                title = title,
                isGif = true
            )
        }
        if (RedditFallbackHelpers.isDirectRedditCdnUrl(rawUrl) &&
            !RedditFallbackHelpers.isStaticRedditPreviewUrl(rawUrl)
        ) {
            val cleanLower = rawUrl.lowercase().substringBefore('?')
            return RedditWebViewFetcher.DirectMediaHint(
                directMediaUrl = rawUrl,
                title = title,
                isGif = cleanLower.endsWith(".gif") || cleanLower.endsWith(".gifv")
            )
        }

        return null
    }

    private fun matchesVideoOrGif(post: JSONObject): Boolean {
        if (post.optBoolean("is_video", false)) return true
        val postHint = post.optString("post_hint").lowercase()
        if (postHint == "hosted:video" || postHint == "rich:video") return true

        val secureMedia = post.optJSONObject("secure_media")
        val media = post.optJSONObject("media")
        if (secureMedia?.optJSONObject("reddit_video") != null ||
            media?.optJSONObject("reddit_video") != null
        ) {
            return true
        }
        val oembed = secureMedia?.optJSONObject("oembed") ?: media?.optJSONObject("oembed")
        if (oembed != null) {
            val oembedType = oembed.optString("type").lowercase()
            val provider = oembed.optString("provider_name").lowercase()
            if (oembedType == "video" &&
                (provider.contains("redgifs") || provider.contains("gfycat") || provider.contains("imgur"))
            ) {
                return true
            }
        }
        val preview = post.optJSONObject("preview")
        val previewVideo = preview?.optJSONObject("reddit_video_preview")
        if (previewVideo != null && (
                previewVideo.optString("fallback_url").isNotBlank() ||
                    previewVideo.optString("hls_url").isNotBlank() ||
                    previewVideo.optString("dash_url").isNotBlank() ||
                    previewVideo.optString("scrubber_media_url").isNotBlank()
                )
        ) {
            return true
        }
        val previewImages = preview?.optJSONArray("images")
        if (previewImages != null) {
            for (i in 0 until previewImages.length()) {
                val variants = previewImages.optJSONObject(i)?.optJSONObject("variants") ?: continue
                if (variants.optJSONObject("mp4") != null || variants.optJSONObject("gif") != null) {
                    return true
                }
            }
        }
        val mediaMetadata = post.optJSONObject("media_metadata")
        if (mediaMetadata != null) {
            val keys = mediaMetadata.keys()
            while (keys.hasNext()) {
                val meta = mediaMetadata.optJSONObject(keys.next()) ?: continue
                val src = meta.optJSONObject("s")
                val mime = meta.optString("m").lowercase()
                val hasAnimatedType = meta.optString("e").equals("AnimatedImage", ignoreCase = true) ||
                    mime == "image/gif" ||
                    mime == "video/mp4" ||
                    mime == "video/webm"
                val hasAnimatedSrc = src != null && (
                    src.optString("mp4").let { it.isNotBlank() && !it.equals("null", true) } ||
                        src.optString("gif").let { it.isNotBlank() && !it.equals("null", true) }
                    )
                if (hasAnimatedType || hasAnimatedSrc) return true
            }
        }

        val url = post.optString("url_overridden_by_dest").ifBlank { post.optString("url") }
        val domain = post.optString("domain")
        return BulkImportHelpers.isRedditVideoOrGifUrl(url = url, domain = domain)
    }

    private fun matchesImage(post: JSONObject): Boolean {
        if (post.optBoolean("is_gallery", false)) return true
        val postHint = post.optString("post_hint").lowercase()
        if (postHint == "image") return true

        val domain = post.optString("domain").lowercase()
        if (domain == "i.redd.it" || domain == "i.imgur.com") return true

        val url = post.optString("url_overridden_by_dest").ifBlank { post.optString("url") }
        val cleanUrl = url.substringBefore('?').substringBefore('#').lowercase()
        return cleanUrl.endsWith(".jpg") ||
            cleanUrl.endsWith(".jpeg") ||
            cleanUrl.endsWith(".png") ||
            cleanUrl.endsWith(".webp") ||
            cleanUrl.endsWith(".heic")
    }

    private suspend fun fetchYouTubeSourceUrls(
        app: ReelVaultApp,
        source: BulkSourceEntity,
        allowCookies: Boolean,
        tempDir: java.io.File
    ): kotlin.Result<List<String>> {
        val tempCookieFile = if (allowCookies) {
            app.secureCookieStore.writeTempCookieCopy(tempDir, "bulk_yt_${source.id}_${System.currentTimeMillis()}")
        } else {
            null
        }
        return try {
            app.extractor.expandYouTubeSourceUrls(
                url = source.handleOrUrl,
                itemCount = source.itemCount,
                cookiesFile = tempCookieFile
            )
        } finally {
            runCatching { tempCookieFile?.delete() }
        }
    }

    private fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun postNotificationSafe(notifId: Int, notification: android.app.Notification) {
        if (!canPostNotifications()) return
        runCatching {
            applicationContext.getSystemService(NotificationManager::class.java)
                .notify(notifId, notification)
        }
    }

    private fun cancelNotificationSafe(notifId: Int) {
        runCatching {
            applicationContext.getSystemService(NotificationManager::class.java)
                .cancel(notifId)
        }
    }

    private fun buildOpenTabPendingIntent(notifId: Int, category: VaultCategory): PendingIntent {
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(DownloadWorker.EXTRA_OPEN_TAB, category.name)
        }
        return PendingIntent.getActivity(
            applicationContext,
            ("bulk_${category.name}_$notifId").hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createForegroundInfo(
        notifId: Int,
        title: String,
        contentText: String,
        progress: Int,
        indeterminate: Boolean,
        category: VaultCategory
    ): ForegroundInfo {
        val notification = buildProgressNotification(
            notifId = notifId,
            title = title,
            contentText = contentText,
            progress = progress,
            indeterminate = indeterminate,
            category = category
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notifId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    private fun buildProgressNotification(
        notifId: Int,
        title: String,
        contentText: String,
        progress: Int,
        indeterminate: Boolean,
        category: VaultCategory
    ) = NotificationCompat.Builder(applicationContext, DownloadWorker.CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(title)
        .setContentText(contentText)
        .setContentIntent(buildOpenTabPendingIntent(notifId, category))
        .setProgress(100, progress, indeterminate)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .build()

    private fun buildSummaryNotification(
        notifId: Int,
        title: String,
        contentText: String,
        isError: Boolean,
        category: VaultCategory
    ) = NotificationCompat.Builder(applicationContext, DownloadWorker.CHANNEL_ID)
        .setSmallIcon(
            if (isError) android.R.drawable.stat_notify_error
            else android.R.drawable.stat_sys_download_done
        )
        .setContentTitle(title)
        .setContentText(contentText)
        .setContentIntent(buildOpenTabPendingIntent(notifId, category))
        .setAutoCancel(true)
        .setOngoing(false)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .build()

    private fun ensureChannel() {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(DownloadWorker.CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                DownloadWorker.CHANNEL_ID,
                "Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        const val KEY_PRESET_ID = "preset_id"
        const val KEY_SOURCE_ID = "source_id"
        const val KEY_PROGRESS_TEXT = "progress_text"
        const val KEY_RESULT_SUMMARY = "result_summary"
        const val KEY_FAILURE_DETAILS = "failure_details"
        const val KEY_ADDED_COUNT = "added_count"
        const val KEY_QUEUED_COUNT = "queued_count"
        const val KEY_SKIPPED_COUNT = "skipped_count"
        const val KEY_FAILED_SOURCES = "failed_sources"
        const val KEY_REQUESTED_COUNT = "requested_count"
        const val KEY_SOURCE_BREAKDOWN = "source_breakdown"
        const val TAG_BULK_IMPORT = "manual_bulk_import"

        private const val BULK_NOTIF_BASE_ID = 42000
        private const val POLITE_SOURCE_DELAY_MS = 900L
        private const val REDDIT_PAGE_DELAY_MS = 1_200L
        private const val LISTING_429_PAUSE_MS = 2_500L
        private const val MAX_REDDIT_PAGES = 8

        internal fun formatProgressText(
            sourceLabel: String,
            currentIndex: Int,
            totalSources: Int,
            queuedCount: Int
        ): String = if (queuedCount > 0) {
            "Loading $sourceLabel ($currentIndex/$totalSources) · $queuedCount queued"
        } else {
            "Loading $sourceLabel ($currentIndex/$totalSources)..."
        }

        fun enqueuePreset(context: Context, presetId: Long): java.util.UUID {
            val request = OneTimeWorkRequestBuilder<BulkImportWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setInputData(
                    workDataOf(
                        KEY_PRESET_ID to presetId,
                        KEY_SOURCE_ID to -1L
                    )
                )
                .addTag(TAG_BULK_IMPORT)
                .build()
            WorkManager.getInstance(context).enqueue(request)
            return request.id
        }

        fun enqueueSource(context: Context, presetId: Long, sourceId: Long): java.util.UUID {
            val request = OneTimeWorkRequestBuilder<BulkImportWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setInputData(
                    workDataOf(
                        KEY_PRESET_ID to presetId,
                        KEY_SOURCE_ID to sourceId
                    )
                )
                .addTag(TAG_BULK_IMPORT)
                .build()
            WorkManager.getInstance(context).enqueue(request)
            return request.id
        }
    }
}
