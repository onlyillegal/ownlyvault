package com.onlyillegal.reelvault.data.extractor

import com.onlyillegal.reelvault.data.db.MediaType
import java.io.File

data class ExtractedMedia(
    val mediaType: MediaType,
    val mediaFiles: List<File>, // Single video, single photo, or ordered carousel slides
    val thumbFile: File?,
    val title: String,
    val platform: String,
    val durationMs: Long,
    val fileSizeBytes: Long
)

class ExtractorException(
    message: String,
    val fullLog: String,
    val retryAfterMs: Long? = null,
    val isRateLimited: Boolean = false
) : Exception(message)

interface VideoExtractor {
    suspend fun ensureInitialized()

    suspend fun download(
        url: String,
        taskId: String,
        tempDir: File,
        cookiesFile: File?,
        referer: String? = null,
        userAgent: String? = null,
        cookieHeaderOverride: String? = null,
        audioOnly: Boolean = false,
        onProgress: (progress: Float, etaSeconds: Long, statusLine: String) -> Unit,
        onTitleResolved: (title: String) -> Unit = {},
        directMediaUrl: String? = null,
        directMediaIsGif: Boolean = false
    ): Result<ExtractedMedia>

    fun cancel(taskId: String)

    fun processIdFor(taskId: String): String = "rv_dl_$taskId"

    suspend fun updateExtractor(): Result<String>

    suspend fun resetBinariesAndUpdate(): Result<String>

    suspend fun expandPlaylistUrls(
        url: String,
        cookiesFile: File?
    ): Result<List<String>> = Result.success(emptyList())

    suspend fun expandYouTubeSourceUrls(
        url: String,
        itemCount: Int,
        cookiesFile: File? = null
    ): Result<List<String>> = expandPlaylistUrls(url, cookiesFile).map { it.take(itemCount) }

    fun currentVersion(): String?
}
