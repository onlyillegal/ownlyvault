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
 * new URLs into DownloadScheduler using NetworkType.CONNECTED only (no Wi-Fi-only rule,
 * no periodic/scheduled syncing).
 */
class BulkImportWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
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

            // Build canonical dedup set from existing vault items and active/queued download tasks
            val seenKeys = HashSet<String>()
            reelDao.getAllSourceUrls().forEach { url ->
                val key = BulkImportHelpers.dedupKeyForUrl(url)
                if (key.isNotEmpty()) seenKeys.add(key)
            }
            taskDao.getNonFailedUrls().forEach { url ->
                val key = BulkImportHelpers.dedupKeyForUrl(url)
                if (key.isNotEmpty()) seenKeys.add(key)
            }

            val settings = runCatching { app.preferences.settingsFlow.first() }.getOrNull()
            val allowCookies = settings?.cookiesEnabled == true && app.secureCookieStore.hasCookies()

            var addedCount = 0
            var skippedCount = 0
            var failedSources = 0
            var succeededSources = 0
            val now = System.currentTimeMillis()

            for ((index, source) in sources.withIndex()) {
                if (isStopped) break

                val sourceLabel = source.displayName.ifBlank { source.handleOrUrl }
                postNotificationSafe(
                    notifId = progressNotifId,
                    notification = buildProgressNotification(
                        notifId = progressNotifId,
                        title = activeTitle,
                        contentText = "(${index + 1}/${sources.size}) $sourceLabel",
                        progress = ((index * 100) / sources.size).coerceIn(0, 99),
                        indeterminate = false,
                        category = preset.targetCategory
                    )
                )
                setProgress(
                    workDataOf(
                        KEY_PRESET_ID to presetId,
                        KEY_SOURCE_ID to sourceId,
                        KEY_PROGRESS_TEXT to "Loading $sourceLabel (${index + 1}/${sources.size})..."
                    )
                )

                val fetchedUrls: kotlin.Result<List<String>> = when (source.platform) {
                    BulkPlatform.REDDIT -> fetchRedditSourceUrls(source)
                    BulkPlatform.YOUTUBE -> fetchYouTubeSourceUrls(
                        app = app,
                        source = source,
                        allowCookies = allowCookies,
                        tempDir = storage.tempDir
                    )
                }

                fetchedUrls.fold(
                    onSuccess = { urls ->
                        succeededSources++
                        val capped = urls.take(
                            source.itemCount.coerceIn(
                                BulkImportHelpers.MIN_ITEM_COUNT,
                                BulkImportHelpers.MAX_ITEM_COUNT
                            )
                        )
                        for (candidateUrl in capped) {
                            val key = BulkImportHelpers.dedupKeyForUrl(candidateUrl)
                            if (key.isNotEmpty() && key in seenKeys) {
                                skippedCount++
                                continue
                            }
                            val enqueued = scheduler.enqueueResolvedItem(
                                rawUrl = candidateUrl,
                                category = preset.targetCategory
                            )
                            if (enqueued) {
                                if (key.isNotEmpty()) seenKeys.add(key)
                                addedCount++
                            }
                        }
                        presetDao.updateSourceLastLoaded(source.id, now)
                    },
                    onFailure = {
                        failedSources++
                    }
                )

                // Polite short delay between sources
                if (index < sources.lastIndex && !isStopped) {
                    delay(POLITE_SOURCE_DELAY_MS)
                }
            }

            if (succeededSources > 0) {
                presetDao.updatePresetLastLoaded(presetId, now)
            }

            val summary = BulkImportHelpers.buildSummaryMessage(
                addedCount = addedCount,
                skippedCount = skippedCount,
                targetCategory = preset.targetCategory,
                failedSources = failedSources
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
                    KEY_ADDED_COUNT to addedCount,
                    KEY_SKIPPED_COUNT to skippedCount,
                    KEY_FAILED_SOURCES to failedSources
                )
            )
        } finally {
            cancelNotificationSafe(progressNotifId)
        }
    }

    private suspend fun fetchRedditSourceUrls(source: BulkSourceEntity): kotlin.Result<List<String>> = runCatching {
        val sort = RedditSort.fromString(source.redditSort)
        val targetCount = source.itemCount.coerceIn(
            BulkImportHelpers.MIN_ITEM_COUNT,
            BulkImportHelpers.MAX_ITEM_COUNT
        )
        val collected = LinkedHashSet<String>()
        var afterToken: String? = null
        var pagesFetched = 0

        while (collected.size < targetCount && pagesFetched < MAX_REDDIT_PAGES) {
            val jsonBody = requestRedditListingJson(
                handleOrUrl = source.handleOrUrl,
                sort = sort,
                itemCount = targetCount,
                videosOnly = source.redditVideosOnly,
                afterToken = afterToken
            ) ?: if (pagesFetched == 0) {
                throw IllegalStateException("Could not load ${source.displayName}")
            } else {
                break
            }

            val page = parseRedditListingPage(
                jsonBody = jsonBody,
                videosOnly = source.redditVideosOnly
            )
            for (permalink in page.permalinks) {
                collected.add(permalink)
                if (collected.size >= targetCount) break
            }

            pagesFetched++
            afterToken = page.afterToken
            if (afterToken.isNullOrBlank()) break
            if (collected.size < targetCount) {
                delay(350L)
            }
        }

        collected.toList()
    }

    private fun requestRedditListingJson(
        handleOrUrl: String,
        sort: RedditSort,
        itemCount: Int,
        videosOnly: Boolean,
        afterToken: String?
    ): String? {
        val hosts = listOf(RedditFallbackHelpers.OLD_REDDIT_HOST, "www.reddit.com")
        for (host in hosts) {
            val endpoint = BulkImportHelpers.buildRedditListingUrl(
                handleOrUrl = handleOrUrl,
                sort = sort,
                itemCount = itemCount,
                videosOnly = videosOnly,
                host = host,
                afterToken = afterToken
            ) ?: return null

            val request = Request.Builder()
                .url(endpoint)
                .header("User-Agent", RedditFallbackHelpers.REDDIT_API_USER_AGENT)
                .header("Accept", "application/json")
                .header("Cookie", "over18=1")
                .build()

            val body = runCatching {
                httpClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val text = resp.body?.string().orEmpty()
                    if (RedditFallbackHelpers.isRedditJsonPayload(text)) text else null
                }
            }.getOrNull()

            if (body != null) return body
        }
        return null
    }

    private data class RedditPage(
        val permalinks: List<String>,
        val afterToken: String?
    )

    private fun parseRedditListingPage(jsonBody: String, videosOnly: Boolean): RedditPage {
        val root = runCatching { JSONObject(jsonBody) }.getOrNull()
            ?: return RedditPage(emptyList(), null)
        val dataObj = root.optJSONObject("data") ?: return RedditPage(emptyList(), null)
        val afterToken = dataObj.optString("after")
            .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
        val children = dataObj.optJSONArray("children") ?: return RedditPage(emptyList(), afterToken)

        val out = LinkedHashSet<String>()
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
            }
        }
        return RedditPage(out.toList(), afterToken)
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
        if (post.optJSONObject("preview")?.optJSONObject("reddit_video_preview") != null) {
            return true
        }

        val url = post.optString("url_overridden_by_dest").ifBlank { post.optString("url") }
        if (RedditFallbackHelpers.isRedgifsUrl(url)) return true

        val domain = post.optString("domain").lowercase()
        if (domain.contains("redgifs.com") || domain == "v.redd.it" || domain.contains("gfycat.com")) {
            return true
        }

        val cleanUrl = url.substringBefore('?').substringBefore('#').lowercase()
        return cleanUrl.endsWith(".mp4") ||
            cleanUrl.endsWith(".mov") ||
            cleanUrl.endsWith(".webm") ||
            cleanUrl.endsWith(".gifv") ||
            cleanUrl.endsWith(".gif")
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
        const val KEY_ADDED_COUNT = "added_count"
        const val KEY_SKIPPED_COUNT = "skipped_count"
        const val KEY_FAILED_SOURCES = "failed_sources"
        const val TAG_BULK_IMPORT = "manual_bulk_import"

        private const val BULK_NOTIF_BASE_ID = 42000
        private const val POLITE_SOURCE_DELAY_MS = 900L
        private const val MAX_REDDIT_PAGES = 3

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
