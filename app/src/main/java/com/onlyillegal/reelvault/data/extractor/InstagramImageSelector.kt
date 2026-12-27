package com.onlyillegal.reelvault.data.extractor

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * Pure-Kotlin helper for selecting the full uncropped, highest-resolution Instagram image URL
 * from `image_versions2.candidates`, `display_resources`, `display_url`, `yt-dlp` entries/formats,
 * and HTML fallbacks. Never mutates signed CDN URLs.
 */
object InstagramImageSelector {

    data class ImageCandidate(
        val url: String,
        val width: Long = 0L,
        val height: Long = 0L
    )

    private data class ResizeToken(
        val prefix: Char,
        val width: Long,
        val height: Long
    ) {
        val area: Long get() = width * height
        val maxDim: Long get() = maxOf(width, height)
        val isProportional: Boolean get() = prefix == 'p'
    }

    // Matches Instagram/Meta CDN explicit crop segments in paths or stp= params,
    // e.g. /c0.135.1080.1080a/, /c0.180.1080.1080/, stp=c0.135.1080.1080a_dst-jpg_e35_tt6
    private val CROP_SEGMENT_REGEX = Regex(
        """(?:^|[/_?&;=])c\d+\.\d+\.\d+\.\d+[a-z]?(?:$|[/_?&;=])""",
        RegexOption.IGNORE_CASE
    )
    private val CROP_QUERY_PARAM_REGEX = Regex(
        """[?&]crop=""",
        RegexOption.IGNORE_CASE
    )

    // Matches resized preview/bounding-box tokens such as /s640x640/, /p1080x1080/, _s640x640_
    private val RESIZE_TOKEN_REGEX = Regex(
        """(?:^|[/_?&;=])([sp])(\d+)x(\d+)(?:$|[/_?&;=])""",
        RegexOption.IGNORE_CASE
    )

    // Tiny square avatar/icon thumbnails that should be rejected outright
    private val TINY_THUMB_REGEX = Regex(
        """(?:^|[/_?&;=])[sp](?:150x150|240x240|320x320)(?:$|[/_?&;=])""",
        RegexOption.IGNORE_CASE
    )

    fun isAllowedMediaUrl(url: String): Boolean {
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        val lower = url.lowercase()
        if (lower.contains("profile_pic") || lower.contains("static.cdninstagram.com")) {
            return false
        }
        if (TINY_THUMB_REGEX.containsMatchIn(lower)) {
            return false
        }
        return true
    }

    fun hasCropSegment(url: String): Boolean {
        val withoutFragment = url.substringBefore('#')
        return CROP_SEGMENT_REGEX.containsMatchIn(withoutFragment) ||
            CROP_QUERY_PARAM_REGEX.containsMatchIn(withoutFragment)
    }

    private fun parseResizeToken(url: String): ResizeToken? {
        val withoutFragment = url.substringBefore('#')
        return RESIZE_TOKEN_REGEX.findAll(withoutFragment)
            .mapNotNull { match ->
                val prefix = match.groupValues[1].lowercase().firstOrNull() ?: return@mapNotNull null
                val w = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                val h = match.groupValues[3].toLongOrNull() ?: return@mapNotNull null
                if (w <= 0L || h <= 0L) null else ResizeToken(prefix, w, h)
            }
            .minByOrNull { it.area }
    }

    /**
     * Returns true if [candidate] is strictly preferred over [current].
     *
     * Priority:
     * 1. Non-tiny explicit dimensions (maxDim > 320px or unknown) over tiny thumbnails.
     * 2. Uncropped URLs (no `/cX.Y.W.H/` or `crop=` param) over cropped URLs.
     * 3. Unresized URLs or >= 1080px candidates over smaller `sWxH` / `pWxH` resized previews.
     * 4. Largest explicit pixel area (`width * height`).
     * 5. Unresized URL over `sWxH` / `pWxH` sibling when tied on explicit area.
     * 6. Proportional (`pWxH`) over square-box (`sWxH`).
     * 7. Largest resize token area (`w * h`).
     */
    fun isBetterCandidate(candidate: ImageCandidate, current: ImageCandidate): Boolean {
        return compareCandidates(candidate, current) > 0
    }

    fun compareCandidates(a: ImageCandidate, b: ImageCandidate): Int {
        val aTiny = a.width > 0L && a.height > 0L && maxOf(a.width, a.height) <= 320L
        val bTiny = b.width > 0L && b.height > 0L && maxOf(b.width, b.height) <= 320L
        if (aTiny != bTiny) return if (!aTiny) 1 else -1

        val aCropped = hasCropSegment(a.url)
        val bCropped = hasCropSegment(b.url)
        if (aCropped != bCropped) return if (!aCropped) 1 else -1

        val aResize = parseResizeToken(a.url)
        val bResize = parseResizeToken(b.url)
        val aMaxHint = maxOf(a.width, a.height, aResize?.maxDim ?: 0L)
        val bMaxHint = maxOf(b.width, b.height, bResize?.maxDim ?: 0L)

        val aHighOrUnresized = aResize == null || aMaxHint >= 1080L
        val bHighOrUnresized = bResize == null || bMaxHint >= 1080L
        if (aHighOrUnresized != bHighOrUnresized) return if (aHighOrUnresized) 1 else -1

        val aArea = if (a.width > 0L && a.height > 0L) a.width * a.height else 0L
        val bArea = if (b.width > 0L && b.height > 0L) b.width * b.height else 0L
        if (aArea != bArea) return aArea.compareTo(bArea)

        val aUnresized = aResize == null
        val bUnresized = bResize == null
        if (aUnresized != bUnresized) return if (aUnresized) 1 else -1

        if (aResize != null && bResize != null) {
            if (aResize.isProportional != bResize.isProportional) {
                return if (aResize.isProportional) 1 else -1
            }
            if (aResize.area != bResize.area) {
                return aResize.area.compareTo(bResize.area)
            }
        }
        return 0
    }

