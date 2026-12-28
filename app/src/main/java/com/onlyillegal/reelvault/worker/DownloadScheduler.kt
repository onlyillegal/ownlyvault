package com.onlyillegal.reelvault.worker

import android.content.Context
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.onlyillegal.reelvault.data.db.DownloadStatus
import com.onlyillegal.reelvault.data.db.DownloadTaskDao
import com.onlyillegal.reelvault.data.db.DownloadTaskEntity
import com.onlyillegal.reelvault.data.db.ReelDao
import com.onlyillegal.reelvault.data.db.VaultCategory
import com.onlyillegal.reelvault.data.extractor.BulkImportHelpers
import com.onlyillegal.reelvault.data.extractor.SecureCookieStore
import com.onlyillegal.reelvault.data.extractor.UrlUtils
import com.onlyillegal.reelvault.data.extractor.VideoExtractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class DownloadScheduler(
    private val context: Context,
    private val taskDao: DownloadTaskDao,
    private val reelDao: ReelDao,
    private val extractor: VideoExtractor,
    private val appScope: CoroutineScope,
    private val secureCookieStore: SecureCookieStore? = null,
    private val tempDir: File? = null,
    private val cookiesEnabledProvider: (suspend () -> Boolean)? = null
) {
    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    fun enqueue(
        rawUrl: String,
        category: VaultCategory,
        referer: String? = null,
        userAgent: String? = null,
        cookieHeader: String? = null,
        exportToGalleryOnly: Boolean = false,
        onMessage: ((String) -> Unit)? = null,
        onResult: ((queued: Boolean) -> Unit)? = null
    ) {
        val url = (UrlUtils.extractFirstUrl(rawUrl) ?: rawUrl).trim()
        if (!UrlUtils.isValidHttpUrl(url)) return

        // Handle YouTube & YouTube Music playlists (ignoring infinite RD Mix/Radio lists)
        if (UrlUtils.isYouTubePlaylistUrl(url)) {
            val effectiveCategory = if (!exportToGalleryOnly && UrlUtils.isMusicYouTubeUrl(url) && category == VaultCategory.SFW) {
                VaultCategory.MUSIC
            } else {
                category
            }
            appScope.launch(Dispatchers.IO) {
                withContext(Dispatchers.Main) {
                    val loadingMsg = "Loading playlist items..."
                    if (onMessage != null) onMessage(loadingMsg)
                    else Toast.makeText(context, loadingMsg, Toast.LENGTH_SHORT).show()
                }
                val cookiesAllowed = runCatching { cookiesEnabledProvider?.invoke() ?: false }.getOrDefault(false)
                val tempCookieFile = if (cookiesAllowed && secureCookieStore?.hasCookies() == true && tempDir != null) {
                    secureCookieStore.writeTempCookieCopy(tempDir, "pl_${UUID.randomUUID()}")
                } else {
                    null
                }
                val expanded = try {
                    extractor.expandPlaylistUrls(url, tempCookieFile)
                } finally {
                    runCatching { tempCookieFile?.delete() }
                }
                expanded.fold(
                    onSuccess = { urls ->
                        var queuedCount = 0
                        var skippedCount = 0
                        for (itemUrl in urls) {
                            if (!exportToGalleryOnly) {
                                val duplicate = reelDao.findBySourceUrl(itemUrl.trim())
                                if (duplicate != null) {
                                    skippedCount++
                                    continue
                                }
                            }
                            val taskId = UUID.randomUUID().toString()
                            val platform = UrlUtils.inferPlatform(itemUrl)
                            val displayTitle = when {
                                exportToGalleryOnly -> "$platform → Gallery"
                                effectiveCategory == VaultCategory.NSFW -> "Private clip"
                                effectiveCategory == VaultCategory.MUSIC -> "$platform track"
                                else -> "$platform clip"
                            }
                            taskDao.upsert(
                                DownloadTaskEntity(
                                    id = taskId,
                                    url = itemUrl,
                                    category = effectiveCategory,
                                    status = DownloadStatus.QUEUED,
                                    progress = 0f,
                                    title = displayTitle,
                                    platform = platform
                                )
                            )
                            dispatchWork(
                                taskId = taskId,
                                url = itemUrl,
                                category = effectiveCategory,
                                referer = referer,
                                userAgent = userAgent,
                                cookieHeader = cookieHeader,
                                exportToGalleryOnly = exportToGalleryOnly
                            )
                            queuedCount++
                        }
                        val msg = when {
                            urls.isEmpty() -> "Playlist is empty or unavailable"
                            queuedCount == 0 -> "All $skippedCount playlist items already saved"
                            exportToGalleryOnly -> "Queued $queuedCount playlist items to Gallery"
                            skippedCount > 0 -> "Queued $queuedCount playlist items ($skippedCount skipped)"
                            queuedCount == 1 -> "Queued 1 playlist item"
                            else -> "Queued $queuedCount playlist items"
                        }
                        withContext(Dispatchers.Main) {
                            if (onMessage != null) onMessage(msg)
                            else Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            onResult?.invoke(queuedCount > 0)
                        }
                    },
                    onFailure = { err ->
                        val msg = err.message
                            ?.replace(Regex("""^ERROR:\s*\[[^\]]+\]\s*[A-Za-z0-9_-]+:\s*""", RegexOption.IGNORE_CASE), "")
                            ?.trim()
                            ?.take(160)
                            ?.ifBlank { null }
                            ?: "Failed to load playlist"
                        withContext(Dispatchers.Main) {
                            if (onMessage != null) onMessage(msg)
                            else Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            onResult?.invoke(false)
                        }
                    }
                )
            }
            return
        }

        val taskId = UUID.randomUUID().toString()
        val platform = UrlUtils.inferPlatform(url)
        val displayTitle = when {
            exportToGalleryOnly -> "$platform → Gallery"
            category == VaultCategory.NSFW -> "Private clip"
            category == VaultCategory.MUSIC -> "$platform track"
            else -> "$platform clip"
        }

        appScope.launch(Dispatchers.IO) {
            if (!exportToGalleryOnly) {
                val duplicate = reelDao.findBySourceUrl(url.trim())
                if (duplicate != null) {
                    withContext(Dispatchers.Main) {
                        onMessage?.invoke("Already saved in vault")
                        onResult?.invoke(false)
                    }
                    return@launch
                }
            }
            val entity = DownloadTaskEntity(
                id = taskId,
                url = url,
                category = category,
                status = DownloadStatus.QUEUED,
                progress = 0f,
                title = displayTitle,
                platform = platform
            )
            taskDao.upsert(entity)
            dispatchWork(
                taskId = taskId,
                url = url,
                category = category,
                referer = referer,
                userAgent = userAgent,
                cookieHeader = cookieHeader,
                exportToGalleryOnly = exportToGalleryOnly
            )
            withContext(Dispatchers.Main) {
                val msg = when {
                    exportToGalleryOnly -> "Queued to Gallery"
                    category == VaultCategory.NSFW -> "Queued privately"
                    category == VaultCategory.MUSIC -> "Queued to Music"
                    else -> "Queued to vault"
                }
                onMessage?.invoke(msg)
                onResult?.invoke(true)
            }
        }
    }

    fun retry(task: DownloadTaskEntity) {
        val isGalleryTask = task.title.endsWith("→ Gallery")
        appScope.launch(Dispatchers.IO) {
            taskDao.updateProgress(
                id = task.id,
                status = DownloadStatus.QUEUED,
                progress = 0f,
                etaSeconds = 0L,
                title = if (task.category == VaultCategory.NSFW && !isGalleryTask) "Private item" else task.title,
                errorMessage = null,
                errorLog = null
            )
            dispatchWork(
                taskId = task.id,
                url = task.url,
                category = task.category,
                exportToGalleryOnly = isGalleryTask
            )
        }
    }

    fun retryAllFailed(onMessage: ((String) -> Unit)? = null) {
        appScope.launch(Dispatchers.IO) {
            // Snapshot existing failed tasks before reconciliation so newly-interrupted rows stay visible
            val failed = taskDao.getFailedTasks()
            val (removedSaved, markedInterrupted) = reconcileOrphanedTasksInternal()

            if (failed.isEmpty()) {
                val msg = buildString {
                    append("Queue refreshed")
                    if (removedSaved > 0) append(" · cleared $removedSaved saved")
                    if (markedInterrupted > 0) append(" · $markedInterrupted interrupted")
                    if (removedSaved == 0 && markedInterrupted == 0) append(" · no failed tasks")
                }
                withContext(Dispatchers.Main) {
                    onMessage?.invoke(msg)
                }
                return@launch
            }
            for (task in failed) {
                val isGalleryTask = task.title.endsWith("→ Gallery")
                taskDao.updateProgress(
                    id = task.id,
                    status = DownloadStatus.QUEUED,
                    progress = 0f,
                    etaSeconds = 0L,
                    title = if (task.category == VaultCategory.NSFW && !isGalleryTask) "Private item" else task.title,
                    errorMessage = null,
                    errorLog = null
                )
                dispatchWork(
                    taskId = task.id,
                    url = task.url,
                    category = task.category,
                    exportToGalleryOnly = isGalleryTask
                )
            }
            val msg = buildString {
                val label = if (failed.size == 1) "1 failed task" else "${failed.size} failed tasks"
                append("Queue refreshed · retrying $label")
                if (removedSaved > 0) append(" · cleared $removedSaved saved")
                if (markedInterrupted > 0) append(" · $markedInterrupted interrupted")
            }
            withContext(Dispatchers.Main) {
                onMessage?.invoke(msg)
            }
        }
    }

    fun reconcileOnStartup() {
        appScope.launch(Dispatchers.IO) {
            runCatching { reconcileOrphanedTasksInternal() }
        }
    }

    private suspend fun reconcileOrphanedTasksInternal(): Pair<Int, Int> {
        val activeTasks = taskDao.getActiveTasks()
        if (activeTasks.isEmpty()) return 0 to 0

        val existingUrls = reelDao.getAllSourceUrls()
        val exactUrls = HashSet<String>(existingUrls.size)
        val dedupKeys = HashSet<String>(existingUrls.size)
        for (url in existingUrls) {
            val trimmed = url.trim()
            if (trimmed.isNotEmpty()) {
                exactUrls.add(trimmed)
                val key = BulkImportHelpers.dedupKeyForUrl(trimmed)
                if (key.isNotEmpty()) dedupKeys.add(key)
            }
        }

        var removedSaved = 0
        var markedInterrupted = 0

        for (task in activeTasks) {
            val hasActiveWork = hasActiveWorkManagerJob(task)
            if (hasActiveWork) continue

            val isGalleryTask = task.title.endsWith("→ Gallery")
            val trimmedUrl = task.url.trim()
            val dedupKey = BulkImportHelpers.dedupKeyForUrl(trimmedUrl)
            val alreadyInVault = !isGalleryTask && (
                trimmedUrl in exactUrls || (dedupKey.isNotEmpty() && dedupKey in dedupKeys)
            )

            if (alreadyInVault) {
                taskDao.deleteById(task.id)
                removedSaved++
            } else {
                taskDao.markFailed(
                    id = task.id,
                    title = "",
                    errorMessage = "Interrupted — tap to retry",
                    errorLog = "No active WorkManager job found during queue reconciliation."
                )
                markedInterrupted++
            }
        }

        return removedSaved to markedInterrupted
    }

    private fun hasActiveWorkManagerJob(task: DownloadTaskEntity): Boolean {
        val byIdActive = task.workId?.let { rawId ->
            runCatching {
                val info = workManager.getWorkInfoById(UUID.fromString(rawId)).get()
                info != null && isWorkInfoActive(info.state)
            }.getOrDefault(false)
        } ?: false
        if (byIdActive) return true

        return runCatching {
            val infos = workManager.getWorkInfosByTag("download_${task.id}").get()
            infos.any { isWorkInfoActive(it.state) }
        }.getOrDefault(false)
    }

    private fun isWorkInfoActive(state: WorkInfo.State): Boolean =
        state == WorkInfo.State.ENQUEUED ||
            state == WorkInfo.State.RUNNING ||
            state == WorkInfo.State.BLOCKED

    fun cancel(task: DownloadTaskEntity) {
        runCatching { extractor.cancel(task.id) }
        task.workId?.let { workId ->
            runCatching { workManager.cancelWorkById(UUID.fromString(workId)) }
        }
        runCatching { workManager.cancelAllWorkByTag("download_${task.id}") }
        appScope.launch(Dispatchers.IO) {
            taskDao.deleteById(task.id)
        }
    }

    fun dismiss(taskId: String) {
        appScope.launch(Dispatchers.IO) {
            taskDao.deleteById(taskId)
        }
    }

    /**
     * Enqueues a single already-resolved URL (used by manual BulkImportWorker) directly
     * into DownloadWorker with NetworkType.CONNECTED only (no Wi-Fi-only constraint).
     */
    suspend fun enqueueResolvedItem(
        rawUrl: String,
        category: VaultCategory,
        directMediaUrl: String? = null,
        mediaTitle: String? = null,
        isGif: Boolean = false
    ): Boolean {
        val url = (UrlUtils.extractFirstUrl(rawUrl) ?: rawUrl).trim()
        if (!UrlUtils.isValidHttpUrl(url)) return false

        val taskId = UUID.randomUUID().toString()
        val platform = UrlUtils.inferPlatform(url)
        val cleanTitle = mediaTitle?.trim()?.take(120)?.takeIf { it.isNotEmpty() }
        val displayTitle = when (category) {
            VaultCategory.NSFW -> "Private clip"
            VaultCategory.MUSIC -> cleanTitle ?: "$platform track"
            VaultCategory.SFW -> cleanTitle ?: "$platform clip"
        }
        taskDao.upsert(
            DownloadTaskEntity(
                id = taskId,
                url = url,
                category = category,
                status = DownloadStatus.QUEUED,
                progress = 0f,
                title = displayTitle,
                platform = platform
            )
        )
        dispatchWork(
            taskId = taskId,
            url = url,
            category = category,
            directMediaUrl = directMediaUrl,
            mediaTitle = cleanTitle,
            isGif = isGif
        )
        return true
    }

    private suspend fun dispatchWork(
        taskId: String,
        url: String,
        category: VaultCategory,
        referer: String? = null,
        userAgent: String? = null,
        cookieHeader: String? = null,
        exportToGalleryOnly: Boolean = false,
        directMediaUrl: String? = null,
        mediaTitle: String? = null,
        isGif: Boolean = false
    ) {
        val pairs = buildList<Pair<String, Any?>> {
            add(DownloadWorker.KEY_TASK_ID to taskId)
            add(DownloadWorker.KEY_URL to url)
            add(DownloadWorker.KEY_CATEGORY to category.name)
            add(DownloadWorker.KEY_EXPORT_TO_GALLERY_ONLY to exportToGalleryOnly)
            if (!referer.isNullOrBlank()) add(DownloadWorker.KEY_REFERER to referer)
            if (!userAgent.isNullOrBlank()) add(DownloadWorker.KEY_USER_AGENT to userAgent)
            if (!cookieHeader.isNullOrBlank()) add(DownloadWorker.KEY_COOKIE_HEADER to cookieHeader.take(4096))
            if (!directMediaUrl.isNullOrBlank()) add(DownloadWorker.KEY_DIRECT_MEDIA_URL to directMediaUrl.take(2048))
            if (!mediaTitle.isNullOrBlank()) add(DownloadWorker.KEY_MEDIA_TITLE to mediaTitle.take(120))
            if (isGif) add(DownloadWorker.KEY_IS_GIF to true)
        }
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setInputData(workDataOf(*pairs.toTypedArray()))
            .addTag("download_$taskId")
            .build()

        taskDao.updateWorkId(taskId, request.id.toString())
        workManager.enqueue(request)
    }
}
