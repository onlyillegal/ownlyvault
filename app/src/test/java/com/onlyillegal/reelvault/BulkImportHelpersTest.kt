package com.onlyillegal.reelvault

import com.onlyillegal.reelvault.data.db.RedditSort
import com.onlyillegal.reelvault.data.db.VaultCategory
import com.onlyillegal.reelvault.data.extractor.BulkImportHelpers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BulkImportHelpersTest {

    @Test
    fun normalizesRedditSubredditsFromAllForms() {
        assertEquals("videos", BulkImportHelpers.normalizeRedditSubreddit("r/videos"))
        assertEquals("videos", BulkImportHelpers.normalizeRedditSubreddit("/r/videos/"))
        assertEquals("videos", BulkImportHelpers.normalizeRedditSubreddit("videos"))
        assertEquals("pics", BulkImportHelpers.normalizeRedditSubreddit("https://www.reddit.com/r/pics/top/?t=week"))
        assertEquals("gifs", BulkImportHelpers.normalizeRedditSubreddit("https://old.reddit.com/r/gifs/hot"))
        assertNull(BulkImportHelpers.normalizeRedditSubreddit("https://www.instagram.com/reel/abc/"))
        assertNull(BulkImportHelpers.normalizeRedditSubreddit(""))
        assertEquals("r/videos", BulkImportHelpers.formatRedditDisplayName("https://reddit.com/r/videos/"))
    }

    @Test
    fun buildsRedditListingUrlsWithHeadroom() {
        assertEquals(
            "https://old.reddit.com/r/aww/hot.json?raw_json=1&limit=30",
            BulkImportHelpers.buildRedditListingUrl("r/aww", RedditSort.HOT, itemCount = 10, videosOnly = true)
        )
        assertEquals(
            "https://old.reddit.com/r/aww/top.json?t=week&raw_json=1&limit=60&after=t3_xyz",
            BulkImportHelpers.buildRedditListingUrl(
                "aww",
                RedditSort.TOP_WEEK,
                itemCount = 20,
                videosOnly = true,
                afterToken = "t3_xyz"
            )
        )
        assertEquals(
            "https://www.reddit.com/r/pics/top.json?t=month&raw_json=1&limit=25",
            BulkImportHelpers.buildRedditListingUrl(
                "r/pics",
                RedditSort.TOP_MONTH,
                itemCount = 5,
                videosOnly = false,
                host = "www.reddit.com"
            )
        )
        assertEquals(
            "https://old.reddit.com/r/funny/new.json?raw_json=1&limit=100",
            BulkImportHelpers.buildRedditListingUrl("r/funny", RedditSort.NEW, itemCount = 50, videosOnly = true)
        )
    }

    @Test
    fun buildsRedditRssUrlsAndExtractsPostPermalinks() {
        assertEquals(
            "https://old.reddit.com/r/aww/hot.rss?limit=30",
            BulkImportHelpers.buildRedditRssUrl("r/aww", RedditSort.HOT, itemCount = 10, videosOnly = true)
        )
        assertEquals(
            "https://www.reddit.com/r/pics/top.rss?t=week&limit=25",
            BulkImportHelpers.buildRedditRssUrl(
                "pics",
                RedditSort.TOP_WEEK,
                itemCount = 5,
                videosOnly = false,
                host = "www.reddit.com"
            )
        )
        assertEquals(
            "https://old.reddit.com/r/funny/top.rss?t=month&limit=60",
            BulkImportHelpers.buildRedditRssUrl("r/funny", RedditSort.TOP_MONTH, itemCount = 20, videosOnly = true)
        )
        assertEquals(
            "https://old.reddit.com/r/gifs/new.rss?limit=25",
            BulkImportHelpers.buildRedditRssUrl("r/gifs", RedditSort.NEW, itemCount = 10, videosOnly = false)
        )

        val atomXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <link href="https://www.reddit.com/r/aww/"/>
              <entry>
                <author><uri>https://www.reddit.com/user/someone</uri></author>
                <link href="https://www.reddit.com/r/aww/comments/1abcde/first_post/?utm_source=rss" />
              </entry>
              <entry>
                <link rel="alternate" href='https://old.reddit.com/r/aww/comments/2fghij/second_post/'/>
              </entry>
              <entry>
                <link href="https://www.reddit.com/r/aww/comments/1abcde/duplicate_slug/" />
              </entry>
              <entry>
                <link href="https://www.reddit.com/r/aww/comments/3klmno/third_post/" />
              </entry>
            </feed>
        """.trimIndent()

        assertEquals(
            listOf(
                "https://www.reddit.com/r/aww/comments/1abcde/first_post/",
                "https://old.reddit.com/r/aww/comments/2fghij/second_post/"
            ),
            BulkImportHelpers.parseRedditRssPermalinks(atomXml, itemCount = 2)
        )
    }

    @Test
    fun normalizesYouTubeHandlesChannelsAndPlaylists() {
        assertEquals(
            "https://www.youtube.com/@veritasium/videos",
            BulkImportHelpers.normalizeYouTubeSourceUrl("@veritasium").getOrNull()
        )
        assertEquals(
            "https://www.youtube.com/@veritasium/videos",
            BulkImportHelpers.normalizeYouTubeSourceUrl("veritasium").getOrNull()
        )
        assertEquals(
            "https://www.youtube.com/@mkbhd/shorts",
            BulkImportHelpers.normalizeYouTubeSourceUrl("https://www.youtube.com/@mkbhd/shorts").getOrNull()
        )
        assertEquals(
            "https://www.youtube.com/playlist?list=PL1234567890",
            BulkImportHelpers.normalizeYouTubeSourceUrl("https://music.youtube.com/playlist?list=PL1234567890&si=abc").getOrNull()
        )
        assertTrue(
            BulkImportHelpers.normalizeYouTubeSourceUrl("https://www.youtube.com/playlist?list=RD12345").isFailure
        )
        assertTrue(
            BulkImportHelpers.normalizeYouTubeSourceUrl("https://www.instagram.com/someuser/").isFailure
        )
    }

    @Test
    fun computesCanonicalDedupKeys() {
        assertEquals(
            "reddit:1abcde",
            BulkImportHelpers.dedupKeyForUrl("https://old.reddit.com/r/videos/comments/1abcde/cool_title/")
        )
        assertEquals(
            "reddit:1abcde",
            BulkImportHelpers.dedupKeyForUrl("https://www.reddit.com/r/videos/comments/1abcde/different_slug/?ref=share")
        )
        assertEquals(
            "youtube:dQw4w9WgXcQ",
            BulkImportHelpers.dedupKeyForUrl("https://youtu.be/dQw4w9WgXcQ?si=xyz")
        )
        assertEquals(
            "youtube:dQw4w9WgXcQ",
            BulkImportHelpers.dedupKeyForUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s")
        )
        assertEquals(
            "youtube:dQw4w9WgXcQ",
            BulkImportHelpers.dedupKeyForUrl("https://www.youtube.com/shorts/dQw4w9WgXcQ")
        )
    }

    @Test
    fun buildsClearSummaryMessages() {
        assertEquals(
            "Added 24 new items to Private (skipped 6 duplicates)",
            BulkImportHelpers.buildSummaryMessage(24, 6, VaultCategory.NSFW)
        )
        assertEquals(
            "Added 1 new item to Vault",
            BulkImportHelpers.buildSummaryMessage(1, 0, VaultCategory.SFW)
        )
        assertEquals(
            "No new items for Music (skipped 5 duplicates)",
            BulkImportHelpers.buildSummaryMessage(0, 5, VaultCategory.MUSIC)
        )
        assertEquals(
            "Could not load items for Private (r/foo: HTTP 403)",
            BulkImportHelpers.buildSummaryMessage(
                addedCount = 0,
                skippedCount = 0,
                targetCategory = VaultCategory.NSFW,
                failedSources = 1,
                failureDetails = listOf("r/foo: HTTP 403")
            )
        )
        assertEquals(
            "Added 5 new items to Vault · r/foo: HTML block",
            BulkImportHelpers.buildSummaryMessage(
                addedCount = 5,
                skippedCount = 0,
                targetCategory = VaultCategory.SFW,
                failedSources = 1,
                failureDetails = listOf("r/foo: HTML block")
            )
        )
        assertEquals(
            "3 Reddit · 2 YouTube",
            BulkImportHelpers.formatSourceSummary(3, 2)
        )
        assertEquals(
            "Queued 14/40 (r/sub1: 10, r/sub2: 2, r/sub3: 2, r/sub4: 0)",
            BulkImportHelpers.buildSummaryMessage(
                addedCount = 14,
                skippedCount = 0,
                targetCategory = VaultCategory.SFW,
                requestedCount = 40,
                sourceCounts = listOf("r/sub1" to 10, "r/sub2" to 2, "r/sub3" to 2, "r/sub4" to 0)
            )
        )
        assertEquals(
            "Queued 14/40 (r/sub1: 10, r/sub2: 2, r/sub3: 2) · 3 duplicates skipped · r/sub4: HTTP 403",
            BulkImportHelpers.buildSummaryMessage(
                addedCount = 14,
                skippedCount = 3,
                targetCategory = VaultCategory.SFW,
                failedSources = 1,
                failureDetails = listOf("r/sub4: HTTP 403"),
                requestedCount = 40,
                sourceCounts = listOf("r/sub1" to 10, "r/sub2" to 2, "r/sub3" to 2, "r/sub4" to 0)
            )
        )
        assertEquals(
            "Queued 14/40 (r/sub1: 10, r/sub2: 2, r/sub3: 2) · r/sub4: OkHttp 403, WebView HTTP 429",
            BulkImportHelpers.buildSummaryMessage(
                addedCount = 14,
                skippedCount = 0,
                targetCategory = VaultCategory.SFW,
                failedSources = 1,
                failureDetails = listOf("r/sub4: OkHttp 403, WebView HTTP 429"),
                requestedCount = 40,
                sourceCounts = listOf("r/sub1" to 10, "r/sub2" to 2, "r/sub3" to 2, "r/sub4" to 0)
            )
        )
        // Exact build-47 failure string: must never duplicate "(r/<sub>: 0)"
        val build47Failure = BulkImportHelpers.buildSummaryMessage(
            addedCount = 0,
            skippedCount = 0,
            targetCategory = VaultCategory.NSFW,
            failedSources = 1,
            failureDetails = listOf("r/<sub>: OkHttp 403, WebView HTTP 429"),
            requestedCount = 10,
            sourceCounts = listOf("r/<sub>" to 0)
        )
        assertEquals(
            "Could not load items for Private (r/<sub>: OkHttp 403, WebView HTTP 429)",
            build47Failure
        )
        assertTrue(!build47Failure.contains("r/<sub>: 0"))

        // Case-insensitive and normalized subreddit label matching against failureDetails
        assertEquals(
            listOf("r/ok" to 3, "r/empty" to 0),
            BulkImportHelpers.filterSourceCountsForBreakdown(
                sourceCounts = listOf("r/ok" to 3, "r/Sub" to 0, "/r/other/" to 0, "r/empty" to 0),
                failureDetails = listOf("r/sub: OkHttp 403, WebView HTTP 429", "other: timeout")
            )
        )
        assertEquals(
            "Queued 3/20 (r/ok: 3) · r/sub: OkHttp 403, WebView HTTP 429",
            BulkImportHelpers.buildSummaryMessage(
                addedCount = 3,
                skippedCount = 0,
                targetCategory = VaultCategory.NSFW,
                failedSources = 1,
                failureDetails = listOf("r/sub: OkHttp 403, WebView HTTP 429"),
                requestedCount = 20,
                sourceCounts = listOf("r/ok" to 3, "r/Sub" to 0)
            )
        )
    }

    @Test
    fun detectsWidenedRedditVideoAndGifUrls() {
        assertTrue(BulkImportHelpers.isRedditVideoOrGifUrl("https://v.redd.it/abc123", "v.redd.it"))
        assertTrue(BulkImportHelpers.isRedditVideoOrGifUrl("https://www.redgifs.com/watch/coolclip", "redgifs.com"))
        assertTrue(BulkImportHelpers.isRedditVideoOrGifUrl("https://gfycat.com/someclip", "gfycat.com"))
        assertTrue(BulkImportHelpers.isRedditVideoOrGifUrl("https://i.imgur.com/abc123.gifv", "i.imgur.com"))
        assertTrue(BulkImportHelpers.isRedditVideoOrGifUrl("https://i.imgur.com/abc123.mp4", "i.imgur.com"))
        assertTrue(BulkImportHelpers.isRedditVideoOrGifUrl("https://i.redd.it/loop.gif", "i.redd.it"))
        assertTrue(BulkImportHelpers.isRedditVideoOrGifUrl("https://example.com/clip.webm", "example.com"))
        assertTrue(BulkImportHelpers.isRedditVideoOrGifUrl("https://preview.redd.it/anim.gif?format=mp4&s=xyz", "preview.redd.it"))
        assertTrue(!BulkImportHelpers.isRedditVideoOrGifUrl("https://i.redd.it/static_photo.jpg", "i.redd.it"))
        assertTrue(!BulkImportHelpers.isRedditVideoOrGifUrl("https://i.imgur.com/static_photo.png", "i.imgur.com"))
        assertTrue(!BulkImportHelpers.isRedditVideoOrGifUrl("https://www.reddit.com/r/askreddit/comments/abc/text/", "self.askreddit"))
    }

    @Test
    fun buildsOldRedditHtmlUrlsAndWebViewFallbackDiagnostics() {
        assertEquals(
            "https://old.reddit.com/r/aww/hot/",
            BulkImportHelpers.buildOldRedditHtmlListingUrl("r/aww", RedditSort.HOT)
        )
        assertEquals(
            "https://old.reddit.com/r/aww/new/",
            BulkImportHelpers.buildOldRedditHtmlListingUrl("aww", RedditSort.NEW)
        )
        assertEquals(
            "https://old.reddit.com/r/aww/top/?t=week",
            BulkImportHelpers.buildOldRedditHtmlListingUrl("https://www.reddit.com/r/aww/", RedditSort.TOP_WEEK)
        )
        assertEquals(
            "https://old.reddit.com/r/aww/top/?t=month",
            BulkImportHelpers.buildOldRedditHtmlListingUrl("r/aww", RedditSort.TOP_MONTH)
        )
        assertTrue(BulkImportHelpers.shouldTriggerRedditWebViewFallback("HTTP 403"))
        assertTrue(BulkImportHelpers.shouldTriggerRedditWebViewFallback("Forbidden"))
        assertTrue(BulkImportHelpers.shouldTriggerRedditWebViewFallback("HTTP 429"))
        assertTrue(BulkImportHelpers.shouldTriggerRedditWebViewFallback("Too Many Requests"))
        assertTrue(BulkImportHelpers.shouldTriggerRedditWebViewFallback("Rate limit exceeded"))
        assertTrue(BulkImportHelpers.shouldTriggerRedditWebViewFallback("HTML block"))
        assertTrue(!BulkImportHelpers.shouldTriggerRedditWebViewFallback("JSON parse error"))
        assertEquals(
            "HTTP 403",
            BulkImportHelpers.pickRedditListingError(listOf("JSON parse error", "HTTP 403"), "fallback")
        )
        assertEquals(
            "HTTP 429",
            BulkImportHelpers.pickRedditListingError(listOf("RSS parse error", "HTTP 429"), "fallback")
        )
        assertEquals(
            "JSON parse error",
            BulkImportHelpers.pickRedditListingError(listOf("JSON parse error", "RSS parse error"), "fallback")
        )
        assertEquals(
            "OkHttp 403, WebView timeout",
            BulkImportHelpers.formatRedditWebViewCombinedError("HTTP 403", "timeout")
        )
        assertEquals(
            "OkHttp 403, WebView HTTP 403",
            BulkImportHelpers.formatRedditWebViewCombinedError("http  403", "HTTP 403")
        )
        assertEquals(
            "OkHttp 429, WebView 0 posts",
            BulkImportHelpers.formatRedditWebViewCombinedError("HTTP 429", "0 posts")
        )
        assertEquals(
            "OkHttp HTML block, WebView error",
            BulkImportHelpers.formatRedditWebViewCombinedError("HTML block", "error")
        )
    }

    @Test
    fun extractsYouTubeChannelIdsAndDerivesUploadPlaylists() {
        assertTrue(BulkImportHelpers.isYouTubeChannelUrl("https://www.youtube.com/@trippykitchen/videos"))
        assertTrue(BulkImportHelpers.isYouTubeChannelUrl("https://www.youtube.com/@trippykitchen/shorts"))
        assertTrue(BulkImportHelpers.isYouTubeChannelUrl("https://www.youtube.com/channel/UCabc123_-99"))
        assertTrue(!BulkImportHelpers.isYouTubeChannelUrl("https://www.youtube.com/playlist?list=PL1234567890"))
        assertTrue(BulkImportHelpers.isYouTubeShortsChannelUrl("https://www.youtube.com/@trippykitchen/shorts"))
        assertTrue(!BulkImportHelpers.isYouTubeShortsChannelUrl("https://www.youtube.com/@trippykitchen/videos"))

        assertEquals(
            "UCabc123_-99",
            BulkImportHelpers.extractYouTubeChannelIdFromUrl("https://www.youtube.com/channel/UCabc123_-99/shorts")
        )
        assertNull(BulkImportHelpers.extractYouTubeChannelIdFromUrl("https://www.youtube.com/@trippykitchen/videos"))

        assertEquals(
            "UCext12345",
            BulkImportHelpers.extractYouTubeChannelIdFromHtml("""{"externalId":"UCext12345","title":"Test"}""")
        )
        assertEquals(
            "UCchn67890",
            BulkImportHelpers.extractYouTubeChannelIdFromHtml("""{"channelId":"UCchn67890"}""")
        )
        assertEquals(
            "UCmeta1122",
            BulkImportHelpers.extractYouTubeChannelIdFromHtml("""<meta itemprop="channelId" content="UCmeta1122">""")
        )

        assertEquals(
            listOf("UUSHxyz123", "UUxyz123"),
            BulkImportHelpers.deriveYouTubeChannelPlaylistIds("UCxyz123", shortsOnly = true)
        )
        assertEquals(
            listOf("UULFxyz123", "UUxyz123"),
            BulkImportHelpers.deriveYouTubeChannelPlaylistIds("UCxyz123", shortsOnly = false)
        )
    }

    @Test
    fun normalizesShortsVsVideosAndDetectsChipLabels() {
        // Channel input detection (true for handles & channel paths, false for playlists/videos/IG)
        assertTrue(BulkImportHelpers.isYouTubeChannelInput("@veritasium"))
        assertTrue(BulkImportHelpers.isYouTubeChannelInput("/@veritasium"))
        assertTrue(BulkImportHelpers.isYouTubeChannelInput("/channel/UCabc123_-99"))
        assertTrue(BulkImportHelpers.isYouTubeChannelInput("/c/SomeChannel"))
        assertTrue(BulkImportHelpers.isYouTubeChannelInput("/user/SomeUser"))
        assertTrue(BulkImportHelpers.isYouTubeChannelInput("https://www.youtube.com/@mkbhd/shorts"))
        assertTrue(BulkImportHelpers.isYouTubeChannelInput("https://www.youtube.com/@mkbhd/videos"))
        assertTrue(!BulkImportHelpers.isYouTubeChannelInput("https://www.youtube.com/playlist?list=PL1234567890"))
        assertTrue(!BulkImportHelpers.isYouTubeChannelInput("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(!BulkImportHelpers.isYouTubeChannelInput("https://www.instagram.com/someuser/"))
        assertTrue(!BulkImportHelpers.isYouTubeChannelInput(""))

        // Explicit Shorts vs Long Videos normalization
        assertEquals(
            "https://www.youtube.com/@veritasium/shorts",
            BulkImportHelpers.normalizeYouTubeSourceUrl("@veritasium", preferShorts = true).getOrNull()
        )
        assertEquals(
            "https://www.youtube.com/@veritasium/videos",
            BulkImportHelpers.normalizeYouTubeSourceUrl("@veritasium", preferShorts = false).getOrNull()
        )
        assertEquals(
            "https://www.youtube.com/@veritasium/shorts",
            BulkImportHelpers.normalizeYouTubeSourceUrl("/@veritasium", preferShorts = true).getOrNull()
        )
        assertEquals(
            "https://www.youtube.com/channel/UCabc123_-99/shorts",
            BulkImportHelpers.normalizeYouTubeSourceUrl("/channel/UCabc123_-99", preferShorts = true).getOrNull()
        )
        assertEquals(
            "https://www.youtube.com/c/SomeChannel/videos",
            BulkImportHelpers.normalizeYouTubeSourceUrl("https://www.youtube.com/c/SomeChannel/shorts", preferShorts = false).getOrNull()
        )
        assertEquals(
            "https://www.youtube.com/user/SomeUser/shorts",
            BulkImportHelpers.normalizeYouTubeSourceUrl("https://www.youtube.com/user/SomeUser/videos", preferShorts = true).getOrNull()
        )
        // Playlists ignore preferShorts and canonicalize cleanly
        assertEquals(
            "https://www.youtube.com/playlist?list=PL1234567890",
            BulkImportHelpers.normalizeYouTubeSourceUrl("https://www.youtube.com/playlist?list=PL1234567890&si=abc", preferShorts = true).getOrNull()
        )

        // Tab auto-selection detection
        assertEquals(true, BulkImportHelpers.youTubeSourceTabFromUrl("https://www.youtube.com/@mkbhd/shorts"))
        assertEquals(true, BulkImportHelpers.youTubeSourceTabFromUrl("/@mkbhd/shorts/"))
        assertEquals(false, BulkImportHelpers.youTubeSourceTabFromUrl("https://www.youtube.com/@mkbhd/videos"))
        assertEquals(false, BulkImportHelpers.youTubeSourceTabFromUrl("/@mkbhd/videos"))
        assertNull(BulkImportHelpers.youTubeSourceTabFromUrl("https://www.youtube.com/@mkbhd"))
        assertNull(BulkImportHelpers.youTubeSourceTabFromUrl("https://www.youtube.com/playlist?list=PL1234567890"))

        // Source card chip labels
        assertEquals("Shorts", BulkImportHelpers.youTubeSourceChipLabel("https://www.youtube.com/@mkbhd/shorts"))
        assertEquals("Shorts", BulkImportHelpers.youTubeSourceChipLabel("https://www.youtube.com/channel/UCabc/shorts/"))
        assertEquals("Videos", BulkImportHelpers.youTubeSourceChipLabel("https://www.youtube.com/@mkbhd/videos"))
        assertEquals("Videos", BulkImportHelpers.youTubeSourceChipLabel("https://www.youtube.com/@mkbhd"))
        assertEquals("Playlist", BulkImportHelpers.youTubeSourceChipLabel("https://www.youtube.com/playlist?list=PL1234567890"))
    }

    @Test
    fun parsesYouTubeHtmlAndAtomFeedVideoIdsInOrder() {
        val html = """
            <script>var ytInitialData = {"a":{"videoId":"abcdefghijk"},"b":{"videoId":"abcdefghijk"},"c":{"videoId":"12345678901"},"d":{"videoId":"ZZZZZZZZZZZ"}};</script>
        """.trimIndent()
        assertEquals(
            listOf("abcdefghijk", "12345678901"),
            BulkImportHelpers.extractYouTubeVideoIdsFromHtml(html, itemCount = 2)
        )

        val feedXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns:yt="http://www.youtube.com/xml/schemas/2015">
              <entry><yt:videoId>vid00000001</yt:videoId></entry>
              <entry><yt:videoId>vid00000001</yt:videoId></entry>
              <entry><yt:videoId>vid00000002</yt:videoId></entry>
              <entry><yt:videoId>vid00000003</yt:videoId></entry>
            </feed>
        """.trimIndent()
        assertEquals(
            listOf("vid00000001", "vid00000002"),
            BulkImportHelpers.parseYouTubeFeedVideoIds(feedXml, itemCount = 2)
        )

        assertEquals(
            "https://www.youtube.com/shorts/vid00000001",
            BulkImportHelpers.canonicalYouTubeVideoUrl("vid00000001", shorts = true)
        )
        assertEquals(
            "https://www.youtube.com/watch?v=vid00000001",
            BulkImportHelpers.canonicalYouTubeVideoUrl("vid00000001", shorts = false)
        )
    }
}
