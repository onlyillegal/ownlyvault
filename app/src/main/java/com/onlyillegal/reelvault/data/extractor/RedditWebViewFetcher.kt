package com.onlyillegal.reelvault.data.extractor

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.SslError
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CancellationException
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
 * Paginates across up to [MAX_PAGES] pages using `span.next-button a[href]` with a hard
 * [SOURCE_TIMEOUT_MS] wall-clock cap per subreddit, immediate 2-strike HTTP 429 bailout,
 * and guaranteed continuation resumption (including XML/RSS downloads, redirects, and
 * renderer crashes).
 * Never logs, prints, or exposes cookie values.
 */
object RedditWebViewFetcher {

    private const val PER_PAGE_TIMEOUT_MS = 12_000L
    private const val RSS_TIMEOUT_MS = 7_000L
    private const val SOURCE_TIMEOUT_MS = 40_000L
    private const val MAX_PAGES = 8
    private const val PAGE_DELAY_MS = 1_200L
    private const val RATE_LIMIT_429_RETRY_DELAY_MS = 4_000L
    private const val MAX_429_HITS_PER_SOURCE = 2
    private val REDDIT_COOKIE_ORIGINS = listOf(
        "https://${RedditFallbackHelpers.OLD_REDDIT_HOST}",
        "https://www.reddit.com",
        "https://reddit.com"
    )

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
        val sourceDeadlineMs = SystemClock.elapsedRealtime() + SOURCE_TIMEOUT_MS
        var webView: WebView? = null
        var cookieBackup: Map<String, List<Pair<String, String>>>? = null
        val activeToken = AtomicInteger(0)
        val lastMainFrameHttpCode = AtomicInteger(0)
        val rssMode = AtomicBoolean(false)
        val activePageCallback = AtomicReference<((PageOutcome) -> Unit)?>(null)

        fun remainingBudgetMs(): Long = sourceDeadlineMs - SystemClock.elapsedRealtime()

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

                    // Ensure XML/RSS feeds that WebView attempts to download never hang the continuation
                    instance.setDownloadListener { _, _, _, _, _ ->
                        activePageCallback.get()?.invoke(PageOutcome.Err("download"))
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
                            val cbAtStart = activePageCallback.get() ?: return

                            if (lastMainFrameHttpCode.get() == 429) {
                                cbAtStart(PageOutcome.Err("HTTP 429"))
                                return
                            }

                            val host = runCatching { URI(finishedUrl).host?.lowercase().orEmpty() }.getOrDefault("")
                            if (!host.contains("reddit.com")) {
                                cbAtStart(PageOutcome.Err("redirect"))
                                return
                            }

                            val isRss = rssMode.get()
                            val js = if (isRss) buildExtractRssScript() else buildExtractPostsScript()
                            val targetView = view ?: run {
                                cbAtStart(PageOutcome.Err("error"))
                                return
                            }
                            try {
                                targetView.evaluateJavascript(js) { rawResult ->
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
                            } catch (_: Throwable) {
                                cbAtStart(PageOutcome.Err("error"))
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
                                if (code == 429 || code == 404 || code >= 500) {
                                    activePageCallback.get()?.invoke(PageOutcome.Err("HTTP $code"))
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

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?
                        ): Boolean {
                            activePageCallback.get()?.invoke(PageOutcome.Err("renderer gone"))
                            return true
                        }
                    }
                }
            }

