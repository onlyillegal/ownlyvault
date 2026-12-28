package com.onlyillegal.reelvault.data.extractor

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * Lightweight off-screen headless WebView fallback for Bulk Import subreddit listings
 * on old.reddit.com when OkHttp receives HTTP 403 / 429 / HTML block pages.
 * Paginates across up to [MAX_PAGES] pages using `span.next-button a[href]` and
 * deduplicates against already-saved vault / active task keys while paginating.
 * Never logs, prints, or exposes cookie values.
 */
object RedditWebViewFetcher {

    private const val PER_PAGE_TIMEOUT_MS = 15_000L
    private const val MAX_PAGES = 8
    private const val PAGE_DELAY_MS = 1_200L
    private const val RATE_LIMIT_429_RETRY_DELAY_MS = 8_000L

    data class DirectMediaHint(
        val directMediaUrl: String? = null,
        val title: String? = null,
        val isGif: Boolean = false
    )

    data class ListingResult(
        val permalinks: List<String>,
        val error: String?,
        val skippedDuplicates: Int = 0,
        val mediaHints: Map<String, DirectMediaHint> = emptyMap()
    )

    private data class ParsedItem(
        val permalink: String,
        val isVideo: Boolean,
        val isImage: Boolean,
        val isSelf: Boolean,
        val directMediaUrl: String? = null,
        val title: String? = null
    )