    fun pickBest(candidates: List<ImageCandidate>): String? {
        var best: ImageCandidate? = null
        for (c in candidates) {
            if (!isAllowedMediaUrl(c.url)) continue
            if (best == null || isBetterCandidate(c, best)) {
                best = c
            }
        }
        return best?.url
    }

    fun isBetterUrl(candidateUrl: String, currentUrl: String): Boolean {
        if (!isAllowedMediaUrl(candidateUrl)) return false
        if (!isAllowedMediaUrl(currentUrl)) return true
        return isBetterCandidate(ImageCandidate(candidateUrl), ImageCandidate(currentUrl))
    }

    /**
     * Collects all full-image candidates from an Instagram media/slide JSON object
     * (`image_versions2.candidates`, `display_resources`, `display_url`, `display_uri`)
     * and returns the best uncropped, highest-resolution URL.
     * Deliberately ignores `thumbnail_url` / `thumbnail_src` / `thumbnail_resources`.
     */
    fun pickBestFullImageFromMediaJson(
        obj: JSONObject,
        unescape: (String) -> String = { RedditFallbackHelpers.unescapeHtmlAndJson(it) }
    ): String? {
        val candidates = mutableListOf<ImageCandidate>()
        collectFullImageCandidates(obj, candidates, unescape)
        return pickBest(candidates)
    }

    fun pickBestCandidatesArray(
        candidatesArray: JSONArray?,
        unescape: (String) -> String = { RedditFallbackHelpers.unescapeHtmlAndJson(it) }
    ): String? {
        if (candidatesArray == null) return null
        val list = mutableListOf<ImageCandidate>()
        for (i in 0 until candidatesArray.length()) {
            val c = candidatesArray.optJSONObject(i) ?: continue
            val u = c.optString("url").takeIf { it.isNotBlank() }?.let(unescape) ?: continue
            val w = c.optLong("width", c.optLong("config_width", 0L))
            val h = c.optLong("height", c.optLong("config_height", 0L))
            list.add(ImageCandidate(u, w, h))
        }
        return pickBest(list)
    }