            suspend fun loadSinglePage(
                targetUrl: String,
                isRss: Boolean,
                timeoutMs: Long,
                noCache: Boolean = false
            ): PageOutcome? {
                if (timeoutMs <= 500L) return null
                val token = activeToken.incrementAndGet()
                lastMainFrameHttpCode.set(0)
                rssMode.set(isRss)

                val outcome = withTimeoutOrNull(timeoutMs) {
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
                                if (noCache) {
                                    wv.loadUrl(targetUrl, mapOf("Cache-Control" to "no-cache"))
                                } else {
                                    wv.loadUrl(targetUrl)
                                }
                            } catch (_: Throwable) {
                                finishOnce(PageOutcome.Err("error"))
                            }
                        }
                    }
                }
                if (outcome == null) {
                    activeToken.incrementAndGet()
                    activePageCallback.set(null)
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        runCatching { wv.stopLoading() }
                    }
                    val httpCode = lastMainFrameHttpCode.get()
                    if (httpCode in 400..599) {
                        return PageOutcome.Err("HTTP $httpCode")
                    }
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
            var http429Hits = 0
            var used429Retry = false
            var used403CleanCookieRetry = false

            for (pageIndex in 0 until MAX_PAGES) {
                val remainingBeforePage = remainingBudgetMs()
                if (remainingBeforePage <= 1_000L) {
                    if (lastError == null) lastError = "timeout"
                    break
                }

                val pageUrl = currentPageUrl?.trim()?.takeIf { it.isNotEmpty() } ?: break
                if (!visitedPageUrls.add(pageUrl)) break

                var pageOutcome = loadSinglePage(
                    targetUrl = pageUrl,
                    isRss = false,
                    timeoutMs = minOf(PER_PAGE_TIMEOUT_MS, remainingBeforePage)
                )

                // If saved reddit.com cookies cause HTTP 403, retry once with only over18=1; Path=/
                // without touching SecureCookieStore or logging any cookie values.
                if (pageOutcome is PageOutcome.Err && pageOutcome.reason == "HTTP 403" && !used403CleanCookieRetry) {
                    val remainingFor403 = remainingBudgetMs()
                    val hasSaved = withContext(Dispatchers.Main.immediate) {
                        hasSavedRedditCookies(CookieManager.getInstance(), savedCookiesText)
                    }
                    if (hasSaved && remainingFor403 > 2_000L) {
                        used403CleanCookieRetry = true
                        withContext(Dispatchers.Main.immediate) {
                            val cm = CookieManager.getInstance()
                            if (cookieBackup == null) {
                                cookieBackup = snapshotRedditCookies(cm)
                            }
                            clearRedditCookiesToOver18Only(cm, savedCookiesText)
                        }
                        val remainingAfterClear = remainingBudgetMs()
                        if (remainingAfterClear > 1_000L) {
                            pageOutcome = loadSinglePage(
                                targetUrl = pageUrl,
                                isRss = false,
                                timeoutMs = minOf(PER_PAGE_TIMEOUT_MS, remainingAfterClear),
                                noCache = true
                            )
                        }
                    }
                }

                if (pageOutcome is PageOutcome.Err && pageOutcome.reason == "HTTP 429") {
                    http429Hits++
                    if (http429Hits >= MAX_429_HITS_PER_SOURCE || used429Retry) {
                        lastError = "HTTP 429"
                        break
                    }

                    used429Retry = true
                    val remainingForRetry = remainingBudgetMs()
                    if (remainingForRetry <= 3_000L) {
                        lastError = "HTTP 429"
                        break
                    }
                    val retryDelayMs = minOf(
                        RATE_LIMIT_429_RETRY_DELAY_MS,
                        (remainingForRetry - 2_000L).coerceAtLeast(500L)
                    )
                    delay(retryDelayMs)

                    val remainingAfterDelay = remainingBudgetMs()
                    if (remainingAfterDelay <= 1_000L) {
                        lastError = "HTTP 429"
                        break
                    }
                    pageOutcome = loadSinglePage(
                        targetUrl = pageUrl,
                        isRss = false,
                        timeoutMs = minOf(PER_PAGE_TIMEOUT_MS, remainingAfterDelay)
                    )

                    if (pageOutcome is PageOutcome.Err && pageOutcome.reason == "HTTP 429") {
                        http429Hits++
                        // Only try RSS fallback once on page 0 when nothing has been collected yet
                        val remainingForRss = remainingBudgetMs()
                        if (pageIndex == 0 &&
                            collected.isEmpty() &&
                            !rssFallbackUrl.isNullOrBlank() &&
                            remainingForRss >= 2_500L
                        ) {
                            val rssOutcome = loadSinglePage(
                                targetUrl = rssFallbackUrl,
                                isRss = true,
                                timeoutMs = minOf(RSS_TIMEOUT_MS, remainingForRss)
                            )
                            if (rssOutcome is PageOutcome.Ok && rssOutcome.items.isNotEmpty()) {
                                pageOutcome = rssOutcome
                            }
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
                        if (http429Hits >= MAX_429_HITS_PER_SOURCE) break

                        val nextUrl = pageOutcome.nextPageUrl?.takeIf { it.isNotBlank() && it !in visitedPageUrls }
                        if (nextUrl == null) break
                        val remainingForNext = remainingBudgetMs()
                        if (remainingForNext <= PAGE_DELAY_MS + 1_500L) {
                            if (collected.isEmpty() && lastError == null) lastError = "timeout"
                            break
                        }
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
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ListingResult(emptyList(), "error")
        } finally {
            activeToken.incrementAndGet()
            activePageCallback.set(null)
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                cookieBackup?.let { backup ->
                    runCatching { restoreRedditCookies(CookieManager.getInstance(), backup) }
                    cookieBackup = null
                }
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

    private fun hasSavedRedditCookies(
        cookieManager: CookieManager,
        savedCookiesText: String?
    ): Boolean {
        if (!savedCookiesText.isNullOrBlank()) {
            val hasOld = RedditFallbackHelpers.parseNetscapeCookiesForHost(
                savedCookiesText,
                RedditFallbackHelpers.OLD_REDDIT_HOST
            ).any { (name, _) -> !name.equals("over18", ignoreCase = true) }
            val hasWww = RedditFallbackHelpers.parseNetscapeCookiesForHost(
                savedCookiesText,
                "www.reddit.com"
            ).any { (name, _) -> !name.equals("over18", ignoreCase = true) }
            if (hasOld || hasWww) return true
        }
        return runCatching {
            REDDIT_COOKIE_ORIGINS.any { origin ->
                cookieManager.getCookie(origin).orEmpty()
                    .split(';')
                    .map { it.trim() }
                    .filter { it.contains('=') }
                    .any { pair ->
                        val name = pair.substringBefore('=').trim()
                        name.isNotEmpty() && !name.equals("over18", ignoreCase = true)
                    }
            }
        }.getOrDefault(false)
    }

    private fun snapshotRedditCookies(cookieManager: CookieManager): Map<String, List<Pair<String, String>>> {
        val out = LinkedHashMap<String, List<Pair<String, String>>>()
        runCatching {
            for (origin in REDDIT_COOKIE_ORIGINS) {
                val pairs = cookieManager.getCookie(origin).orEmpty()
                    .split(';')
                    .map { it.trim() }
                    .filter { it.contains('=') }
                    .map { entry ->
                        val name = entry.substringBefore('=').trim()
                        val value = entry.substringAfter('=')
                        name to value
                    }
                    .filter { (name, _) -> name.isNotEmpty() }
                if (pairs.isNotEmpty()) {
                    out[origin] = pairs
                }
            }
        }
        return out
    }

    private fun clearRedditCookiesToOver18Only(
        cookieManager: CookieManager,
        savedCookiesText: String?
    ) {
        runCatching {
            val names = LinkedHashSet<String>()
            for (origin in REDDIT_COOKIE_ORIGINS) {
                cookieManager.getCookie(origin).orEmpty()
                    .split(';')
                    .map { it.trim() }
                    .filter { it.contains('=') }
                    .forEach { entry ->
                        val name = entry.substringBefore('=').trim()
                        if (name.isNotEmpty() && !name.equals("over18", ignoreCase = true)) {
                            names.add(name)
                        }
                    }
            }
            if (!savedCookiesText.isNullOrBlank()) {
                listOf(RedditFallbackHelpers.OLD_REDDIT_HOST, "www.reddit.com").forEach { host ->
                    RedditFallbackHelpers.parseNetscapeCookiesForHost(savedCookiesText, host)
                        .forEach { (name, _) ->
                            if (name.isNotEmpty() && !name.equals("over18", ignoreCase = true)) {
                                names.add(name)
                            }
                        }
                }
            }
            val expireSuffixes = listOf(
                "Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/",
                "Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/; Secure",
                "Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=.reddit.com; Path=/",
                "Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=.reddit.com; Path=/; Secure"
            )
            for (name in names) {
                for (origin in REDDIT_COOKIE_ORIGINS) {
                    for (suffix in expireSuffixes) {
                        cookieManager.setCookie(origin, "$name=; $suffix")
                    }
                }
            }
            cookieManager.setCookie("https://${RedditFallbackHelpers.OLD_REDDIT_HOST}", "over18=1; Path=/")
            cookieManager.flush()
        }
    }

    private fun restoreRedditCookies(
        cookieManager: CookieManager,
        backup: Map<String, List<Pair<String, String>>>
    ) {
        runCatching {
            for ((origin, pairs) in backup) {
                for ((name, value) in pairs) {
                    cookieManager.setCookie(origin, "$name=$value; Domain=.reddit.com; Path=/; Secure")
                }
            }
            cookieManager.flush()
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
                domain.indexOf('imgur.com') !== -1 &&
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
                domain === 'imgur.com' ||
                domain.indexOf('.imgur.com') !== -1 ||
                domain === 'preview.redd.it' ||
                cleanUrl.indexOf('/gallery/') !== -1 ||
                cleanUrl.indexOf('reddit.com/media') !== -1 ||
                cleanUrl.indexOf('i.redd.it') !== -1 ||
                cleanUrl.indexOf('i.imgur.com') !== -1 ||
                postHint === 'image' ||
                el.getAttribute('data-is-gallery') === 'true' ||
                el.querySelector('.expando-button.image') !== null ||
                cachedHtml.indexOf('i.redd.it') !== -1 ||
                cachedHtml.indexOf('i.imgur.com') !== -1 ||
                cachedHtml.indexOf('preview.redd.it') !== -1 ||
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
            var viewerNode = document.getElementById('webkit-xml-viewer-source-xml');
            var xml = viewerNode ? (viewerNode.innerHTML || viewerNode.textContent || '') : '';
            var text = (document.body && (document.body.innerText || document.body.textContent)) || '';
            if (!xml && document.documentElement) {
              xml = document.documentElement.outerHTML || document.documentElement.textContent || '';
            }
            return JSON.stringify({ xml: xml, text: text });
          } catch (e) {
            return JSON.stringify({ xml: '', text: '' });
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
        val obj = runCatching { JSONObject(jsonText) }.getOrNull()
        val xml = obj?.optString("xml").orEmpty()
        val text = obj?.optString("text").orEmpty()
        val links = sequenceOf(
            xml,
            RedditFallbackHelpers.unescapeHtmlAndJson(xml),
            text,
            RedditFallbackHelpers.unescapeHtmlAndJson(text)
        ).firstNotNullOfOrNull { candidate ->
            if (candidate.isBlank()) null
            else BulkImportHelpers.parseRedditRssPermalinks(candidate, itemCount).takeIf { it.isNotEmpty() }
        }.orEmpty()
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
