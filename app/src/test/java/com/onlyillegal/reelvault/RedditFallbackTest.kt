package com.onlyillegal.reelvault

import com.onlyillegal.reelvault.data.extractor.RedditFallbackHelpers
import com.onlyillegal.reelvault.data.extractor.UrlUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RedditFallbackTest {

    @Test
    fun detectsShareAndShortLinks() {
        assertTrue(RedditFallbackHelpers.isRedditShareLink("https://www.reddit.com/r/pics/s/AbC123xyz"))
        assertTrue(RedditFallbackHelpers.isRedditShareLink("https://reddit.com/s/9xYz_12"))
        assertTrue(RedditFallbackHelpers.isRedditShareLink("https://redd.it/1abcde"))
        assertTrue(RedditFallbackHelpers.isRedditShareLink("https://reddit.app.link/abc123"))
        assertTrue(RedditFallbackHelpers.isRedditShareLink("https://v.redd.it/xyz123"))
        assertTrue(UrlUtils.isRedditUrl("https://reddit.app.link/abc123"))

        assertFalse(RedditFallbackHelpers.isRedditShareLink("https://www.reddit.com/r/videos/comments/abc123/title/"))
        assertFalse(RedditFallbackHelpers.isRedditShareLink("https://old.reddit.com/r/pics/comments/abc123/"))
    }

    @Test
    fun canonicalizesPostUrlsToOldReddit() {
        assertEquals(
            "https://old.reddit.com/r/videos/comments/1abcde/",
            RedditFallbackHelpers.canonicalizeToOldRedditPostUrl(
                "https://www.reddit.com/r/videos/comments/1abcde/cool_slug/?utm_source=share"
            )
        )
        assertEquals(
            "https://old.reddit.com/user/alice/comments/9xyz/",
            RedditFallbackHelpers.canonicalizeToOldRedditPostUrl(
                "https://reddit.com/u/alice/comments/9xyz/my_post/"
            )
        )
        assertEquals(
            "https://old.reddit.com/comments/1abcde/",
            RedditFallbackHelpers.canonicalizeToOldRedditPostUrl(
                "https://www.reddit.com/comments/1abcde/"
            )
        )
        assertNull(
            RedditFallbackHelpers.canonicalizeToOldRedditPostUrl(
                "https://www.reddit.com/r/videos/s/AbCd123"
            )
        )
        assertEquals(
            "https://old.reddit.com/r/videos/comments/1abcde/.json?raw_json=1",
            RedditFallbackHelpers.toOldRedditJsonUrl(
                "https://www.reddit.com/r/videos/comments/1abcde/cool_slug/?ref=share"
            )
        )
    }

    @Test
    fun derivesExactAudioCandidatesFromFallbackUrl() {
        val candidates = RedditFallbackHelpers.buildRedditAudioCandidateUrls(
            "https://v.redd.it/abc123/DASH_720.mp4?source=fallback"
        )
        assertEquals(
            listOf(
                "https://v.redd.it/abc123/CMAF_AUDIO_128.mp4",
                "https://v.redd.it/abc123/CMAF_AUDIO_64.mp4",
                "https://v.redd.it/abc123/DASH_AUDIO_128.mp4",
                "https://v.redd.it/abc123/DASH_audio.mp4"
            ),
            candidates
        )
    }

    @Test
    fun parsesAndMatchesCookiesWithoutLeakingValuesInSummary() {
        val netscape = """
            # Netscape HTTP Cookie File
            .reddit.com	TRUE	/	TRUE	1999999999	reddit_session	SECRET_VALUE_1
            old.reddit.com	FALSE	/	TRUE	1999999999	over18	1
            .instagram.com	TRUE	/	TRUE	1999999999	sessionid	IG_SECRET
        """.trimIndent()

        val header = RedditFallbackHelpers.buildCookieHeader(netscape, "old.reddit.com")
        assertNotNull(header)
        assertEquals("reddit_session=SECRET_VALUE_1; over18=1", header)

        val summary = RedditFallbackHelpers.summarizeCookieHeader(header)
        assertTrue(summary.contains("2 cookie(s)"))
        assertTrue(summary.contains("reddit_session"))
        assertTrue(summary.contains("over18"))
        assertFalse(summary.contains("SECRET_VALUE_1"))
        assertNull(RedditFallbackHelpers.buildCookieHeader(netscape, "redd.it"))
    }

    @Test
    fun detectsWafAndBlockedResponsesForWebViewFallback() {
        assertTrue(RedditFallbackHelpers.shouldTriggerWebViewFallback(403, "text/html", "<html>blocked</html>"))
        assertTrue(RedditFallbackHelpers.shouldTriggerWebViewFallback(429, "application/json", "{}"))
        assertTrue(
            RedditFallbackHelpers.shouldTriggerWebViewFallback(
                200,
                "application/json",
                "Your IP address is unable to access the Reddit API"
            )
        )
        assertTrue(
            RedditFallbackHelpers.shouldTriggerWebViewFallback(
                200,
                "text/html; charset=utf-8",
                "<!doctype html><html><title>Reddit</title></html>"
            )
        )
        assertFalse(
            RedditFallbackHelpers.shouldTriggerWebViewFallback(
                200,
                "application/json; charset=UTF-8",
                "[{\"kind\":\"Listing\",\"data\":{\"children\":[]}}]"
            )
        )
    }

    @Test
    fun usesRequiredCustomRedditApiUserAgent() {
        assertEquals(
            "android:onlyillegal.reelvault:v1.0 (by /u/reelvault)",
            RedditFallbackHelpers.REDDIT_API_USER_AGENT
        )
    }

    @Test
    fun convertsGifvUrlsToMp4() {
        assertTrue(RedditFallbackHelpers.isGifvUrl("https://i.imgur.com/AbCdEf.gifv"))
        assertTrue(RedditFallbackHelpers.isGifvUrl("https://i.imgur.com/AbCdEf.GIFV?fbclid=123"))
        assertFalse(RedditFallbackHelpers.isGifvUrl("https://i.redd.it/AbCdEf.gif"))

        assertEquals(
            "https://i.imgur.com/AbCdEf.mp4",
            RedditFallbackHelpers.gifvToMp4Url("https://i.imgur.com/AbCdEf.gifv?foo=bar")
        )
        assertNull(RedditFallbackHelpers.gifvToMp4Url("https://i.redd.it/AbCdEf.gif"))
    }

    @Test
    fun resolvesTrueMediaExtensionFromContentTypeAndFormatParam() {
        assertEquals(
            "mp4",
            RedditFallbackHelpers.resolveDownloadedMediaExtension(
                "https://preview.redd.it/abc123.gif?format=mp4&s=deadbeef",
                "video/mp4"
            )
        )
        assertEquals(
            "mp4",
            RedditFallbackHelpers.resolveDownloadedMediaExtension(
                "https://preview.redd.it/abc123.gif?format=mp4&s=deadbeef",
                "application/octet-stream"
            )
        )
        assertEquals(
            "gif",
            RedditFallbackHelpers.resolveDownloadedMediaExtension(
                "https://i.imgur.com/abc123.jpg",
                "image/gif"
            )
        )
        assertEquals(
            "gif",
            RedditFallbackHelpers.resolveDownloadedMediaExtension(
                "https://i.redd.it/abc123.gif",
                null
            )
        )
        assertEquals(
            "jpg",
            RedditFallbackHelpers.resolveDownloadedMediaExtension(
                "https://i.redd.it/abc123?format=pjpg&s=deadbeef",
                "application/octet-stream"
            )
        )
    }

    @Test
    fun handlesRateLimitExplicitJsonUrlAndDirectCdnClassification() {
        // Retry-After parsing and 30s cap
        assertEquals(5_000L, RedditFallbackHelpers.parseRetryAfterMs("5"))
        assertEquals(30_000L, RedditFallbackHelpers.parseRetryAfterMs("120"))
        assertNull(RedditFallbackHelpers.parseRetryAfterMs("0"))
        assertNull(RedditFallbackHelpers.parseRetryAfterMs("not-a-number"))
        assertNull(RedditFallbackHelpers.parseRetryAfterMs(null))

        // HTTP 429 detection
        assertTrue(RedditFallbackHelpers.isHttp429Error("ERROR: HTTP Error 429: Too Many Requests"))
        assertTrue(RedditFallbackHelpers.isHttp429Error("HTTP 429"))
        assertTrue(RedditFallbackHelpers.isHttp429Error("Reddit rate-limited request"))
        assertFalse(RedditFallbackHelpers.isHttp429Error("HTTP 403 Forbidden"))
        assertFalse(RedditFallbackHelpers.isHttp429Error("video id 142900 unavailable"))

        // Explicit Reddit JSON URL resolver never emits null/.json
        assertEquals(
            "https://old.reddit.com/r/videos/comments/abc123/.json?raw_json=1",
            RedditFallbackHelpers.resolveExplicitRedditJsonUrl(
                "https://old.reddit.com/r/videos/comments/abc123/",
                "https://www.reddit.com/r/videos/comments/abc123/slug/"
            )
        )
        assertEquals(
            "https://old.reddit.com/r/pics/comments/xyz999/.json?raw_json=1",
            RedditFallbackHelpers.resolveExplicitRedditJsonUrl(
                null,
                "https://www.reddit.com/r/pics/comments/xyz999/title/"
            )
        )
        assertNull(RedditFallbackHelpers.resolveExplicitRedditJsonUrl(null, "null"))
        assertNull(RedditFallbackHelpers.resolveExplicitRedditJsonUrl(null, ""))
        assertNull(RedditFallbackHelpers.resolveExplicitRedditJsonUrl(null, "null/.json?raw_json=1"))
        assertNull(RedditFallbackHelpers.resolveExplicitRedditJsonUrl(null, "https://example.com/foo"))

        // Direct CDN URL classification
        assertTrue(RedditFallbackHelpers.isDirectRedditCdnUrl("https://i.redd.it/abc123.jpg"))
        assertTrue(RedditFallbackHelpers.isDirectRedditCdnUrl("https://v.redd.it/abc123/DASH_720.mp4?source=fallback"))
        assertTrue(RedditFallbackHelpers.isDirectRedditCdnUrl("https://v.redd.it/abc123"))
        assertTrue(RedditFallbackHelpers.isDirectRedditCdnUrl("https://www.redgifs.com/watch/coolclip"))
        assertTrue(RedditFallbackHelpers.isDirectRedditCdnUrl("https://i.imgur.com/abc123.gifv"))
        assertTrue(RedditFallbackHelpers.isDirectRedditCdnUrl("https://preview.redd.it/anim.gif?format=mp4&s=abc"))
        assertFalse(RedditFallbackHelpers.isDirectRedditCdnUrl("https://www.reddit.com/r/videos/comments/abc123/title/"))
        assertFalse(RedditFallbackHelpers.isDirectRedditCdnUrl("https://old.reddit.com/r/pics/comments/xyz999/"))

        // v.redd.it stream vs bare link
        assertTrue(RedditFallbackHelpers.isVRedditFallbackVideoUrl("https://v.redd.it/abc123/DASH_720.mp4?source=fallback"))
        assertFalse(RedditFallbackHelpers.isVRedditFallbackVideoUrl("https://v.redd.it/abc123"))
        assertTrue(RedditFallbackHelpers.isBareVRedditUrl("https://v.redd.it/abc123"))
        assertFalse(RedditFallbackHelpers.isBareVRedditUrl("https://v.redd.it/abc123/DASH_720.mp4"))

        // Imgur GIF/GIFV -> MP4 rewrite
        assertEquals(
            "https://i.imgur.com/abc123.mp4",
            RedditFallbackHelpers.rewriteImgurGifToMp4("https://i.imgur.com/abc123.gifv?foo=bar")
        )
        assertEquals(
            "https://i.imgur.com/abc123.mp4",
            RedditFallbackHelpers.rewriteImgurGifToMp4("http://i.imgur.com/abc123.gif")
        )
        assertNull(RedditFallbackHelpers.rewriteImgurGifToMp4("https://i.imgur.com/abc123.jpg"))
        assertNull(RedditFallbackHelpers.rewriteImgurGifToMp4("https://i.redd.it/abc123.gif"))

        // GIF magic bytes detection (GIF87a / GIF89a)
        assertTrue(RedditFallbackHelpers.isGifMagicBytes("GIF87a...".toByteArray(Charsets.US_ASCII)))
        assertTrue(RedditFallbackHelpers.isGifMagicBytes("GIF89a...".toByteArray(Charsets.US_ASCII)))
        assertFalse(RedditFallbackHelpers.isGifMagicBytes("PNG12345".toByteArray(Charsets.US_ASCII)))
        assertFalse(RedditFallbackHelpers.isGifMagicBytes("GIF89".toByteArray(Charsets.US_ASCII)))
        assertFalse(RedditFallbackHelpers.isGifMagicBytes(byteArrayOf()))

        // Static Reddit preview detection
        assertTrue(RedditFallbackHelpers.isStaticRedditPreviewUrl("https://preview.redd.it/abc.gif?format=png8&s=123"))
        assertTrue(RedditFallbackHelpers.isStaticRedditPreviewUrl("https://preview.redd.it/abc.jpg?auto=webp&s=123"))
        assertFalse(RedditFallbackHelpers.isStaticRedditPreviewUrl("https://preview.redd.it/abc.gif?format=mp4&s=123"))
        assertFalse(RedditFallbackHelpers.isStaticRedditPreviewUrl("https://preview.redd.it/abc.gif?format=gif&s=123"))
        assertFalse(RedditFallbackHelpers.isStaticRedditPreviewUrl("https://i.redd.it/abc.jpg"))
    }
}
