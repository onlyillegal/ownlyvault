package com.onlyillegal.reelvault.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.onlyillegal.reelvault.MainActivity
import com.onlyillegal.reelvault.ReelVaultApp
import com.onlyillegal.reelvault.data.db.DownloadStatus
import com.onlyillegal.reelvault.data.db.MediaType
import com.onlyillegal.reelvault.data.db.ReelEntity
import com.onlyillegal.reelvault.data.db.VaultCategory
import com.onlyillegal.reelvault.data.extractor.ExtractorException
import com.onlyillegal.reelvault.data.extractor.RedditFallbackHelpers
import com.onlyillegal.reelvault.data.extractor.UrlUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        val url = inputData.getString(KEY_URL) ?: return Result.failure()
        val categoryName = inputData.getString(KEY_CATEGORY) ?: VaultCategory.SFW.name
        val category = runCatching { VaultCategory.valueOf(categoryName) }.getOrDefault(VaultCategory.SFW)
        val exportToGalleryOnly = inputData.getBoolean(KEY_EXPORT_TO_GALLERY_ONLY, false)
        val isPrivate = !exportToGalleryOnly && category == VaultCategory.NSFW
        val isAudioJob = !exportToGalleryOnly && category == VaultCategory.MUSIC
        val referer = inputData.getString(KEY_REFERER)?.takeIf { it.isNotBlank() }
        val userAgent = inputData.getString(KEY_USER_AGENT)?.takeIf { it.isNotBlank() }
        val cookieHeaderOverride = inputData.getString(KEY_COOKIE_HEADER)?.takeIf { it.isNotBlank() }
        val directMediaUrl = inputData.getString(KEY_DIRECT_MEDIA_URL)?.takeIf { it.isNotBlank() }
        val mediaTitle = inputData.getString(KEY_MEDIA_TITLE)?.trim()?.take(120)?.takeIf { it.isNotBlank() }
        val directMediaIsGif = inputData.getBoolean(KEY_IS_GIF, false)

        val app = applicationContext as ReelVaultApp
        val taskDao = app.database.downloadTaskDao()
        val reelDao = app.database.reelDao()
        val storage = app.storageManager
        val extractor = app.extractor
        val settings = app.preferences.settingsFlow.first()

        ensureChannel()
        val progressNotifId = taskId.hashCode()
        val resultNotifId = progressNotifId xor 0x55AA
        val defaultActiveTitle = when {
            exportToGalleryOnly -> "Saving to Gallery..."
            isPrivate -> "Downloading private item..."
            isAudioJob -> "Downloading track..."
            else -> "Downloading item..."
        }
        val resolvedTitleRef = AtomicReference(if (!isPrivate && mediaTitle != null) mediaTitle else "")
        val isTerminal = AtomicBoolean(false)
        val lastActivityAt = AtomicLong(System.currentTimeMillis())
        val inPostProcess = AtomicBoolean(false)
        val timedOutReason = AtomicReference<String?>(null)

        fun currentNotifTitle(): String {
            val resolved = resolvedTitleRef.get()
            return if (!isPrivate && resolved.isNotBlank()) resolved else defaultActiveTitle
        }

        try {
            runCatching {
                setForeground(
                    createForegroundInfo(
                        notifId = progressNotifId,
                        title = currentNotifTitle(),
                        contentText = "Preparing...",
                        progress = 0,
                        indeterminate = true,
                        category = category
                    )
                )
            }

            taskDao.updateProgressIfActive(
                id = taskId,
                status = DownloadStatus.EXTRACTING,
                progress = 0f,
                etaSeconds = 0L,
                title = when {
                    exportToGalleryOnly -> "Saving to Gallery..."
                    isPrivate -> "Private item"
                    else -> resolvedTitleRef.get()
                },
                errorMessage = null,
                errorLog = null
            )

            var lastDbUpdate = 0L
            var lastNotifUpdate = 0L

            val tempCookieFile = if (settings.cookiesEnabled && app.secureCookieStore.hasCookies()) {
                app.secureCookieStore.writeTempCookieCopy(storage.tempDir, taskId)
            } else {
                null
            }

            val result = try {
                coroutineScope {
                    val downloadJobRef = AtomicReference<Job?>(null)
                    val outcomeRef = AtomicReference<kotlin.Result<com.onlyillegal.reelvault.data.extractor.ExtractedMedia>?>(null)
                    val watchdogJob = launch {
                        while (!isTerminal.get() && !isStopped) {
                            delay(WATCHDOG_INTERVAL_MS)
                            if (isTerminal.get() || isStopped) break
                            val idleMs = System.currentTimeMillis() - lastActivityAt.get()
                            val postProcessing = inPostProcess.get()
                            val timeoutMs = if (postProcessing) POST_PROCESS_TIMEOUT_MS else IDLE_TIMEOUT_MS
                            if (idleMs > timeoutMs) {
                                val reason = if (postProcessing) {
                                    "Processing timed out — tap to retry"
                                } else {
                                    "Download stalled — timed out"
                                }
                                timedOutReason.compareAndSet(null, reason)
                                extractor.cancel(taskId)
                                downloadJobRef.get()?.cancel(CancellationException(reason))
                                break
                            }
                        }
                    }

                    val deferredResult = try {
                        val job = launch {
                            val res = extractor.download(
                                url = url,
                                taskId = taskId,
                                tempDir = storage.tempDir,
                                cookiesFile = tempCookieFile,
                                referer = referer,
                                userAgent = userAgent,
                                cookieHeaderOverride = cookieHeaderOverride,
                                audioOnly = isAudioJob,
                                onProgress = progressCb@{ progress, eta, statusLine ->
                                    if (isTerminal.get() || isStopped) return@progressCb
                                    val now = System.currentTimeMillis()
                                    lastActivityAt.set(now)

                                    val isMuxing = statusLine.contains("Merger", ignoreCase = true) ||
                                        statusLine.contains("Merging", ignoreCase = true) ||
                                        statusLine.contains("ffmpeg", ignoreCase = true) ||
                                        statusLine.contains("Muxing", ignoreCase = true) ||
                                        statusLine.contains("ExtractAudio", ignoreCase = true) ||
                                        statusLine.contains("Fixup", ignoreCase = true) ||
                                        statusLine.contains("VideoConvertor", ignoreCase = true)
                                    val isPostStage = isMuxing || progress >= 0.995f
                                    inPostProcess.set(isPostStage)
                                    val isExtracting = progress <= 0f && !isMuxing
                                    val pct = (progress * 100).toInt().coerceIn(0, 100)
                                    val stageLabel = if (isPostStage) {
                                        when {
                                            isPrivate -> "Processing…"
                                            isAudioJob -> "Processing audio…"
                                            else -> "Processing video…"
                                        }
                                    } else {
                                        null
                                    }

                                    if (now - lastDbUpdate > 280L || progress >= 0.99f || isMuxing) {
                                        lastDbUpdate = now
                                        app.backgroundScopeLaunch {
                                            if (isTerminal.get()) return@backgroundScopeLaunch
                                            taskDao.updateProgressIfActive(
                                                id = taskId,
                                                status = if (progress > 0f || isMuxing) DownloadStatus.DOWNLOADING else DownloadStatus.EXTRACTING,
                                                progress = progress,
                                                etaSeconds = if (isPostStage) 0L else eta,
                                                title = if (isPrivate) "Private item" else resolvedTitleRef.get(),
                                                errorMessage = stageLabel,
                                                errorLog = null
                                            )
                                        }
                                    }

                                    if (now - lastNotifUpdate > 550L || isMuxing || pct == 100) {
                                        lastNotifUpdate = now
                                        val text = when {
                                            stageLabel != null -> stageLabel
                                            isExtracting -> "Preparing..."
                                            eta > 0L -> "$pct% • ${eta}s left"
                                            else -> "$pct%"
                                        }
                                        postNotificationSafe(
                                            notifId = progressNotifId,
                                            notification = buildProgressNotification(
                                                notifId = progressNotifId,
                                                title = currentNotifTitle(),
                                                contentText = text,
                                                progress = pct,
                                                indeterminate = isPostStage || isExtracting,
                                                category = category
                                            )
                                        )
                                    }
                                },
                                onTitleResolved = titleCb@{ resolvedTitle ->
                                    if (isPrivate || isTerminal.get() || isStopped) return@titleCb
                                    val clean = resolvedTitle.trim().take(120)
                                    if (clean.isNotBlank() && resolvedTitleRef.compareAndSet("", clean)) {
                                        lastActivityAt.set(System.currentTimeMillis())
                                        app.backgroundScopeLaunch {
                                            if (!isTerminal.get()) {
                                                taskDao.updateTitleIfActive(taskId, clean)
                                            }
                                        }
                                    }
                                },
                                directMediaUrl = directMediaUrl,
                                directMediaIsGif = directMediaIsGif
                            )
                            outcomeRef.set(res)
                        }
                        downloadJobRef.set(job)
                        job.join()
                        val timeoutErr = timedOutReason.get()
                        val outcome = outcomeRef.get()
                        when {
                            timeoutErr != null -> kotlin.Result.failure(
                                ExtractorException(timeoutErr, "Watchdog cancelled task $taskId: $timeoutErr")
                            )
                            outcome != null -> outcome
                            isStopped -> throw CancellationException("WorkManager stopped download $taskId")
                            else -> kotlin.Result.failure(IllegalStateException("Download ended without result"))
                        }
                    } finally {
                        watchdogJob.cancel()
                    }
                    deferredResult
                }
            } finally {
                runCatching { tempCookieFile?.delete() }
            }

            if (isStopped && timedOutReason.get() == null) {
                extractor.cancel(taskId)
                runCatching { File(storage.tempDir, taskId).deleteRecursively() }
                return Result.failure()
            }

            return result.fold(
                onSuccess = { rawExtracted ->
                    val extracted = if (!mediaTitle.isNullOrBlank() && (
                            directMediaUrl != null ||
                                rawExtracted.title.isBlank() ||
                                rawExtracted.title.equals("${rawExtracted.platform} clip", true) ||
                                rawExtracted.title.equals("${rawExtracted.platform} photo", true)
                            )
                    ) {
                        rawExtracted.copy(title = mediaTitle)
                    } else {
                        rawExtracted
                    }
                    if (!isPrivate && extracted.title.isNotBlank()) {
                        resolvedTitleRef.set(extracted.title.take(120))
                    }
                    // Signal real saving stage instead of raw 100%
                    taskDao.updateProgressIfActive(
                        id = taskId,
                        status = DownloadStatus.DOWNLOADING,
                        progress = 1f,
                        etaSeconds = 0L,
                        title = if (isPrivate) "Private item" else extracted.title.take(120),
                        errorMessage = "Saving…",
                        errorLog = null
                    )

                    if (exportToGalleryOnly) {
                        val exportResult = try {
                            storage.exportExtractedFilesToGallery(
                                files = extracted.mediaFiles,
                                mediaType = extracted.mediaType,
                                title = extracted.title,
                                id = taskId
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (err: Throwable) {
                            kotlin.Result.failure(err)
                        }
                        // Always delete temporary app-private files after gallery export
                        runCatching { File(storage.tempDir, taskId).deleteRecursively() }
                        extracted.mediaFiles.forEach { f -> runCatching { f.delete() } }
                        extracted.thumbFile?.let { f -> runCatching { f.delete() } }

                        val exported = exportResult.getOrElse { err ->
                            isTerminal.set(true)
                            val shortErr = err.message?.take(160) ?: "Gallery export failed"
                            taskDao.markFailed(
                                id = taskId,
                                title = "${extracted.platform} → Gallery",
                                errorMessage = shortErr,
                                errorLog = err.stackTraceToString().take(4000)
                            )
                            cancelNotificationSafe(progressNotifId)
                            postNotificationSafe(
                                notifId = resultNotifId,
                                notification = buildFinalNotification(
                                    notifId = resultNotifId,
                                    title = "Gallery save failed",
                                    contentText = shortErr,
                                    isError = true,
                                    category = category
                                )
                            )
                            return@fold Result.failure()
                        }

                        isTerminal.set(true)
                        taskDao.markCompleted(
                            id = taskId,
                            title = "${extracted.title.ifBlank { extracted.platform }} → Gallery"
                        )

                        val firstExport = exported.firstOrNull()
                        val galleryDoneText = when {
                            exported.size > 1 -> "Saved ${exported.size} items to Gallery"
                            extracted.mediaType == MediaType.AUDIO -> extracted.title.take(64).ifBlank { "Saved to Music/ReelVault" }
                            extracted.mediaType == MediaType.PHOTO -> extracted.title.take(64).ifBlank { "Saved to Pictures/ReelVault" }
                            else -> extracted.title.take(64).ifBlank { "Saved to Movies/ReelVault" }
                        }
                        val openIntent = buildOpenGalleryPendingIntent(
                            notifId = resultNotifId,
                            savedUri = firstExport?.first,
                            mimeType = firstExport?.second
                        )
                        cancelNotificationSafe(progressNotifId)
                        postNotificationSafe(
                            notifId = resultNotifId,
                            notification = buildFinalNotification(
                                notifId = resultNotifId,
                                title = "Saved to Gallery",
                                contentText = galleryDoneText,
                                isError = false,
                                category = category,
                                contentIntentOverride = openIntent
                            )
                        )
                        return@fold Result.success()
                    }

                    val savedPaths = mutableListOf<String>()
                    var totalBytes = 0L

                    try {
                        if (extracted.mediaFiles.isEmpty()) {
                            throw IllegalStateException("No downloaded media files found")
                        }

                        if (extracted.mediaType == MediaType.AUDIO || category == VaultCategory.MUSIC) {
                            val srcAudio = extracted.mediaFiles.first()
                            val ext = srcAudio.extension.lowercase().ifBlank { "m4a" }
                            val targetAudio = storage.audioFileFor(category, taskId, ext)
                            moveFile(srcAudio, targetAudio)
                            savedPaths.add(targetAudio.absolutePath)
                            totalBytes = targetAudio.length()

                            val targetThumb = storage.thumbFileFor(category, taskId)
                            if (extracted.thumbFile != null && extracted.thumbFile.exists()) {
                                runCatching { moveFile(extracted.thumbFile, targetThumb) }
                            }

                            val finalDuration = if (extracted.durationMs > 0L) {
                                extracted.durationMs
                            } else {
                                runCatching { storage.readDurationMs(targetAudio) }.getOrDefault(0L)
                            }

                            reelDao.insert(
                                ReelEntity(
                                    id = taskId,
                                    category = category,
                                    sourceUrl = url,
                                    platform = extracted.platform,
                                    title = extracted.title,
                                    localVideoPath = targetAudio.absolutePath,
                                    thumbPath = targetThumb.takeIf { it.exists() }?.absolutePath.orEmpty(),
                                    durationMs = finalDuration,
                                    fileSizeBytes = totalBytes,
                                    createdAt = System.currentTimeMillis(),
                                    mediaType = MediaType.AUDIO,
                                    carouselPaths = ""
                                )
                            )
                        } else if (extracted.mediaType == MediaType.VIDEO) {
                            val srcVideo = extracted.mediaFiles.first()
                            val ext = srcVideo.extension.lowercase().ifBlank { "mp4" }
                            val targetVideo = storage.videoFileFor(category, taskId, ext)
                            moveFile(srcVideo, targetVideo)
                            savedPaths.add(targetVideo.absolutePath)
                            totalBytes = targetVideo.length()

                            val targetThumb = storage.thumbFileFor(category, taskId)
                            if (extracted.thumbFile != null && extracted.thumbFile.exists()) {
                                runCatching { moveFile(extracted.thumbFile, targetThumb) }
                            } else {
                                runCatching { storage.generateThumbnailIfNeeded(targetVideo, targetThumb) }
                            }

                            val finalDuration = if (extracted.durationMs > 0L) {
                                extracted.durationMs
                            } else {
                                runCatching { storage.readDurationMs(targetVideo) }.getOrDefault(0L)
                            }
                            val (videoWidth, videoHeight) = runCatching {
                                storage.readVideoDimensions(targetVideo)
                            }.getOrDefault(0 to 0)

                            reelDao.insert(
                                ReelEntity(
                                    id = taskId,
                                    category = category,
                                    sourceUrl = url,
                                    platform = extracted.platform,
                                    title = extracted.title,
                                    localVideoPath = targetVideo.absolutePath,
                                    thumbPath = targetThumb.takeIf { it.exists() }?.absolutePath.orEmpty(),
                                    durationMs = finalDuration,
                                    fileSizeBytes = totalBytes,
                                    createdAt = System.currentTimeMillis(),
                                    mediaType = MediaType.VIDEO,
                                    carouselPaths = "",
                                    width = videoWidth,
                                    height = videoHeight
                                )
                            )
                        } else {
                            val videoExts = setOf("mp4", "mkv", "webm", "mov", "m4v")
                            extracted.mediaFiles.forEachIndexed { idx, srcSlide ->
                                val ext = srcSlide.extension.lowercase().ifBlank { "jpg" }
                                val targetSlide = storage.photoFileFor(category, taskId, idx, ext)
                                moveFile(srcSlide, targetSlide)
                                savedPaths.add(targetSlide.absolutePath)
                                totalBytes += targetSlide.length()
                            }
                            val primarySlide = savedPaths.first()
                            val primaryFile = File(primarySlide)
                            val thumbPath = if (primaryFile.extension.lowercase() in videoExts) {
                                val generated = storage.thumbFileFor(category, taskId)
                                runCatching { storage.generateThumbnailIfNeeded(primaryFile, generated) }
                                generated.takeIf { it.exists() }?.absolutePath ?: primarySlide
                            } else {
                                primarySlide
                            }
                            reelDao.insert(
                                ReelEntity(
                                    id = taskId,
                                    category = category,
                                    sourceUrl = url,
                                    platform = extracted.platform,
                                    title = extracted.title,
                                    localVideoPath = primarySlide,
                                    thumbPath = thumbPath,
                                    durationMs = 0L,
                                    fileSizeBytes = totalBytes,
                                    createdAt = System.currentTimeMillis(),
                                    mediaType = MediaType.PHOTO,
                                    carouselPaths = if (savedPaths.size > 1) savedPaths.joinToString("|") else ""
                                )
                            )
                        }

                        runCatching { File(storage.tempDir, taskId).deleteRecursively() }

                        isTerminal.set(true)
                        taskDao.markCompleted(
                            id = taskId,
                            title = if (isPrivate) "Private item" else extracted.title
                        )
                    } catch (ce: CancellationException) {
                        runCatching { File(storage.tempDir, taskId).deleteRecursively() }
                        throw ce
                    } catch (saveError: Throwable) {
                        runCatching { File(storage.tempDir, taskId).deleteRecursively() }
                        isTerminal.set(true)
                        val shortErr = saveError.message?.take(160) ?: "Failed to save downloaded media"
                        taskDao.markFailed(
                            id = taskId,
                            title = if (isPrivate) "Private item" else extracted.title.take(120),
                            errorMessage = shortErr,
                            errorLog = saveError.stackTraceToString().take(4000)
                        )
                        cancelNotificationSafe(progressNotifId)
                        postNotificationSafe(
                            notifId = resultNotifId,
                            notification = buildFinalNotification(
                                notifId = resultNotifId,
                                title = if (isPrivate) "Private save failed" else "Save failed",
                                contentText = if (isPrivate) "Tap app to retry or inspect log" else shortErr,
                                isError = true,
                                category = category
                            )
                        )
                        return@fold Result.failure()
                    }

                    val doneTitle = when {
                        isPrivate -> "Private item saved"
                        category == VaultCategory.MUSIC -> "Track saved"
                        else -> "Download complete"
                    }
                    val doneText = when {
                        isPrivate -> "Saved to locked vault"
                        category == VaultCategory.MUSIC -> extracted.title.take(64).ifBlank { "Saved to Music" }
                        extracted.mediaFiles.size > 1 -> "Saved ${extracted.mediaFiles.size} photos to vault"
                        else -> extracted.title.take(64).ifBlank { "Saved to vault" }
                    }
                    cancelNotificationSafe(progressNotifId)
                    postNotificationSafe(
                        notifId = resultNotifId,
                        notification = buildFinalNotification(
                            notifId = resultNotifId,
                            title = doneTitle,
                            contentText = doneText,
                            isError = false,
                            category = category
                        )
                    )
                    Result.success()
                },
                onFailure = { error ->
                    runCatching { File(storage.tempDir, taskId).deleteRecursively() }
                    val isRateLimited = (error as? ExtractorException)?.isRateLimited == true ||
                        (UrlUtils.isRedditUrl(url) && RedditFallbackHelpers.isHttp429Error(error.message))
                    if (isRateLimited && runAttemptCount < MAX_RATE_LIMIT_RETRIES && !isStopped) {
                        val defaultBackoffMs = if (runAttemptCount == 0) {
                            RATE_LIMIT_BACKOFF_1_MS
                        } else {
                            RATE_LIMIT_BACKOFF_2_MS
                        }
                        val backoffMs = (
                            (error as? ExtractorException)?.retryAfterMs ?: defaultBackoffMs
                            ).coerceIn(1_000L, RedditFallbackHelpers.MAX_RETRY_AFTER_MS)
                        val waitSec = ((backoffMs + 999L) / 1_000L).coerceAtLeast(1L)
                        taskDao.updateProgressIfActive(
                            id = taskId,
                            status = DownloadStatus.QUEUED,
                            progress = 0f,
                            etaSeconds = waitSec,
                            title = if (isPrivate) "Private item" else resolvedTitleRef.get(),
                            errorMessage = "Rate-limited (429) · retrying in ${waitSec}s…",
                            errorLog = null
                        )
                        cancelNotificationSafe(progressNotifId)
                        delay(backoffMs)
                        return@fold if (isStopped) Result.failure() else Result.retry()
                    }

                    isTerminal.set(true)
                    val fullLog = if (error is ExtractorException) {
                        error.fullLog
                    } else {
                        error.stackTraceToString().take(4000)
                    }
                    val shortErr = if (isRateLimited) {
                        "Reddit rate-limited (HTTP 429) — tap to retry"
                    } else {
                        error.message?.take(160) ?: "Download failed"
                    }
                    taskDao.markFailed(
                        id = taskId,
                        title = if (isPrivate) "Private item" else resolvedTitleRef.get(),
                        errorMessage = shortErr,
                        errorLog = fullLog
                    )

                    val failTitle = if (isPrivate) "Private download failed" else "Download failed"
                    val failText = if (isPrivate) "Tap app to retry or inspect log" else shortErr
                    cancelNotificationSafe(progressNotifId)
                    postNotificationSafe(
                        notifId = resultNotifId,
                        notification = buildFinalNotification(
                            notifId = resultNotifId,
                            title = failTitle,
                            contentText = failText,
                            isError = true,
                            category = category
                        )
                    )
                    Result.failure()
                }
            )
        } catch (ce: CancellationException) {
            extractor.cancel(taskId)
            runCatching { File(storage.tempDir, taskId).deleteRecursively() }
            throw ce
        } catch (err: Throwable) {
            isTerminal.set(true)
            extractor.cancel(taskId)
            runCatching { File(storage.tempDir, taskId).deleteRecursively() }
            val shortErr = err.message?.take(160) ?: "Download failed"
            runCatching {
                taskDao.markFailed(
                    id = taskId,
                    title = if (isPrivate) "Private item" else resolvedTitleRef.get(),
                    errorMessage = shortErr,
                    errorLog = err.stackTraceToString().take(4000)
                )
            }
            cancelNotificationSafe(progressNotifId)
            postNotificationSafe(
                notifId = resultNotifId,
                notification = buildFinalNotification(
                    notifId = resultNotifId,
                    title = if (isPrivate) "Private download failed" else "Download failed",
                    contentText = if (isPrivate) "Tap app to retry or inspect log" else shortErr,
                    isError = true,
                    category = category
                )
            )
            return Result.failure()
        } finally {
            isTerminal.set(true)
            cancelNotificationSafe(progressNotifId)
        }
    }

    private fun moveFile(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        if (dst.exists()) dst.delete()
        if (!src.renameTo(dst)) {
            src.copyTo(dst, overwrite = true)
            src.delete()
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
            val nm = applicationContext.getSystemService(NotificationManager::class.java)
            nm.notify(notifId, notification)
        }
    }

    private fun cancelNotificationSafe(notifId: Int) {
        runCatching {
            val nm = applicationContext.getSystemService(NotificationManager::class.java)
            nm.cancel(notifId)
        }
    }

    private fun buildOpenTabPendingIntent(notifId: Int, category: VaultCategory): PendingIntent {
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, category.name)
        }
        return PendingIntent.getActivity(
            applicationContext,
            (category.name + "_" + notifId).hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildOpenGalleryPendingIntent(
        notifId: Int,
        savedUri: Uri?,
        mimeType: String?
    ): PendingIntent {
        val viewIntent = if (savedUri != null) {
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(savedUri, mimeType ?: "*/*")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        val safeIntent = if (viewIntent.resolveActivity(applicationContext.packageManager) != null) {
            viewIntent
        } else {
            Intent(Intent.ACTION_VIEW).apply {
                data = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return PendingIntent.getActivity(
            applicationContext,
            ("gallery_$notifId").hashCode(),
            safeIntent,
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
        val notification = buildProgressNotification(notifId, title, contentText, progress, indeterminate, category)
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
    ) = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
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

    private fun buildFinalNotification(
        notifId: Int,
        title: String,
        contentText: String,
        isError: Boolean,
        category: VaultCategory,
        contentIntentOverride: PendingIntent? = null
    ) = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
        .setSmallIcon(
            if (isError) android.R.drawable.stat_notify_error
            else android.R.drawable.stat_sys_download_done
        )
        .setContentTitle(title)
        .setContentText(contentText)
        .setContentIntent(contentIntentOverride ?: buildOpenTabPendingIntent(notifId, category))
        .setAutoCancel(true)
        .setOngoing(false)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .build()

    private fun ensureChannel() {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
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
        const val KEY_TASK_ID = "task_id"
        const val KEY_URL = "url"
        const val KEY_CATEGORY = "category"
        const val KEY_EXPORT_TO_GALLERY_ONLY = "export_to_gallery_only"
        const val KEY_REFERER = "referer"
        const val KEY_USER_AGENT = "user_agent"
        const val KEY_COOKIE_HEADER = "cookie_header"
        const val KEY_DIRECT_MEDIA_URL = "direct_media_url"
        const val KEY_MEDIA_TITLE = "media_title"
        const val KEY_IS_GIF = "is_gif"
        const val EXTRA_OPEN_TAB = "extra_open_tab"
        const val CHANNEL_ID = "reel_vault_downloads"
        private const val WATCHDOG_INTERVAL_MS = 5_000L
        private const val IDLE_TIMEOUT_MS = 180_000L
        private const val POST_PROCESS_TIMEOUT_MS = 120_000L
        private const val MAX_RATE_LIMIT_RETRIES = 2
        private const val RATE_LIMIT_BACKOFF_1_MS = 5_000L
        private const val RATE_LIMIT_BACKOFF_2_MS = 12_000L
    }
}
