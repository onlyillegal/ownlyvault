package com.onlyillegal.reelvault.data.extractor

import java.net.URI

/**
 * Pure-Kotlin helpers for the native Reddit JSON fallback so URL canonicalization,
 * cookie header matching, audio candidate derivation, and WAF detection are all
 * deterministic and unit-testable without an Android runtime.
 */
object RedditFallbackHelpers {

    const val REDDIT_API_USER_AGENT = "android:onlyillegal.reelvault:v1.0 (by /u/reelvault)"
    const val OLD_REDDIT_HOST = "old.reddit.com"

    val REDDIT_AUDIO_CANDIDATES: List<String> = listOf(
        "CMAF_AUDIO_128.mp4",
        "CMAF_AUDIO_64.mp4",
        "DASH_AUDIO_128.mp4",
        "DASH_audio.mp4"
    )

    private val SUBREDDIT_POST_REGEX = Regex(
        """/(?:r|u|user)/([^/?#]+)/comments/([a-z0-9]+)""",
        RegexOption.IGNORE_CASE
    )
    private val BARE_POST_REGEX = Regex(
        """/comments/([a-z0-9]+)""",
        RegexOption.IGNORE_CASE
    )
    private val SHARE_PATH_REGEX = Regex(
        """/(?:r/[^/?#]+/)?s/[a-z0-9_-]+""",
        RegexOption.IGNORE_CASE
    )
    private val REDGIFS_PATH_ID_REGEX = Regex(
        """/(?:watch|ifr|gifs/detail)/([A-Za-z0-9_-]+)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Returns true for Reddit share/short links that must be redirected before
     * requesting `.json?raw_json=1`.
     */
    fun isRedditShareLink(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path.orEmpty()
        return host == "redd.it" ||
            host == "www.redd.it" ||
            host.endsWith("reddit.app.link") ||
            host == "v.redd.it" ||
            (host.contains("reddit.com") && SHARE_PATH_REGEX.containsMatchIn(path))
    }

    /**
     * Canonicalizes any Reddit post URL onto `https://old.reddit.com/.../comments/<id>/`
     * so `.json?raw_json=1` avoids modern shreddit WAF pages and keeps a consistent host
     * for cookie matching. Returns `null` if the URL does not identify a post.
     */
    fun canonicalizeToOldRedditPostUrl(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (!host.contains("reddit.com")) return null
        val path = uri.path.orEmpty()
        if (SHARE_PATH_REGEX.containsMatchIn(path)) return null

        SUBREDDIT_POST_REGEX.find(path)?.let { match ->
            val segment = if (match.value.lowercase().startsWith("/r/")) "r" else "user"
            val owner = match.groupValues[1]
            val postId = match.groupValues[2]
            return "https://$OLD_REDDIT_HOST/$segment/$owner/comments/$postId/"
        }

        BARE_POST_REGEX.find(path)?.let { match ->
            val postId = match.groupValues[1]
            return "https://$OLD_REDDIT_HOST/comments/$postId/"
        }

        return null
    }

    /**
     * Converts a canonical or raw Reddit post URL into the `old.reddit.com` JSON URL
     * with `?raw_json=1`.
     */
    fun toOldRedditJsonUrl(url: String): String {
        val canonical = canonicalizeToOldRedditPostUrl(url)
        if (canonical != null) {
            return "${canonical}.json?raw_json=1"
        }
        val clean = url.substringBefore('#').substringBefore('?').trimEnd('/')
        val oldHostUrl = runCatching {
            val uri = URI(clean)
            val path = uri.path.orEmpty().trimEnd('/')
            if (path.endsWith(".json", ignoreCase = true)) {
                "https://$OLD_REDDIT_HOST$path?raw_json=1"
            } else {
                "https://$OLD_REDDIT_HOST$path/.json?raw_json=1"
            }
        }.getOrNull()
        return oldHostUrl ?: if (clean.endsWith(".json", ignoreCase = true)) {
            "$clean?raw_json=1"
        } else {
            "$clean/.json?raw_json=1"
        }
    }

    /**
     * Derives candidate Reddit DASH/CMAF audio stream URLs next to `fallback_url`.
     */
    fun buildRedditAudioCandidateUrls(fallbackVideoUrl: String): List<String> {
        val clean = fallbackVideoUrl.substringBefore('#').substringBefore('?').trim()
        val lastSlash = clean.lastIndexOf('/')
        if (lastSlash <= "https://".length) return emptyList()
        val baseDir = clean.substring(0, lastSlash + 1)
        return REDDIT_AUDIO_CANDIDATES.map { filename -> "$baseDir$filename" }
    }

    /**
     * Parses a Netscape-format `cookies.txt` file body and returns deduplicated
     * `name=value` pairs matching [targetHost].
     */
    fun parseNetscapeCookiesForHost(cookiesText: String, targetHost: String): List<Pair<String, String>> {
        val normalizedHost = targetHost.lowercase().trim()
        if (normalizedHost.isBlank()) return emptyList()
        val byName = LinkedHashMap<String, String>()
        cookiesText.lineSequence().forEach { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val parts = trimmed.split('\t')
            if (parts.size >= 7) {
                val domain = parts[0].trimStart('.').lowercase()
                val name = parts[5].trim()
                val value = parts[6].trim()
                if (name.isNotEmpty() && (normalizedHost == domain || normalizedHost.endsWith(".$domain"))) {
                    byName[name] = value
                }
            }
        }
        return byName.entries.map { it.key to it.value }
    }

    fun buildCookieHeader(cookiesText: String, targetHost: String): String? {
        val pairs = parseNetscapeCookiesForHost(cookiesText, targetHost)
        return pairs.takeIf { it.isNotEmpty() }?.joinToString("; ") { "${it.first}=${it.second}" }
    }

    /**
     * Parses Netscape cookies for [targetHost] and always ensures `over18=1` is present
     * so Reddit does not gate NSFW posts behind age interstitials.
     */
    fun buildRedditCookieHeader(cookiesText: String?, targetHost: String): String {
        val byName = LinkedHashMap<String, String>()
        if (!cookiesText.isNullOrBlank()) {
            parseNetscapeCookiesForHost(cookiesText, targetHost).forEach { (k, v) ->
                byName[k] = v
            }
        }
        byName["over18"] = "1"
        return byName.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /**
     * Ensures a Netscape cookie file payload contains `.reddit.com ... over18 1`,
     * creating a minimal Netscape header when [cookiesText] is blank.
     */
    fun ensureOver18InNetscapeCookies(cookiesText: String?): String {
        val over18Line = ".reddit.com\tTRUE\t/\tFALSE\t0\tover18\t1"
        val base = cookiesText?.trimEnd()
        if (base.isNullOrBlank()) {
            return "# Netscape HTTP Cookie File\n$over18Line\n"
        }
        val hasOver18 = base.lineSequence().any { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@any false
            val parts = trimmed.split('\t')
            parts.size >= 7 &&
                parts[0].trimStart('.').lowercase().let { it == "reddit.com" || it.endsWith(".reddit.com") } &&
                parts[5].trim() == "over18" &&
                parts[6].trim() == "1"
        }
        return if (hasOver18) "$base\n" else "$base\n$over18Line\n"
    }

    /**
     * Safe cookie summary for logs — never exposes raw cookie values.
     */
    fun summarizeCookieHeader(cookieHeader: String?): String {
        if (cookieHeader.isNullOrBlank()) return "none"
        val names = cookieHeader.split(';')
            .mapNotNull { part -> part.substringBefore('=').trim().takeIf { it.isNotEmpty() } }
        val preview = names.take(8).joinToString(",") + if (names.size > 8) ",…" else ""
        return "${names.size} cookie(s) [$preview]"
    }

    fun isRedditJsonPayload(body: String): Boolean {
        val trimmed = body.trimStart()
        return trimmed.startsWith('[') || trimmed.startsWith('{')
    }

    fun shouldTriggerWebViewFallback(
        statusCode: Int,
        contentType: String?,
        body: String
    ): Boolean {
        if (statusCode == 403 || statusCode == 429 || statusCode == 503 || statusCode == 451) {
            return true
        }
        val lowerType = contentType.orEmpty().lowercase()
        val lowerBody = body.take(2000).lowercase()
        val looksLikeHtml = lowerType.contains("text/html") ||
            lowerBody.trimStart().startsWith("<!doctype") ||
            lowerBody.trimStart().startsWith("<html")
        if (looksLikeHtml) return true
        if (statusCode in 200..299 && !isRedditJsonPayload(body)) return true
        if (lowerBody.contains("unable to access") ||
            lowerBody.contains("blocked by network security") ||
            lowerBody.contains("whoa there, pardner") ||
            lowerBody.contains("prove your humanity") ||
            lowerBody.contains("captcha")
        ) {
            return true
        }
        return false
    }

    fun unescapeHtmlAndJson(raw: String): String =
        raw.replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("\\u003d", "=")
            .replace("\\u003D", "=")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#x3D;", "=")
            .replace("&#x3d;", "=")
            .replace("&#x2F;", "/")
            .replace("&#x2f;", "/")
            .replace("&#39;", "'")

    /**
     * Returns true if [url] points to a `redgifs.com` host (including subdomains).
     */
    fun isRedgifsUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val cleaned = unescapeHtmlAndJson(url).trim()
        val host = runCatching { URI(cleaned).host?.lowercase().orEmpty() }.getOrDefault("")
        return host.contains("redgifs.com")
    }

    /**
     * Returns the first unescaped non-blank candidate URL matching `redgifs.com`.
     */
    fun findRedgifsUrl(vararg candidates: String?): String? {
        for (raw in candidates) {
            if (raw.isNullOrBlank()) continue
            val cleaned = unescapeHtmlAndJson(raw).trim()
            if (isRedgifsUrl(cleaned)) return cleaned
        }
        return null
    }

    /**
     * Extracts the lowercase Redgifs gif ID from `/watch/<id>`, `/ifr/<id>`,
     * `/gifs/detail/<id>`, or direct media filenames (e.g. `FooBar-mobile.mp4`).
     */
    fun extractRedgifsId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val cleaned = unescapeHtmlAndJson(url).trim()
        val uri = runCatching { URI(cleaned) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (!host.contains("redgifs.com")) return null
        val path = uri.path.orEmpty()
        REDGIFS_PATH_ID_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { id ->
            return id.lowercase()
        }
        val lastSeg = path.trimEnd('/').substringAfterLast('/').substringBefore('.')
        if (lastSeg.isNotBlank() && lastSeg.all { it.isLetterOrDigit() || it == '_' || it == '-' }) {
            val normalized = lastSeg
                .removeSuffix("-mobile")
                .removeSuffix("-size_restricted")
                .removeSuffix("-poster")
            if (normalized.isNotBlank() &&
                !normalized.equals("watch", ignoreCase = true) &&
                !normalized.equals("ifr", ignoreCase = true) &&
                !normalized.equals("detail", ignoreCase = true)
            ) {
                return normalized.lowercase()
            }
        }
        return null
    }

    /**
     * Returns true when [url]'s path ends with `.gifv` (ignoring query/fragment).
     */
    fun isGifvUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val clean = unescapeHtmlAndJson(url).trim().substringBefore('#').substringBefore('?')
        return clean.endsWith(".gifv", ignoreCase = true)
    }

    /**
     * Converts a `.gifv` URL to its corresponding `.mp4` stream URL (stripping `.gifv` query/fragment).
     */
    fun gifvToMp4Url(url: String?): String? {
        if (!isGifvUrl(url)) return null
        val clean = unescapeHtmlAndJson(url!!).trim().substringBefore('#').substringBefore('?')
        return clean.dropLast(5) + ".mp4"
    }

    /**
     * Resolves the true file extension for downloaded image/GIF/video bytes.
     * Trusts explicit HTTP Content-Type (so `image/gif` and `video/mp4` are never saved as `.jpg`/`.gif`),
     * then checks Reddit's `?format=` query parameter, then falls back to URL path extension.
     */
    fun resolveDownloadedMediaExtension(
        urlStr: String,
        contentType: String?,
        defaultExt: String = "jpg"
    ): String {
        val ct = contentType.orEmpty().lowercase().substringBefore(';').trim()
        when {
            ct == "video/mp4" || ct == "application/mp4" -> return "mp4"
            ct == "video/webm" -> return "webm"
            ct == "video/quicktime" -> return "mov"
            ct == "video/x-matroska" -> return "mkv"
            ct == "image/gif" -> return "gif"
            ct == "image/png" -> return "png"
            ct == "image/webp" -> return "webp"
            ct == "image/heic" || ct == "image/heif" -> return "heic"
            ct == "image/jpeg" || ct == "image/jpg" -> return "jpg"
        }

        val query = runCatching { URI(urlStr).rawQuery.orEmpty() }.getOrDefault("")
        if (query.isNotBlank()) {
            val formatParam = query.split('&')
                .firstOrNull { it.startsWith("format=", ignoreCase = true) }
                ?.substringAfter('=')
                ?.lowercase()
                ?.trim()
            when (formatParam) {
                "mp4" -> return "mp4"
                "webm" -> return "webm"
                "gif" -> return "gif"
                "png" -> return "png"
                "webp" -> return "webp"
                "heic" -> return "heic"
                "jpg", "jpeg", "pjpg" -> return "jpg"
            }
        }

        return UrlUtils.inferExtensionFromUrl(urlStr, defaultExt)
    }

    const val MAX_RETRY_AFTER_MS = 30_000L

    /**
     * Parses an HTTP `Retry-After` header (integer seconds) and clamps it to `[1s, 30s]`.
     * Returns `null` when absent or unparseable.
     */
    fun parseRetryAfterMs(headerValue: String?): Long? {
        val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val seconds = raw.toLongOrNull() ?: return null
        if (seconds <= 0L) return null
        return (seconds * 1_000L).coerceIn(1_000L, MAX_RETRY_AFTER_MS)
    }

    /**
     * Detects HTTP 429 / rate-limit errors from yt-dlp stderr, OkHttp status messages, or WebView errors.
     */
    fun isHttp429Error(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val lower = raw.lowercase()
        return lower.contains("too many requests") ||
            lower.contains("rate-limited") ||
            lower.contains("rate limited") ||
            lower.contains("http error 429") ||
            lower.contains("http 429") ||
            Regex("""\b429\b""").containsMatchIn(lower)
    }

    /**
     * Resolves an explicit `https://old.reddit.com/.../.json?raw_json=1` URL for WebView JS fetch.
     * Never returns a relative or `null/.json...` URL.
     */
    fun resolveExplicitRedditJsonUrl(canonicalPostUrl: String?, fallbackUrl: String): String? {
        val candidate = canonicalPostUrl?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals("null", ignoreCase = true)
        } ?: fallbackUrl.trim()
        if (candidate.isBlank() || candidate.equals("null", ignoreCase = true)) return null
        if (!candidate.startsWith("http://", ignoreCase = true) &&
            !candidate.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        val candidateHost = runCatching { URI(candidate).host?.lowercase().orEmpty() }.getOrDefault("")
        if (!candidateHost.contains("reddit.com")) return null
        val jsonUrl = toOldRedditJsonUrl(candidate)
        if (!jsonUrl.startsWith("https://", ignoreCase = true) &&
            !jsonUrl.startsWith("http://", ignoreCase = true)
        ) {
            return null
        }
        if (jsonUrl.contains("null/.json", ignoreCase = true) ||
            jsonUrl.contains("://null", ignoreCase = true)
        ) {
            return null
        }
        val host = runCatching { URI(jsonUrl).host?.lowercase().orEmpty() }.getOrDefault("")
        if (!host.contains("reddit.com")) return null
        return jsonUrl
    }

    /**
     * Returns true when [url] already points directly to a media CDN asset (`i.redd.it`, `v.redd.it`,
     * `preview.redd.it`, `redgifs.com`, `i.imgur.com` media, or direct `.mp4`/`.webm`/`.gif`/`.gifv`/image)
     * rather than a `reddit.com/r/.../comments/...` post permalink.
     */
    fun isDirectRedditCdnUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val cleaned = unescapeHtmlAndJson(url).trim()
        if (!cleaned.startsWith("http://", true) && !cleaned.startsWith("https://", true)) return false
        val uri = runCatching { URI(cleaned) }.getOrNull() ?: return false
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path.orEmpty().lowercase()

        if (host.contains("reddit.com") && path.contains("/comments/")) return false
        if (host.contains("redgifs.com")) return true
        if (host == "i.redd.it" || host == "v.redd.it" || host == "preview.redd.it" || host == "external-preview.redd.it") {
            return true
        }
        if (host == "i.imgur.com" && (
                path.endsWith(".mp4") ||
                    path.endsWith(".gifv") ||
                    path.endsWith(".gif") ||
                    path.endsWith(".webm") ||
                    path.endsWith(".jpg") ||
                    path.endsWith(".jpeg") ||
                    path.endsWith(".png") ||
                    path.endsWith(".webp")
                )
        ) {
            return true
        }
        return UrlUtils.isDirectMediaUrl(cleaned) ||
            UrlUtils.isDirectImageUrl(cleaned) ||
            isGifvUrl(cleaned)
    }

    /**
     * Returns true when [url] is a direct `v.redd.it/.../DASH_*.mp4` or `CMAF_*.mp4` fallback video stream
     * where audio lives on a sibling URL on `v.redd.it` and should be probed + muxed.
     */
    fun isVRedditFallbackVideoUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val cleaned = unescapeHtmlAndJson(url).trim()
        val uri = runCatching { URI(cleaned) }.getOrNull() ?: return false
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path.orEmpty().lowercase()
        return host == "v.redd.it" && (path.endsWith(".mp4") || path.contains("dash_") || path.contains("cmaf_"))
    }

    /**
     * Returns true for a bare `https://v.redd.it/<id>` link (not a direct `.mp4` stream).
     */
    fun isBareVRedditUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val cleaned = unescapeHtmlAndJson(url).trim()
        val uri = runCatching { URI(cleaned) }.getOrNull() ?: return false
        val host = uri.host?.lowercase().orEmpty()
        return host == "v.redd.it" && !isVRedditFallbackVideoUrl(cleaned)
    }

    /**
     * Rewrites `i.imgur.com/<id>.gifv` or `i.imgur.com/<id>.gif` (including `imgur.com` direct file URLs)
     * to `https://i.imgur.com/<id>.mp4`. Returns `null` for non-matching URLs.
     */
    fun rewriteImgurGifToMp4(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val cleaned = unescapeHtmlAndJson(url).trim()
        val uri = runCatching { URI(cleaned) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (host != "i.imgur.com") return null
        val path = uri.path.orEmpty()
        val lowerPath = path.lowercase()
        val basePath = when {
            lowerPath.endsWith(".gifv") -> path.dropLast(5)
            lowerPath.endsWith(".gif") -> path.dropLast(4)
            else -> return null
        }
        val id = basePath.trimStart('/')
        if (id.isBlank() || id.contains('/')) return null
        return "https://i.imgur.com/$id.mp4"
    }

    /**
     * Checks whether the leading bytes match the GIF87a or GIF89a magic signature.
     */
    fun isGifMagicBytes(header: ByteArray, length: Int = header.size): Boolean {
        val count = length.coerceAtMost(header.size)
        if (count < 6) return false
        return header[0] == 'G'.code.toByte() &&
            header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() &&
            header[3] == '8'.code.toByte() &&
            (header[4] == '7'.code.toByte() || header[4] == '9'.code.toByte()) &&
            header[5] == 'a'.code.toByte()
    }

    /**
     * Returns true when [url] is a static image preview URL on `preview.redd.it` / `external-preview.redd.it`
     * (e.g. `?format=png8`, `?format=jpg`, `?format=pjpg`, `?format=webp`).
     */
    fun isStaticRedditPreviewUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val cleaned = unescapeHtmlAndJson(url).trim()
        val uri = runCatching { URI(cleaned) }.getOrNull() ?: return false
        val host = uri.host?.lowercase().orEmpty()
        if (host != "preview.redd.it" && host != "external-preview.redd.it") return false
        val query = uri.rawQuery.orEmpty().lowercase()
        val formatParam = query.split('&')
            .firstOrNull { it.startsWith("format=") }
            ?.substringAfter('=')
            ?.trim()
        if (formatParam == "mp4" || formatParam == "webm" || formatParam == "gif") return false
        if (formatParam in setOf("png8", "png", "jpg", "jpeg", "pjpg", "webp")) return true
        val path = uri.path.orEmpty().lowercase()
        return path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".png") || path.endsWith(".webp")
    }
}