    fun collectFullImageCandidates(
        obj: JSONObject,
        out: MutableList<ImageCandidate>,
        unescape: (String) -> String = { RedditFallbackHelpers.unescapeHtmlAndJson(it) }
    ) {
        // 1. image_versions2.candidates
        obj.optJSONObject("image_versions2")?.optJSONArray("candidates")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val u = c.optString("url").takeIf { it.isNotBlank() }?.let(unescape) ?: continue
                val w = c.optLong("width", 0L)
                val h = c.optLong("height", 0L)
                out.add(ImageCandidate(u, w, h))
            }
        }

        // 2. display_resources (GraphQL array of {src, config_width, config_height})
        obj.optJSONArray("display_resources")?.let { arr ->
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                val rawUrl = r.optString("src").ifBlank { r.optString("url") }
                if (rawUrl.isBlank()) continue
                val w = r.optLong("config_width", r.optLong("width", 0L))
                val h = r.optLong("config_height", r.optLong("height", 0L))
                out.add(ImageCandidate(unescape(rawUrl), w, h))
            }
        }

        // 3. display_url / display_uri (with original/dimensions metadata when present)
        val dims = obj.optJSONObject("dimensions")
        val fallbackW = obj.optLong("original_width", dims?.optLong("width", 0L) ?: 0L)
        val fallbackH = obj.optLong("original_height", dims?.optLong("height", 0L) ?: 0L)
        obj.optString("display_url").takeIf { it.isNotBlank() }?.let { raw ->
            out.add(ImageCandidate(unescape(raw), fallbackW, fallbackH))
        }
        obj.optString("display_uri").takeIf { it.isNotBlank() }?.let { raw ->
            out.add(ImageCandidate(unescape(raw), fallbackW, fallbackH))
        }
    }

    /**
     * Picks the best uncropped, highest-resolution image URL from a `yt-dlp` entry's
     * non-thumbnail sources (`image_versions2`, `display_resources`, `display_url`, `display_uri`,
     * image `formats`, and direct image `url`). Returns `null` if none exist.
     */
    fun pickBestFullImageFromYtDlpEntry(
        entry: JSONObject,
        imageExts: Set<String>,
        unescape: (String) -> String = { RedditFallbackHelpers.unescapeHtmlAndJson(it) }
    ): String? {
        val candidates = mutableListOf<ImageCandidate>()
        collectFullImageCandidates(entry, candidates, unescape)

        entry.optJSONArray("formats")?.let { formats ->
            for (i in 0 until formats.length()) {
                val fmt = formats.optJSONObject(i) ?: continue
                val fmtUrl = fmt.optString("url").takeIf { it.isNotBlank() }?.let(unescape) ?: continue
                val protocol = fmt.optString("protocol").lowercase()
                if (protocol.contains("m3u8")) continue
                val ext = fmt.optString("ext").lowercase()
                val vcodec = fmt.optString("vcodec").lowercase()
                val isImageFormat = ext in imageExts || UrlUtils.isDirectImageUrl(fmtUrl)
                val isVideoCodec = vcodec.isNotBlank() && vcodec != "none"
                if (!isImageFormat || isVideoCodec) continue
                val w = fmt.optLong("width", 0L)
                val h = fmt.optLong("height", 0L)
                candidates.add(ImageCandidate(fmtUrl, w, h))
            }
        }

        val entryUrl = entry.optString("url").takeIf { it.isNotBlank() }?.let(unescape)
        if (entryUrl != null) {
            val ext = entry.optString("ext").lowercase()
            val vcodec = entry.optString("vcodec").lowercase()
            val isImageUrl = ext in imageExts || UrlUtils.isDirectImageUrl(entryUrl)
            val isVideoCodec = vcodec.isNotBlank() && vcodec != "none"
            if (isImageUrl && !isVideoCodec) {
                val w = entry.optLong("width", 0L)
                val h = entry.optLong("height", 0L)
                candidates.add(ImageCandidate(entryUrl, w, h))
            }
        }

        return pickBest(candidates)
    }

    /**
     * Last-resort thumbnail picker for `yt-dlp` entries that have no full-res image URLs.
     * Still avoids cropped/tiny thumbnails when an uncropped higher-res sibling exists.
     */
    fun pickBestThumbnailFromYtDlpEntry(
        entry: JSONObject,
        unescape: (String) -> String = { RedditFallbackHelpers.unescapeHtmlAndJson(it) }
    ): String? {
        val candidates = mutableListOf<ImageCandidate>()
        entry.optJSONArray("thumbnails")?.let { thumbs ->
            for (i in 0 until thumbs.length()) {
                val t = thumbs.optJSONObject(i) ?: continue
                val u = t.optString("url").takeIf { it.isNotBlank() }?.let(unescape) ?: continue
                val w = t.optLong("width", 0L)
                val h = t.optLong("height", 0L)
                candidates.add(ImageCandidate(u, w, h))
            }
        }
        entry.optString("thumbnail").takeIf { it.isNotBlank() }?.let { raw ->
            candidates.add(ImageCandidate(unescape(raw), 0L, 0L))
        }
        return pickBest(candidates)
    }

    /**
     * Extracts balanced JSON array bodies for a named array key (e.g. `"candidates"`,
     * `"display_resources"`) from raw HTML/JS text.
     */
    fun extractJsonArrayBodies(html: String, keyName: String): List<String> {
        val result = mutableListOf<String>()
        val keyRegex = Regex(""""${Regex.escape(keyName)}"\s*:\s*\[""")
        for (match in keyRegex.findAll(html)) {
            val startIdx = match.range.last + 1
            var depth = 1
            var inString = false
            var escape = false
            var i = startIdx
            val limit = minOf(html.length, startIdx + 50_000)
            while (i < limit && depth > 0) {
                val ch = html[i]
                if (inString) {
                    if (escape) {
                        escape = false
                    } else if (ch == '\\') {
                        escape = true
                    } else if (ch == '"') {
                        inString = false
                    }
                } else {
                    when (ch) {
                        '"' -> inString = true
                        '[' -> depth++
                        ']' -> depth--
                    }
                }
                i++
            }
            if (depth == 0) {
                result.add(html.substring(startIdx, i - 1))
            }
        }
        return result
    }

    fun pickBestFromSrcset(srcsetRaw: String): String? {
        val candidates = srcsetRaw
            .replace("&amp;", "&")
            .split(",")
            .mapNotNull { part ->
                val tokens = part.trim().split(Regex("\\s+"))
                val u = tokens.firstOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val descriptor = tokens.getOrNull(1).orEmpty()
                val w = descriptor.removeSuffix("w").toLongOrNull() ?: 0L
                ImageCandidate(u, width = w, height = if (w > 0L) w else 0L)
            }
        return pickBest(candidates)
    }

    private val PATH_TRANSFORM_SEGMENT_REGEX = Regex(
        """/(?:c\d+\.\d+\.\d+\.\d+[a-z]?|[sp]\d+x\d+)(?=/)""",
        RegexOption.IGNORE_CASE
    )

    fun canonicalPathKey(url: String): String {
        val rawPath = runCatching { URI(url).path }.getOrNull()?.takeIf { it.isNotBlank() } ?: return url
        return PATH_TRANSFORM_SEGMENT_REGEX.replace(rawPath, "")
    }
}