    private sealed interface PageOutcome {
        data class Ok(val items: List<ParsedItem>, val nextPageUrl: String?) : PageOutcome
        data class Err(val reason: String) : PageOutcome
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetchSubredditPermalinks(
        context: Context,
        listingUrl: String,
        savedCookiesText: String?,
        itemCount: Int,
        videosOnly: Boolean,
        existingDedupKeys: Set<String> = emptySet(),
        rssFallbackUrl: String? = null
    ): ListingResult {
        val cap = itemCount.coerceIn(BulkImportHelpers.MIN_ITEM_COUNT, BulkImportHelpers.MAX_ITEM_COUNT)
        var webView: WebView? = null
        val activeToken = AtomicInteger(0)
        val lastMainFrameHttpCode = AtomicInteger(0)
        val rssMode = AtomicBoolean(false)
        val activePageCallback = AtomicReference<((PageOutcome) -> Unit)?>(null)

        return try {
            val wv = withContext(Dispatchers.Main.immediate) {
                val appContext = context.applicationContext
                val cookieManager = CookieManager.getInstance()
                cookieManager.setAcceptCookie(true)
                injectRedditCookies(cookieManager, savedCookiesText)

                WebView(appContext).also { instance ->
                    webView = instance
                    cookieManager.setAcceptThirdPartyCookies(instance, true)

                    instance.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = false
                        userAgentString = BulkImportHelpers.CHROME_MOBILE_USER_AGENT
                        cacheMode = WebSettings.LOAD_DEFAULT
                        loadsImagesAutomatically = false
                        blockNetworkImage = true
                        mediaPlaybackRequiresUserGesture = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    }

                    instance.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val scheme = request?.url?.scheme?.lowercase().orEmpty()
                            return scheme != "http" && scheme != "https"
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            val finishedUrl = url.orEmpty()
                            if (finishedUrl.isBlank() || finishedUrl == "about:blank") return
                            val token = activeToken.get()
                            if (activePageCallback.get() == null) return

                            val host = runCatching { URI(finishedUrl).host?.lowercase().orEmpty() }.getOrDefault("")
                            if (!host.contains("reddit.com")) return

                            val isRss = rssMode.get()
                            val js = if (isRss) buildExtractRssScript() else buildExtractPostsScript()
                            view?.evaluateJavascript(js) { rawResult ->
                                if (activeToken.get() != token) return@evaluateJavascript
                                val cb = activePageCallback.get() ?: return@evaluateJavascript
                                val parsed = if (isRss) {
                                    parseRssExtractionResult(
                                        rawResult = rawResult,
                                        itemCount = cap,
                                        lastMainFrameHttpCode = lastMainFrameHttpCode.get()
                                    )
                                } else {
                                    parsePageExtractionResult(
                                        rawResult = rawResult,
                                        pageUrl = finishedUrl,
                                        lastMainFrameHttpCode = lastMainFrameHttpCode.get()
                                    )
                                }
                                // null means an over18 interstitial was submitted — wait for the next onPageFinished
                                if (parsed != null) {
                                    cb(parsed)
                                }
                            }
                        }

                        override fun onReceivedHttpError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            errorResponse: WebResourceResponse?
                        ) {
                            if (request?.isForMainFrame == true) {
                                val code = errorResponse?.statusCode ?: 0
                                lastMainFrameHttpCode.set(code)
                                if (code == 429) {
                                    activePageCallback.get()?.invoke(PageOutcome.Err("HTTP 429"))
                                }
                            }
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            if (request?.isForMainFrame == true) {
                                activePageCallback.get()?.invoke(PageOutcome.Err("error"))
                            }
                        }

                        override fun onReceivedSslError(
                            view: WebView?,
                            handler: SslErrorHandler?,
                            error: SslError?
                        ) {
                            handler?.cancel()
                            activePageCallback.get()?.invoke(PageOutcome.Err("SSL error"))
                        }
                    }
                }
            }

            suspend fun loadSinglePage(targetUrl: String, isRss: Boolean): PageOutcome? {
                val token = activeToken.incrementAndGet()
                lastMainFrameHttpCode.set(0)
                rssMode.set(isRss)

                val outcome = withTimeoutOrNull(PER_PAGE_TIMEOUT_MS) {
                    withContext(Dispatchers.Main.immediate) {
                        suspendCancellableCoroutine<PageOutcome> { cont ->
                            val completed = AtomicBoolean(false)

                            fun finishOnce(result: PageOutcome) {
                                if (activeToken.get() == token && completed.compareAndSet(false, true)) {
                                    activePageCallback.set(null)
                                    if (cont.isActive) {
                                        cont.resume(result)
                                    }
                                }
                            }

                            cont.invokeOnCancellation {
                                completed.set(true)
                                if (activeToken.get() == token) {
                                    activePageCallback.set(null)
                                }
                            }

                            activePageCallback.set(::finishOnce)
                            try {
                                wv.loadUrl(targetUrl)
                            } catch (_: Throwable) {
                                finishOnce(PageOutcome.Err("error"))
                            }
                        }
                    }
                }
                if (outcome == null) {
                    activePageCallback.set(null)
                }
                return outcome
            }

            val collected = LinkedHashSet<String>()
            val mediaHints = LinkedHashMap<String, DirectMediaHint>()
            val seenDedupKeys = HashSet<String>(existingDedupKeys)
            val countedDuplicateKeys = HashSet<String>()
            val visitedPageUrls = HashSet<String>()
            var skippedDuplicates = 0
            var currentPageUrl: String? = listingUrl
            var lastError: String? = null
            var used429Retry = false

            for (pageIndex in 0 until MAX_PAGES) {
                val pageUrl = currentPageUrl?.trim()?.takeIf { it.isNotEmpty() } ?: break
                if (!visitedPageUrls.add(pageUrl)) break

                var pageOutcome = loadSinglePage(pageUrl, isRss = false)

                if (pageOutcome is PageOutcome.Err && pageOutcome.reason == "HTTP 429" && !used429Retry) {
                    used429Retry = true
                    delay(RATE_LIMIT_429_RETRY_DELAY_MS)
                    pageOutcome = loadSinglePage(pageUrl, isRss = false)

                    if (pageOutcome is PageOutcome.Err &&
                        pageOutcome.reason == "HTTP 429" &&
                        pageIndex == 0 &&
                        !rssFallbackUrl.isNullOrBlank()
                    ) {
                        val rssOutcome = loadSinglePage(rssFallbackUrl, isRss = true)
                        if (rssOutcome is PageOutcome.Ok && rssOutcome.items.isNotEmpty()) {
                            pageOutcome = rssOutcome
                        }
                    }
                }

                if (pageOutcome == null) {
                    if (lastError == null) lastError = "timeout"
                    break
                }

                when (pageOutcome) {
                    is PageOutcome.Err -> {
                        lastError = pageOutcome.reason
                        break
                    }
                    is PageOutcome.Ok -> {
                        for (item in pageOutcome.items) {
                            if (collected.size >= cap) break
                            if (item.isSelf) continue
                            val accepted = if (videosOnly) item.isVideo else (item.isVideo || item.isImage)
                            if (!accepted) continue
                            val normalized = BulkImportHelpers.normalizeRedditPermalink(item.permalink) ?: continue
                            val dedupKey = BulkImportHelpers.dedupKeyForUrl(normalized)
                            if (dedupKey.isNotEmpty() && dedupKey in seenDedupKeys) {
                                if (dedupKey in existingDedupKeys && countedDuplicateKeys.add(dedupKey)) {
                                    skippedDuplicates++
                                }
                                continue
                            }
                            if (dedupKey.isNotEmpty()) {
                                seenDedupKeys.add(dedupKey)
                            }
                            collected.add(normalized)
                            val rewrittenUrl = item.directMediaUrl?.let { raw ->
                                val imgurMp4 = RedditFallbackHelpers.rewriteImgurGifToMp4(raw)
                                when {
                                    imgurMp4 != null -> imgurMp4
                                    item.isVideo && RedditFallbackHelpers.isStaticRedditPreviewUrl(raw) -> null
                                    RedditFallbackHelpers.isDirectRedditCdnUrl(raw) -> raw
                                    else -> null
                                }
                            }
                            if (!rewrittenUrl.isNullOrBlank() || !item.title.isNullOrBlank()) {
                                mediaHints[normalized] = DirectMediaHint(
                                    directMediaUrl = rewrittenUrl,
                                    title = item.title?.take(120)?.takeIf { it.isNotBlank() },
                                    isGif = item.directMediaUrl?.let {
                                        it.lowercase().substringBefore('?').let { p ->
                                            p.endsWith(".gif") || p.endsWith(".gifv")
                                        }
                                    } ?: false
                                )
                            }
                        }

                        if (collected.size >= cap) break

                        val nextUrl = pageOutcome.nextPageUrl?.takeIf { it.isNotBlank() && it !in visitedPageUrls }
                        if (nextUrl == null) break
                        currentPageUrl = nextUrl
                        delay(PAGE_DELAY_MS)
                    }
                }
            }

            when {
                collected.isNotEmpty() -> ListingResult(collected.toList(), null, skippedDuplicates, mediaHints)
                skippedDuplicates > 0 -> ListingResult(emptyList(), null, skippedDuplicates, mediaHints)
                lastError != null -> ListingResult(emptyList(), lastError, skippedDuplicates, mediaHints)
                else -> ListingResult(emptyList(), "0 posts", skippedDuplicates, mediaHints)
            }
        } catch (_: Throwable) {
            ListingResult(emptyList(), "error")
        } finally {
            activeToken.incrementAndGet()
            activePageCallback.set(null)
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                runCatching {
                    webView?.apply {
                        stopLoading()
                        loadUrl("about:blank")
                        clearHistory()
                        removeAllViews()
                        destroy()
                    }
                }
                webView = null
            }
        }
    }

    private fun injectRedditCookies(
        cookieManager: CookieManager,
        savedCookiesText: String?
    ) {
        runCatching {
            val baseUrl = "https://${RedditFallbackHelpers.OLD_REDDIT_HOST}"
            cookieManager.setCookie(baseUrl, "over18=1; Path=/")
            cookieManager.setCookie(baseUrl, "over18=1; Domain=.reddit.com; Path=/")

            if (!savedCookiesText.isNullOrBlank()) {
                val merged = LinkedHashMap<String, String>()
                RedditFallbackHelpers.parseNetscapeCookiesForHost(
                    savedCookiesText,
                    RedditFallbackHelpers.OLD_REDDIT_HOST
                ).forEach { (name, value) -> merged[name] = value }
                RedditFallbackHelpers.parseNetscapeCookiesForHost(
                    savedCookiesText,
                    "www.reddit.com"
                ).forEach { (name, value) -> merged.putIfAbsent(name, value) }

                for ((name, value) in merged) {
                    if (name.equals("over18", ignoreCase = true)) continue
                    cookieManager.setCookie(
                        baseUrl,
                        "$name=$value; Domain=.reddit.com; Path=/; Secure"
                    )
                }
            }
            cookieManager.flush()
        }
    }

    private fun buildExtractPostsScript(): String = """
        (function() {
          try {
            var path = (location.pathname || '').toLowerCase();
            if (path.indexOf('/login') === 0 || path.indexOf('/account/login') === 0) {
              return JSON.stringify({ status: 'login', items: [], nextUrl: '' });
            }
            var over18Btn = document.querySelector(
              'form[action*="over18"] button[value="yes"], ' +
              'form[action*="over18"] input[type="submit"][value="yes"], ' +
              'button[name="over18"][value="yes"]'
            );
            var over18Form = (path.indexOf('/over18') === 0)
              ? (document.querySelector('form[action*="over18"]') || document.querySelector('form'))
              : null;
            if ((over18Btn || over18Form) && !window.__rvOver18Submitted) {
              window.__rvOver18Submitted = true;
              if (over18Btn) {
                over18Btn.click();
              } else {
                over18Form.submit();
              }
              return JSON.stringify({ status: 'over18', items: [], nextUrl: '' });
            }
            var nextEl = document.querySelector('span.next-button a[href]');
            var nextUrl = nextEl ? (nextEl.href || nextEl.getAttribute('href') || '') : '';
            var nodes = document.querySelectorAll('div.thing[data-permalink]');
            if (!nodes || nodes.length === 0) {
              var bodyText = ((document.body && document.body.innerText) || '').slice(0, 1200).toLowerCase();
              if (bodyText.indexOf('blocked by network security') !== -1 ||
                  bodyText.indexOf('whoa there, pardner') !== -1 ||
                  bodyText.indexOf('prove your humanity') !== -1) {
                return JSON.stringify({ status: 'blocked', items: [], nextUrl: '' });
              }
              return JSON.stringify({ status: 'empty', items: [], nextUrl: nextUrl });
            }
            var items = [];
            for (var i = 0; i < nodes.length; i++) {
              var el = nodes[i];
              if (el.classList.contains('stickied') ||
                  el.classList.contains('promoted') ||
                  el.classList.contains('promotedlink') ||
                  el.getAttribute('data-promoted') === 'true') {
                continue;
              }
              var rawPermalink = el.getAttribute('data-permalink') || '';
              if (!rawPermalink) continue;
              var permalink = (rawPermalink.indexOf('http://') === 0 || rawPermalink.indexOf('https://') === 0)
                ? rawPermalink
                : ('https://www.reddit.com' + (rawPermalink.charAt(0) === '/' ? '' : '/') + rawPermalink);
              var titleAnchor = el.querySelector('a.title');
              var url = el.getAttribute('data-url') || (titleAnchor ? (titleAnchor.getAttribute('href') || '') : '');
              var domain = (el.getAttribute('data-domain') || '').toLowerCase();
              var lowerUrl = url.toLowerCase();
              var cleanUrl = lowerUrl.split('?')[0].split('#')[0];
              var isSelf = el.classList.contains('self') || domain.indexOf('self.') === 0;
              var postHint = (el.getAttribute('data-post-hint') || '').toLowerCase();
              var expandoEl = el.querySelector('.expando');
              var cachedHtml = (expandoEl ? (expandoEl.getAttribute('data-cachedhtml') || '') : '').toLowerCase();
              var hasAnimatedQuery = /[?&]format=(mp4|webm|gif)(?:&|$)/.test(lowerUrl);
              var hasImgurVideo = (
                domain.indexOf('i.imgur.com') !== -1 &&
                /\.(gifv|mp4|webm|gif)$/.test(cleanUrl)
              );
              var hasCachedVideo = (
                cachedHtml.indexOf('<video') !== -1 ||
                cachedHtml.indexOf('reddit_video_preview') !== -1 ||
                cachedHtml.indexOf('v.redd.it') !== -1 ||
                cachedHtml.indexOf('redgifs.com') !== -1 ||
                cachedHtml.indexOf('gfycat.com') !== -1 ||
                cachedHtml.indexOf('animatedimage') !== -1 ||
                /\.(mp4|webm|gifv)(\?|"|'|&|$)/.test(cachedHtml) ||
                /[?&]format=(mp4|webm|gif)(?:&|"|'|$)/.test(cachedHtml)
              );
              var isVideo = (
                domain.indexOf('v.redd.it') !== -1 ||
                domain.indexOf('redgifs.com') !== -1 ||
                domain.indexOf('redgifs') !== -1 ||
                domain.indexOf('gfycat.com') !== -1 ||
                domain.indexOf('gfycat') !== -1 ||
                cleanUrl.indexOf('v.redd.it') !== -1 ||
                cleanUrl.indexOf('redgifs.com') !== -1 ||
                cleanUrl.indexOf('gfycat.com') !== -1 ||
                hasImgurVideo ||
                hasAnimatedQuery ||
                /\.(mp4|mov|webm|gifv|gif)$/.test(cleanUrl) ||
                postHint === 'hosted:video' ||
                postHint === 'rich:video' ||
                el.getAttribute('data-type') === 'video' ||
                el.getAttribute('data-is-video') === 'true' ||
                el.querySelector('.expando-button.video') !== null ||
                el.querySelector('video, source[type*="video"]') !== null ||
                hasCachedVideo
              );
              var isImage = (
                domain === 'i.redd.it' ||
                domain === 'i.imgur.com' ||
                cleanUrl.indexOf('/gallery/') !== -1 ||
                /\.(jpg|jpeg|png|webp|heic)$/.test(cleanUrl)
              );
              var titleText = titleAnchor ? ((titleAnchor.innerText || titleAnchor.textContent || '').trim()) : '';
              items.push({
                permalink: permalink,
                url: url,
                title: titleText.slice(0, 120),
                isVideo: isVideo,
                isImage: isImage,
                isSelf: isSelf
              });
            }
            return JSON.stringify({ status: 'ok', items: items, nextUrl: nextUrl });
          } catch (e) {
            return JSON.stringify({ status: 'error', items: [], nextUrl: '' });
          }
        })();
    """.trimIndent()

    private fun parsePageExtractionResult(
        rawResult: String?,
        pageUrl: String,
        lastMainFrameHttpCode: Int
    ): PageOutcome? {
        if (rawResult.isNullOrBlank() || rawResult == "null") {
            return PageOutcome.Err("0 posts")
        }

        val jsonText = runCatching {
            val tok = JSONTokener(rawResult).nextValue()
            tok as? String ?: rawResult
        }.getOrDefault(rawResult)

        val root = runCatching { JSONObject(jsonText) }.getOrNull()
            ?: return PageOutcome.Err("error")

        when (root.optString("status")) {
            // Wait for the next onPageFinished after submitting the over18 interstitial form
            "over18" -> return null
            "login" -> return PageOutcome.Err("login")
            "blocked" -> {
                val label = if (lastMainFrameHttpCode > 0) "HTTP $lastMainFrameHttpCode" else "blocked"
                return PageOutcome.Err(label)
            }
            "error" -> return PageOutcome.Err("error")
            "empty" -> {
                val label = if (lastMainFrameHttpCode in 400..599) "HTTP $lastMainFrameHttpCode" else "0 posts"
                return PageOutcome.Err(label)
            }
        }

        val itemsArray = root.optJSONArray("items")
        val items = if (itemsArray != null) {
            buildList {
                for (i in 0 until itemsArray.length()) {
                    val obj = itemsArray.optJSONObject(i) ?: continue
                    val permalink = obj.optString("permalink").trim()
                    if (permalink.isEmpty()) continue
                    val rawMediaUrl = obj.optString("url")
                        .let(RedditFallbackHelpers::unescapeHtmlAndJson)
                        .trim()
                        .takeIf { RedditFallbackHelpers.isDirectRedditCdnUrl(it) }
                    val rawTitle = obj.optString("title").trim().take(120).takeIf { it.isNotEmpty() }
                    add(
                        ParsedItem(
                            permalink = permalink,
                            isVideo = obj.optBoolean("isVideo", false),
                            isImage = obj.optBoolean("isImage", false),
                            isSelf = obj.optBoolean("isSelf", false),
                            directMediaUrl = rawMediaUrl,
                            title = rawTitle
                        )
                    )
                }
            }
        } else {
            emptyList()
        }

        val nextPageUrl = resolveNextPageUrl(pageUrl, root.optString("nextUrl"))
        return PageOutcome.Ok(items, nextPageUrl)
    }

    private fun resolveNextPageUrl(baseUrl: String, rawNextUrl: String?): String? {
        val cleaned = rawNextUrl?.let { RedditFallbackHelpers.unescapeHtmlAndJson(it).trim() }
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        return runCatching {
            val baseUri = URI(baseUrl)
            val resolvedUri = if (cleaned.startsWith("http://", true) || cleaned.startsWith("https://", true)) {
                URI(cleaned)
            } else {
                baseUri.resolve(cleaned)
            }
            val host = resolvedUri.host?.lowercase().orEmpty()
            if (!host.contains("reddit.com")) return null
            val urlStr = resolvedUri.toString()
            if (urlStr.startsWith("http://", true)) {
                "https://" + urlStr.substring(7)
            } else {
                urlStr
            }
        }.getOrNull()
    }

    private fun buildExtractRssScript(): String = """
        (function() {
          try {
            var xml = '';
            if (document.documentElement) {
              xml = document.documentElement.outerHTML || document.documentElement.textContent || '';
            }
            if (!xml && document.body) {
              xml = document.body.innerText || document.body.textContent || '';
            }
            return JSON.stringify({ xml: xml });
          } catch (e) {
            return JSON.stringify({ xml: '' });
          }
        })();
    """.trimIndent()

    private fun parseRssExtractionResult(
        rawResult: String?,
        itemCount: Int,
        lastMainFrameHttpCode: Int
    ): PageOutcome {
        if (lastMainFrameHttpCode == 429) {
            return PageOutcome.Err("HTTP 429")
        }
        if (rawResult.isNullOrBlank() || rawResult == "null") {
            return PageOutcome.Err(if (lastMainFrameHttpCode in 400..599) "HTTP $lastMainFrameHttpCode" else "0 posts")
        }
        val jsonText = runCatching {
            val tok = JSONTokener(rawResult).nextValue()
            tok as? String ?: rawResult
        }.getOrDefault(rawResult)
        val xml = runCatching { JSONObject(jsonText).optString("xml") }.getOrDefault("")
        if (xml.isBlank()) {
            return PageOutcome.Err(if (lastMainFrameHttpCode in 400..599) "HTTP $lastMainFrameHttpCode" else "0 posts")
        }
        val links = BulkImportHelpers.parseRedditRssPermalinks(xml, itemCount)
        if (links.isEmpty()) {
            return PageOutcome.Err(if (lastMainFrameHttpCode in 400..599) "HTTP $lastMainFrameHttpCode" else "0 posts")
        }
        val items = links.map { permalink ->
            ParsedItem(
                permalink = permalink,
                isVideo = true,
                isImage = true,
                isSelf = false
            )
        }
        return PageOutcome.Ok(items, nextPageUrl = null)
    }
}
