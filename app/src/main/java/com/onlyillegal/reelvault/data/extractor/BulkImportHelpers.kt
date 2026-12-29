package com.onlyillegal.reelvault.data.extractor

import com.onlyillegal.reelvault.data.db.RedditSort
import com.onlyillegal.reelvault.data.db.VaultCategory
import java.net.URI

/**
 * Pure-Kotlin helpers for manual Bulk Import Presets (Reddit + YouTube only).
 * Kept free of Android/org.json dependencies so JVM unit tests run cleanly.
 */
object BulkImportHelpers {

    val PRESET_COUNT_CHIPS: List<Int> = listOf(5, 10, 20, 30, 50)
    const val MIN_ITEM_COUNT = 1
    const val MAX_ITEM_COUNT = 100
    const val CHROME_MOBILE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val SUBREDDIT_NAME_REGEX = Regex("""^[A-Za-z0-9_]{2,40}$""")
    private val SUBREDDIT_URL_REGEX = Regex("""/r/([A-Za-z0-9_]{2,40})""", RegexOption.IGNORE_CASE)
    private val REDDIT_POST_ID_REGEX = Regex("""/comments/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
    private val YOUTUBE_VIDEO_ID_QUERY_REGEX = Regex("""(?:^|&)v=([A-Za-z0-9_-]{11})(?:&|$)""")
    private val YOUTUBE_VIDEO_ID_PATH_REGEX = Regex("""/(?:shorts|embed|live|v)/([A-Za-z0-9_-]{11})(?:[/?#]|$)""")
    private val YOUTUBE_BARE_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
    private val YOUTUBE_HANDLE_REGEX = Regex("""^@?[A-Za-z0-9_.\-]{3,60}$""")
    private val YOUTUBE_TAB_PATH_REGEX = Regex("""/(?:videos|shorts|streams|playlists|featured|releases|podcasts)/?$""", RegexOption.IGNORE_CASE)

    fun normalizeRedditSubreddit(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (UrlUtils.isInstagramUrl(trimmed)) return null

        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val host = uri.host?.lowercase().orEmpty()
            if (!host.contains("reddit.com")) return null
            val match = SUBREDDIT_URL_REGEX.find(uri.path.orEmpty()) ?: return null
            return match.groupValues[1].takeIf { SUBREDDIT_NAME_REGEX.matches(it) }
        }

        val cleaned = trimmed
            .removePrefix("/")
            .removePrefix("r/")
            .removePrefix("R/")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .trim()
        return cleaned.takeIf { SUBREDDIT_NAME_REGEX.matches(it) }
    }

    fun formatRedditDisplayName(rawOrNormalized: String): String {
        val sub = normalizeRedditSubreddit(rawOrNormalized) ?: rawOrNormalized.trim().removePrefix("r/")
        return "r/$sub"
    }

    fun redditFetchLimit(itemCount: Int, videosOnly: Boolean): Int {
        val clamped = itemCount.coerceIn(MIN_ITEM_COUNT, MAX_ITEM_COUNT)
        val multiplier = if (videosOnly) 3 else 2
        return (clamped * multiplier).coerceIn(25, 100)
    }

    fun buildRedditListingUrl(
        handleOrUrl: String,
        sort: RedditSort,
        itemCount: Int,
        videosOnly: Boolean,
        host: String = RedditFallbackHelpers.OLD_REDDIT_HOST,
        afterToken: String? = null
    ): String? {
        val sub = normalizeRedditSubreddit(handleOrUrl) ?: return null
        val limit = redditFetchLimit(itemCount, videosOnly)
        val base = when (sort) {
            RedditSort.HOT -> "https://$host/r/$sub/hot.json?raw_json=1&limit=$limit"
            RedditSort.TOP_WEEK -> "https://$host/r/$sub/top.json?t=week&raw_json=1&limit=$limit"
            RedditSort.TOP_MONTH -> "https://$host/r/$sub/top.json?t=month&raw_json=1&limit=$limit"
            RedditSort.NEW -> "https://$host/r/$sub/new.json?raw_json=1&limit=$limit"
        }
        val cleanAfter = afterToken?.trim()?.takeIf { it.isNotEmpty() }
        return if (cleanAfter != null) "$base&after=$cleanAfter" else base
    }

    fun buildRedditRssUrl(
        handleOrUrl: String,
        sort: RedditSort,
        itemCount: Int,
        videosOnly: Boolean,
        host: String = RedditFallbackHelpers.OLD_REDDIT_HOST
    ): String? {
        val sub = normalizeRedditSubreddit(handleOrUrl) ?: return null
        val limit = redditFetchLimit(itemCount, videosOnly)
        return when (sort) {
            RedditSort.HOT -> "https://$host/r/$sub/hot.rss?limit=$limit"
            RedditSort.TOP_WEEK -> "https://$host/r/$sub/top.rss?t=week&limit=$limit"
            RedditSort.TOP_MONTH -> "https://$host/r/$sub/top.rss?t=month&limit=$limit"
            RedditSort.NEW -> "https://$host/r/$sub/new.rss?limit=$limit"
        }
    }

    fun buildOldRedditHtmlListingUrl(
        handleOrUrl: String,
        sort: RedditSort
    ): String? {
        val sub = normalizeRedditSubreddit(handleOrUrl) ?: return null
        return when (sort) {
            RedditSort.HOT -> "https://${RedditFallbackHelpers.OLD_REDDIT_HOST}/r/$sub/hot/"
            RedditSort.NEW -> "https://${RedditFallbackHelpers.OLD_REDDIT_HOST}/r/$sub/new/"
            RedditSort.TOP_WEEK -> "https://${RedditFallbackHelpers.OLD_REDDIT_HOST}/r/$sub/top/?t=week"
            RedditSort.TOP_MONTH -> "https://${RedditFallbackHelpers.OLD_REDDIT_HOST}/r/$sub/top/?t=month"
        }
    }

    fun shouldTriggerRedditWebViewFallback(errorReason: String?): Boolean {
        if (errorReason.isNullOrBlank()) return false
        val lower = errorReason.lowercase()
        return lower.contains("403") ||
            lower.contains("forbidden") ||
            lower.contains("429") ||
            lower.contains("too many requests") ||
            lower.contains("rate limit") ||
            lower.contains("html block")
    }

    /**
     * Picks the most actionable OkHttp listing error, preferring any 403/429/HTML-block
     * error over secondary parse errors so WebView fallback is never skipped.
     */
    fun pickRedditListingError(errors: List<String>, fallback: String): String {
        val cleaned = errors.map { it.trim() }.filter { it.isNotEmpty() }
        return cleaned.firstOrNull { shouldTriggerRedditWebViewFallback(it) }
            ?: cleaned.firstOrNull()
            ?: fallback
    }

    fun formatRedditWebViewCombinedError(okHttpError: String?, webViewError: String): String {
        val cleanOkHttp = okHttpError.orEmpty()
            .trim()
            .replaceFirst(Regex("""^HTTP\s+""", RegexOption.IGNORE_CASE), "")
            .ifBlank { "error" }
        val cleanWv = webViewError.trim().ifBlank { "error" }
        return "OkHttp $cleanOkHttp, WebView $cleanWv"
    }

    private val RSS_ENTRY_REGEX = Regex("""<entry\b[^>]*>(.*?)</entry>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val RSS_LINK_HREF_REGEX = Regex("""<link\b[^>]*\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    /**
     * Extracts unique Reddit post permalinks from Atom XML `<entry>` `<link href="..."/>` elements.
     * Kept pure-Kotlin (no Android XML parser) so JVM unit tests run cleanly.
     */
    fun parseRedditRssPermalinks(xmlBody: String, itemCount: Int): List<String> {
        if (xmlBody.isBlank()) return emptyList()
        val cap = itemCount.coerceIn(MIN_ITEM_COUNT, MAX_ITEM_COUNT)
        val out = LinkedHashSet<String>()
        for (entryMatch in RSS_ENTRY_REGEX.findAll(xmlBody)) {
            if (out.size >= cap) break
            val entryXml = entryMatch.groupValues[1]
            for (linkMatch in RSS_LINK_HREF_REGEX.findAll(entryXml)) {
                val rawHref = RedditFallbackHelpers.unescapeHtmlAndJson(linkMatch.groupValues[1]).trim()
                val lower = rawHref.lowercase()
                if (lower.contains("reddit.com/") && lower.contains("/comments/")) {
                    val normalized = normalizeRedditPermalink(rawHref)
                    if (normalized != null) {
                        out.add(normalized)
                        break
                    }
                }
            }
        }
        return out.toList()
    }

    fun normalizeRedditPermalink(rawPermalink: String?): String? {
        val clean = rawPermalink?.trim()?.substringBefore('?')?.substringBefore('#') ?: return null
        if (clean.isEmpty()) return null
        return if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) {
            clean
        } else {
            val path = if (clean.startsWith("/")) clean else "/$clean"
            "https://www.reddit.com$path"
        }
    }

    /**
     * Validates and normalizes a YouTube handle (`@name`, `/@name`), channel URL (`/channel/UC...`,
     * `/c/...`, `/user/...`), or playlist URL.
     * When [preferShorts] is non-null, channel inputs are normalized to `/shorts` (true) or
     * `/videos` (false), overriding any existing trailing tab segment.
     * When [preferShorts] is null, explicit `/shorts` or `/videos` tabs are preserved and untabbed
     * channels default to `/videos` (legacy behavior).
     * Explicitly rejects Instagram URLs and infinite `RD*` Mix/Radio playlists.
     */
    fun normalizeYouTubeSourceUrl(raw: String, preferShorts: Boolean? = null): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter a YouTube @handle, channel URL, or playlist URL"))
        }
        if (UrlUtils.isInstagramUrl(trimmed)) {
            return Result.failure(IllegalArgumentException("Instagram is not supported in Bulk Import"))
        }

        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            val uri = runCatching { URI(trimmed) }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("Invalid YouTube URL"))
            val host = uri.host?.lowercase().orEmpty()
            if (!host.contains("youtube.com") && !host.contains("youtu.be")) {
                return Result.failure(IllegalArgumentException("Only YouTube URLs or @handles are supported"))
            }
            val listId = UrlUtils.extractYouTubePlaylistId(trimmed)
            if (UrlUtils.isRadioOrMixPlaylistId(listId)) {
                return Result.failure(IllegalArgumentException("Mix/Radio playlists (RD*) are not supported"))
            }
            if (UrlUtils.isYouTubePlaylistUrl(trimmed)) {
                return Result.success(UrlUtils.canonicalizeYouTubePlaylistUrl(trimmed))
            }
            val path = uri.path.orEmpty().trimEnd('/')
            val isChannelLike = path.startsWith("/@") ||
                path.startsWith("/channel/") ||
                path.startsWith("/c/") ||
                path.startsWith("/user/")
            return if (isChannelLike) {
                val baseHost = if (host.contains("music.youtube.com")) "https://music.youtube.com" else "https://www.youtube.com"
                val hasTab = YOUTUBE_TAB_PATH_REGEX.containsMatchIn(path)
                when {
                    preferShorts != null -> {
                        val basePath = YOUTUBE_TAB_PATH_REGEX.replace(path, "")
                        val suffix = if (preferShorts) "/shorts" else "/videos"
                        Result.success("$baseHost$basePath$suffix")
                    }
                    !hasTab -> Result.success("$baseHost$path/videos")
                    else -> Result.success(trimmed)
                }
            } else {
                Result.success(trimmed)
            }
        }

        // Support relative channel paths: /@handle, /channel/UC..., /c/..., /user/...
        if (trimmed.startsWith("/")) {
            val cleanPath = trimmed.substringBefore('?').substringBefore('#').trimEnd('/')
            val isChannelPath = YOUTUBE_CHANNEL_PATH_REGEX.containsMatchIn(cleanPath)
            if (isChannelPath && !cleanPath.contains(' ')) {
                val hasTab = YOUTUBE_TAB_PATH_REGEX.containsMatchIn(cleanPath)
                return when {
                    preferShorts != null -> {
                        val basePath = YOUTUBE_TAB_PATH_REGEX.replace(cleanPath, "")
                        val suffix = if (preferShorts) "/shorts" else "/videos"
                        Result.success("https://www.youtube.com$basePath$suffix")
                    }
                    !hasTab -> Result.success("https://www.youtube.com$cleanPath/videos")
                    else -> Result.success("https://www.youtube.com$cleanPath")
                }
            }
        }

        val handleCandidate = if (trimmed.startsWith("@")) trimmed else "@$trimmed"
        if (!trimmed.contains('/') && !trimmed.contains(' ') && YOUTUBE_HANDLE_REGEX.matches(handleCandidate)) {
            val suffix = if (preferShorts == true) "/shorts" else "/videos"
            return Result.success("https://www.youtube.com/$handleCandidate$suffix")
        }

        return Result.failure(IllegalArgumentException("Enter a valid YouTube @handle, channel URL, or playlist URL"))
    }

    private val YOUTUBE_CHANNEL_PATH_REGEX = Regex("""^/(?:@|channel/|c/|user/)""", RegexOption.IGNORE_CASE)
    private val YOUTUBE_CHANNEL_ID_PATH_REGEX = Regex("""/channel/(UC[\w-]+)""", RegexOption.IGNORE_CASE)
    private val YOUTUBE_EXTERNAL_ID_REGEX = Regex(""""externalId"\s*:\s*"(UC[\w-]+)"""")
    private val YOUTUBE_CHANNEL_ID_JSON_REGEX = Regex(""""channelId"\s*:\s*"(UC[\w-]+)"""")
    private val YOUTUBE_CHANNEL_ID_META_REGEX = Regex("""itemprop\s*=\s*["']channelId["'][^>]*content\s*=\s*["'](UC[\w-]+)["']""", RegexOption.IGNORE_CASE)
    private val YOUTUBE_CHANNEL_ID_META_REV_REGEX = Regex("""content\s*=\s*["'](UC[\w-]+)["'][^>]*itemprop\s*=\s*["']channelId["']""", RegexOption.IGNORE_CASE)
    private val YOUTUBE_VIDEO_ID_JSON_REGEX = Regex(""""videoId"\s*:\s*"([A-Za-z0-9_-]{11})"""")
    private val YOUTUBE_FEED_VIDEO_ID_REGEX = Regex("""<yt:videoId>\s*([A-Za-z0-9_-]{11})\s*</yt:videoId>""", RegexOption.IGNORE_CASE)

    /**
     * Returns true when raw editor input refers to a YouTube channel (`@handle`, `/@handle`,
     * `/channel/UC...`, `/c/...`, `/user/...`) and NOT a playlist or single video URL.
     */
    fun isYouTubeChannelInput(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        if (UrlUtils.isInstagramUrl(trimmed)) return false
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return isYouTubeChannelUrl(trimmed)
        }
        if (trimmed.startsWith("/")) {
            val cleanPath = trimmed.substringBefore('?').substringBefore('#').trimEnd('/')
            if (cleanPath.startsWith("/playlist", ignoreCase = true)) return false
            return !cleanPath.contains(' ') && YOUTUBE_CHANNEL_PATH_REGEX.containsMatchIn(cleanPath)
        }
        val handleCandidate = if (trimmed.startsWith("@")) trimmed else "@$trimmed"
        return !trimmed.contains('/') && !trimmed.contains(' ') && YOUTUBE_HANDLE_REGEX.matches(handleCandidate)
    }

    /**
     * Detects an explicit trailing `/shorts` (true) or `/videos` (false) tab from a pasted or
     * stored YouTube channel URL/path. Returns null when no explicit tab is present.
     */
    fun youTubeSourceTabFromUrl(raw: String): Boolean? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val path = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val host = uri.host?.lowercase().orEmpty()
            if (!host.contains("youtube.com")) return null
            uri.path.orEmpty()
        } else {
            trimmed.substringBefore('?').substringBefore('#')
        }.trimEnd('/')
        return when {
            path.endsWith("/shorts", ignoreCase = true) -> true
            path.endsWith("/videos", ignoreCase = true) -> false
            else -> null
        }
    }

    /**
     * Badge chip label for saved YouTube bulk-import source cards.
     */
    fun youTubeSourceChipLabel(url: String): String {
        val trimmed = url.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull()
        val path = uri?.path.orEmpty().lowercase()
        return when {
            UrlUtils.isYouTubePlaylistUrl(trimmed) || path.startsWith("/playlist") -> "Playlist"
            isYouTubeShortsChannelUrl(trimmed) -> "Shorts"
            else -> "Videos"
        }
    }

    fun isYouTubeChannelUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val host = uri.host?.lowercase().orEmpty()
        if (!host.contains("youtube.com")) return false
        if (UrlUtils.isYouTubePlaylistUrl(url)) return false
        return YOUTUBE_CHANNEL_PATH_REGEX.containsMatchIn(uri.path.orEmpty())
    }

    fun isYouTubeShortsChannelUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val host = uri.host?.lowercase().orEmpty()
        if (!host.contains("youtube.com")) return false
        return uri.path.orEmpty().trimEnd('/').endsWith("/shorts", ignoreCase = true)
    }

    fun extractYouTubeChannelIdFromUrl(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        return YOUTUBE_CHANNEL_ID_PATH_REGEX.find(uri.path.orEmpty())?.groupValues?.getOrNull(1)
    }

    fun extractYouTubeChannelIdFromHtml(html: String): String? {
        if (html.isBlank()) return null
        return YOUTUBE_EXTERNAL_ID_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?: YOUTUBE_CHANNEL_ID_JSON_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?: YOUTUBE_CHANNEL_ID_META_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?: YOUTUBE_CHANNEL_ID_META_REV_REGEX.find(html)?.groupValues?.getOrNull(1)
    }

    /**
     * Converts a `UC...` channel ID into deterministic upload playlist IDs:
     * - `/shorts` sources: `UUSH<suffix>` first (Shorts-only), then `UU<suffix>` (all uploads)
     * - `/videos` / other channel sources: `UULF<suffix>` first (long-form only), then `UU<suffix>` (all uploads)
     */
    fun deriveYouTubeChannelPlaylistIds(channelId: String, shortsOnly: Boolean): List<String> {
        val trimmed = channelId.trim()
        if (!trimmed.startsWith("UC") || trimmed.length < 4) return emptyList()
        val suffix = trimmed.substring(2)
        val candidates = if (shortsOnly) {
            listOf("UUSH$suffix", "UU$suffix")
        } else {
            listOf("UULF$suffix", "UU$suffix")
        }
        return candidates.filterNot { UrlUtils.isRadioOrMixPlaylistId(it) }
    }

    fun extractYouTubeVideoIdsFromHtml(html: String, itemCount: Int): List<String> {
        if (html.isBlank()) return emptyList()
        val cap = itemCount.coerceIn(MIN_ITEM_COUNT, MAX_ITEM_COUNT)
        val scope = UrlUtils.extractYtInitialDataJson(html) ?: html
        val out = LinkedHashSet<String>()
        for (match in YOUTUBE_VIDEO_ID_JSON_REGEX.findAll(scope)) {
            if (out.size >= cap) break
            out.add(match.groupValues[1])
        }
        return out.toList()
    }

    fun parseYouTubeFeedVideoIds(xmlBody: String, itemCount: Int): List<String> {
        if (xmlBody.isBlank()) return emptyList()
        val cap = itemCount.coerceIn(MIN_ITEM_COUNT, MAX_ITEM_COUNT)
        val out = LinkedHashSet<String>()
        for (match in YOUTUBE_FEED_VIDEO_ID_REGEX.findAll(xmlBody)) {
            if (out.size >= cap) break
            out.add(match.groupValues[1])
        }
        return out.toList()
    }

    fun canonicalYouTubeVideoUrl(
        videoId: String,
        shorts: Boolean = false,
        isMusic: Boolean = false
    ): String = when {
        shorts -> "https://www.youtube.com/shorts/$videoId"
        isMusic -> "https://music.youtube.com/watch?v=$videoId"
        else -> "https://www.youtube.com/watch?v=$videoId"
    }

    fun formatYouTubeDisplayName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "YouTube"
        if (trimmed.startsWith("@") && !trimmed.contains('/')) return trimmed
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            val listId = UrlUtils.extractYouTubePlaylistId(trimmed)
            if (UrlUtils.isYouTubePlaylistUrl(trimmed) && !listId.isNullOrBlank()) {
                val shortId = if (listId.length > 10) "${listId.take(8)}…" else listId
                return "Playlist $shortId"
            }
            val uri = runCatching { URI(trimmed) }.getOrNull()
            val segments = uri?.path?.split('/')?.filter { it.isNotBlank() }.orEmpty()
            val handle = segments.firstOrNull { it.startsWith("@") }
            if (handle != null) return handle
            val cleaned = segments.filterNot {
                it.equals("videos", true) ||
                    it.equals("shorts", true) ||
                    it.equals("streams", true) ||
                    it.equals("playlists", true) ||
                    it.equals("featured", true) ||
                    it.equals("channel", true) ||
                    it.equals("c", true) ||
                    it.equals("user", true)
            }.lastOrNull()
            if (!cleaned.isNullOrBlank()) return cleaned
        }
        return if (!trimmed.startsWith("@") && !trimmed.contains('/')) "@$trimmed" else trimmed.take(40)
    }

    fun clampItemCount(raw: String, fallback: Int = 10): Int {
        val parsed = raw.trim().toIntOrNull() ?: return fallback.coerceIn(MIN_ITEM_COUNT, MAX_ITEM_COUNT)
        return parsed.coerceIn(MIN_ITEM_COUNT, MAX_ITEM_COUNT)
    }

    /**
     * Produces a canonical deduplication key so equivalent URLs (e.g. old.reddit vs www.reddit,
     * youtu.be vs youtube.com/watch?v=...) are recognized as already saved.
     */
    fun dedupKeyForUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val uri = runCatching { URI(trimmed) }.getOrNull()
        val host = uri?.host?.lowercase().orEmpty()
        val path = uri?.path.orEmpty()
        val query = uri?.rawQuery.orEmpty()

        if (host.contains("reddit.com")) {
            REDDIT_POST_ID_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { postId ->
                return "reddit:${postId.lowercase()}"
            }
        }

        if (host.contains("youtu.be")) {
            val id = path.trim('/').substringBefore('/').substringBefore('?')
            if (YOUTUBE_BARE_ID_REGEX.matches(id)) {
                return "youtube:$id"
            }
        } else if (host.contains("youtube.com")) {
            YOUTUBE_VIDEO_ID_QUERY_REGEX.find(query)?.groupValues?.getOrNull(1)?.let { id ->
                return "youtube:$id"
            }
            YOUTUBE_VIDEO_ID_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { id ->
                return "youtube:$id"
            }
        }

        return trimmed
            .substringBefore('#')
            .trimEnd('/')
            .replaceFirst(Regex("""^http://""", RegexOption.IGNORE_CASE), "https://")
            .lowercase()
    }

    fun targetVaultLabel(category: VaultCategory): String = when (category) {
        VaultCategory.SFW -> "Vault"
        VaultCategory.NSFW -> "Private"
        VaultCategory.MUSIC -> "Music"
    }

    /**
     * Pure-Kotlin check for Reddit video/GIF/animated media URLs and domains when `videosOnly` is enabled.
     * Matches v.redd.it, redgifs.com, gfycat.com, i.imgur.com (.gifv/.mp4/.webm/.gif),
     * direct .gif/.gifv/.mp4/.webm/.mov URLs, and `?format=mp4|webm|gif` query variants.
     */
    fun isRedditVideoOrGifUrl(url: String?, domain: String? = null): Boolean {
        val cleanDomain = domain.orEmpty().lowercase().trim()
        val rawUrl = url.orEmpty().trim()
        val lowerUrl = rawUrl.lowercase()
        val cleanUrl = lowerUrl.substringBefore('?').substringBefore('#')

        if (cleanDomain.contains("v.redd.it") ||
            cleanDomain.contains("redgifs.com") ||
            cleanDomain.contains("gfycat.com")
        ) {
            return true
        }
        if (RedditFallbackHelpers.isRedgifsUrl(rawUrl)) return true
        if (lowerUrl.contains("v.redd.it") ||
            lowerUrl.contains("redgifs.com") ||
            lowerUrl.contains("gfycat.com")
        ) {
            return true
        }
        if (cleanDomain.contains("i.imgur.com") || lowerUrl.contains("i.imgur.com/")) {
            if (cleanUrl.endsWith(".gifv") ||
                cleanUrl.endsWith(".mp4") ||
                cleanUrl.endsWith(".webm") ||
                cleanUrl.endsWith(".gif")
            ) {
                return true
            }
        }
        if (cleanUrl.endsWith(".mp4") ||
            cleanUrl.endsWith(".mov") ||
            cleanUrl.endsWith(".webm") ||
            cleanUrl.endsWith(".gifv") ||
            cleanUrl.endsWith(".gif")
        ) {
            return true
        }
        val query = lowerUrl.substringAfter('?', "").substringBefore('#')
        if (query.isNotEmpty()) {
            val format = query.split('&')
                .firstOrNull { it.startsWith("format=") }
                ?.substringAfter('=')
            if (format == "mp4" || format == "webm" || format == "gif") {
                return true
            }
        }
        return false
    }

    private fun normalizeSourceLabelKey(raw: String): String {
        val trimmed = raw.trim().lowercase()
        return when {
            trimmed.startsWith("/r/") -> trimmed.removePrefix("/r/").trim('/')
            trimmed.startsWith("r/") -> trimmed.removePrefix("r/").trim('/')
            else -> trimmed
        }
    }

    /**
     * Removes zero-count entries whose normalized source label already appears in [failureDetails]
     * (case-insensitive, ignoring optional leading `r/` or `/r/` and trailing slashes).
     */
    fun filterSourceCountsForBreakdown(
        sourceCounts: List<Pair<String, Int>>,
        failureDetails: List<String>
    ): List<Pair<String, Int>> {
        val failedLabels = failureDetails
            .map { it.substringBefore(':').trim() }
            .filter { it.isNotEmpty() }
            .map(::normalizeSourceLabelKey)
            .filter { it.isNotEmpty() }
            .toSet()
        if (failedLabels.isEmpty()) return sourceCounts
        return sourceCounts.filterNot { (label, count) ->
            count == 0 && normalizeSourceLabelKey(label) in failedLabels
        }
    }

    fun formatSourceBreakdown(sourceCounts: List<Pair<String, Int>>): String =
        sourceCounts
            .filter { it.first.isNotBlank() }
            .joinToString(", ") { (label, count) -> "$label: $count" }

    fun buildSummaryMessage(
        addedCount: Int,
        skippedCount: Int,
        targetCategory: VaultCategory,
        failedSources: Int = 0,
        failureDetails: List<String> = emptyList(),
        requestedCount: Int = 0,
        sourceCounts: List<Pair<String, Int>> = emptyList()
    ): String {
        val vault = targetVaultLabel(targetCategory)
        val itemWord = if (addedCount == 1) "item" else "items"
        val dupWord = if (skippedCount == 1) "duplicate" else "duplicates"
        val cleanDetails = failureDetails
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val failureText = when {
            cleanDetails.isNotEmpty() -> {
                val shown = cleanDetails.take(3).joinToString("; ")
                val more = if (cleanDetails.size > 3) " +${cleanDetails.size - 3} more" else ""
                "$shown$more"
            }
            failedSources > 0 -> "$failedSources source${if (failedSources == 1) "" else "s"} failed"
            else -> ""
        }
        val breakdownCounts = filterSourceCountsForBreakdown(sourceCounts, cleanDetails)
        val breakdown = formatSourceBreakdown(breakdownCounts)
        val isShortfall = requestedCount > 0 && addedCount < requestedCount &&
            (breakdown.isNotEmpty() || (failedSources > 0 && failureText.isNotEmpty()))
        if (isShortfall && (addedCount > 0 || (skippedCount == 0 && failedSources == 0 && sourceCounts.size > 1))) {
            val header = if (breakdown.isNotEmpty()) {
                "Queued $addedCount/$requestedCount ($breakdown)"
            } else {
                "Queued $addedCount/$requestedCount"
            }
            val parts = buildList {
                add(header)
                if (skippedCount > 0) add("$skippedCount $dupWord skipped")
                if (failedSources > 0 && failureText.isNotEmpty()) add(failureText)
            }
            return parts.joinToString(" · ")
        }
        val base = when {
            addedCount == 0 && skippedCount > 0 ->
                "No new items for $vault (skipped $skippedCount $dupWord)"
            addedCount == 0 && failedSources > 0 ->
                "Could not load items for $vault ($failureText)"
            addedCount == 0 ->
                "No matching items found for $vault"
            skippedCount > 0 ->
                "Added $addedCount new $itemWord to $vault (skipped $skippedCount $dupWord)"
            else ->
                "Added $addedCount new $itemWord to $vault"
        }
        return if ((addedCount > 0 || skippedCount > 0) && failedSources > 0 && failureText.isNotEmpty()) {
            "$base · $failureText"
        } else {
            base
        }
    }

    fun formatSourceSummary(redditCount: Int, youtubeCount: Int): String {
        val parts = buildList {
            if (redditCount > 0) add("$redditCount Reddit")
            if (youtubeCount > 0) add("$youtubeCount YouTube")
        }
        return if (parts.isEmpty()) "No sources yet" else parts.joinToString(" · ")
    }
}
