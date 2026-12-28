package com.onlyillegal.reelvault.data.extractor

import android.content.Context
import android.media.MediaMetadataRetriever
import com.onlyillegal.reelvault.data.db.MediaType
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

class YtDlpVideoExtractor(
    private val context: Context
) : VideoExtractor {

    private val initMutex = Mutex()
    private val redditMetaMutex = Mutex()
    private val activeProcessIds = ConcurrentHashMap<String, MutableSet<String>>()

    @Volatile
    private var lastRedditMetaLookupAtMs = 0L

    @Volatile
    private var initialized = false

    private suspend fun paceRedditMetadataLookup() {
        redditMetaMutex.withLock {
            val minSpacingMs = 1_800L + Random.nextLong(0L, 700L)
            val elapsed = System.currentTimeMillis() - lastRedditMetaLookupAtMs
            if (lastRedditMetaLookupAtMs > 0L && elapsed < minSpacingMs) {
                delay(minSpacingMs - elapsed)
            }
            lastRedditMetaLookupAtMs = System.currentTimeMillis()
        }
    }

    override fun processIdFor(taskId: String): String = "rv_dl_$taskId"

    private fun registerProcessId(taskId: String, processId: String) {
        activeProcessIds.computeIfAbsent(taskId) { ConcurrentHashMap.newKeySet() }.add(processId)
    }

    private fun unregisterProcessId(taskId: String, processId: String) {
        val set = activeProcessIds[taskId] ?: return
        set.remove(processId)
        if (set.isEmpty()) activeProcessIds.remove(taskId, set)
    }

    private fun tryResolveTitleFromJobDir(
        jobDir: File,
        emitted: AtomicBoolean,
        onTitleResolved: (String) -> Unit
    ) {
        if (emitted.get()) return
        val infoFile = runCatching {
            jobDir.listFiles()?.firstOrNull { f ->
                f.isFile && f.name.endsWith(".info.json", ignoreCase = true) && f.length() > 10L
            }
        }.getOrNull() ?: return
        val title = readTitleFromInfoJson(infoFile).take(120)
        if (title.isNotBlank() && emitted.compareAndSet(false, true)) {
            runCatching { onTitleResolved(title) }
        }
    }

    private val videoExts = setOf("mp4", "mkv", "webm", "mov", "m4v")
    private val audioExts = setOf("m4a", "mp3", "aac", "ogg", "opus", "flac", "wav", "weba")
    private val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif", "heic")
    private val browserUserAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val instagramAppUserAgent =
        "Instagram 312.0.0.34.111 Android (33/13; 420dpi; 1080x2400; Google/google; Pixel 7; panther; panther; en_US; 552503421)"

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val noRedirectClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    override suspend fun ensureInitialized() {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return
            withContext(Dispatchers.IO) {
                YoutubeDL.getInstance().init(context.applicationContext)
                FFmpeg.getInstance().init(context.applicationContext)
                initialized = true
            }
        }
    }

    override suspend fun download(
        url: String,
        taskId: String,
        tempDir: File,
        cookiesFile: File?,
        referer: String?,
        userAgent: String?,
        cookieHeaderOverride: String?,
        audioOnly: Boolean,
        onProgress: (progress: Float, etaSeconds: Long, statusLine: String) -> Unit,
        onTitleResolved: (title: String) -> Unit,
        directMediaUrl: String?,
        directMediaIsGif: Boolean
    ): Result<ExtractedMedia> = withContext(Dispatchers.IO) {
        val logBuilder = StringBuilder()
        val platform = UrlUtils.inferPlatform(url)
        val titleEmitted = AtomicBoolean(false)
        val jobDir = File(tempDir, taskId).apply {
            deleteRecursively()
            mkdirs()
        }

        val validCookies = cookiesFile?.takeIf { it.exists() && it.length() > 10L }
        val cleanCookieOverride = cookieHeaderOverride?.takeIf { it.isNotBlank() }
        val cookieHeader = cleanCookieOverride ?: validCookies?.let { buildCookieHeaderForUrl(it, url) }

        logBuilder.appendLine("=== ReelVault Download Log ===")
        logBuilder.appendLine("Platform: $platform")
        logBuilder.appendLine("Mode: ${if (audioOnly) "AUDIO_ONLY" else "MEDIA"}")
        logBuilder.appendLine("URL: $url")
        logBuilder.appendLine(
            "Cookies: ${
                when {
                    cleanCookieOverride != null -> "browser-header override"
                    validCookies != null -> "present (${validCookies.length()} B)"
                    else -> "none"
                }
            }"
        )
        if (!referer.isNullOrBlank()) logBuilder.appendLine("Referer: $referer")
        if (!userAgent.isNullOrBlank()) logBuilder.appendLine("User-Agent override: present")

        runCatching {
            // 0. Audio-only extraction path (Music vault or direct audio URL)
            if (audioOnly || UrlUtils.isDirectAudioUrl(url)) {
                if (UrlUtils.isDirectAudioUrl(url)) {
                    logBuilder.appendLine("[Strategy] Direct audio download via OkHttp")
                    val direct = downloadDirectAudio(
                        urlStr = url,
                        jobDir = jobDir,
                        taskId = taskId,
                        platform = platform,
                        cookieHeader = cookieHeader,
                        referer = referer,
                        userAgent = userAgent,
                        onProgress = onProgress,
                        logBuilder = logBuilder
                    )
                    if (direct != null) {
                        if (direct.title.isNotBlank() && titleEmitted.compareAndSet(false, true)) {
                            runCatching { onTitleResolved(direct.title) }
                        }
                        return@runCatching direct
                    }
                }

                ensureInitialized()
                onProgress(0f, 0L, "Extracting audio")
                logBuilder.appendLine("yt-dlp version: ${currentVersion() ?: "unknown"}")

                val masterCookieSnapshot = validCookies?.let { runCatching { it.readText() }.getOrNull() }
                val isIgOrYt = UrlUtils.isInstagramUrl(url) || UrlUtils.isYouTubeUrl(url)
                var lastAudioErr: Throwable? = null
                var anonAudioSawAuthError = false
                val audioPlans = buildYtDlpAudioAttempts(
                    url,
                    hasCookies = masterCookieSnapshot != null || !cleanCookieOverride.isNullOrBlank()
                )
                for ((idx, plan) in audioPlans.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    if (isIgOrYt && plan.useCookies && !anonAudioSawAuthError) {
                        logBuilder.appendLine(
                            "\n[Audio Attempt ${idx + 1}/${audioPlans.size}] skipped (cookies=true) — anonymous failure was not an auth/login/private/age-restricted error"
                        )
                        continue
                    }
                    val targetUrl = plan.urlOverride ?: url
                    jobDir.listFiles()?.forEach { it.deleteRecursively() }
                    logBuilder.appendLine(
                        "\n[Audio Attempt ${idx + 1}/${audioPlans.size}] remux=${plan.convertToM4a} cookies=${plan.useCookies} target=$targetUrl args=${plan.extraArgs}"
                    )

                    val tempCookieCopy = if (!plan.useCookies) {
                        null
                    } else if (UrlUtils.isRedditUrl(url)) {
                        File(jobDir, "cookies_copy_${taskId}.txt").apply {
                            writeText(RedditFallbackHelpers.ensureOver18InNetscapeCookies(masterCookieSnapshot))
                        }
                    } else if (masterCookieSnapshot != null) {
                        File(jobDir, "cookies_copy_${taskId}.txt").apply { writeText(masterCookieSnapshot) }
                    } else {
                        null
                    }

                    try {
                        val audioResult = executeYtDlpAudioAttempt(
                            url = targetUrl,
                            taskId = taskId,
                            jobDir = jobDir,
                            platform = platform,
                            cookiesFile = tempCookieCopy,
                            extraArgs = plan.extraArgs,
                            referer = referer,
                            userAgent = userAgent,
                            cookieHeader = if (plan.useCookies && tempCookieCopy == null) cleanCookieOverride else null,
                            convertToM4a = plan.convertToM4a,
                            onProgress = onProgress,
                            onTitleResolved = onTitleResolved,
                            titleEmitted = titleEmitted,
                            logBuilder = logBuilder
                        )
                        if (audioResult != null) return@runCatching audioResult
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Throwable) {
                        currentCoroutineContext().ensureActive()
                        lastAudioErr = e
                        val msg = e.message ?: e.javaClass.simpleName
                        logBuilder.appendLine("ERROR: $msg")
                        if (!plan.useCookies && isAuthRequiredError(msg)) {
                            anonAudioSawAuthError = true
                            logBuilder.appendLine("Detected auth/login/private/age-restricted error — authenticated fallback allowed.")
                        }
                        if (UrlUtils.isRedditUrl(url) && RedditFallbackHelpers.isHttp429Error(msg)) {
                            logBuilder.appendLine("HTTP 429 rate-limited — skipping instant yt-dlp retry.")
                            break
                        }
                    } finally {
                        tempCookieCopy?.delete()
                    }
                }

                val summary = buildFriendlyErrorSummary(platform, lastAudioErr?.message, validCookies != null)
                val is429 = UrlUtils.isRedditUrl(url) && RedditFallbackHelpers.isHttp429Error(lastAudioErr?.message)
                throw ExtractorException(summary, logBuilder.toString(), isRateLimited = is429)
            }

            // 1. Direct Image / GIF fast path (zero compression, untouched original bytes)
            if (UrlUtils.isDirectImageUrl(url)) {
                logBuilder.appendLine("[Strategy] Direct image/GIF download")
                val out = downloadDirectImage(url, jobDir, taskId, 0, cookieHeader, referer, userAgent)
                if (out != null) {
                    val isVideo = out.extension.lowercase() in videoExts
                    return@runCatching ExtractedMedia(
                        mediaType = if (isVideo) MediaType.VIDEO else MediaType.PHOTO,
                        mediaFiles = listOf(out),
                        thumbFile = if (isVideo) null else out,
                        title = filenameTitleFromUrl(url, if (isVideo) "$platform clip" else "$platform photo"),
                        platform = platform,
                        durationMs = if (isVideo) readDurationMs(out) else 0L,
                        fileSizeBytes = out.length()
                    )
                }
            }

            // 1b. Direct .gifv fast path (convert to .mp4 stream so it saves as playable video)
            val gifvMp4Url = RedditFallbackHelpers.gifvToMp4Url(url)
            if (gifvMp4Url != null) {
                logBuilder.appendLine("[Strategy] Direct .gifv -> .mp4 video download: $gifvMp4Url")
                val out = downloadDirectVideo(gifvMp4Url, jobDir, taskId, platform, cookieHeader, referer, userAgent, onProgress)
                if (out != null) return@runCatching out
            }

            // 2. Direct Video fast path (zero compression, untouched original bytes)
            if (UrlUtils.isDirectMediaUrl(url)) {
                logBuilder.appendLine("[Strategy] Direct video download")
                val out = downloadDirectVideo(url, jobDir, taskId, platform, cookieHeader, referer, userAgent, onProgress)
                if (out != null) return@runCatching out
            }

            // 2b. Direct media CDN fast path (from Bulk Import listing metadata — avoids hitting reddit.com)
            val cleanDirectUrl = directMediaUrl?.let(RedditFallbackHelpers::unescapeHtmlAndJson)?.trim()
                ?.takeIf { it.isNotBlank() && RedditFallbackHelpers.isDirectRedditCdnUrl(it) }
            if (cleanDirectUrl != null) {
                logBuilder.appendLine("[Strategy] Direct media CDN download (skipping reddit.com): $cleanDirectUrl")
                val cdnMedia = tryDirectRedditCdnDownload(
                    mediaUrl = cleanDirectUrl,
                    isGif = directMediaIsGif,
                    jobDir = jobDir,
                    taskId = taskId,
                    platform = platform,
                    cookieHeader = cookieHeader,
                    cookiesText = validCookies?.let { runCatching { it.readText() }.getOrNull() },
                    referer = referer,
                    userAgent = userAgent,
                    onProgress = onProgress,
                    onTitleResolved = onTitleResolved,
                    titleEmitted = titleEmitted,
                    logBuilder = logBuilder
                )
                if (cdnMedia != null) {
                    return@runCatching cdnMedia
                }
                logBuilder.appendLine("[Strategy] Direct media CDN download failed — falling back to post permalink")
                jobDir.listFiles()?.forEach { it.deleteRecursively() }
            }

            // 3. Primary yt-dlp execution (with platform-specific strategy & fallbacks)
            val isRedditPermalink = UrlUtils.isRedditUrl(url) && !RedditFallbackHelpers.isDirectRedditCdnUrl(url)
            if (isRedditPermalink) {
                paceRedditMetadataLookup()
            }
            ensureInitialized()
            onProgress(0f, 0L, "Extracting")
            logBuilder.appendLine("yt-dlp version: ${currentVersion() ?: "unknown"}")

            val masterCookieSnapshot = validCookies?.let { runCatching { it.readText() }.getOrNull() }
            val isIgOrYt = UrlUtils.isInstagramUrl(url) || UrlUtils.isYouTubeUrl(url)
            val attempts = buildYtDlpAttempts(url, hasCookies = masterCookieSnapshot != null || !cleanCookieOverride.isNullOrBlank())
            var lastError: Throwable? = null
            var noVideoFormatsDetected = false
            var anonSawAuthError = false
            var sawHttp429 = false
            var rateLimitRetryAfterMs: Long? = null

            for ((idx, plan) in attempts.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (isIgOrYt && plan.useCookies && !anonSawAuthError) {
                    logBuilder.appendLine(
                        "\n[Attempt ${idx + 1}/${attempts.size}] skipped (cookies=true) — anonymous failure was not an auth/login/private/age-restricted error"
                    )
                    continue
                }
                val targetUrl = plan.urlOverride ?: url
                // Clean any partial debris from previous failed attempt
                jobDir.listFiles()?.forEach { it.deleteRecursively() }
                logBuilder.appendLine(
                    "\n[Attempt ${idx + 1}/${attempts.size}] cookies=${plan.useCookies} faststart=${plan.useFaststart} target=$targetUrl extraArgs=${plan.extraArgs}"
                )

                // NEVER pass master cookies.txt directly to yt-dlp (prevents session cookie corruption)
                val tempCookieCopy = if (!plan.useCookies) {
                    null
                } else if (UrlUtils.isRedditUrl(url)) {
                    File(jobDir, "cookies_copy_${taskId}.txt").apply {
                        writeText(RedditFallbackHelpers.ensureOver18InNetscapeCookies(masterCookieSnapshot))
                    }
                } else if (masterCookieSnapshot != null) {
                    File(jobDir, "cookies_copy_${taskId}.txt").apply { writeText(masterCookieSnapshot) }
                } else {
                    null
                }

                try {
                    val result = executeYtDlpAttempt(
                        url = targetUrl,
                        taskId = taskId,
                        jobDir = jobDir,
                        platform = platform,
                        cookiesFile = tempCookieCopy,
                        extraArgs = plan.extraArgs,
                        useFaststart = plan.useFaststart,
                        referer = referer,
                        userAgent = userAgent,
                        cookieHeader = if (plan.useCookies && tempCookieCopy == null) cleanCookieOverride else null,
                        onProgress = onProgress,
                        onTitleResolved = onTitleResolved,
                        titleEmitted = titleEmitted,
                        logBuilder = logBuilder
                    )
                    if (result != null) {
                        return@runCatching result
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    currentCoroutineContext().ensureActive()
                    lastError = t
                    val msg = t.message.orEmpty()
                    logBuilder.appendLine("ERROR: $msg")
                    if (!plan.useCookies && isAuthRequiredError(msg)) {
                        anonSawAuthError = true
                        logBuilder.appendLine("Detected auth/login/private/age-restricted error — authenticated fallback allowed.")
                    }
                    if (UrlUtils.isRedditUrl(url) && RedditFallbackHelpers.isHttp429Error(msg)) {
                        sawHttp429 = true
                        logBuilder.appendLine("HTTP 429 rate-limited — skipping instant yt-dlp retry and moving to fallback/backoff.")
                        break
                    }
                    if (msg.contains("No video formats found", ignoreCase = true) ||
                        msg.contains("There is no video in this post", ignoreCase = true)
                    ) {
                        noVideoFormatsDetected = true
                        logBuilder.appendLine("Detected image/carousel post — jumping directly to photo extractor.")
                        break
                    }
                    if (msg.contains("WARNING: Your yt-dlp version", ignoreCase = true) ||
                        msg.contains("is older than", ignoreCase = true)
                    ) {
                        logBuilder.appendLine(
                            "HINT: yt-dlp is outdated. Open Settings -> Update Extractor (Nightly) and retry."
                        )
                    }
                } finally {
                    runCatching { tempCookieCopy?.delete() }
                }
            }

            // 4. Platform-specific photo / gallery / carousel fallbacks (full original resolution)
            if (UrlUtils.isRedditUrl(url)) {
                logBuilder.appendLine("\n[Fallback] Reddit JSON API (OkHttp + FFmpeg + WebView bridge)")
                val redditCookieCopy = File(jobDir, "reddit_cookies_${taskId}.txt").apply {
                    writeText(RedditFallbackHelpers.ensureOver18InNetscapeCookies(masterCookieSnapshot))
                }
                val redditMedia = try {
                    tryRedditJsonFallback(
                        url = url,
                        jobDir = jobDir,
                        taskId = taskId,
                        cookiesFile = redditCookieCopy,
                        onProgress = onProgress,
                        onTitleResolved = onTitleResolved,
                        titleEmitted = titleEmitted,
                        onRateLimit = { retryAfterMs ->
                            sawHttp429 = true
                            if (retryAfterMs != null) {
                                rateLimitRetryAfterMs = retryAfterMs
                            }
                        },
                        logBuilder = logBuilder
                    )
                } finally {
                    runCatching { redditCookieCopy.delete() }
                }
                if (redditMedia != null) return@runCatching redditMedia
            }

            if (RedditFallbackHelpers.isRedgifsUrl(url)) {
                logBuilder.appendLine("\n[Fallback] Redgifs v2 API (OkHttp)")
                val redgifsMedia = tryDownloadRedgifs(
                    redgifsUrl = url,
                    jobDir = jobDir,
                    taskId = taskId,
                    title = filenameTitleFromUrl(url, "Redgifs video"),
                    platform = platform,
                    allowYtDlpFallback = false,
                    onProgress = onProgress,
                    onTitleResolved = onTitleResolved,
                    titleEmitted = titleEmitted,
                    log = { msg -> synchronized(logBuilder) { logBuilder.appendLine("[Redgifs] $msg") } },
                    logBuilder = logBuilder
                )
                if (redgifsMedia != null) return@runCatching redgifsMedia
            }

            var igFailureReason: String? = null
            if (UrlUtils.isInstagramUrl(url) || noVideoFormatsDetected) {
                logBuilder.appendLine("\n[Fallback] Native OkHttp Instagram photo & carousel extractor (anonymous-first)")
                val igResult = tryInstagramFallback(
                    url = url,
                    jobDir = jobDir,
                    taskId = taskId,
                    cookieText = masterCookieSnapshot,
                    priorAuthError = anonSawAuthError,
                    onProgress = onProgress,
                    logBuilder = logBuilder
                )
                if (igResult.media != null) return@runCatching igResult.media
                igFailureReason = igResult.failureReason
            }

            // All strategies failed — surface concise message + FULL copyable log
            jobDir.deleteRecursively()
            val summary = when {
                sawHttp429 && UrlUtils.isRedditUrl(url) ->
                    "Reddit rate-limited request (HTTP 429) — retrying shortly"
                !igFailureReason.isNullOrBlank() && (noVideoFormatsDetected || UrlUtils.isInstagramUrl(url)) ->
                    igFailureReason
                else ->
                    buildFriendlyErrorSummary(platform, lastError?.message, validCookies != null)
            }
            throw ExtractorException(
                message = summary,
                fullLog = logBuilder.toString().trim(),
                retryAfterMs = rateLimitRetryAfterMs,
                isRateLimited = sawHttp429
            )
        }.onFailure { err ->
            if (err is CancellationException) {
                runCatching { jobDir.deleteRecursively() }
                throw err
            }
            runCatching { jobDir.deleteRecursively() }
            if (err !is ExtractorException) {
                logBuilder.appendLine("UNCAUGHT: ${err.message}")
            }
        }
    }

    private data class YtDlpAttemptPlan(
        val extraArgs: List<Pair<String, String?>>,
        val useCookies: Boolean = false,
        val useFaststart: Boolean = true,
        val urlOverride: String? = null
    )

    private data class YtDlpAudioAttemptPlan(
        val convertToM4a: Boolean,
        val useCookies: Boolean,
        val extraArgs: List<Pair<String, String?>> = emptyList(),
        val urlOverride: String? = null
    )

    private fun buildYtDlpAudioAttempts(url: String, hasCookies: Boolean): List<YtDlpAudioAttemptPlan> {
        return when {
            UrlUtils.isYouTubeUrl(url) -> buildList {
                // Always try fast native audio (bestaudio[ext=m4a]/bestaudio) anonymously FIRST
                add(YtDlpAudioAttemptPlan(convertToM4a = false, useCookies = false))
                add(
                    YtDlpAudioAttemptPlan(
                        convertToM4a = false,
                        useCookies = false,
                        extraArgs = listOf("--extractor-args" to "youtube:player_client=android_vr,android,ios,web_embedded")
                    )
                )
                // Stream-copy remux fallback only if native audio download did not produce a playable audio file
                add(
                    YtDlpAudioAttemptPlan(
                        convertToM4a = true,
                        useCookies = false,
                        extraArgs = listOf("--extractor-args" to "youtube:player_client=android_vr,android,ios,web_embedded")
                    )
                )
                // Only reached when anonymous fails specifically with auth/login/private/age-restricted error
                if (hasCookies) {
                    add(YtDlpAudioAttemptPlan(convertToM4a = false, useCookies = true))
                    add(
                        YtDlpAudioAttemptPlan(
                            convertToM4a = false,
                            useCookies = true,
                            extraArgs = listOf("--extractor-args" to "youtube:player_client=android,ios,mweb")
                        )
                    )
                }
            }
            UrlUtils.isInstagramUrl(url) -> buildList {
                val altUrl = alternateInstagramUrl(url)
                // Always try anonymous native audio FIRST (and retry /p/ <-> /reel/) so burner accounts are never flagged
                add(YtDlpAudioAttemptPlan(convertToM4a = false, useCookies = false))
                if (altUrl != null) {
                    add(YtDlpAudioAttemptPlan(convertToM4a = false, useCookies = false, urlOverride = altUrl))
                }
                add(YtDlpAudioAttemptPlan(convertToM4a = true, useCookies = false))
                // Only reached on auth/login/private/401/403 error
                if (hasCookies) {
                    add(YtDlpAudioAttemptPlan(convertToM4a = false, useCookies = true))
                    add(YtDlpAudioAttemptPlan(convertToM4a = true, useCookies = true))
                }
            }
            else -> buildList {
                add(YtDlpAudioAttemptPlan(convertToM4a = false, useCookies = hasCookies))
                add(YtDlpAudioAttemptPlan(convertToM4a = true, useCookies = hasCookies))
                if (hasCookies) {
                    add(YtDlpAudioAttemptPlan(convertToM4a = false, useCookies = false))
                }
            }
        }
    }

    private fun buildYtDlpAttempts(url: String, hasCookies: Boolean): List<YtDlpAttemptPlan> {
        return when {
            UrlUtils.isYouTubeUrl(url) -> buildList {
                // Always try anonymous default -> anonymous alternate player_client FIRST
                add(YtDlpAttemptPlan(emptyList(), useCookies = false, useFaststart = true))
                add(
                    YtDlpAttemptPlan(
                        extraArgs = listOf("--extractor-args" to "youtube:player_client=android_vr,android,ios,web_embedded"),
                        useCookies = false,
                        useFaststart = false
                    )
                )
                // Only reached when anonymous fails specifically with auth/login/private/age-restricted error
                if (hasCookies) {
                    add(YtDlpAttemptPlan(emptyList(), useCookies = true, useFaststart = true))
                    add(
                        YtDlpAttemptPlan(
                            extraArgs = listOf("--extractor-args" to "youtube:player_client=android,ios,mweb"),
                            useCookies = true,
                            useFaststart = false
                        )
                    )
                }
            }
            UrlUtils.isInstagramUrl(url) -> buildList {
                val altUrl = alternateInstagramUrl(url)
                // Always try anonymous FIRST (/p/ <-> /reel/ + mobile app UA + --ignore-no-formats-error)
                add(YtDlpAttemptPlan(listOf("--user-agent" to browserUserAgent), useCookies = false, useFaststart = true))
                if (altUrl != null) {
                    add(
                        YtDlpAttemptPlan(
                            extraArgs = listOf("--user-agent" to browserUserAgent),
                            useCookies = false,
                            useFaststart = false,
                            urlOverride = altUrl
                        )
                    )
                }
                add(
                    YtDlpAttemptPlan(
                        extraArgs = listOf("--user-agent" to instagramAppUserAgent),
                        useCookies = false,
                        useFaststart = false
                    )
                )
                add(
                    YtDlpAttemptPlan(
                        extraArgs = listOf(
                            "--user-agent" to browserUserAgent,
                            "--ignore-no-formats-error" to null
                        ),
                        useCookies = false,
                        useFaststart = false
                    )
                )
                // Only reached on auth/login/private/401/403 error
                if (hasCookies) {
                    add(YtDlpAttemptPlan(listOf("--user-agent" to browserUserAgent), useCookies = true, useFaststart = true))
                    add(
                        YtDlpAttemptPlan(
                            extraArgs = listOf("--user-agent" to instagramAppUserAgent),
                            useCookies = true,
                            useFaststart = false
                        )
                    )
                }
            }
            UrlUtils.isRedditUrl(url) -> listOf(
                YtDlpAttemptPlan(listOf("--user-agent" to browserUserAgent), useCookies = true, useFaststart = true),
                YtDlpAttemptPlan(emptyList(), useCookies = true, useFaststart = false)
            )
            else -> buildList {
                add(YtDlpAttemptPlan(emptyList(), useCookies = hasCookies, useFaststart = true))
                // Retry without faststart Merger postprocessor args in case ffmpeg isn't merging
                add(YtDlpAttemptPlan(emptyList(), useCookies = hasCookies, useFaststart = false))
                if (hasCookies) {
                    // Retry without cookies in case stale cookies trigger a block on public sites
                    add(YtDlpAttemptPlan(emptyList(), useCookies = false, useFaststart = false))
                }
            }
        }
    }

    private fun alternateInstagramUrl(url: String): String? {
        val shortcode = extractInstagramShortcode(url) ?: return null
        val isReel = Regex("""instagram\.com/reels?/""", RegexOption.IGNORE_CASE).containsMatchIn(url)
        return if (isReel) {
            "https://www.instagram.com/p/$shortcode/"
        } else {
            "https://www.instagram.com/reel/$shortcode/"
        }
    }

    private fun isAuthRequiredError(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val msg = raw.lowercase()
        // Never trigger cookie fallback solely for YouTube anti-bot challenges
        if (msg.contains("not a bot") &&
            !msg.contains("confirm your age") &&
            !msg.contains("age-restricted") &&
            !msg.contains("age restricted") &&
            !msg.contains("private video") &&
            !msg.contains("members-only") &&
            !msg.contains("members only")
        ) {
            return false
        }
        return msg.contains("login required") ||
            msg.contains("login_required") ||
            msg.contains("accounts/login") ||
            msg.contains("log in") ||
            msg.contains("must be logged in") ||
            msg.contains("not logged in") ||
            msg.contains("empty media response") ||
            msg.contains("private video") ||
            msg.contains("private account") ||
            msg.contains("this account is private") ||
            msg.contains("this playlist is private") ||
            msg.contains("age-restricted") ||
            msg.contains("age restricted") ||
            msg.contains("confirm your age") ||
            msg.contains("inappropriate for some users") ||
            msg.contains("members-only") ||
            msg.contains("members only") ||
            msg.contains("requires authentication") ||
            msg.contains("unauthorized") ||
            msg.contains("http error 401") ||
            msg.contains("http error 403") ||
            Regex("""\bhttp\s+(?:401|403)\b""").containsMatchIn(msg) ||
            Regex("""\bstatus\s*[:=]\s*(?:401|403)\b""").containsMatchIn(msg) ||
            msg.contains("401 unauthorized") ||
            msg.contains("403 forbidden")
    }

    private fun executeYtDlpAttempt(
        url: String,
        taskId: String,
        jobDir: File,
        platform: String,
        cookiesFile: File?,
        extraArgs: List<Pair<String, String?>>,
        useFaststart: Boolean = true,
        referer: String? = null,
        userAgent: String? = null,
        cookieHeader: String? = null,
        onProgress: (Float, Long, String) -> Unit,
        onTitleResolved: (String) -> Unit,
        titleEmitted: AtomicBoolean,
        logBuilder: StringBuilder
    ): ExtractedMedia? {
        val isInstagram = UrlUtils.isInstagramUrl(url)
        val request = YoutubeDLRequest(url).apply {
            // Strictly highest original video + audio streams (no compression or downscaling)
            addOption("-f", "bestvideo+bestaudio/best")
            addOption("--merge-output-format", "mp4")
            if (useFaststart) {
                addOption("--postprocessor-args", "Merger+ffmpeg_o:-c copy -movflags +faststart")
            } else {
                addOption("--postprocessor-args", "Merger+ffmpeg_o:-c copy")
            }
            // Allow Instagram carousels to download all slides; skip playlists on YouTube etc.
            if (!isInstagram) {
                addOption("--no-playlist")
            }
            addOption("--no-mtime")
            addOption("--write-thumbnail")
            addOption("--convert-thumbnails", "jpg")
            addOption("--write-info-json")
            addOption("--restrict-filenames")
            addOption("--newline")
            addOption("--retries", "3")
            addOption("--fragment-retries", "3")
            addOption("--concurrent-fragments", "3")
            addOption("--no-check-certificates")
            addOption("-o", "${jobDir.absolutePath}/${taskId}_%(autonumber)03d.%(ext)s")

            if (cookiesFile != null) {
                addOption("--cookies", cookiesFile.absolutePath)
            }
            if (!referer.isNullOrBlank()) {
                addOption("--referer", referer)
            }
            if (!userAgent.isNullOrBlank() && extraArgs.none { it.first == "--user-agent" }) {
                addOption("--user-agent", userAgent)
            }
            if (!cookieHeader.isNullOrBlank()) {
                addOption("--add-header", "Cookie: $cookieHeader")
            }

            extraArgs.forEach { (k, v) ->
                if (v != null) addOption(k, v) else addOption(k)
            }
        }

        val processId = processIdFor(taskId)
        var lastTitleProbeMs = 0L
        registerProcessId(taskId, processId)
        val response = try {
            YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
                val clamped = (progress / 100f).coerceIn(0f, 1f)
                val now = System.currentTimeMillis()
                if (!titleEmitted.get() && now - lastTitleProbeMs > 400L) {
                    lastTitleProbeMs = now
                    tryResolveTitleFromJobDir(jobDir, titleEmitted, onTitleResolved)
                }
                onProgress(clamped, etaInSeconds.coerceAtLeast(0L), line)
            }
        } finally {
            unregisterProcessId(taskId, processId)
        }

        tryResolveTitleFromJobDir(jobDir, titleEmitted, onTitleResolved)

        if (response.err.isNotBlank()) {
            logBuilder.appendLine("STDERR: ${response.err.take(2500)}")
        }
        if (response.out.isNotBlank()) {
            logBuilder.appendLine("STDOUT: ${response.out.take(1500)}")
        }

        // Collect all downloaded videos (preferred) or original images
        val allFiles = jobDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        val videoFiles = allFiles.filter { it.extension.lowercase() in videoExts && it.length() > 1024L }
        val infoTitle = readTitleFromInfoJson(allFiles.firstOrNull { it.extension.equals("json", true) })
        if (infoTitle.isNotBlank() && titleEmitted.compareAndSet(false, true)) {
            runCatching { onTitleResolved(infoTitle.take(120)) }
        }

        if (videoFiles.isNotEmpty()) {
            val primaryVideo = videoFiles.maxByOrNull { it.length() }!!
            val thumbFile = allFiles.firstOrNull { it.extension.lowercase() in imageExts && it.length() > 1024L }
            val durationMs = runCatching { readDurationMs(primaryVideo) }.getOrDefault(0L)
            return ExtractedMedia(
                mediaType = MediaType.VIDEO,
                mediaFiles = listOf(primaryVideo),
                thumbFile = thumbFile,
                title = infoTitle.ifBlank { "$platform clip" }.take(120),
                platform = platform,
                durationMs = durationMs,
                fileSizeBytes = primaryVideo.length()
            )
        }

        // If yt-dlp saved photos directly (no video), treat them as full-res photos / carousel.
        // On Instagram, Reddit, and Redgifs, --write-thumbnail converts the post thumbnail/poster
        // (often a square crop or static frame of a video/GIF) to .jpg; never treat it as the
        // downloaded media — defer to the platform's native extractor instead.
        val isRedditOrRedgifs = UrlUtils.isRedditUrl(url) || RedditFallbackHelpers.isRedgifsUrl(url)
        val imageFiles = allFiles.filter {
            it.extension.lowercase() in imageExts && it.length() > 4096L
        }
        if (imageFiles.isNotEmpty()) {
            if (isInstagram || isRedditOrRedgifs) {
                val label = if (isInstagram) "Instagram" else "Reddit/Redgifs"
                logBuilder.appendLine(
                    "Skipping ${imageFiles.size} yt-dlp image/thumbnail file(s) on $label — deferring to native extractor."
                )
                return null
            }
            return ExtractedMedia(
                mediaType = MediaType.PHOTO,
                mediaFiles = imageFiles,
                thumbFile = imageFiles.first(),
                title = infoTitle.ifBlank { "$platform photo" }.take(120),
                platform = platform,
                durationMs = 0L,
                fileSizeBytes = imageFiles.sumOf { it.length() }
            )
        }

        return null
    }

    private suspend fun tryDirectRedditCdnDownload(
        mediaUrl: String,
        isGif: Boolean,
        jobDir: File,
        taskId: String,
        platform: String,
        cookieHeader: String?,
        cookiesText: String?,
        referer: String?,
        userAgent: String?,
        onProgress: (Float, Long, String) -> Unit,
        onTitleResolved: (String) -> Unit,
        titleEmitted: AtomicBoolean,
        logBuilder: StringBuilder
    ): ExtractedMedia? {
        fun log(msg: String) {
            synchronized(logBuilder) {
                logBuilder.appendLine("[RedditCDN] $msg")
            }
        }

        // 1. Redgifs URL -> direct Redgifs v2 API (never hits reddit.com)
        if (RedditFallbackHelpers.isRedgifsUrl(mediaUrl)) {
            return tryDownloadRedgifs(
                redgifsUrl = mediaUrl,
                jobDir = jobDir,
                taskId = taskId,
                title = filenameTitleFromUrl(mediaUrl, "$platform clip"),
                platform = platform,
                allowYtDlpFallback = false,
                onProgress = onProgress,
                onTitleResolved = onTitleResolved,
                titleEmitted = titleEmitted,
                log = ::log,
                logBuilder = logBuilder
            )
        }

        // 1b. Rewrite i.imgur.com/<id>.gifv or .gif -> https://i.imgur.com/<id>.mp4 first
        val imgurMp4Url = RedditFallbackHelpers.rewriteImgurGifToMp4(mediaUrl)
        if (imgurMp4Url != null) {
            log("Rewrote Imgur GIF/GIFV -> MP4: $imgurMp4Url")
            val out = downloadDirectVideo(imgurMp4Url, jobDir, taskId, platform, cookieHeader, referer, userAgent, onProgress)
            if (out != null) return out
        }

        // 2. Direct v.redd.it fallback video stream -> download + probe sibling audio + mux
        if (RedditFallbackHelpers.isVRedditFallbackVideoUrl(mediaUrl)) {
            val pseudoJson = JSONObject()
                .put("fallback_url", mediaUrl)
                .put("is_gif", isGif)
            return downloadRedditVideoStream(
                redditVideo = pseudoJson,
                sourceLabel = "direct_vreddit_cdn",
                jobDir = jobDir,
                taskId = taskId,
                title = "$platform clip",
                cookiesText = cookiesText,
                onProgress = onProgress,
                log = ::log
            )
        }

        // 3. Direct image / GIF (i.redd.it, preview.redd.it, i.imgur.com/*.gif, etc.)
        //    Skip static preview.redd.it images when the listing flagged this post as animated/GIF.
        if (UrlUtils.isDirectImageUrl(mediaUrl) &&
            !(isGif && RedditFallbackHelpers.isStaticRedditPreviewUrl(mediaUrl))
        ) {
            val out = downloadDirectImage(mediaUrl, jobDir, taskId, 0, cookieHeader, referer, userAgent)
            if (out != null) {
                val defaultTitle = if (out.extension.lowercase() in videoExts || out.extension.lowercase() == "gif") {
                    "$platform clip"
                } else {
                    "$platform photo"
                }
                return finalizeDownloadedImageOrGif(
                    downloadedFile = out,
                    jobDir = jobDir,
                    taskId = taskId,
                    title = filenameTitleFromUrl(mediaUrl, defaultTitle),
                    platform = platform,
                    forceGifCheck = isGif,
                    log = ::log
                )
            }
        }

        // 4. Non-Imgur direct .gifv -> .mp4
        val gifvMp4Url = RedditFallbackHelpers.gifvToMp4Url(mediaUrl)
        if (gifvMp4Url != null) {
            val out = downloadDirectVideo(gifvMp4Url, jobDir, taskId, platform, cookieHeader, referer, userAgent, onProgress)
            if (out != null) return out
        }

        // 5. Direct .mp4 / .webm / .mov / .m4v
        if (UrlUtils.isDirectMediaUrl(mediaUrl)) {
            val out = downloadDirectVideo(mediaUrl, jobDir, taskId, platform, cookieHeader, referer, userAgent, onProgress)
            if (out != null) return out
        }

        // 6. Bare v.redd.it/<id> -> single direct yt-dlp hit on v.redd.it (no reddit.com API call)
        if (RedditFallbackHelpers.isBareVRedditUrl(mediaUrl)) {
            return runCatching {
                ensureInitialized()
                executeYtDlpAttempt(
                    url = mediaUrl,
                    taskId = taskId,
                    jobDir = jobDir,
                    platform = platform,
                    cookiesFile = null,
                    extraArgs = listOf("--user-agent" to browserUserAgent),
                    useFaststart = true,
                    referer = null,
                    userAgent = browserUserAgent,
                    cookieHeader = null,
                    onProgress = onProgress,
                    onTitleResolved = onTitleResolved,
                    titleEmitted = titleEmitted,
                    logBuilder = logBuilder
                )
            }.onFailure { err ->
                log("Direct bare v.redd.it yt-dlp failed: ${err.message}")
            }.getOrNull()
        }

        return null
    }

    private suspend fun tryRedditJsonFallback(
        url: String,
        jobDir: File,
        taskId: String,
        cookiesFile: File?,
        onProgress: (Float, Long, String) -> Unit,
        onTitleResolved: (String) -> Unit = {},
        titleEmitted: AtomicBoolean = AtomicBoolean(false),
        onRateLimit: (retryAfterMs: Long?) -> Unit = {},
        logBuilder: StringBuilder
    ): ExtractedMedia? {
        fun log(msg: String) {
            synchronized(logBuilder) {
                logBuilder.appendLine("[Reddit] $msg")
            }
        }

        return runCatching {
            paceRedditMetadataLookup()

            val cookiesText = cookiesFile?.takeIf { it.exists() && it.length() > 10L }
                ?.let { runCatching { it.readText() }.getOrNull() }
            val oldRedditCookieHeader = RedditFallbackHelpers.buildRedditCookieHeader(
                cookiesText,
                RedditFallbackHelpers.OLD_REDDIT_HOST
            )
            log("Input URL: $url")
            log("UA: ${RedditFallbackHelpers.REDDIT_API_USER_AGENT}")
            log("Cookies for ${RedditFallbackHelpers.OLD_REDDIT_HOST}: ${RedditFallbackHelpers.summarizeCookieHeader(oldRedditCookieHeader)}")

            // 1. Resolve share/short links (/s/..., redd.it, reddit.app.link, v.redd.it)
            var resolvedUrl = url
            var shareResolutionBlocked = false
            if (RedditFallbackHelpers.isRedditShareLink(url)) {
                log("Detected share/short link — resolving redirects via OkHttp…")
                val resolved = resolveShareLinkWithOkHttp(url, cookiesText, ::log)
                resolvedUrl = resolved.finalUrl
                shareResolutionBlocked = resolved.blocked
                log("Share resolution result: $resolvedUrl (blocked=$shareResolutionBlocked)")
            }

            // 2. Canonicalize to old.reddit.com post URL + .json?raw_json=1
            val canonicalPostUrl = RedditFallbackHelpers.canonicalizeToOldRedditPostUrl(resolvedUrl)
            val jsonUrl = RedditFallbackHelpers.resolveExplicitRedditJsonUrl(canonicalPostUrl, resolvedUrl)
                ?: RedditFallbackHelpers.toOldRedditJsonUrl(resolvedUrl)
            log("Canonical post URL: ${canonicalPostUrl ?: "(unresolved — using raw path)"}")
            log("JSON endpoint: $jsonUrl")

            // 3. Request old.reddit.com JSON via OkHttp (with custom Reddit API UA + cookies)
            var jsonBody: String? = null
            var needWebViewFallback = shareResolutionBlocked && canonicalPostUrl == null
            var webViewReason = if (needWebViewFallback) "share-link resolution blocked by WAF" else ""

            if (!needWebViewFallback) {
                val requestBuilder = Request.Builder()
                    .url(jsonUrl)
                    .header("User-Agent", RedditFallbackHelpers.REDDIT_API_USER_AGENT)
                    .header("Accept", "application/json")
                    .header("Cookie", oldRedditCookieHeader)

                try {
                    httpClient.newCall(requestBuilder.build()).execute().use { resp ->
                        val code = resp.code
                        val contentType = resp.header("Content-Type")
                        val body = resp.body?.string().orEmpty()
                        val redirectedFrom = resp.priorResponse?.request?.url
                        val redirectNote = if (redirectedFrom != null) " (redirected from $redirectedFrom)" else ""
                        log("OkHttp GET ${resp.request.url}$redirectNote -> HTTP $code (Content-Type=${contentType ?: "n/a"}, ${body.length} chars)")

                        if (code in 200..299 && RedditFallbackHelpers.isRedditJsonPayload(body)) {
                            jsonBody = body
                        } else if (code == 429) {
                            val retryAfterMs = RedditFallbackHelpers.parseRetryAfterMs(resp.header("Retry-After"))
                            log("OkHttp hit HTTP 429 (Retry-After=${retryAfterMs?.let { "${it / 1000}s" } ?: "none"}) — skipping immediate WebView hammer")
                            onRateLimit(retryAfterMs)
                            return@runCatching null
                        } else {
                            val snippet = body.replace(Regex("""\s+"""), " ").take(350)
                            log("OkHttp JSON unusable (HTTP $code): $snippet")
                            if (RedditFallbackHelpers.shouldTriggerWebViewFallback(code, contentType, body)) {
                                needWebViewFallback = true
                                webViewReason = "OkHttp returned HTTP $code / non-JSON response"
                            }
                        }
                    }
                } catch (t: Throwable) {
                    log("OkHttp JSON request exception: ${t.javaClass.simpleName}: ${t.message}")
                    needWebViewFallback = true
                    webViewReason = "OkHttp exception: ${t.message}"
                }
            }

            // 4. Off-screen WebView JSON bridge fallback when OkHttp is blocked (403/WAF/HTML)
            if (jsonBody == null && needWebViewFallback) {
                val webViewTarget = canonicalPostUrl ?: resolvedUrl
                val explicitJsonUrl = RedditFallbackHelpers.resolveExplicitRedditJsonUrl(canonicalPostUrl, resolvedUrl)
                log("Triggering off-screen WebView JSON bridge ($webViewReason) -> $webViewTarget")
                val wvResult = RedditWebViewJsonFetcher.fetchPostJson(
                    context = context,
                    targetUrl = webViewTarget,
                    cookiesFile = cookiesFile,
                    explicitJsonUrl = explicitJsonUrl,
                    log = ::log
                )
                if (!wvResult.jsonBody.isNullOrBlank() && RedditFallbackHelpers.isRedditJsonPayload(wvResult.jsonBody)) {
                    jsonBody = wvResult.jsonBody
                    log("WebView JSON bridge succeeded (${wvResult.jsonBody.length} chars from ${wvResult.fetchedUrl})")
                } else {
                    if (wvResult.statusCode == 429) {
                        onRateLimit(wvResult.retryAfterMs)
                    }
                    log("WebView JSON bridge failed: ${wvResult.error ?: "empty response"}")
                }
            }

            val payload = jsonBody ?: run {
                log("No Reddit JSON payload obtained from OkHttp or WebView bridge.")
                return null
            }

            // 5. Parse Reddit post object (with crosspost_parent_list[0] fallback)
            val primaryPost = extractRedditPostObject(payload) ?: run {
                val snippet = payload.replace(Regex("""\s+"""), " ").take(300)
                log("Failed to locate Reddit post object in JSON: $snippet")
                return null
            }
            val crosspost = primaryPost.optJSONArray("crosspost_parent_list")
                ?.takeIf { it.length() > 0 }
                ?.optJSONObject(0)
            val title = primaryPost.optString("title", "Reddit post").ifBlank { "Reddit post" }.take(120)
            log(
                "Parsed post: title=\"$title\" over_18=${primaryPost.optBoolean("over_18")} " +
                    "is_video=${primaryPost.optBoolean("is_video")} is_gallery=${primaryPost.optBoolean("is_gallery")} " +
                    "has_crosspost=${crosspost != null}"
            )

            // 6. Prefer real MP4 streams in strict order:
            //    a) preview.images[0].variants.mp4.source.url
            //    b) preview.reddit_video_preview.fallback_url
            //    c) media.reddit_video.fallback_url / secure_media.reddit_video.fallback_url
            val videoCandidates = listOfNotNull(primaryPost, crosspost)
            for (postObj in videoCandidates) {
                val previewMp4Url = postObj.optJSONObject("preview")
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
                if (!previewMp4Url.isNullOrBlank() && previewMp4Url.startsWith("http", ignoreCase = true)) {
                    log("Found preview.images[0].variants.mp4.source.url: $previewMp4Url")
                    val outFile = File(jobDir, "${taskId}_preview.mp4")
                    val ok = okHttpDownloadToFile(
                        urlStr = previewMp4Url,
                        outFile = outFile,
                        cookiesText = cookiesText,
                        userAgent = RedditFallbackHelpers.REDDIT_API_USER_AGENT,
                        minBytes = 1024L,
                        log = ::log
                    ) { pct, eta, line -> onProgress(pct, eta, line) }
                    if (ok && outFile.exists() && outFile.length() > 1024L) {
                        onProgress(1f, 0L, "Done")
                        return ExtractedMedia(
                            mediaType = MediaType.VIDEO,
                            mediaFiles = listOf(outFile),
                            thumbFile = null,
                            title = title,
                            platform = "Reddit",
                            durationMs = readDurationMs(outFile),
                            fileSizeBytes = outFile.length()
                        )
                    }
                }
            }

            for (postObj in videoCandidates) {
                val previewVideo = postObj.optJSONObject("preview")
                    ?.optJSONObject("reddit_video_preview")
                    ?: continue
                val media = downloadRedditVideoStream(
                    redditVideo = previewVideo,
                    sourceLabel = "preview.reddit_video_preview",
                    jobDir = jobDir,
                    taskId = taskId,
                    title = title,
                    cookiesText = cookiesText,
                    onProgress = onProgress,
                    log = ::log
                )
                if (media != null) return media
            }

            for (postObj in videoCandidates) {
                val secureVid = postObj.optJSONObject("secure_media")?.optJSONObject("reddit_video")
                val plainVid = postObj.optJSONObject("media")?.optJSONObject("reddit_video")
                val redditVideo = listOfNotNull(secureVid, plainVid)
                    .firstOrNull { it.optString("fallback_url").let { u -> u.isNotBlank() && !u.equals("null", true) } }
                    ?: continue
                val media = downloadRedditVideoStream(
                    redditVideo = redditVideo,
                    sourceLabel = "reddit_video",
                    jobDir = jobDir,
                    taskId = taskId,
                    title = title,
                    cookiesText = cookiesText,
                    onProgress = onProgress,
                    log = ::log
                )
                if (media != null) return media
            }

            // 7. Multi-photo Reddit gallery (is_gallery / gallery_data + media_metadata)
            //    Single AnimatedImage media_metadata entries (s.mp4 / s.gif) are deferred to step 9b below.
            for (postObj in listOfNotNull(primaryPost, crosspost)) {
                val mediaMetadata = postObj.optJSONObject("media_metadata") ?: continue
                val galleryData = postObj.optJSONObject("gallery_data")
                val galleryUrls = mutableListOf<String>()

                val items = galleryData?.optJSONArray("items")
                val totalEntries = items?.length() ?: mediaMetadata.length()
                if (totalEntries == 1) {
                    val onlyId = items?.optJSONObject(0)?.optString("media_id").orEmpty()
                        .ifBlank { mediaMetadata.keys().takeIf { it.hasNext() }?.next().orEmpty() }
                    val onlyMeta = mediaMetadata.optJSONObject(onlyId)
                    val onlySource = onlyMeta?.optJSONObject("s")
                    val onlyIsAnimated = onlyMeta?.optString("e").equals("AnimatedImage", ignoreCase = true)
                    val onlyHasAnimatedSrc = onlySource != null && (
                        onlySource.optString("mp4").let { it.isNotBlank() && !it.equals("null", true) } ||
                            onlySource.optString("gif").let { it.isNotBlank() && !it.equals("null", true) }
                        )
                    if (onlyIsAnimated || onlyHasAnimatedSrc) {
                        continue
                    }
                }

                if (items != null && items.length() > 0) {
                    for (i in 0 until items.length()) {
                        val mediaId = items.optJSONObject(i)?.optString("media_id").orEmpty()
                        if (mediaId.isBlank()) continue
                        extractFullResGalleryUrl(mediaMetadata.optJSONObject(mediaId))?.let {
                            galleryUrls.add(it)
                        }
                    }
                } else if (mediaMetadata.length() > 0) {
                    val keys = mediaMetadata.keys()
                    while (keys.hasNext()) {
                        val mediaId = keys.next()
                        extractFullResGalleryUrl(mediaMetadata.optJSONObject(mediaId))?.let {
                            galleryUrls.add(it)
                        }
                    }
                }

                if (galleryUrls.isNotEmpty()) {
                    log("Found gallery with ${galleryUrls.size} full-res image(s)")
                    val downloaded = mutableListOf<File>()
                    galleryUrls.forEachIndexed { idx, imgUrl ->
                        onProgress(
                            (idx + 1).toFloat() / galleryUrls.size.coerceAtLeast(1),
                            0L,
                            "Downloading photo ${idx + 1}/${galleryUrls.size}"
                        )
                        val f = okHttpDownloadImage(
                            urlStr = imgUrl,
                            jobDir = jobDir,
                            taskId = taskId,
                            index = idx,
                            cookiesText = cookiesText,
                            userAgent = RedditFallbackHelpers.REDDIT_API_USER_AGENT,
                            log = ::log
                        )
                        if (f != null) downloaded.add(f)
                    }
                    if (downloaded.isNotEmpty()) {
                        log("Gallery download succeeded: ${downloaded.size}/${galleryUrls.size} photos")
                        return ExtractedMedia(
                            mediaType = MediaType.PHOTO,
                            mediaFiles = downloaded,
                            thumbFile = downloaded.first(),
                            title = title,
                            platform = "Reddit",
                            durationMs = 0L,
                            fileSizeBytes = downloaded.sumOf { it.length() }
                        )
                    }
                }
            }

            // 8. Redgifs link extraction (url_overridden_by_dest, url, secure_media.oembed.url)
            for (postObj in listOfNotNull(primaryPost, crosspost)) {
                val redgifsCandidate = RedditFallbackHelpers.findRedgifsUrl(
                    postObj.optString("url_overridden_by_dest"),
                    postObj.optString("url"),
                    postObj.optJSONObject("secure_media")?.optJSONObject("oembed")?.optString("url"),
                    postObj.optJSONObject("media")?.optJSONObject("oembed")?.optString("url")
                )
                if (redgifsCandidate != null) {
                    log("Found Redgifs URL in post: $redgifsCandidate")
                    val redgifsMedia = tryDownloadRedgifs(
                        redgifsUrl = redgifsCandidate,
                        jobDir = jobDir,
                        taskId = taskId,
                        title = title,
                        platform = "Reddit",
                        allowYtDlpFallback = true,
                        onProgress = onProgress,
                        onTitleResolved = onTitleResolved,
                        titleEmitted = titleEmitted,
                        log = ::log,
                        logBuilder = logBuilder
                    )
                    if (redgifsMedia != null) return redgifsMedia
                }
            }

            // 9. Animated GIF / MP4 inside media_metadata (s.mp4 when e == AnimatedImage -> VIDEO, s.gif -> convert to looping MP4)
            for (postObj in listOfNotNull(primaryPost, crosspost)) {
                val mediaMetadata = postObj.optJSONObject("media_metadata") ?: continue
                val keys = mediaMetadata.keys()
                while (keys.hasNext()) {
                    val mediaId = keys.next()
                    val meta = mediaMetadata.optJSONObject(mediaId) ?: continue
                    val source = meta.optJSONObject("s") ?: continue
                    val isAnimated = meta.optString("e").equals("AnimatedImage", ignoreCase = true)
                    val mp4Url = source.optString("mp4")
                        .takeIf { it.isNotBlank() && !it.equals("null", true) }
                        ?.let(RedditFallbackHelpers::unescapeHtmlAndJson)
                        ?.trim()
                    if (!mp4Url.isNullOrBlank() && mp4Url.startsWith("http")) {
                        log("Found animated media_metadata s.mp4 (animated=$isAnimated): $mp4Url")
                        val outFile = File(jobDir, "${taskId}_anim.mp4")
                        val ok = okHttpDownloadToFile(
                            urlStr = mp4Url,
                            outFile = outFile,
                            cookiesText = cookiesText,
                            userAgent = RedditFallbackHelpers.REDDIT_API_USER_AGENT,
                            minBytes = 1024L,
                            log = ::log
                        ) { pct, eta, line -> onProgress(pct, eta, line) }
                        if (ok && outFile.exists() && outFile.length() > 1024L) {
                            onProgress(1f, 0L, "Done")
                            return ExtractedMedia(
                                mediaType = MediaType.VIDEO,
                                mediaFiles = listOf(outFile),
                                thumbFile = null,
                                title = title,
                                platform = "Reddit",
                                durationMs = readDurationMs(outFile),
                                fileSizeBytes = outFile.length()
                            )
                        }
                    }

                    val gifUrl = source.optString("gif")
                        .takeIf { it.isNotBlank() && !it.equals("null", true) }
                        ?.let(RedditFallbackHelpers::unescapeHtmlAndJson)
                        ?.trim()
                    if (!gifUrl.isNullOrBlank() && gifUrl.startsWith("http")) {
                        log("Found animated media_metadata s.gif: $gifUrl")
                        onProgress(0.3f, 0L, "Downloading GIF")
                        val f = okHttpDownloadImage(
                            urlStr = gifUrl,
                            jobDir = jobDir,
                            taskId = taskId,
                            index = 0,
                            cookiesText = cookiesText,
                            userAgent = RedditFallbackHelpers.REDDIT_API_USER_AGENT,
                            log = ::log
                        )
                        if (f != null) {
                            onProgress(0.85f, 0L, "Processing GIF…")
                            return finalizeDownloadedImageOrGif(
                                downloadedFile = f,
                                jobDir = jobDir,
                                taskId = taskId,
                                title = title,
                                platform = "Reddit",
                                forceGifCheck = true,
                                log = ::log
                            )
                        }
                    }
                }
            }

            // 9c. Direct i.imgur.com/<id>.gifv or .gif rewritten to .mp4 (or other .gifv/.gif)
            for (postObj in listOfNotNull(primaryPost, crosspost)) {
                val dest = postObj.optString("url_overridden_by_dest")
                    .ifBlank { postObj.optString("url") }
                    .let(RedditFallbackHelpers::unescapeHtmlAndJson)
                    .trim()
                if (dest.isBlank()) continue
                val cleanDest = dest.substringBefore('#').substringBefore('?')
                val preferredMp4 = RedditFallbackHelpers.rewriteImgurGifToMp4(dest)
                    ?: RedditFallbackHelpers.gifvToMp4Url(dest)
                if (preferredMp4 != null) {
                    log("Rewrote GIF/GIFV -> .mp4: $preferredMp4")
                    val outFile = File(jobDir, "${taskId}_gifv.mp4")
                    val ok = okHttpDownloadToFile(
                        urlStr = preferredMp4,
                        outFile = outFile,
                        cookiesText = cookiesText,
                        userAgent = RedditFallbackHelpers.REDDIT_API_USER_AGENT,
                        minBytes = 1024L,
                        log = ::log
                    ) { pct, eta, line -> onProgress(pct, eta, line) }
                    if (ok && outFile.exists() && outFile.length() > 1024L) {
                        onProgress(1f, 0L, "Done")
                        return ExtractedMedia(
                            mediaType = MediaType.VIDEO,
                            mediaFiles = listOf(outFile),
                            thumbFile = null,
                            title = title,
                            platform = "Reddit",
                            durationMs = readDurationMs(outFile),
                            fileSizeBytes = outFile.length()
                        )
                    }
                }
                if (cleanDest.endsWith(".gif", ignoreCase = true)) {
                    log("Found direct .gif URL: $dest")
                    onProgress(0.3f, 0L, "Downloading GIF")
                    val f = okHttpDownloadImage(
                        urlStr = dest,
                        jobDir = jobDir,
                        taskId = taskId,
                        index = 0,
                        cookiesText = cookiesText,
                        userAgent = RedditFallbackHelpers.REDDIT_API_USER_AGENT,
                        log = ::log
                    )
                    if (f != null) {
                        onProgress(0.85f, 0L, "Processing GIF…")
                        return finalizeDownloadedImageOrGif(
                            downloadedFile = f,
                            jobDir = jobDir,
                            taskId = taskId,
                            title = title,
                            platform = "Reddit",
                            forceGifCheck = true,
                            log = ::log
                        )
                    }
                }
            }

            // 10. Direct single image post (url_overridden_by_dest or url — magic-byte GIF check converts disguised GIFs)
            for (postObj in listOfNotNull(primaryPost, crosspost)) {
                val dest = postObj.optString("url_overridden_by_dest")
                    .ifBlank { postObj.optString("url") }
                    .let(RedditFallbackHelpers::unescapeHtmlAndJson)
                    .trim()
                if (dest.isBlank()) continue
                if (RedditFallbackHelpers.isStaticRedditPreviewUrl(dest)) continue
                val destHost = runCatching { URI(dest).host?.lowercase().orEmpty() }.getOrDefault("")
                if (UrlUtils.isDirectImageUrl(dest) || destHost == "i.redd.it") {
                    log("Found single image URL: $dest")
                    onProgress(0.3f, 0L, "Downloading photo")
                    val f = okHttpDownloadImage(
                        urlStr = dest,
                        jobDir = jobDir,
                        taskId = taskId,
                        index = 0,
                        cookiesText = cookiesText,
                        userAgent = RedditFallbackHelpers.REDDIT_API_USER_AGENT,
                        log = ::log
                    )
                    if (f != null) {
                        return finalizeDownloadedImageOrGif(
                            downloadedFile = f,
                            jobDir = jobDir,
                            taskId = taskId,
                            title = title,
                            platform = "Reddit",
                            forceGifCheck = false,
                            log = ::log
                        )
                    }
                }
            }

            log("Post JSON parsed cleanly, but no downloadable video, gallery, or direct image was found.")
            null
        }.onFailure {
            log("Unhandled error: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    private suspend fun downloadRedditVideoStream(
        redditVideo: JSONObject,
        sourceLabel: String,
        jobDir: File,
        taskId: String,
        title: String,
        cookiesText: String?,
        onProgress: (Float, Long, String) -> Unit,
        log: (String) -> Unit
    ): ExtractedMedia? {
        val fallbackVideoUrl = redditVideo.optString("fallback_url")
            .let(RedditFallbackHelpers::unescapeHtmlAndJson)
            .trim()
        if (fallbackVideoUrl.isBlank()) return null

        val isGif = redditVideo.optBoolean("is_gif", false)
        log("Found $sourceLabel: is_gif=$isGif url=$fallbackVideoUrl")
        val rawVideoFile = File(jobDir, "${taskId}_raw_video.mp4")
        val videoOk = okHttpDownloadToFile(
            urlStr = fallbackVideoUrl,
            outFile = rawVideoFile,
            cookiesText = cookiesText,
            userAgent = RedditFallbackHelpers.REDDIT_API_USER_AGENT,
            minBytes = 1024L,
            log = log
        ) { pct, eta, line ->
            onProgress((pct * 0.8f).coerceIn(0f, 0.8f), eta, line)
        }
        if (!videoOk) {
            log("Failed to download $sourceLabel fallback_url video stream: $fallbackVideoUrl")
            return null
        }

        // Probe and download DASH/CMAF audio stream (skipping only if marked silent GIF)
        var rawAudioFile: File? = null
        if (!isGif) {
            val audioCandidates = RedditFallbackHelpers.buildRedditAudioCandidateUrls(fallbackVideoUrl)
            log("Probing ${audioCandidates.size} audio candidate(s)…")
            for (audioUrl in audioCandidates) {
                val candidateFile = File(jobDir, "${taskId}_raw_audio.mp4")
                val audioOk = okHttpDownloadToFile(
                    urlStr = audioUrl,
                    outFile = candidateFile,
                    cookiesText = cookiesText,
                    userAgent = RedditFallbackHelpers.REDDIT_API_USER_AGENT,
                    minBytes = 512L,
                    log = log,
                    onProgress = null
                )
                if (audioOk) {
                    rawAudioFile = candidateFile
                    log("Matched audio stream: $audioUrl (${candidateFile.length()} B)")
                    break
                } else {
                    candidateFile.delete()
                }
            }
            if (rawAudioFile == null) {
                log("No audio stream found across candidates — post may be silent")
            }
        } else {
            log("Video marked is_gif=true — skipping audio probe")
        }

        val finalVideoFile = if (rawAudioFile != null) {
            onProgress(0.88f, 0L, "Muxing audio")
            val muxedFile = File(jobDir, "$taskId.mp4")
            val muxOk = muxVideoAndAudioWithFfmpeg(rawVideoFile, rawAudioFile, muxedFile, log)
            if (muxOk && muxedFile.exists() && muxedFile.length() > 1024L) {
                rawVideoFile.delete()
                rawAudioFile.delete()
                log("Mux succeeded: ${muxedFile.name} (${muxedFile.length()} B)")
                muxedFile
            } else {
                muxedFile.delete()
                rawAudioFile.delete()
                log("Mux failed — returning video-only stream (${rawVideoFile.length()} B)")
                rawVideoFile
            }
        } else {
            rawVideoFile
        }

        onProgress(1f, 0L, "Done")
        return ExtractedMedia(
            mediaType = MediaType.VIDEO,
            mediaFiles = listOf(finalVideoFile),
            thumbFile = null,
            title = title,
            platform = "Reddit",
            durationMs = readDurationMs(finalVideoFile),
            fileSizeBytes = finalVideoFile.length()
        )
    }

    private suspend fun tryDownloadRedgifs(
        redgifsUrl: String,
        jobDir: File,
        taskId: String,
        title: String,
        platform: String,
        allowYtDlpFallback: Boolean,
        onProgress: (Float, Long, String) -> Unit,
        onTitleResolved: (String) -> Unit = {},
        titleEmitted: AtomicBoolean = AtomicBoolean(false),
        log: (String) -> Unit,
        logBuilder: StringBuilder
    ): ExtractedMedia? {
        val cleanUrl = RedditFallbackHelpers.unescapeHtmlAndJson(redgifsUrl).trim()
        val gifId = RedditFallbackHelpers.extractRedgifsId(cleanUrl)
        log("Attempting Redgifs extraction: url=$cleanUrl, id=${gifId ?: "unresolved"}")

        // 1. Direct Redgifs v2 API (temporary auth token -> metadata -> hd/sd MP4)
        if (gifId != null) {
            var token: String? = null
            val authUrl = "https://api.redgifs.com/v2/auth/temporary"
            runCatching {
                val authReq = Request.Builder()
                    .url(authUrl)
                    .header("User-Agent", browserUserAgent)
                    .header("Accept", "application/json")
                    .build()
                httpClient.newCall(authReq).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    log("Redgifs auth GET $authUrl -> HTTP ${resp.code} (${body.length} chars)")
                    if (resp.isSuccessful && body.trimStart().startsWith("{")) {
                        token = JSONObject(body).optString("token").takeIf { it.isNotBlank() }
                        if (token == null) {
                            log("Redgifs auth response missing token field")
                        }
                    } else {
                        log("Redgifs auth failed: HTTP ${resp.code}")
                    }
                }
            }.onFailure {
                log("Redgifs auth exception: ${it.javaClass.simpleName}: ${it.message}")
            }

            val bearerToken = token
            if (!bearerToken.isNullOrBlank()) {
                var videoUrl: String? = null
                var qualityLabel = ""
                var metaTitle: String? = null
                val metaUrl = "https://api.redgifs.com/v2/gifs/$gifId"
                runCatching {
                    val metaReq = Request.Builder()
                        .url(metaUrl)
                        .header("User-Agent", browserUserAgent)
                        .header("Accept", "application/json")
                        .header("Authorization", "Bearer $bearerToken")
                        .build()
                    httpClient.newCall(metaReq).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        log("Redgifs metadata GET $metaUrl -> HTTP ${resp.code} (${body.length} chars)")
                        if (resp.isSuccessful && body.trimStart().startsWith("{")) {
                            val gifObj = JSONObject(body).optJSONObject("gif")
                            val urlsObj = gifObj?.optJSONObject("urls")
                            val hd = urlsObj?.optString("hd")?.takeIf { it.startsWith("http") }
                            val sd = urlsObj?.optString("sd")?.takeIf { it.startsWith("http") }
                            if (hd != null) {
                                videoUrl = hd
                                qualityLabel = "hd"
                            } else if (sd != null) {
                                videoUrl = sd
                                qualityLabel = "sd"
                            } else {
                                log("Redgifs metadata missing gif.urls.hd and gif.urls.sd")
                            }
                            metaTitle = gifObj?.optString("title")?.takeIf { it.isNotBlank() }
                        } else {
                            log("Redgifs metadata failed: HTTP ${resp.code}")
                        }
                    }
                }.onFailure {
                    log("Redgifs metadata exception: ${it.javaClass.simpleName}: ${it.message}")
                }

                val targetVideoUrl = videoUrl
                if (!targetVideoUrl.isNullOrBlank()) {
                    val outFile = File(jobDir, "${taskId}_redgifs.mp4")
                    log("Redgifs downloading $qualityLabel stream: $targetVideoUrl")
                    val ok = okHttpDownloadToFile(
                        urlStr = targetVideoUrl,
                        outFile = outFile,
                        cookiesText = null,
                        userAgent = browserUserAgent,
                        minBytes = 1024L,
                        log = log
                    ) { pct, eta, line ->
                        onProgress(pct, eta, line)
                    }
                    if (ok && outFile.exists() && outFile.length() > 1024L) {
                        onProgress(1f, 0L, "Done")
                        log("Redgifs v2 download succeeded ($qualityLabel): ${outFile.name} (${outFile.length()} B)")
                        val resolvedTitle = title.takeIf { it.isNotBlank() && it != "Reddit post" }
                            ?: metaTitle
                            ?: "Redgifs video"
                        return ExtractedMedia(
                            mediaType = MediaType.VIDEO,
                            mediaFiles = listOf(outFile),
                            thumbFile = null,
                            title = resolvedTitle.take(120),
                            platform = platform,
                            durationMs = readDurationMs(outFile),
                            fileSizeBytes = outFile.length()
                        )
                    } else {
                        log("Redgifs v2 download failed for $qualityLabel URL")
                    }
                }
            }
        }

        // 2. Fall back to executeYtDlpAttempt on the extracted Redgifs URL when v2 API fails
        if (allowYtDlpFallback) {
            log("Redgifs v2 API failed — falling back to yt-dlp for $cleanUrl")
            runCatching {
                ensureInitialized()
                val ytSubDir = File(jobDir, "redgifs_ytdlp").apply {
                    deleteRecursively()
                    mkdirs()
                }
                val result = executeYtDlpAttempt(
                    url = cleanUrl,
                    taskId = taskId,
                    jobDir = ytSubDir,
                    platform = platform,
                    cookiesFile = null,
                    extraArgs = listOf("--user-agent" to browserUserAgent),
                    onProgress = onProgress,
                    onTitleResolved = onTitleResolved,
                    titleEmitted = titleEmitted,
                    logBuilder = logBuilder
                )
                if (result != null) {
                    log("Redgifs yt-dlp fallback succeeded: ${result.mediaFiles.firstOrNull()?.name}")
                    val resolvedTitle = title.takeIf { it.isNotBlank() && it != "Reddit post" } ?: result.title
                    return result.copy(title = resolvedTitle.take(120), platform = platform)
                }
                log("Redgifs yt-dlp fallback returned no media files")
            }.onFailure {
                log("Redgifs yt-dlp fallback error: ${it.javaClass.simpleName}: ${it.message}")
            }
        }

        return null
    }

    private data class ShareResolveResult(
        val finalUrl: String,
        val blocked: Boolean
    )

    private fun resolveShareLinkWithOkHttp(
        startUrl: String,
        cookiesText: String?,
        log: (String) -> Unit
    ): ShareResolveResult {
        var current = startUrl
        repeat(8) { hop ->
            val host = runCatching { URI(current).host?.lowercase().orEmpty() }.getOrDefault("")
            val cookieHeader = if (host.contains("reddit.com")) {
                RedditFallbackHelpers.buildRedditCookieHeader(cookiesText, host)
            } else {
                cookiesText?.let { RedditFallbackHelpers.buildCookieHeader(it, host) }
            }
            val req = Request.Builder()
                .url(current)
                .header("User-Agent", RedditFallbackHelpers.REDDIT_API_USER_AGENT)
                .header("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
                .apply {
                    if (!cookieHeader.isNullOrBlank()) header("Cookie", cookieHeader)
                }
                .build()
            val nextInfo = try {
                noRedirectClient.newCall(req).execute().use { resp ->
                    val location = resp.header("Location")
                    val redirectedFrom = resp.priorResponse?.request?.url
                    val redirectNote = if (redirectedFrom != null) " (redirected from $redirectedFrom)" else ""
                    log("Share hop ${hop + 1}: HTTP ${resp.code} ${resp.request.url}$redirectNote -> Location=${location ?: "none"}")
                    when {
                        resp.code in 300..399 && !location.isNullOrBlank() -> {
                            val resolved = runCatching { URI(current).resolve(location).toString() }
                                .getOrDefault(location)
                            Triple(resolved, false, true)
                        }
                        resp.code == 403 || resp.code == 429 || resp.code == 503 || resp.code == 451 -> {
                            Triple(current, true, false)
                        }
                        else -> Triple(current, false, false)
                    }
                }
            } catch (t: Throwable) {
                log("Share hop ${hop + 1} exception on $current: ${t.javaClass.simpleName}: ${t.message}")
                return ShareResolveResult(current, blocked = true)
            }

            current = nextInfo.first
            if (nextInfo.second) {
                return ShareResolveResult(current, blocked = true)
            }
            if (!nextInfo.third) {
                return ShareResolveResult(current, blocked = false)
            }
            if (RedditFallbackHelpers.canonicalizeToOldRedditPostUrl(current) != null) {
                return ShareResolveResult(current, blocked = false)
            }
        }
        return ShareResolveResult(current, blocked = false)
    }

    private fun extractRedditPostObject(payload: String): JSONObject? {
        val trimmed = payload.trimStart()
        return runCatching {
            if (trimmed.startsWith('[')) {
                val arr = JSONArray(trimmed)
                arr.optJSONObject(0)
                    ?.optJSONObject("data")
                    ?.optJSONArray("children")
                    ?.optJSONObject(0)
                    ?.optJSONObject("data")
            } else {
                val obj = JSONObject(trimmed)
                obj.optJSONObject("data")
                    ?.optJSONArray("children")
                    ?.optJSONObject(0)
                    ?.optJSONObject("data")
                    ?: obj
            }
        }.getOrNull()
    }

    private fun extractFullResGalleryUrl(meta: JSONObject?): String? {
        if (meta == null) return null
        val source = meta.optJSONObject("s") ?: return null
        fun cleanField(key: String): String? = source.optString(key)
            .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?.let(RedditFallbackHelpers::unescapeHtmlAndJson)
            ?.trim()
            ?.takeIf { it.startsWith("http", ignoreCase = true) }

        val mp4Url = cleanField("mp4")
        val gifUrl = cleanField("gif")
        val staticUrl = cleanField("u")
        val isAnimated = meta.optString("e").equals("AnimatedImage", ignoreCase = true) ||
            meta.optString("m").equals("image/gif", ignoreCase = true) ||
            mp4Url != null ||
            gifUrl != null

        return if (isAnimated) {
            mp4Url ?: gifUrl ?: staticUrl
        } else {
            staticUrl ?: mp4Url ?: gifUrl
        }
    }

    private fun okHttpDownloadToFile(
        urlStr: String,
        outFile: File,
        cookiesText: String?,
        userAgent: String,
        minBytes: Long,
        log: (String) -> Unit,
        onProgress: ((Float, Long, String) -> Unit)?
    ): Boolean {
        return runCatching {
            val host = runCatching { URI(urlStr).host?.lowercase().orEmpty() }.getOrDefault("")
            val cookieHeader = cookiesText?.let { RedditFallbackHelpers.buildCookieHeader(it, host) }
            val req = Request.Builder()
                .url(urlStr)
                .header("User-Agent", userAgent)
                .apply {
                    if (!cookieHeader.isNullOrBlank()) header("Cookie", cookieHeader)
                }
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val contentType = resp.header("Content-Type")
                if (!resp.isSuccessful) {
                    log("GET $urlStr -> HTTP ${resp.code} (Content-Type=${contentType ?: "n/a"})")
                    return false
                }
                val body = resp.body ?: run {
                    log("GET $urlStr -> empty body")
                    return false
                }
                val total = body.contentLength()
                var downloaded = 0L
                val startedAt = System.currentTimeMillis()
                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                            downloaded += read
                            if (onProgress != null && total > 0L) {
                                val pct = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                val elapsedSec = ((System.currentTimeMillis() - startedAt) / 1000.0).coerceAtLeast(0.1)
                                val speed = downloaded / elapsedSec
                                val eta = if (speed > 0) ((total - downloaded) / speed).toLong() else 0L
                                onProgress(pct, eta, "Downloading")
                            }
                        }
                    }
                }
                log("GET $urlStr -> HTTP ${resp.code} ($downloaded B, Content-Type=${contentType ?: "n/a"})")
                if (outFile.length() < minBytes) {
                    outFile.delete()
                    false
                } else {
                    true
                }
            }
        }.onFailure {
            outFile.delete()
            log("Download error $urlStr: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)
    }

    private fun okHttpDownloadImage(
        urlStr: String,
        jobDir: File,
        taskId: String,
        index: Int,
        cookiesText: String?,
        userAgent: String,
        log: (String) -> Unit
    ): File? {
        return runCatching {
            val host = runCatching { URI(urlStr).host?.lowercase().orEmpty() }.getOrDefault("")
            val cookieHeader = cookiesText?.let { RedditFallbackHelpers.buildCookieHeader(it, host) }
            val req = Request.Builder()
                .url(urlStr)
                .header("User-Agent", userAgent)
                .apply {
                    if (!cookieHeader.isNullOrBlank()) header("Cookie", cookieHeader)
                }
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (!resp.isSuccessful) {
                    log("Image GET $urlStr -> HTTP ${resp.code} (Content-Type=$contentType)")
                    return null
                }
                val ext = RedditFallbackHelpers.resolveDownloadedMediaExtension(
                    urlStr = urlStr,
                    contentType = contentType,
                    defaultExt = "jpg"
                )
                val suffix = if (index == 0) "" else "_$index"
                val outFile = File(jobDir, "${taskId}${suffix}.$ext")
                val body = resp.body ?: return null
                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                log("Image GET $urlStr -> HTTP ${resp.code} (${outFile.length()} B, ext=$ext)")
                if (outFile.length() < 512L) {
                    outFile.delete()
                    null
                } else {
                    ensureGifExtensionIfNeeded(outFile, log)
                }
            }
        }.onFailure {
            log("Image download error $urlStr: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    private fun hasGifMagicBytes(file: File): Boolean {
        if (!file.exists() || file.length() < 6L) return false
        return runCatching {
            val header = ByteArray(6)
            val read = file.inputStream().use { it.read(header) }
            RedditFallbackHelpers.isGifMagicBytes(header, read)
        }.getOrDefault(false)
    }

    private fun ensureGifExtensionIfNeeded(file: File, log: ((String) -> Unit)? = null): File {
        val ext = file.extension.lowercase()
        if (ext == "gif" || ext in videoExts) return file
        if (!hasGifMagicBytes(file)) return file
        val gifFile = File(file.parentFile, "${file.nameWithoutExtension}.gif")
        return if (file.renameTo(gifFile) || (runCatching { file.copyTo(gifFile, overwrite = true); file.delete() }.isSuccess)) {
            log?.invoke("Detected GIF magic bytes — renamed ${file.name} -> ${gifFile.name}")
            gifFile
        } else {
            file
        }
    }

    private suspend fun convertGifToMp4WithFfmpeg(
        inputGif: File,
        outputMp4: File,
        log: (String) -> Unit
    ): Boolean {
        runCatching { ensureInitialized() }
        val appContext = context.applicationContext
        val ffmpegBin = File(appContext.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!ffmpegBin.exists()) {
            log("FFmpeg binary missing at ${ffmpegBin.absolutePath}")
            return false
        }
        val baseDir = File(appContext.noBackupFilesDir, YoutubeDL.baseName)
        val packagesDir = File(baseDir, "packages")
        val ldLibPath = listOf(
            File(packagesDir, "ffmpeg/usr/lib").absolutePath,
            File(packagesDir, "python/usr/lib").absolutePath
        ).joinToString(":")

        outputMp4.delete()
        val cmd = listOf(
            ffmpegBin.absolutePath, "-y",
            "-i", inputGif.absolutePath,
            "-movflags", "+faststart",
            "-pix_fmt", "yuv420p",
            "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2",
            outputMp4.absolutePath
        )
        return runFfmpegProcess(cmd, ldLibPath, appContext.cacheDir.absolutePath, "gif-to-mp4", log)
    }

    private suspend fun finalizeDownloadedImageOrGif(
        downloadedFile: File,
        jobDir: File,
        taskId: String,
        title: String,
        platform: String,
        forceGifCheck: Boolean,
        log: (String) -> Unit
    ): ExtractedMedia {
        val checkedFile = ensureGifExtensionIfNeeded(downloadedFile, log)
        val ext = checkedFile.extension.lowercase()
        if (ext in videoExts) {
            log("Media download is video: ${checkedFile.name} (${checkedFile.length()} B)")
            return ExtractedMedia(
                mediaType = MediaType.VIDEO,
                mediaFiles = listOf(checkedFile),
                thumbFile = null,
                title = title,
                platform = platform,
                durationMs = readDurationMs(checkedFile),
                fileSizeBytes = checkedFile.length()
            )
        }
        val isActualGif = ext == "gif" || (forceGifCheck && hasGifMagicBytes(checkedFile))
        if (isActualGif) {
            val gifFile = if (ext != "gif") {
                val target = File(jobDir, "${taskId}.gif")
                if (checkedFile.renameTo(target)) target else checkedFile
            } else {
                checkedFile
            }
            val mp4File = File(jobDir, "${taskId}_gif.mp4")
            val converted = convertGifToMp4WithFfmpeg(gifFile, mp4File, log)
            if (converted && mp4File.exists() && mp4File.length() > 1024L) {
                log("Converted GIF -> looping MP4: ${mp4File.name} (${mp4File.length()} B)")
                gifFile.delete()
                return ExtractedMedia(
                    mediaType = MediaType.VIDEO,
                    mediaFiles = listOf(mp4File),
                    thumbFile = null,
                    title = title,
                    platform = platform,
                    durationMs = readDurationMs(mp4File),
                    fileSizeBytes = mp4File.length()
                )
            }
            mp4File.delete()
            log("FFmpeg GIF->MP4 failed — preserving animated .gif: ${gifFile.name} (${gifFile.length()} B)")
            return ExtractedMedia(
                mediaType = MediaType.PHOTO,
                mediaFiles = listOf(gifFile),
                thumbFile = gifFile,
                title = title,
                platform = platform,
                durationMs = 0L,
                fileSizeBytes = gifFile.length()
            )
        }
        log("Single photo download succeeded: ${checkedFile.name} (${checkedFile.length()} B)")
        return ExtractedMedia(
            mediaType = MediaType.PHOTO,
            mediaFiles = listOf(checkedFile),
            thumbFile = checkedFile,
            title = title,
            platform = platform,
            durationMs = 0L,
            fileSizeBytes = checkedFile.length()
        )
    }

    private suspend fun muxVideoAndAudioWithFfmpeg(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        log: (String) -> Unit
    ): Boolean {
        runCatching { ensureInitialized() }
        val appContext = context.applicationContext
        val ffmpegBin = File(appContext.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!ffmpegBin.exists()) {
            log("FFmpeg binary missing at ${ffmpegBin.absolutePath}")
            return false
        }
        val baseDir = File(appContext.noBackupFilesDir, YoutubeDL.baseName)
        val packagesDir = File(baseDir, "packages")
        val ldLibPath = listOf(
            File(packagesDir, "ffmpeg/usr/lib").absolutePath,
            File(packagesDir, "python/usr/lib").absolutePath
        ).joinToString(":")

        val copyCmd = listOf(
            ffmpegBin.absolutePath, "-y",
            "-i", videoFile.absolutePath,
            "-i", audioFile.absolutePath,
            "-c", "copy",
            "-movflags", "+faststart",
            outputFile.absolutePath
        )
        if (runFfmpegProcess(copyCmd, ldLibPath, appContext.cacheDir.absolutePath, "stream-copy", log)) {
            return true
        }

        // Fallback if container/codec rejects stream copy (re-encode audio to AAC only, keep video untouched)
        outputFile.delete()
        val aacCmd = listOf(
            ffmpegBin.absolutePath, "-y",
            "-i", videoFile.absolutePath,
            "-i", audioFile.absolutePath,
            "-c:v", "copy",
            "-c:a", "aac",
            "-b:a", "192k",
            "-movflags", "+faststart",
            outputFile.absolutePath
        )
        return runFfmpegProcess(aacCmd, ldLibPath, appContext.cacheDir.absolutePath, "copy-video+aac", log)
    }

    private fun runFfmpegProcess(
        command: List<String>,
        ldLibraryPath: String,
        tmpDir: String,
        label: String,
        log: (String) -> Unit
    ): Boolean {
        return runCatching {
            log("FFmpeg ($label): ${command.drop(1).joinToString(" ")}")
            val pb = ProcessBuilder(command).apply {
                redirectErrorStream(true)
                environment()["LD_LIBRARY_PATH"] = ldLibraryPath
                environment()["TMPDIR"] = tmpDir
            }
            val process = pb.start()
            val outputBuf = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (outputBuf.length < 4000) {
                                outputBuf.appendLine(line)
                            }
                        }
                    }
                }
            }.apply { start() }

            val finished = process.waitFor(90, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(1000)
                log("FFmpeg ($label) timed out after 90s")
                return false
            }
            readerThread.join(2000)
            val exitCode = process.exitValue()
            val tail = outputBuf.toString().trim().takeLast(600)
            log("FFmpeg ($label) exited with code=$exitCode${if (tail.isNotBlank()) " | output: $tail" else ""}")
            exitCode == 0
        }.onFailure {
            log("FFmpeg ($label) exception: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)
    }

    private data class IgSlide(val url: String, val isVideo: Boolean)
    private data class IgFallbackResult(
        val media: ExtractedMedia?,
        val failureReason: String? = null
    )
    private data class YtDlpIgMetaResult(
        val slides: List<IgSlide>,
        val title: String?,
        val error: String?,
        val usedThumbnailFallback: Boolean = false
    )

    private suspend fun tryInstagramFallback(
        url: String,
        jobDir: File,
        taskId: String,
        cookieText: String?,
        priorAuthError: Boolean = false,
        onProgress: (Float, Long, String) -> Unit,
        logBuilder: StringBuilder
    ): IgFallbackResult {
        val statusCodes = LinkedHashSet<Int>()
        val slideStatusCodes = LinkedHashSet<Int>()
        var sawLoginRedirect = false
        var sawAnonAuthError = priorAuthError
        var lastErrorMsg: String? = null

        fun formatRedirectInfo(resp: okhttp3.Response): String {
            val hops = mutableListOf<String>()
            var cur = resp.priorResponse
            while (cur != null) {
                val loc = cur.header("Location")
                hops.add("HTTP ${cur.code} ${cur.request.url}${if (!loc.isNullOrBlank()) " -> $loc" else ""}")
                cur = cur.priorResponse
            }
            return if (hops.isEmpty()) "" else " [redirects: ${hops.reversed().joinToString(" | ")}]"
        }

        fun wasRedirectedToLogin(resp: okhttp3.Response): Boolean {
            if (resp.request.url.toString().contains("/accounts/login", ignoreCase = true)) return true
            var cur = resp.priorResponse
            while (cur != null) {
                val loc = cur.header("Location").orEmpty()
                if (loc.contains("/accounts/login", ignoreCase = true) ||
                    cur.request.url.toString().contains("/accounts/login", ignoreCase = true)
                ) return true
                cur = cur.priorResponse
            }
            return false
        }

        fun buildFailureReason(hasSession: Boolean, totalSlidesFound: Int): String {
            if (totalSlidesFound > 0) {
                val codeSuffix = if (slideStatusCodes.isNotEmpty()) {
                    "HTTP ${slideStatusCodes.joinToString("/")}"
                } else {
                    lastErrorMsg ?: "no bytes received"
                }
                return "Instagram found $totalSlidesFound slide(s) but download failed ($codeSuffix)"
            }
            if (sawLoginRedirect) {
                return if (hasSession) {
                    "Instagram redirected to /accounts/login (session expired or challenge required)"
                } else {
                    "Instagram redirected to /accounts/login (add cookies in Settings)"
                }
            }
            if (429 in statusCodes) {
                return "Instagram returned HTTP 429 (rate-limited)"
            }
            if (401 in statusCodes) {
                return "Instagram returned HTTP 401 (unauthorized — refresh cookies in Settings)"
            }
            if (403 in statusCodes) {
                return "Instagram returned HTTP 403 (forbidden / blocked)"
            }
            val errorCodes = statusCodes.filter { it >= 400 }
            if (errorCodes.isNotEmpty()) {
                return "Instagram returned HTTP ${errorCodes.joinToString("/")} (0 slides found)"
            }
            if (!lastErrorMsg.isNullOrBlank()) {
                return "Instagram fallback failed: $lastErrorMsg"
            }
            val seenSuffix = if (statusCodes.isNotEmpty()) " (HTTP ${statusCodes.joinToString("/")})" else ""
            return "Instagram fallback found 0 slides$seenSuffix"
        }

        return runCatching {
            val shortcode = extractInstagramShortcode(url)
            val isReelUrl = Regex("""instagram\.com/reels?/""", RegexOption.IGNORE_CASE).containsMatchIn(url)
            val cleanUrl = if (shortcode != null) {
                "https://www.instagram.com/p/$shortcode/"
            } else {
                url.substringBefore('?').trimEnd('/') + "/"
            }

            // Load persisted cookies lazily only if an anonymous attempt fails with an auth/login error
            val effectiveCookieText = cookieText?.takeIf { it.isNotBlank() }
                ?: runCatching { SecureCookieStore(context).getCookies() }.getOrNull()
            val cookieHeader = effectiveCookieText?.let {
                RedditFallbackHelpers.buildCookieHeader(it, "www.instagram.com")
            }
            val csrfToken = extractCookieValue(effectiveCookieText, "csrftoken")
            val hasSession = !extractCookieValue(effectiveCookieText, "sessionid").isNullOrBlank()
            val hasDsUserId = !extractCookieValue(effectiveCookieText, "ds_user_id").isNullOrBlank()

            logBuilder.appendLine(
                "IG extractor (anonymous-first): shortcode=${shortcode ?: "none"}, isReel=$isReelUrl, cookiesAvailable=${!cookieHeader.isNullOrBlank()}, sessionid=$hasSession, csrftoken=${!csrfToken.isNullOrBlank()}, ds_user_id=$hasDsUserId, priorAuthError=$priorAuthError"
            )

            val slides = mutableListOf<IgSlide>()
            var postTitle = "Instagram post"

            fun buildIgHeaders(
                authCookie: String?,
                isJson: Boolean,
                userAgent: String = browserUserAgent
            ): Map<String, String> = buildMap {
                put("User-Agent", userAgent)
                put("Referer", "https://www.instagram.com/")
                put("X-IG-App-ID", "936619743392459")
                put("Accept-Language", "en-US,en;q=0.9")
                if (isJson) {
                    put("Accept", "application/json")
                    put("X-Requested-With", "XMLHttpRequest")
                    if (!authCookie.isNullOrBlank() && !csrfToken.isNullOrBlank()) {
                        put("X-CSRFToken", csrfToken)
                    }
                } else {
                    put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                }
                if (!authCookie.isNullOrBlank()) put("Cookie", authCookie)
            }

            fun tryJsonEndpoint(
                endpointUrl: String,
                label: String,
                authCookie: String?,
                userAgent: String = browserUserAgent
            ): Boolean {
                val isAnon = authCookie.isNullOrBlank()
                return runCatching {
                    val req = Request.Builder().url(endpointUrl).apply {
                        buildIgHeaders(authCookie, isJson = true, userAgent = userAgent)
                            .forEach { (k, v) -> header(k, v) }
                    }.build()
                    httpClient.newCall(req).execute().use { resp ->
                        val finalUrl = resp.request.url.toString()
                        val redirectInfo = formatRedirectInfo(resp)
                        val redirectedToLogin = wasRedirectedToLogin(resp)
                        statusCodes.add(resp.code)
                        if (redirectedToLogin) {
                            sawLoginRedirect = true
                            if (isAnon) sawAnonAuthError = true
                        }
                        if (isAnon && (resp.code == 401 || resp.code == 403)) {
                            sawAnonAuthError = true
                        }
                        val body = resp.body?.string()
                        if (redirectedToLogin) {
                            logBuilder.appendLine("IG $label skipped: HTTP ${resp.code}, finalUrl=$finalUrl$redirectInfo (redirected to /accounts/login)")
                            return@use false
                        }
                        if (!resp.isSuccessful || body.isNullOrBlank() || !body.trimStart().startsWith("{")) {
                            val errMsg = if (!body.isNullOrBlank() && body.trimStart().startsWith("{")) {
                                runCatching { JSONObject(body).optString("message").take(200) }.getOrNull()
                                    ?.takeIf { it.isNotBlank() }?.also { msg ->
                                        if (isAnon && isAuthRequiredError(msg)) sawAnonAuthError = true
                                    }?.let { ", message=\"$it\"" }.orEmpty()
                            } else ""
                            logBuilder.appendLine("IG $label skipped: HTTP ${resp.code}, finalUrl=$finalUrl$redirectInfo, len=${body?.length ?: 0}$errMsg")
                            return@use false
                        }
                        val root = JSONObject(body)
                        val media = root.optJSONObject("data")?.optJSONObject("shortcode_media")
                            ?: root.optJSONObject("data")?.optJSONObject("xdt_api__v1__media__shortcode__web_info")
                                ?.optJSONArray("items")?.optJSONObject(0)
                            ?: root.optJSONObject("graphql")?.optJSONObject("shortcode_media")
                            ?: root.optJSONArray("items")?.optJSONObject(0)
                            ?: run {
                                val topKeys = buildList {
                                    val iter = root.keys()
                                    while (iter.hasNext() && size < 20) add(iter.next())
                                }
                                val msgDetail = if ("message" in topKeys) {
                                    root.optString("message").take(200)
                                        .takeIf { it.isNotBlank() }?.also { msg ->
                                            if (isAnon && isAuthRequiredError(msg)) sawAnonAuthError = true
                                        }?.let { ", message=\"$it\"" }.orEmpty()
                                } else ""
                                logBuilder.appendLine("IG $label had no media node (HTTP ${resp.code}, finalUrl=$finalUrl$redirectInfo, keys=[${topKeys.joinToString(",")}]${msgDetail})")
                                return@use false
                            }
                        val parsed = parseInstagramMediaObject(media)
                        if (parsed.first.isNotEmpty()) {
                            slides.clear()
                            slides.addAll(parsed.first)
                            if (parsed.second.isNotBlank()) postTitle = parsed.second
                            logBuilder.appendLine("IG $label parsed ${slides.size} slide(s) in exact order (HTTP ${resp.code}, finalUrl=$finalUrl$redirectInfo)")
                            return@use true
                        }
                        logBuilder.appendLine("IG $label returned 0 slides (HTTP ${resp.code}, finalUrl=$finalUrl$redirectInfo)")
                        false
                    }
                }.onFailure {
                    lastErrorMsg = it.message ?: it.javaClass.simpleName
                    logBuilder.appendLine("IG $label error: ${it.javaClass.simpleName}: ${it.message}")
                }.getOrDefault(false)
            }

            // Last-resort fallbacks (used only when no full uncropped image/video URLs are found)
            var ytThumbFallbackSlides: List<IgSlide> = emptyList()
            var ytThumbFallbackTitle: String? = null
            var ogFallbackSlides: List<IgSlide> = emptyList()
            var ogFallbackTitle: String? = null

            fun isBetterFallbackList(candidate: List<IgSlide>, current: List<IgSlide>): Boolean {
                if (candidate.isEmpty()) return false
                if (current.isEmpty()) return true
                if (candidate.size != current.size) return candidate.size > current.size
                val candCropped = candidate.count { !it.isVideo && InstagramImageSelector.hasCropSegment(it.url) }
                val curCropped = current.count { !it.isVideo && InstagramImageSelector.hasCropSegment(it.url) }
                return candCropped < curCropped
            }

            fun recordYtMetaResult(result: YtDlpIgMetaResult, isAnon: Boolean) {
                if (result.slides.isNotEmpty()) {
                    val hasCroppedPhoto = result.slides.any {
                        !it.isVideo && InstagramImageSelector.hasCropSegment(it.url)
                    }
                    if (!result.usedThumbnailFallback && !hasCroppedPhoto) {
                        slides.clear()
                        slides.addAll(result.slides)
                        if (!result.title.isNullOrBlank()) postTitle = result.title
                    } else if (isBetterFallbackList(result.slides, ytThumbFallbackSlides)) {
                        ytThumbFallbackSlides = result.slides
                        if (!result.title.isNullOrBlank()) ytThumbFallbackTitle = result.title
                        logBuilder.appendLine(
                            "IG deferring ${result.slides.size} yt-dlp ${if (result.usedThumbnailFallback) "thumbnail" else "cropped"} slide(s) as last-resort fallback."
                        )
                    }
                } else if (isAnon && isAuthRequiredError(result.error)) {
                    sawAnonAuthError = true
                }
            }

            // 0. yt-dlp metadata dump (--ignore-no-formats-error), ANONYMOUS FIRST (+ /p/ <-> /reel/)
            val altUrl = alternateInstagramUrl(url)
            val metaTargetUrls = buildList {
                add(url)
                if (altUrl != null && !altUrl.equals(url, ignoreCase = true)) add(altUrl)
            }
            for (metaUrl in metaTargetUrls) {
                if (slides.isNotEmpty()) break
                val ytMeta = tryYtDlpInstagramMetadataDump(
                    url = metaUrl,
                    jobDir = jobDir,
                    taskId = taskId,
                    effectiveCookieText = null,
                    logBuilder = logBuilder
                )
                recordYtMetaResult(ytMeta, isAnon = true)
            }

            // 1. JSON API endpoints — ANONYMOUS FIRST across all endpoints
            if (slides.isEmpty()) {
                val jsonEndpoints = buildList {
                    if (shortcode != null && isReelUrl) {
                        add(Triple("https://www.instagram.com/reel/$shortcode/?__a=1&__d=dis", "reel?__a=1", browserUserAgent))
                    }
                    add(Triple("${cleanUrl}?__a=1&__d=dis", "?__a=1", browserUserAgent))
                    if (shortcode != null) {
                        shortcodeToMediaId(shortcode)?.let { mediaId ->
                            add(Triple("https://i.instagram.com/api/v1/media/$mediaId/info/", "media_info", instagramAppUserAgent))
                        }
                        add(
                            Triple(
                                "https://www.instagram.com/graphql/query/?query_hash=b3055c01b4b222b8a47dc12b090e4e64&variables=%7B%22shortcode%22%3A%22$shortcode%22%7D",
                                "graphql",
                                browserUserAgent
                            )
                        )
                    }
                }
                for ((endpoint, label, ua) in jsonEndpoints) {
                    if (slides.isNotEmpty()) break
                    if (tryJsonEndpoint(endpoint, "$label(anon)", null, ua)) break
                }

                // 2. HTML + /embed/captioned/ fallback — ANONYMOUS FIRST, then cookies ONLY if auth error
                val pages = buildList {
                    if (shortcode != null) {
                        if (isReelUrl) {
                            add("https://www.instagram.com/reel/$shortcode/embed/captioned/")
                            add("https://www.instagram.com/reel/$shortcode/")
                        }
                        add("https://www.instagram.com/p/$shortcode/embed/captioned/")
                        add("https://www.instagram.com/p/$shortcode/")
                    } else {
                        add("${cleanUrl}embed/captioned/")
                        add(cleanUrl)
                    }
                }

                fun tryHtmlPages(authHeader: String?): Boolean {
                    val mode = if (authHeader != null) "auth" else "anon"
                    val isAnon = authHeader == null
                    for (page in pages) {
                        val req = Request.Builder().url(page).apply {
                            buildIgHeaders(authHeader, isJson = false).forEach { (k, v) -> header(k, v) }
                        }.build()
                        val html = runCatching {
                            httpClient.newCall(req).execute().use { resp ->
                                val finalUrl = resp.request.url.toString()
                                val redirectInfo = formatRedirectInfo(resp)
                                val redirectedToLogin = wasRedirectedToLogin(resp)
                                statusCodes.add(resp.code)
                                if (redirectedToLogin) {
                                    sawLoginRedirect = true
                                    if (isAnon) sawAnonAuthError = true
                                    logBuilder.appendLine("IG HTML skipped ($mode, $page): HTTP ${resp.code}, finalUrl=$finalUrl$redirectInfo (redirected to /accounts/login)")
                                    return@use null
                                }
                                if (isAnon && (resp.code == 401 || resp.code == 403)) {
                                    sawAnonAuthError = true
                                }
                                if (!resp.isSuccessful) {
                                    logBuilder.appendLine("IG HTML skipped ($mode, $page): HTTP ${resp.code}, finalUrl=$finalUrl$redirectInfo")
                                    return@use null
                                }
                                val body = resp.body?.string()
                                logBuilder.appendLine("IG HTML fetched ($mode, $page): HTTP ${resp.code}, finalUrl=$finalUrl$redirectInfo, len=${body?.length ?: 0}")
                                body
                            }
                        }.onFailure {
                            lastErrorMsg = it.message ?: it.javaClass.simpleName
                            logBuilder.appendLine("IG HTML error ($mode, $page): ${it.javaClass.simpleName}: ${it.message}")
                        }.getOrNull() ?: continue

                        val seenPathIndex = mutableMapOf<String, Int>()

                        fun addSlideUnique(rawUrl: String, isVideo: Boolean) {
                            val clean = rawUrl.unescapeJsonUrl()
                            if (!clean.startsWith("http")) return
                            if (!isVideo && !isAllowedIgMediaUrl(clean)) return
                            val pathKey = InstagramImageSelector.canonicalPathKey(clean)
                            val existingIdx = seenPathIndex[pathKey]
                            if (existingIdx == null) {
                                seenPathIndex[pathKey] = slides.size
                                slides.add(IgSlide(clean, isVideo))
                            } else if (!isVideo && !slides[existingIdx].isVideo &&
                                InstagramImageSelector.isBetterUrl(clean, slides[existingIdx].url)
                            ) {
                                slides[existingIdx] = IgSlide(clean, isVideo = false)
                            }
                        }

                        // A. Scan all <script type="application/json"...>...</script> SSR blocks
                        val scriptJsonRegex = Regex(
                            """<script[^>]*type=["']application/json["'][^>]*>(.*?)</script>""",
                            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
                        )
                        val scriptBlocks = scriptJsonRegex.findAll(html).map { it.groupValues[1] }.toList()
                        var parsedBlockCount = 0
                        var fallbackCandidateMedia: JSONObject? = null
                        for ((blockIdx, rawBlock) in scriptBlocks.withIndex()) {
                            if (!rawBlock.contains("carousel_media") &&
                                !rawBlock.contains("edge_sidecar_to_children") &&
                                !rawBlock.contains("image_versions2") &&
                                !rawBlock.contains("video_versions") &&
                                !rawBlock.contains("display_resources") &&
                                !rawBlock.contains("display_url") &&
                                !rawBlock.contains("display_uri")
                            ) {
                                continue
                            }
                            parsedBlockCount++
                            val rootObj = runCatching { JSONObject(rawBlock.trim()) }.getOrNull() ?: continue
                            val exactMatch = if (shortcode != null) {
                                findInstagramMediaInJson(rootObj, shortcode, requireShortcodeMatch = true)
                            } else {
                                null
                            }
                            if (exactMatch != null) {
                                val parsed = parseInstagramMediaObject(exactMatch)
                                if (parsed.first.isNotEmpty()) {
                                    slides.clear()
                                    slides.addAll(parsed.first)
                                    if (parsed.second.isNotBlank()) postTitle = parsed.second
                                    logBuilder.appendLine(
                                        "IG SSR JSON matched shortcode=$shortcode in script[$blockIdx]: ${slides.size} slide(s)"
                                    )
                                    break
                                }
                            } else if (fallbackCandidateMedia == null) {
                                fallbackCandidateMedia = findInstagramMediaInJson(
                                    rootObj,
                                    shortcode,
                                    requireShortcodeMatch = false
                                )
                            }
                        }
                        if (slides.isEmpty() && fallbackCandidateMedia != null) {
                            val parsed = parseInstagramMediaObject(fallbackCandidateMedia)
                            if (parsed.first.isNotEmpty()) {
                                slides.clear()
                                slides.addAll(parsed.first)
                                if (parsed.second.isNotBlank()) postTitle = parsed.second
                                logBuilder.appendLine(
                                    "IG SSR JSON fallback matched (scanned ${scriptBlocks.size} scripts, parsed $parsedBlockCount): ${slides.size} slide(s)"
                                )
                            }
                        } else if (slides.isEmpty() && scriptBlocks.isNotEmpty()) {
                            logBuilder.appendLine(
                                "IG SSR JSON scanned ${scriptBlocks.size} script block(s) ($parsedBlockCount candidate JSON): 0 media matched"
                            )
                        }

                        // B. Try parsing embedded shortcode_media JSON directly if present in HTML/embed script
                        if (slides.isEmpty()) {
                            val embeddedJson = Regex("""gql_data["']?\s*[:=]\s*(\{.*?"shortcode_media".*?\})\s*[;,<]""")
                                .find(html)?.groupValues?.getOrNull(1)
                                ?: Regex("""window\.__additionalDataLoaded\([^,]+,\s*(\{.*?"shortcode_media".*?\})\s*\);""")
                                    .find(html)?.groupValues?.getOrNull(1)
                            if (embeddedJson != null) {
                                runCatching {
                                    val obj = JSONObject(embeddedJson)
                                    val media = obj.optJSONObject("graphql")?.optJSONObject("shortcode_media")
                                        ?: obj.optJSONObject("shortcode_media")
                                    if (media != null) {
                                        val parsed = parseInstagramMediaObject(media)
                                        if (parsed.first.isNotEmpty()) {
                                            slides.clear()
                                            slides.addAll(parsed.first)
                                            if (parsed.second.isNotBlank()) postTitle = parsed.second
                                        }
                                    }
                                }
                            }
                        }

                        // C. Fallback regex extraction preserving slide order (videos + full-res uncropped images)
                        if (slides.isEmpty()) {
                            Regex(""""video_url"\s*:\s*"(https?:[^"]+)"""").findAll(html).forEach { m ->
                                addSlideUnique(m.groupValues[1], isVideo = true)
                            }
                            val displayUrlMatches = Regex(""""display_url"\s*:\s*"(https?:[^"]+)"""")
                                .findAll(html).toList()
                            displayUrlMatches.forEach { m ->
                                addSlideUnique(m.groupValues[1], isVideo = false)
                            }

                            val urlRegex = Regex(""""(?:src|url)"\s*:\s*"(https?:[^"]+)"""")
                            val widthRegex = Regex(""""(?:config_width|width)"\s*:\s*(\d+)""")
                            val heightRegex = Regex(""""(?:config_height|height)"\s*:\s*(\d+)""")

                            // Extract best uncropped image from each display_resources array (upgrades cropped/smaller display_url siblings)
                            for (resBody in InstagramImageSelector.extractJsonArrayBodies(html, "display_resources")) {
                                val cands = Regex("""\{([^}]+)\}""").findAll(resBody).mapNotNull { objMatch ->
                                    val objText = objMatch.groupValues[1]
                                    val rawUrl = urlRegex.find(objText)?.groupValues?.getOrNull(1) ?: return@mapNotNull null
                                    val cleanUrl = rawUrl.unescapeJsonUrl()
                                    val w = widthRegex.find(objText)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                                    val h = heightRegex.find(objText)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                                    InstagramImageSelector.ImageCandidate(cleanUrl, w, h)
                                }.toList()
                                InstagramImageSelector.pickBest(cands)?.let { bestUrl ->
                                    addSlideUnique(bestUrl, isVideo = false)
                                }
                            }

                            if (slides.none { !it.isVideo }) {
                                Regex(""""display_uri"\s*:\s*"(https?:[^"]+)"""").findAll(html).forEach { m ->
                                    addSlideUnique(m.groupValues[1], isVideo = false)
                                }
                            }

                            val needsCandidateScan = slides.isEmpty() ||
                                slides.any { !it.isVideo && InstagramImageSelector.hasCropSegment(it.url) }
                            if (needsCandidateScan) {
                                for (candidatesBody in InstagramImageSelector.extractJsonArrayBodies(html, "candidates")) {
                                    val cands = Regex("""\{([^}]+)\}""").findAll(candidatesBody).mapNotNull { objMatch ->
                                        val objText = objMatch.groupValues[1]
                                        val rawUrl = urlRegex.find(objText)?.groupValues?.getOrNull(1) ?: return@mapNotNull null
                                        val cleanUrl = rawUrl.unescapeJsonUrl()
                                        val w = widthRegex.find(objText)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                                        val h = heightRegex.find(objText)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                                        InstagramImageSelector.ImageCandidate(cleanUrl, w, h)
                                    }.toList()
                                    val bestUrl = InstagramImageSelector.pickBest(cands)
                                        ?: urlRegex.findAll(candidatesBody)
                                            .map { it.groupValues[1].unescapeJsonUrl() }
                                            .firstOrNull { isAllowedIgMediaUrl(it) }
                                    if (bestUrl != null) addSlideUnique(bestUrl, isVideo = false)
                                }
                            }
                            if (slides.isEmpty()) {
                                val srcsetPatterns = listOf(
                                    Regex("""class=["'][^"']*EmbeddedMediaImage[^"']*["'][^>]+srcset=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
                                    Regex("""srcset=["']([^"']+)["'][^>]+class=["'][^"']*EmbeddedMediaImage[^"']*["']""", RegexOption.IGNORE_CASE)
                                )
                                for (pattern in srcsetPatterns) {
                                    pattern.findAll(html).forEach { m ->
                                        InstagramImageSelector.pickBestFromSrcset(m.groupValues[1])
                                            ?.let { addSlideUnique(it, isVideo = false) }
                                    }
                                    if (slides.isNotEmpty()) break
                                }
                            }
                            // Only record og:image as a last-resort fallback — do NOT let it short-circuit
                            // other HTML pages, JSON endpoints, or authenticated extraction.
                            if (slides.isEmpty()) {
                                val ogRegex = Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                                val ogReversedRegex = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:image["']""", RegexOption.IGNORE_CASE)
                                val ogUrl = (ogRegex.find(html)?.groupValues?.getOrNull(1)
                                    ?: ogReversedRegex.find(html)?.groupValues?.getOrNull(1))
                                    ?.replace("&amp;", "&")
                                    ?.unescapeJsonUrl()
                                    ?.takeIf { isAllowedIgMediaUrl(it) }
                                if (ogUrl != null) {
                                    val ogCandidate = listOf(IgSlide(ogUrl, isVideo = false))
                                    if (isBetterFallbackList(ogCandidate, ogFallbackSlides)) {
                                        ogFallbackSlides = ogCandidate
                                        logBuilder.appendLine("IG deferring og:image as last-resort fallback ($page)")
                                    }
                                }
                            }
                        }

                        if (slides.isNotEmpty()) return true
                    }
                    return false
                }

                if (slides.isEmpty()) {
                    tryHtmlPages(null)
                }

                // 3. Authenticated fallback ONLY if anonymous failed specifically with auth/login/401/403
                val allowAuthFallback = slides.isEmpty() &&
                    !cookieHeader.isNullOrBlank() &&
                    (sawAnonAuthError || sawLoginRedirect || 401 in statusCodes || 403 in statusCodes)
                if (allowAuthFallback) {
                    logBuilder.appendLine("IG anonymous extraction hit auth/login/401/403 — retrying with saved cookies.")
                    val ytAuthMeta = tryYtDlpInstagramMetadataDump(
                        url = url,
                        jobDir = jobDir,
                        taskId = taskId,
                        effectiveCookieText = effectiveCookieText,
                        logBuilder = logBuilder
                    )
                    recordYtMetaResult(ytAuthMeta, isAnon = false)
                    if (slides.isEmpty()) {
                        for ((endpoint, label, ua) in jsonEndpoints) {
                            if (slides.isNotEmpty()) break
                            if (tryJsonEndpoint(endpoint, "$label(auth)", cookieHeader, ua)) break
                        }
                    }
                    if (slides.isEmpty()) {
                        tryHtmlPages(cookieHeader)
                    }
                } else if (slides.isEmpty() && !cookieHeader.isNullOrBlank()) {
                    logBuilder.appendLine("IG skipping authenticated fallback — anonymous failure was not auth/login/401/403.")
                }
            }

            // Last resort: fall back to yt-dlp thumbnail or og:image only if NO full image URLs were found
            if (slides.isEmpty() && (ytThumbFallbackSlides.isNotEmpty() || ogFallbackSlides.isNotEmpty())) {
                val chosenSlides = if (isBetterFallbackList(ogFallbackSlides, ytThumbFallbackSlides)) {
                    ogFallbackSlides
                } else {
                    if (!ytThumbFallbackTitle.isNullOrBlank()) postTitle = ytThumbFallbackTitle
                    ytThumbFallbackSlides
                }
                slides.addAll(chosenSlides)
                logBuilder.appendLine(
                    "IG falling back to last-resort thumbnail/og:image (${slides.size} slide(s))."
                )
            }

            if (slides.isEmpty()) {
                val reason = buildFailureReason(hasSession = hasSession, totalSlidesFound = 0)
                logBuilder.appendLine("Instagram native extractor found 0 slides ($reason).")
                return IgFallbackResult(null, reason)
            }

            val slideList = slides.take(30)
            val downloadedFiles = mutableListOf<File>()
            slideList.forEachIndexed { idx, slide ->
                val label = if (slide.isVideo) "video" else "photo"
                onProgress(
                    (idx + 1).toFloat() / slideList.size.coerceAtLeast(1),
                    0L,
                    "Downloading $label ${idx + 1}/${slideList.size}"
                )
                val slideUrl = slide.url.unescapeJsonUrl()
                val defaultExt = if (slide.isVideo) "mp4" else "jpg"
                val ext = UrlUtils.inferExtensionFromUrl(slideUrl, defaultExt)
                val suffix = if (idx == 0) "" else "_$idx"
                val outFile = File(jobDir, "${taskId}${suffix}.$ext")
                var anonCode: Int? = null
                var authStatusRecorded = false
                val ok = okHttpDownloadInstagramSlide(slideUrl, outFile, null, logBuilder) { code ->
                    anonCode = code
                    slideStatusCodes.add(code)
                } || (cookieHeader != null && (anonCode == 401 || anonCode == 403) &&
                    okHttpDownloadInstagramSlide(slideUrl, outFile, cookieHeader, logBuilder) { code ->
                        if (!authStatusRecorded) {
                            authStatusRecorded = true
                            slideStatusCodes.add(code)
                        }
                    })
                if (ok) {
                    downloadedFiles.add(outFile)
                } else {
                    logBuilder.appendLine("IG slide ${idx + 1} download failed: ${slideUrl.take(100)}")
                }
            }

            if (downloadedFiles.isEmpty()) {
                val reason = buildFailureReason(hasSession = hasSession, totalSlidesFound = slideList.size)
                logBuilder.appendLine("Instagram native extractor failed to download any slide bytes ($reason).")
                return IgFallbackResult(null, reason)
            }

            val isSingleVideo = downloadedFiles.size == 1 &&
                downloadedFiles.first().extension.lowercase() in videoExts
            val durationMs = if (isSingleVideo) readDurationMs(downloadedFiles.first()) else 0L
            logBuilder.appendLine("Instagram native extractor saved ${downloadedFiles.size}/${slideList.size} slide(s)")

            IgFallbackResult(
                media = ExtractedMedia(
                    mediaType = if (isSingleVideo) MediaType.VIDEO else MediaType.PHOTO,
                    mediaFiles = downloadedFiles,
                    thumbFile = if (isSingleVideo) null else downloadedFiles.first(),
                    title = postTitle,
                    platform = "Instagram",
                    durationMs = durationMs,
                    fileSizeBytes = downloadedFiles.sumOf { it.length() }
                )
            )
        }.getOrElse {
            val msg = it.message ?: it.javaClass.simpleName
            logBuilder.appendLine("Instagram fallback error: ${it.javaClass.simpleName}: $msg")
            IgFallbackResult(null, "Instagram fallback error: $msg")
        }
    }

    private suspend fun tryYtDlpInstagramMetadataDump(
        url: String,
        jobDir: File,
        taskId: String,
        effectiveCookieText: String?,
        logBuilder: StringBuilder
    ): YtDlpIgMetaResult {
        val slides = mutableListOf<IgSlide>()
        var extractedTitle: String? = null
        var lastErrText: String? = null
        var usedThumbnailFallback = false
        var tempCookieCopy: File? = null
        val modeTag = if (!effectiveCookieText.isNullOrBlank()) "auth" else "anon"
        try {
            ensureInitialized()
            jobDir.mkdirs()
            if (!effectiveCookieText.isNullOrBlank()) {
                tempCookieCopy = File(jobDir, "igmeta_cookies_${taskId}.txt").apply {
                    writeText(effectiveCookieText)
                }
            }
            val request = YoutubeDLRequest(url).apply {
                addOption("-j")
                addOption("--ignore-no-formats-error")
                addOption("--skip-download")
                addOption("--no-warnings")
                addOption("--no-check-certificates")
                addOption("--user-agent", browserUserAgent)
                if (tempCookieCopy != null) {
                    addOption("--cookies", tempCookieCopy.absolutePath)
                }
            }
            val igMetaProcessId = "${processIdFor(taskId)}_igmeta_${modeTag}_${url.hashCode()}"
            registerProcessId(taskId, igMetaProcessId)
            val response = try {
                YoutubeDL.getInstance().execute(request, igMetaProcessId)
            } finally {
                unregisterProcessId(taskId, igMetaProcessId)
            }
            val entries = mutableListOf<JSONObject>()
            response.out.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                if (!line.startsWith("{")) return@forEach
                val obj = runCatching { JSONObject(line) }.getOrNull() ?: return@forEach
                val nested = obj.optJSONArray("entries")
                if (nested != null && nested.length() > 0) {
                    for (i in 0 until nested.length()) {
                        nested.optJSONObject(i)?.let { entries.add(it) }
                    }
                } else {
                    entries.add(obj)
                }
            }

            for (entry in entries) {
                if (extractedTitle == null) {
                    val candidate = entry.optString("description")
                        .ifBlank { entry.optString("title") }
                        .trim()
                    if (candidate.isNotBlank()) {
                        extractedTitle = candidate.take(100)
                    }
                }

                // 1. Prefer a real video format (vcodec != "none", direct mp4 URL starting with http)
                var bestCombinedVideoUrl: String? = null
                var bestCombinedArea = -1L
                var bestMp4VideoUrl: String? = null
                var bestMp4Area = -1L
                var bestOtherVideoUrl: String? = null
                var bestOtherArea = -1L
                val formats = entry.optJSONArray("formats")
                if (formats != null) {
                    for (i in 0 until formats.length()) {
                        val fmt = formats.optJSONObject(i) ?: continue
                        val fmtUrl = fmt.optString("url").unescapeJsonUrl()
                        if (!fmtUrl.startsWith("http")) continue
                        val protocol = fmt.optString("protocol").lowercase()
                        if (protocol.contains("m3u8")) continue
                        val ext = fmt.optString("ext").lowercase()
                        val vcodec = fmt.optString("vcodec").lowercase()
                        val acodec = fmt.optString("acodec").lowercase()
                        if (vcodec == "none") continue
                        val isRealVideo = vcodec.isNotBlank() && vcodec != "none"
                        val isMp4 = ext == "mp4"
                        if (!isRealVideo && !isMp4) continue
                        val area = fmt.optLong("width", 0L) * fmt.optLong("height", 0L)
                        val isCombined = isRealVideo && acodec.isNotBlank() && acodec != "none"
                        when {
                            isCombined && isMp4 -> {
                                if (bestCombinedVideoUrl == null || area > bestCombinedArea) {
                                    bestCombinedArea = area
                                    bestCombinedVideoUrl = fmtUrl
                                }
                            }
                            isMp4 -> {
                                if (bestMp4VideoUrl == null || area > bestMp4Area) {
                                    bestMp4Area = area
                                    bestMp4VideoUrl = fmtUrl
                                }
                            }
                            isRealVideo -> {
                                if (bestOtherVideoUrl == null || area > bestOtherArea) {
                                    bestOtherArea = area
                                    bestOtherVideoUrl = fmtUrl
                                }
                            }
                        }
                    }
                }
                val directEntryVideo = entry.optString("url").unescapeJsonUrl().takeIf { u ->
                    u.startsWith("http") &&
                        entry.optString("ext").equals("mp4", ignoreCase = true) &&
                        !entry.optString("vcodec").equals("none", ignoreCase = true)
                }
                val videoUrl = bestCombinedVideoUrl ?: bestMp4VideoUrl ?: bestOtherVideoUrl ?: directEntryVideo
                if (videoUrl != null) {
                    slides.add(IgSlide(videoUrl, isVideo = true))
                    continue
                }

                // 2. Check full-res uncropped image URLs in formats / url / raw IG fields before thumbnails
                val fullImageUrl = InstagramImageSelector.pickBestFullImageFromYtDlpEntry(
                    entry = entry,
                    imageExts = imageExts
                ) { it.unescapeJsonUrl() }
                if (fullImageUrl != null) {
                    slides.add(IgSlide(fullImageUrl, isVideo = false))
                    continue
                }

                // 3. Last resort: best uncropped thumbnail from thumbnails/thumbnail
                val thumbUrl = InstagramImageSelector.pickBestThumbnailFromYtDlpEntry(entry) {
                    it.unescapeJsonUrl()
                }
                if (thumbUrl != null) {
                    usedThumbnailFallback = true
                    slides.add(IgSlide(thumbUrl, isVideo = false))
                }
            }

            if (slides.isEmpty() && response.err.isNotBlank()) {
                lastErrText = response.err.take(800)
            }
            val errTail = if (slides.isEmpty() && response.err.isNotBlank()) {
                " | err: ${response.err.take(400)}"
            } else ""
            val srcTag = if (usedThumbnailFallback) " (thumbnail-fallback)" else ""
            logBuilder.appendLine(
                "IG yt-dlp -j --ignore-no-formats-error ($modeTag) returned ${entries.size} entry/entries, extracted ${slides.size} slide(s)$srcTag$errTail"
            )
        } catch (t: Throwable) {
            lastErrText = t.message?.take(800)
            logBuilder.appendLine(
                "IG yt-dlp -j --ignore-no-formats-error ($modeTag) error: ${t.javaClass.simpleName}: ${t.message?.take(400)}"
            )
        } finally {
            runCatching { tempCookieCopy?.delete() }
        }
        return YtDlpIgMetaResult(
            slides = slides,
            title = extractedTitle,
            error = lastErrText,
            usedThumbnailFallback = usedThumbnailFallback
        )
    }

    private fun isAllowedIgMediaUrl(url: String): Boolean =
        InstagramImageSelector.isAllowedMediaUrl(url)

    private fun isInstagramMediaNode(obj: JSONObject): Boolean {
        return obj.has("carousel_media") ||
            obj.has("edge_sidecar_to_children") ||
            obj.has("image_versions2") ||
            obj.has("video_versions") ||
            obj.has("display_resources") ||
            obj.has("display_url") ||
            obj.has("display_uri")
    }

    private fun extractInstagramShortcodeFromNode(obj: JSONObject): String? {
        return obj.optString("code").takeIf { it.isNotBlank() }
            ?: obj.optString("shortcode").takeIf { it.isNotBlank() }
    }

    private fun findInstagramMediaInJson(
        node: Any?,
        targetShortcode: String?,
        requireShortcodeMatch: Boolean,
        depth: Int = 0
    ): JSONObject? {
        if (node == null || depth > 40) return null
        when (node) {
            is JSONObject -> {
                // Fast path: xdt_api__v1__media__shortcode__web_info.items[0]
                node.optJSONObject("xdt_api__v1__media__shortcode__web_info")
                    ?.optJSONArray("items")
                    ?.let { items ->
                        for (i in 0 until items.length()) {
                            val item = items.optJSONObject(i) ?: continue
                            if (!isInstagramMediaNode(item)) continue
                            val itemCode = extractInstagramShortcodeFromNode(item)
                            if (!requireShortcodeMatch || targetShortcode.isNullOrBlank() || itemCode == targetShortcode) {
                                if (parseInstagramMediaObject(item).first.isNotEmpty()) return item
                            }
                        }
                    }

                if (isInstagramMediaNode(node)) {
                    val nodeCode = extractInstagramShortcodeFromNode(node)
                    val matchesTarget = !requireShortcodeMatch ||
                        targetShortcode.isNullOrBlank() ||
                        nodeCode == targetShortcode
                    if (matchesTarget && parseInstagramMediaObject(node).first.isNotEmpty()) {
                        return node
                    }
                }

                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val found = findInstagramMediaInJson(
                        node = node.opt(key),
                        targetShortcode = targetShortcode,
                        requireShortcodeMatch = requireShortcodeMatch,
                        depth = depth + 1
                    )
                    if (found != null) return found
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = findInstagramMediaInJson(
                        node = node.opt(i),
                        targetShortcode = targetShortcode,
                        requireShortcodeMatch = requireShortcodeMatch,
                        depth = depth + 1
                    )
                    if (found != null) return found
                }
            }
        }
        return null
    }

    private fun parseInstagramMediaObject(media: JSONObject): Pair<List<IgSlide>, String> {
        val slides = mutableListOf<IgSlide>()
        val title = media.optJSONObject("edge_media_to_caption")
            ?.optJSONArray("edges")?.optJSONObject(0)
            ?.optJSONObject("node")?.optString("text")?.take(100)
            ?: media.optJSONObject("caption")?.optString("text")?.take(100)
            ?: "Instagram post"

        fun cleanVidUrl(raw: String?): String? =
            raw?.unescapeJsonUrl()?.takeIf { it.startsWith("http") }

        fun bestFullImg(obj: JSONObject): String? =
            InstagramImageSelector.pickBestFullImageFromMediaJson(obj) { it.unescapeJsonUrl() }

        // 1. Mobile/web carousel_media array (exact order, preserves mixed video + photo slides)
        val carousel = media.optJSONArray("carousel_media")
        if (carousel != null && carousel.length() > 0) {
            for (i in 0 until carousel.length()) {
                val slideObj = carousel.optJSONObject(i) ?: continue
                val vidUrl = cleanVidUrl(slideObj.optJSONArray("video_versions")?.optJSONObject(0)?.optString("url"))
                    ?: cleanVidUrl(slideObj.optString("video_url"))
                if (vidUrl != null) {
                    slides.add(IgSlide(vidUrl, isVideo = true))
                } else {
                    bestFullImg(slideObj)?.let { slides.add(IgSlide(it, isVideo = false)) }
                }
            }
            return slides to title
        }

        // 2. GraphQL edge_sidecar_to_children (exact order, preserves mixed video + photo slides)
        val edges = media.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
        if (edges != null && edges.length() > 0) {
            for (i in 0 until edges.length()) {
                val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                val vidUrl = cleanVidUrl(node.optString("video_url"))
                    ?: cleanVidUrl(node.optJSONArray("video_versions")?.optJSONObject(0)?.optString("url"))
                if (vidUrl != null) {
                    slides.add(IgSlide(vidUrl, isVideo = true))
                } else {
                    bestFullImg(node)?.let { slides.add(IgSlide(it, isVideo = false)) }
                }
            }
            return slides to title
        }

        // 3. Single video or single photo
        val singleVideo = cleanVidUrl(media.optJSONArray("video_versions")?.optJSONObject(0)?.optString("url"))
            ?: cleanVidUrl(media.optString("video_url"))
        if (singleVideo != null) {
            slides.add(IgSlide(singleVideo, isVideo = true))
        } else {
            bestFullImg(media)?.let { slides.add(IgSlide(it, isVideo = false)) }
        }
        return slides to title
    }

    private fun okHttpDownloadInstagramSlide(
        urlStr: String,
        outFile: File,
        cookieHeader: String?,
        logBuilder: StringBuilder,
        onHttpStatus: ((Int) -> Unit)? = null
    ): Boolean {
        return runCatching {
            val cleanUrl = urlStr.unescapeJsonUrl()
            val req = Request.Builder()
                .url(cleanUrl)
                .header("User-Agent", browserUserAgent)
                .header("Referer", "https://www.instagram.com/")
                .apply { if (!cookieHeader.isNullOrBlank()) header("Cookie", cookieHeader) }
                .build()
            val mode = if (cookieHeader.isNullOrBlank()) "no-cookie" else "auth"
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    onHttpStatus?.invoke(resp.code)
                    logBuilder.appendLine("IG slide GET failed ($mode): HTTP ${resp.code}, url=${resp.request.url}")
                    return@use false
                }
                val body = resp.body ?: run {
                    onHttpStatus?.invoke(resp.code)
                    logBuilder.appendLine("IG slide GET empty body ($mode): HTTP ${resp.code}, url=${resp.request.url}")
                    return@use false
                }
                outFile.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                if (outFile.length() < 512L) {
                    onHttpStatus?.invoke(resp.code)
                    logBuilder.appendLine("IG slide GET body too small ($mode, ${outFile.length()} B): HTTP ${resp.code}, url=${resp.request.url}")
                    outFile.delete()
                    false
                } else {
                    logBuilder.appendLine("IG slide GET ok ($mode): HTTP ${resp.code} (${outFile.length()} B), url=${resp.request.url}")
                    true
                }
            }
        }.onFailure {
            logBuilder.appendLine("IG slide GET error: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)
    }

    private fun extractInstagramShortcode(url: String): String? {
        val match = Regex("""instagram\.com/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
            .find(url)
        return match?.groupValues?.getOrNull(1)
    }

    private fun shortcodeToMediaId(shortcode: String): String? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        return runCatching {
            var id = java.math.BigInteger.ZERO
            val base = java.math.BigInteger.valueOf(64L)
            for (ch in shortcode) {
                val idx = alphabet.indexOf(ch)
                if (idx < 0) return null
                id = id.multiply(base).add(java.math.BigInteger.valueOf(idx.toLong()))
            }
            id.toString()
        }.getOrNull()
    }

    private fun extractCookieValue(cookieText: String?, name: String): String? {
        if (cookieText.isNullOrBlank()) return null
        cookieText.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val parts = trimmed.split('\t')
            if (parts.size >= 7 && parts[5] == name) {
                return parts[6]
            }
        }
        return null
    }

    private fun executeYtDlpAudioAttempt(
        url: String,
        taskId: String,
        jobDir: File,
        platform: String,
        cookiesFile: File?,
        extraArgs: List<Pair<String, String?>> = emptyList(),
        referer: String?,
        userAgent: String?,
        cookieHeader: String?,
        convertToM4a: Boolean,
        onProgress: (Float, Long, String) -> Unit,
        onTitleResolved: (String) -> Unit,
        titleEmitted: AtomicBoolean,
        logBuilder: StringBuilder
    ): ExtractedMedia? {
        val request = YoutubeDLRequest(url).apply {
            // Prefer native m4a audio to avoid slow CPU-heavy FFmpeg transcoding on long podcasts/tracks
            addOption("-f", "bestaudio[ext=m4a]/bestaudio/best")
            if (convertToM4a) {
                // Stream-copy remux only (no slow re-encoding, no video-only -movflags +faststart)
                addOption("-x")
                addOption("--audio-format", "best")
                addOption("--postprocessor-args", "ExtractAudio+ffmpeg_o:-c copy")
            }
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("--write-thumbnail")
            addOption("--convert-thumbnails", "jpg")
            addOption("--write-info-json")
            addOption("--restrict-filenames")
            addOption("--newline")
            addOption("--retries", "3")
            addOption("--fragment-retries", "3")
            addOption("--concurrent-fragments", "3")
            addOption("--no-check-certificates")
            addOption("-o", "${jobDir.absolutePath}/${taskId}_%(autonumber)03d.%(ext)s")

            if (cookiesFile != null) {
                addOption("--cookies", cookiesFile.absolutePath)
            }
            if (!referer.isNullOrBlank()) {
                addOption("--referer", referer)
            }
            if (extraArgs.none { it.first == "--user-agent" }) {
                addOption("--user-agent", userAgent?.takeIf { it.isNotBlank() } ?: browserUserAgent)
            }
            if (!cookieHeader.isNullOrBlank()) {
                addOption("--add-header", "Cookie: $cookieHeader")
            }
            extraArgs.forEach { (k, v) ->
                if (v != null) addOption(k, v) else addOption(k)
            }
        }

        val processId = processIdFor(taskId)
        var lastTitleProbeMs = 0L
        registerProcessId(taskId, processId)
        val response = try {
            YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
                val clamped = (progress / 100f).coerceIn(0f, 1f)
                val now = System.currentTimeMillis()
                if (!titleEmitted.get() && now - lastTitleProbeMs > 400L) {
                    lastTitleProbeMs = now
                    tryResolveTitleFromJobDir(jobDir, titleEmitted, onTitleResolved)
                }
                onProgress(clamped, etaInSeconds.coerceAtLeast(0L), line)
            }
        } finally {
            unregisterProcessId(taskId, processId)
        }

        tryResolveTitleFromJobDir(jobDir, titleEmitted, onTitleResolved)

        if (response.err.isNotBlank()) {
            logBuilder.appendLine("STDERR: ${response.err.take(2500)}")
        }
        if (response.out.isNotBlank()) {
            logBuilder.appendLine("STDOUT: ${response.out.take(1500)}")
        }

        val allFiles = jobDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        val infoTitle = readTitleFromInfoJson(allFiles.firstOrNull { it.extension.equals("json", true) })
        if (infoTitle.isNotBlank() && titleEmitted.compareAndSet(false, true)) {
            runCatching { onTitleResolved(infoTitle.take(120)) }
        }
        val thumbFile = allFiles.firstOrNull { it.extension.lowercase() in imageExts && it.length() > 1024L }

        val candidateAudioFiles = allFiles.filter {
            it.extension.lowercase() in audioExts && it.length() > 1024L
        }
        val primaryAudio = candidateAudioFiles.maxByOrNull { it.length() }
            ?: allFiles.filter {
                val ext = it.extension.lowercase()
                ext !in imageExts && ext != "json" && ext != "txt" && ext != "part" && ext != "ytdl" && it.length() > 1024L
            }.maxByOrNull { it.length() }
            ?: return null

        val durationMs = runCatching { readDurationMs(primaryAudio) }.getOrDefault(0L)
        val fallbackTitle = primaryAudio.nameWithoutExtension
            .removePrefix("${taskId}_")
            .removePrefix("001")
            .replace('_', ' ')
            .replace('-', ' ')
            .trim()
            .ifBlank { filenameTitleFromUrl(url, "$platform track") }

        return ExtractedMedia(
            mediaType = MediaType.AUDIO,
            mediaFiles = listOf(primaryAudio),
            thumbFile = thumbFile,
            title = infoTitle.ifBlank { fallbackTitle }.take(120),
            platform = platform,
            durationMs = durationMs,
            fileSizeBytes = primaryAudio.length()
        )
    }

    private fun downloadDirectAudio(
        urlStr: String,
        jobDir: File,
        taskId: String,
        platform: String,
        cookieHeader: String?,
        referer: String? = null,
        userAgent: String? = null,
        onProgress: (Float, Long, String) -> Unit,
        logBuilder: StringBuilder
    ): ExtractedMedia? {
        return runCatching {
            val reqBuilder = Request.Builder()
                .url(urlStr)
                .header("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: browserUserAgent)
            if (!referer.isNullOrBlank()) reqBuilder.header("Referer", referer)
            if (!cookieHeader.isNullOrBlank()) reqBuilder.header("Cookie", cookieHeader)

            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                logBuilder.appendLine("[DirectAudio] HTTP ${resp.code} for $urlStr")
                if (!resp.isSuccessful) return null
                val body = resp.body ?: return null
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                val defaultExt = when {
                    contentType.contains("mpeg") || contentType.contains("mp3") -> "mp3"
                    contentType.contains("mp4") || contentType.contains("m4a") -> "m4a"
                    contentType.contains("aac") -> "aac"
                    contentType.contains("ogg") -> "ogg"
                    contentType.contains("opus") -> "opus"
                    contentType.contains("flac") -> "flac"
                    contentType.contains("wav") -> "wav"
                    else -> "m4a"
                }
                val ext = UrlUtils.inferExtensionFromUrl(urlStr, defaultExt)
                val outFile = File(jobDir, "$taskId.$ext")
                val total = body.contentLength()
                var downloaded = 0L
                val startedAt = System.currentTimeMillis()
                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                            downloaded += read
                            if (total > 0L) {
                                val pct = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                val elapsedSec = ((System.currentTimeMillis() - startedAt) / 1000.0).coerceAtLeast(0.1)
                                val speed = downloaded / elapsedSec
                                val eta = if (speed > 0) ((total - downloaded) / speed).toLong() else 0L
                                onProgress(pct, eta, "Downloading audio")
                            }
                        }
                    }
                }
                if (outFile.length() < 1024L) {
                    outFile.delete()
                    return null
                }
                ExtractedMedia(
                    mediaType = MediaType.AUDIO,
                    mediaFiles = listOf(outFile),
                    thumbFile = null,
                    title = filenameTitleFromUrl(urlStr, "$platform track"),
                    platform = platform,
                    durationMs = readDurationMs(outFile),
                    fileSizeBytes = outFile.length()
                )
            }
        }.onFailure { err ->
            logBuilder.appendLine("[DirectAudio] Error: ${err.message}")
        }.getOrNull()
    }

    private fun downloadDirectVideo(
        urlStr: String,
        jobDir: File,
        taskId: String,
        platform: String,
        cookieHeader: String?,
        referer: String? = null,
        userAgent: String? = null,
        onProgress: (Float, Long, String) -> Unit
    ): ExtractedMedia? {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 45_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: browserUserAgent)
                if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
                if (!cookieHeader.isNullOrBlank()) setRequestProperty("Cookie", cookieHeader)
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            val total = conn.contentLengthLong
            val ext = UrlUtils.inferExtensionFromUrl(urlStr, "mp4")
            val outFile = File(jobDir, "$taskId.$ext")
            var downloaded = 0L
            val startedAt = System.currentTimeMillis()
            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                        downloaded += read
                        if (total > 0L) {
                            val pct = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            val elapsedSec = ((System.currentTimeMillis() - startedAt) / 1000.0).coerceAtLeast(0.1)
                            val speed = downloaded / elapsedSec
                            val eta = if (speed > 0) ((total - downloaded) / speed).toLong() else 0L
                            onProgress(pct, eta, "Downloading")
                        }
                    }
                }
            }
            val contentType = conn.contentType.orEmpty().lowercase()
            conn.disconnect()
            if (outFile.length() < 1024L) {
                outFile.delete()
                return null
            }
            if (contentType.contains("image/gif") || hasGifMagicBytes(outFile)) {
                outFile.delete()
                return null
            }
            ExtractedMedia(
                mediaType = MediaType.VIDEO,
                mediaFiles = listOf(outFile),
                thumbFile = null,
                title = filenameTitleFromUrl(urlStr, "$platform clip"),
                platform = platform,
                durationMs = readDurationMs(outFile),
                fileSizeBytes = outFile.length()
            )
        }.getOrNull()
    }

    private fun downloadDirectImage(
        urlStr: String,
        jobDir: File,
        taskId: String,
        index: Int,
        cookieHeader: String?,
        referer: String? = null,
        userAgent: String? = null
    ): File? {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent?.takeIf { it.isNotBlank() } ?: browserUserAgent)
                if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
                if (!cookieHeader.isNullOrBlank()) setRequestProperty("Cookie", cookieHeader)
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            val contentType = conn.contentType.orEmpty().lowercase()
            val ext = RedditFallbackHelpers.resolveDownloadedMediaExtension(
                urlStr = urlStr,
                contentType = contentType,
                defaultExt = "jpg"
            )
            val suffix = if (index == 0) "" else "_$index"
            val outFile = File(jobDir, "${taskId}${suffix}.$ext")
            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            conn.disconnect()
            if (outFile.length() < 512L) {
                outFile.delete()
                null
            } else {
                ensureGifExtensionIfNeeded(outFile)
            }
        }.getOrNull()
    }

    private fun httpGetString(urlStr: String, cookieHeader: String?, ua: String): String? {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", ua)
                setRequestProperty("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
                if (!cookieHeader.isNullOrBlank()) setRequestProperty("Cookie", cookieHeader)
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            text
        }.getOrNull()
    }

    private fun buildCookieHeaderForUrl(cookiesFile: File, url: String): String? {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        if (host.isBlank()) return null
        val text = runCatching { cookiesFile.readText() }.getOrNull() ?: return null
        return RedditFallbackHelpers.buildCookieHeader(text, host)
    }

    private fun readTitleFromInfoJson(jsonFile: File?): String {
        if (jsonFile == null || !jsonFile.exists()) return ""
        return runCatching {
            val obj = JSONObject(jsonFile.readText())
            obj.optString("title").ifBlank { obj.optString("description").take(80) }.trim()
        }.getOrDefault("")
    }

    private fun filenameTitleFromUrl(urlStr: String, fallback: String): String {
        val rawName = urlStr.substringBefore('?').substringAfterLast('/').substringBeforeLast('.')
        return rawName.replace('_', ' ').replace('-', ' ').trim().ifBlank { fallback }.take(120)
    }

    private fun String.unescapeJsonUrl(): String = RedditFallbackHelpers.unescapeHtmlAndJson(this)

    private fun buildFriendlyErrorSummary(platform: String, raw: String?, hasCookies: Boolean): String {
        val msg = raw.orEmpty()
        val errorLine = msg.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("ERROR:", ignoreCase = true) }
            ?: msg.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }
            .orEmpty()
        val cleanReason = errorLine
            .replace(Regex("""^ERROR:\s*\[[^\]]+\]\s*[^:\s]+:\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^ERROR:\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\.?\s*Use --cookies.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\.?\s*See\s+https://github\.com/yt-dlp.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        return when {
            msg.contains("Your yt-dlp version", true) || msg.contains("older than", true) ->
                "yt-dlp outdated — tap Update Extractor (Nightly) in Settings"
            msg.contains("not a bot", true) ->
                if (hasCookies) "YouTube bot-check — refresh YouTube cookies or tap Retry"
                else "YouTube bot-check — sign in via Settings > Cookies and retry"
            msg.contains("unable to extract yt initial data", true) ->
                "YouTube page data changed — tap Update Extractor (Nightly) in Settings"
            msg.contains("unable to access the Reddit API", true) || msg.contains("blocked by network security", true) ->
                "Reddit blocked this request — tap Retry or inspect log"
            msg.contains("429", true) || msg.contains("Too Many Requests", true) ->
                "$platform rate-limited request (HTTP 429) — try again shortly"
            cleanReason.isNotBlank() ->
                "$platform: ${cleanReason.take(120)}"
            else -> "$platform download failed"
        }
    }

    override fun cancel(taskId: String) {
        val tracked = activeProcessIds.remove(taskId)?.toList().orEmpty()
        val idsToKill = LinkedHashSet<String>().apply {
            add(processIdFor(taskId))
            add(taskId)
            addAll(tracked)
        }
        runCatching {
            if (initialized) {
                val ytDl = YoutubeDL.getInstance()
                for (pid in idsToKill) {
                    runCatching { ytDl.destroyProcessById(pid) }
                }
            }
        }
    }

    override suspend fun updateExtractor(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            ensureInitialized()
            val status = YoutubeDL.getInstance().updateYoutubeDL(
                context.applicationContext,
                YoutubeDL.UpdateChannel.NIGHTLY
            )
            val version = YoutubeDL.getInstance().versionName(context.applicationContext)
                ?: YoutubeDL.getInstance().version(context.applicationContext)
                ?: "nightly"
            when (status) {
                YoutubeDL.UpdateStatus.DONE -> "Updated to $version (nightly)"
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Up to date ($version)"
                null -> "Checked ($version)"
            }
        }
    }

    override suspend fun resetBinariesAndUpdate(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val baseDir = File(context.applicationContext.noBackupFilesDir, YoutubeDL.baseName)
            val ytdlpDir = File(baseDir, "yt-dlp")
            runCatching { ytdlpDir.deleteRecursively() }
            // Reset stored version metadata so YoutubeDLUpdater always pulls a fresh nightly binary
            context.applicationContext
                .getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()

            ensureInitialized()
            val status = YoutubeDL.getInstance().updateYoutubeDL(
                context.applicationContext,
                YoutubeDL.UpdateChannel.NIGHTLY
            )
            val version = YoutubeDL.getInstance().versionName(context.applicationContext)
                ?: YoutubeDL.getInstance().version(context.applicationContext)
                ?: "nightly"
            when (status) {
                YoutubeDL.UpdateStatus.DONE -> "Reset & updated to $version"
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Fresh nightly installed ($version)"
                null -> "Binaries reset ($version)"
            }
        }
    }

    override suspend fun expandPlaylistUrls(
        url: String,
        cookiesFile: File?
    ): Result<List<String>> = expandYouTubeUrlsInternal(
        url = url,
        cookiesFile = cookiesFile,
        playlistEnd = null,
        isBulkSource = false
    )

    override suspend fun expandYouTubeSourceUrls(
        url: String,
        itemCount: Int,
        cookiesFile: File?
    ): Result<List<String>> = expandYouTubeUrlsInternal(
        url = url,
        cookiesFile = cookiesFile,
        playlistEnd = itemCount.coerceIn(
            BulkImportHelpers.MIN_ITEM_COUNT,
            BulkImportHelpers.MAX_ITEM_COUNT
        ),
        isBulkSource = true
    )

    private suspend fun expandYouTubeUrlsInternal(
        url: String,
        cookiesFile: File?,
        playlistEnd: Int?,
        isBulkSource: Boolean
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val isMusic = UrlUtils.isMusicYouTubeUrl(url)
            val listId = UrlUtils.extractYouTubePlaylistId(url)
            if (UrlUtils.isRadioOrMixPlaylistId(listId)) {
                throw ExtractorException("Mix/Radio playlists (RD*) are not supported", url)
            }
            val targetUrl = if (isBulkSource) {
                BulkImportHelpers.normalizeYouTubeSourceUrl(url).getOrThrow()
            } else if (UrlUtils.isYouTubePlaylistUrl(url)) {
                UrlUtils.canonicalizeYouTubePlaylistUrl(url)
            } else {
                url.trim()
            }

            val tempCookieCopy = cookiesFile?.takeIf { it.exists() && it.length() > 10L }?.let { src ->
                runCatching {
                    val copy = File.createTempFile("rv_pl_", ".txt", context.cacheDir)
                    copy.writeText(src.readText())
                    copy
                }.getOrNull()
            }

            val videoIdPattern = Regex("""^[A-Za-z0-9_-]{11}$""")
            val innerTubeSkipKeys = setOf(
                "shelfRenderer",
                "horizontalCardListRenderer",
                "reelShelfRenderer",
                "richShelfRenderer",
                "secondaryResults",
                "watchNextSecondaryResultsRenderer",
                "compactVideoRenderer",
                "compactPlaylistRenderer",
                "gridVideoRenderer",
                "gridPlaylistRenderer",
                "videoCardRenderer",
                "relatedChipCloudRenderer",
                "endscreen",
                "playerOverlayAutoplayRenderer",
                "sidebar",
                "header",
                "microformat",
                "topbar",
                "guide",
                "frameworkUpdates",
                "trackingParams",
                "loggingContext",
                "engagementPanels",
                "continuationItemRenderer",
                "menu",
                "contextMenu",
                "thumbnail",
                "accessibility",
                "badges"
            )

            fun addValidVideoId(rawId: String?, out: LinkedHashSet<String>) {
                val id = rawId?.trim().orEmpty()
                if (videoIdPattern.matches(id)) {
                    out.add(id)
                }
            }

            fun collectInnerTubeVideoIds(
                node: Any?,
                targetPlaylistId: String?,
                includeWatchEndpoint: Boolean,
                out: LinkedHashSet<String>,
                depth: Int = 0
            ) {
                if (node == null || depth > 40) return
                when (node) {
                    is JSONObject -> {
                        node.optJSONObject("playlistVideoRenderer")?.let { renderer ->
                            addValidVideoId(renderer.optString("videoId"), out)
                        }
                        node.optJSONObject("playlistPanelVideoRenderer")?.let { renderer ->
                            addValidVideoId(renderer.optString("videoId"), out)
                        }
                        if (includeWatchEndpoint) {
                            node.optJSONObject("watchEndpoint")?.let { ep ->
                                val epPlaylistId = ep.optString("playlistId").trim()
                                val matchesTarget = targetPlaylistId.isNullOrBlank() ||
                                    epPlaylistId.isBlank() ||
                                    epPlaylistId.equals(targetPlaylistId, ignoreCase = true)
                                if (matchesTarget) {
                                    addValidVideoId(ep.optString("videoId"), out)
                                }
                            }
                        }
                        val keys = node.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            if (key in innerTubeSkipKeys) continue
                            collectInnerTubeVideoIds(
                                node = node.opt(key),
                                targetPlaylistId = targetPlaylistId,
                                includeWatchEndpoint = includeWatchEndpoint,
                                out = out,
                                depth = depth + 1
                            )
                        }
                    }
                    is JSONArray -> {
                        for (i in 0 until node.length()) {
                            collectInnerTubeVideoIds(
                                node = node.opt(i),
                                targetPlaylistId = targetPlaylistId,
                                includeWatchEndpoint = includeWatchEndpoint,
                                out = out,
                                depth = depth + 1
                            )
                        }
                    }
                }
            }

            fun extractPlaylistIdsFromJsonObject(root: JSONObject, targetPlaylistId: String?): List<String> {
                val ordered = LinkedHashSet<String>()
                // Strict pass: exact playlist item renderers in document order
                collectInnerTubeVideoIds(
                    node = root,
                    targetPlaylistId = targetPlaylistId,
                    includeWatchEndpoint = false,
                    out = ordered
                )
                if (ordered.isNotEmpty()) return ordered.toList()
                // Broad pass: also gather watchEndpoint.videoId (e.g. YT Music / newer InnerTube layouts)
                collectInnerTubeVideoIds(
                    node = root,
                    targetPlaylistId = targetPlaylistId,
                    includeWatchEndpoint = true,
                    out = ordered
                )
                return ordered.toList()
            }

            val isChannelUrl = BulkImportHelpers.isYouTubeChannelUrl(targetUrl)
            val isShortsChannel = BulkImportHelpers.isYouTubeShortsChannelUrl(targetUrl)

            fun runExpandAttempt(useCookies: Boolean): Pair<List<String>, String> {
                val request = YoutubeDLRequest(targetUrl).apply {
                    addOption("--flat-playlist")
                    if (playlistEnd != null) {
                        addOption("--playlist-end", playlistEnd.toString())
                    }
                    addOption("--dump-single-json")
                    addOption("--yes-playlist")
                    addOption("--ignore-errors")
                    addOption("--no-warnings")
                    addOption("--no-check-certificates")
                    addOption("--add-header", "Accept-Language:en-US,en;q=0.9")
                    addOption("--user-agent", browserUserAgent)
                    if (useCookies && tempCookieCopy != null) {
                        addOption("--cookies", tempCookieCopy.absolutePath)
                    }
                }
                val suffix = if (useCookies) "auth" else "anon"
                val response = YoutubeDL.getInstance().execute(request, "pl_${targetUrl.hashCode()}_$suffix")
                val out = response.out.trim()
                val err = response.err.trim()
                val exitCode = response.exitCode
                if (out.isBlank()) {
                    val reason = err.ifBlank { if (exitCode != 0) "exit code $exitCode" else "0 entries" }
                    return emptyList<String>() to reason
                }
                val jsonStart = out.indexOf('{')
                if (jsonStart < 0) return emptyList<String>() to (err.ifBlank { out })
                val root = runCatching { JSONObject(out.substring(jsonStart)) }.getOrNull()
                    ?: return emptyList<String>() to (err.ifBlank { out })
                val entries = root.optJSONArray("entries") ?: JSONArray()
                val urls = LinkedHashSet<String>()
                for (i in 0 until entries.length()) {
                    if (playlistEnd != null && urls.size >= playlistEnd) break
                    val entry = entries.optJSONObject(i) ?: continue
                    val rawUrl = entry.optString("url").trim()
                    val webpageUrl = entry.optString("webpage_url").trim()
                    val id = entry.optString("id").trim()
                    if (UrlUtils.isRadioOrMixPlaylistId(id)) continue
                    val resolved = when {
                        rawUrl.startsWith("http://", true) || rawUrl.startsWith("https://", true) -> rawUrl
                        webpageUrl.startsWith("http://", true) || webpageUrl.startsWith("https://", true) -> webpageUrl
                        id.isNotBlank() -> BulkImportHelpers.canonicalYouTubeVideoUrl(id, shorts = isShortsChannel, isMusic = isMusic)
                        rawUrl.isNotBlank() && !rawUrl.contains('/') -> BulkImportHelpers.canonicalYouTubeVideoUrl(rawUrl, shorts = isShortsChannel, isMusic = isMusic)
                        else -> ""
                    }
                    if (resolved.isNotBlank() &&
                        UrlUtils.isValidHttpUrl(resolved) &&
                        !UrlUtils.isRadioOrMixPlaylistId(UrlUtils.extractYouTubePlaylistId(resolved))
                    ) {
                        urls.add(resolved)
                    }
                }
                val finalErr = if (urls.isEmpty() && exitCode != 0 && err.isBlank()) {
                    "exit code $exitCode"
                } else {
                    err
                }
                return urls.toList() to finalErr
            }

            val desktopUa =
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

            fun tryInnerTubeBrowsePlaylist(
                playlistId: String,
                asShorts: Boolean = false
            ): Pair<List<String>, String?> {
                val browseId = if (playlistId.startsWith("VL", ignoreCase = true)) {
                    playlistId
                } else {
                    "VL$playlistId"
                }
                val payload = JSONObject()
                    .put(
                        "context",
                        JSONObject().put(
                            "client",
                            JSONObject()
                                .put("clientName", "WEB")
                                .put("clientVersion", "2.20250101.00.00")
                                .put("hl", "en")
                                .put("gl", "US")
                        )
                    )
                    .put("browseId", browseId)
                    .toString()

                return runCatching {
                    val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())
                    val req = Request.Builder()
                        .url("https://www.youtube.com/youtubei/v1/browse")
                        .post(body)
                        .header("User-Agent", desktopUa)
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .header("Accept", "application/json")
                        .header("Origin", "https://www.youtube.com")
                        .header("Referer", "https://www.youtube.com/playlist?list=$playlistId")
                        .header("Cookie", "CONSENT=YES+cb")
                        .build()

                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            return@use emptyList<String>() to "HTTP ${resp.code}"
                        }
                        val respText = resp.body?.string().orEmpty()
                        if (respText.isBlank()) {
                            return@use emptyList<String>() to "empty response"
                        }
                        val root = JSONObject(respText)
                        val ids = extractPlaylistIdsFromJsonObject(root, playlistId)
                        if (ids.isNotEmpty()) {
                            ids.map {
                                BulkImportHelpers.canonicalYouTubeVideoUrl(it, shorts = asShorts, isMusic = isMusic && !asShorts)
                            } to null
                        } else {
                            emptyList<String>() to "0 entries found"
                        }
                    }
                }.getOrElse { err ->
                    emptyList<String>() to (err.message ?: err.javaClass.simpleName)
                }
            }

            fun fetchOkHttpHtml(pageUrl: String): Pair<String?, String?> = runCatching {
                val req = Request.Builder()
                    .url(pageUrl)
                    .header("User-Agent", desktopUa)
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Cookie", "CONSENT=YES+cb")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@use null to "HTTP ${resp.code}"
                    }
                    resp.body?.string().orEmpty().takeIf { it.isNotBlank() } to null
                }
            }.getOrElse { err ->
                null to (err.message ?: err.javaClass.simpleName)
            }

            fun tryOkHttpPlaylistHtmlFallback(playlistId: String): Pair<List<String>, String?> {
                val htmlUrl = "https://www.youtube.com/playlist?list=$playlistId"
                val (html, err) = fetchOkHttpHtml(htmlUrl)
                if (html.isNullOrBlank()) return emptyList<String>() to (err ?: "empty response")
                val regexIds = UrlUtils.extractYouTubePlaylistVideoIdsFromHtml(html)
                if (regexIds.isNotEmpty()) {
                    return regexIds.map { "https://www.youtube.com/watch?v=$it" } to null
                }
                // Secondary HTML parse: walk ytInitialData JSON tree for watchEndpoint/renderers
                val jsonStr = UrlUtils.extractYtInitialDataJson(html)
                if (!jsonStr.isNullOrBlank()) {
                    val jsonIds = runCatching {
                        extractPlaylistIdsFromJsonObject(JSONObject(jsonStr), playlistId)
                    }.getOrDefault(emptyList())
                    if (jsonIds.isNotEmpty()) {
                        return jsonIds.map { "https://www.youtube.com/watch?v=$it" } to null
                    }
                }
                return emptyList<String>() to "0 entries found"
            }

            fun tryYouTubeChannelAtomFeed(
                channelId: String,
                limit: Int,
                asShorts: Boolean
            ): Pair<List<String>, String?> {
                val feedUrl = "https://www.youtube.com/feeds/videos.xml?channel_id=$channelId"
                return runCatching {
                    val req = Request.Builder()
                        .url(feedUrl)
                        .header("User-Agent", desktopUa)
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .header("Accept", "application/atom+xml,application/xml,text/xml;q=0.9,*/*;q=0.8")
                        .header("Cookie", "CONSENT=YES+cb")
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            return@use emptyList<String>() to "HTTP ${resp.code}"
                        }
                        val xml = resp.body?.string().orEmpty()
                        val ids = BulkImportHelpers.parseYouTubeFeedVideoIds(xml, limit)
                        if (ids.isNotEmpty()) {
                            ids.map {
                                BulkImportHelpers.canonicalYouTubeVideoUrl(it, shorts = asShorts, isMusic = isMusic && !asShorts)
                            } to null
                        } else {
                            emptyList<String>() to "0 entries found"
                        }
                    }
                }.getOrElse { err ->
                    emptyList<String>() to (err.message ?: err.javaClass.simpleName)
                }
            }

            val stageSummaries = mutableListOf<String>()
            val logLines = mutableListOf<String>()

            try {
                // 1. Always try ANONYMOUS yt-dlp FIRST
                val anonAttempt = runCatching {
                    ensureInitialized()
                    runExpandAttempt(useCookies = false)
                }
                val anonUrls = anonAttempt.getOrNull()?.first.orEmpty()
                if (anonUrls.isNotEmpty()) return@runCatching anonUrls
                val anonErr = anonAttempt.getOrNull()?.second?.takeIf { it.isNotBlank() }
                    ?: anonAttempt.exceptionOrNull()?.message.orEmpty()
                logLines.add("[yt-dlp anon] ${anonErr.ifBlank { "0 entries returned" }}")
                stageSummaries.add("yt-dlp anon: ${cleanPlaylistErrorReason(anonErr, fallback = "0 entries")}")

                // 2. Fall back to cookies ONLY on private/auth errors
                if (tempCookieCopy != null && isAuthRequiredError(anonErr)) {
                    val authAttempt = runCatching {
                        ensureInitialized()
                        runExpandAttempt(useCookies = true)
                    }
                    val authUrls = authAttempt.getOrNull()?.first.orEmpty()
                    if (authUrls.isNotEmpty()) return@runCatching authUrls
                    val authErr = authAttempt.getOrNull()?.second?.takeIf { it.isNotBlank() }
                        ?: authAttempt.exceptionOrNull()?.message.orEmpty()
                    logLines.add("[yt-dlp auth] ${authErr.ifBlank { "0 entries returned" }}")
                    stageSummaries.add("yt-dlp auth: ${cleanPlaylistErrorReason(authErr, fallback = "0 entries")}")
                }

                // 3. Direct native OkHttp InnerTube browse JSON API fallback (never bail on yt-dlp tab errors)
                if (listId != null && !UrlUtils.isRadioOrMixPlaylistId(listId)) {
                    val (innerTubeUrls, innerTubeErr) = tryInnerTubeBrowsePlaylist(listId)
                    if (innerTubeUrls.isNotEmpty()) {
                        return@runCatching if (playlistEnd != null) innerTubeUrls.take(playlistEnd) else innerTubeUrls
                    }
                    val detail = innerTubeErr ?: "0 entries found"
                    logLines.add("[InnerTube browse] $detail")
                    stageSummaries.add("InnerTube: $detail")

                    // 4. Native OkHttp HTML parser fallback (CONSENT=YES+cb + both renderers + ytInitialData JSON walk)
                    val (htmlUrls, htmlErr) = tryOkHttpPlaylistHtmlFallback(listId)
                    if (htmlUrls.isNotEmpty()) {
                        return@runCatching if (playlistEnd != null) htmlUrls.take(playlistEnd) else htmlUrls
                    }
                    val htmlDetail = htmlErr ?: "0 entries found"
                    logLines.add("[HTML fallback] $htmlDetail")
                    stageSummaries.add("HTML: $htmlDetail")
                }

                // 5. Multi-layer YouTube channel fallback (/@handle, /channel/UC..., /c/..., /user/...)
                if (isChannelUrl) {
                    val limit = playlistEnd ?: BulkImportHelpers.MAX_ITEM_COUNT
                    var fetchedHtml: String? = null
                    var channelId = BulkImportHelpers.extractYouTubeChannelIdFromUrl(targetUrl)

                    // Step A: Fetch channel HTML via OkHttp if UC... ID isn't already in URL
                    if (channelId == null) {
                        val (html, htmlErr) = fetchOkHttpHtml(targetUrl)
                        fetchedHtml = html
                        if (!html.isNullOrBlank()) {
                            channelId = BulkImportHelpers.extractYouTubeChannelIdFromHtml(html)
                        } else {
                            val detail = htmlErr ?: "empty response"
                            logLines.add("[Channel HTML] $detail")
                            stageSummaries.add("Channel HTML: $detail")
                        }
                    }

                    // Step B & C: Convert UC... to UUSH (for /shorts) or UULF -> UU (for /videos) playlist IDs and query InnerTube
                    if (channelId != null) {
                        val derivedIds = BulkImportHelpers.deriveYouTubeChannelPlaylistIds(
                            channelId = channelId,
                            shortsOnly = isShortsChannel
                        )
                        for (pid in derivedIds) {
                            if (UrlUtils.isRadioOrMixPlaylistId(pid)) continue
                            val (itUrls, itErr) = tryInnerTubeBrowsePlaylist(pid, asShorts = isShortsChannel)
                            if (itUrls.isNotEmpty()) {
                                return@runCatching itUrls.take(limit)
                            }
                            val detail = itErr ?: "0 entries found"
                            logLines.add("[Channel InnerTube $pid] $detail")
                            stageSummaries.add("InnerTube $pid: $detail")
                        }
                    }

                    // Step D1: Extract videoIds directly from already-fetched channel HTML (ytInitialData)
                    if (!fetchedHtml.isNullOrBlank()) {
                        val htmlVideoIds = BulkImportHelpers.extractYouTubeVideoIdsFromHtml(fetchedHtml, limit)
                        if (htmlVideoIds.isNotEmpty()) {
                            return@runCatching htmlVideoIds.map {
                                BulkImportHelpers.canonicalYouTubeVideoUrl(it, shorts = isShortsChannel, isMusic = isMusic && !isShortsChannel)
                            }
                        }
                        logLines.add("[Channel ytInitialData] 0 videoIds found")
                        stageSummaries.add("HTML: 0 entries")
                    }

                    // Step D2: Atom XML channel feed fallback (https://www.youtube.com/feeds/videos.xml?channel_id=UC...)
                    if (channelId != null) {
                        val (feedUrls, feedErr) = tryYouTubeChannelAtomFeed(
                            channelId = channelId,
                            limit = limit,
                            asShorts = isShortsChannel
                        )
                        if (feedUrls.isNotEmpty()) {
                            return@runCatching feedUrls.take(limit)
                        }
                        val detail = feedErr ?: "0 entries found"
                        logLines.add("[Channel Feed] $detail")
                        stageSummaries.add("Feed: $detail")
                    }

                    // Step D3: If /channel/UC... URL skipped Step A HTML fetch and InnerTube/Feed returned empty, fetch HTML now
                    if (fetchedHtml == null) {
                        val (html, htmlErr) = fetchOkHttpHtml(targetUrl)
                        if (!html.isNullOrBlank()) {
                            val htmlVideoIds = BulkImportHelpers.extractYouTubeVideoIdsFromHtml(html, limit)
                            if (htmlVideoIds.isNotEmpty()) {
                                return@runCatching htmlVideoIds.map {
                                    BulkImportHelpers.canonicalYouTubeVideoUrl(it, shorts = isShortsChannel, isMusic = isMusic && !isShortsChannel)
                                }
                            }
                            logLines.add("[Channel ytInitialData] 0 videoIds found")
                        } else {
                            logLines.add("[Channel HTML] ${htmlErr ?: "empty response"}")
                        }
                    }
                }

                val prefix = if (isChannelUrl) "Channel unavailable" else "Playlist unavailable"
                val summary = "$prefix — ${stageSummaries.joinToString(" | ")}".take(180)
                throw ExtractorException(summary, logLines.joinToString("\n").take(2000))
            } finally {
                runCatching { tempCookieCopy?.delete() }
            }
        }
    }

    private fun cleanPlaylistErrorReason(
        rawErr: String,
        fallback: String = "Playlist unavailable or private"
    ): String {
        val errorLine = rawErr.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("ERROR:", ignoreCase = true) }
            ?: rawErr.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }
            ?: return fallback
        // Strip "ERROR: [youtube:tab] PLxxxxxxxx:" and yt-dlp bug-report banners so UI stays clean
        val stripped = errorLine
            .replace(Regex("""^ERROR:\s*\[[^\]]+\]\s*[A-Za-z0-9_-]+:\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^ERROR:\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex(""";?\s*please report this issue.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\.?\s*See\s+https://github\.com/yt-dlp.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\.?\s*Make sure you are using the latest version.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        return stripped.ifBlank { fallback }.take(100)
    }

    override fun currentVersion(): String? {
        if (!initialized) return null
        return runCatching {
            YoutubeDL.getInstance().versionName(context.applicationContext)
                ?: YoutubeDL.getInstance().version(context.applicationContext)
        }.getOrNull()
    }

    private fun readDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }
}
