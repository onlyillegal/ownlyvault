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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Lightweight off-screen headless WebView fallback for Bulk Import subreddit listings
 * on old.reddit.com when OkHttp receives HTTP 403 / 429 / HTML block pages.
 * Never logs, prints, or exposes cookie values.
 */
object RedditWebViewFetcher {

    private const val TIMEOUT_MS = 15_000L

    data class ListingResult(
        val permalinks: List<String>,
        val error: String?
    )

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetchSubredditPermalinks(
        context: Context,
        listingUrl: String,
        savedCookiesText: String?,
        itemCount: Int,
        videosOnly: Boolean
    ): ListingResult {
        val cap = itemCount.coerceIn(BulkImportHelpers.MIN_ITEM_COUNT, BulkImportHelpers.MAX_ITEM_COUNT)
        var webView: WebView? = null

        return try {
            val result = withTimeoutOrNull(TIMEOUT_MS) {
                withContext(Dispatchers.Main.immediate) {
                    suspendCancellableCoroutine<ListingResult> { cont ->
                        val completed = AtomicBoolean(false)
                        var lastMainFrameHttpCode = 0

                        fun finishOnce(outcome: ListingResult) {
                            if (completed.compareAndSet(false, true) && cont.isActive) {
                                cont.resume(outcome)
                            }
                        }

                        cont.invokeOnCancellation {
                            completed.set(true)
                        }

                        try {
                            val appContext = context.applicationContext
                            val cookieManager = CookieManager.getInstance()
                            cookieManager.setAcceptCookie(true)
                            injectRedditCookies(cookieManager, savedCookiesText)

                            val wv = WebView(appContext)
                            webView = wv
                            cookieManager.setAcceptThirdPartyCookies(wv, true)

                            wv.settings.apply {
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

                            wv.webViewClient = object : WebViewClient() {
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
                                    if (completed.get()) return

                                    val host = runCatching { URI(finishedUrl).host?.lowercase().orEmpty() }.getOrDefault("")
                                    if (!host.contains("reddit.com")) return

                                    val js = buildExtractPostsScript()
                                    view?.evaluateJavascript(js) { rawResult ->
                                        if (completed.get()) return@evaluateJavascript
                                        handleExtractionResult(
                                            rawResult = rawResult,
                                            cap = cap,
                                            videosOnly = videosOnly,
                                            lastMainFrameHttpCode = lastMainFrameHttpCode,
                                            onDone = ::finishOnce
                                        )
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    errorResponse: WebResourceResponse?
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        lastMainFrameHttpCode = errorResponse?.statusCode ?: 0
                                    }
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        finishOnce(ListingResult(emptyList(), "error"))
                                    }
                                }

                                override fun onReceivedSslError(
                                    view: WebView?,
                                    handler: SslErrorHandler?,
                                    error: SslError?
                                ) {
                                    handler?.cancel()
                                    finishOnce(ListingResult(emptyList(), "SSL error"))
                                }
                            }

                            wv.loadUrl(listingUrl)
                        } catch (_: Throwable) {
                            finishOnce(ListingResult(emptyList(), "error"))
                        }
                    }
                }
            }
            result ?: ListingResult(emptyList(), "timeout")
        } catch (_: Throwable) {
            ListingResult(emptyList(), "error")
        } finally {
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
              return JSON.stringify({ status: 'login', items: [] });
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
              return JSON.stringify({ status: 'over18', items: [] });
            }
            var nodes = document.querySelectorAll('div.thing[data-permalink]');
            if (!nodes || nodes.length === 0) {
              var bodyText = ((document.body && document.body.innerText) || '').slice(0, 1200).toLowerCase();
              if (bodyText.indexOf('blocked by network security') !== -1 ||
                  bodyText.indexOf('whoa there, pardner') !== -1 ||
                  bodyText.indexOf('prove your humanity') !== -1) {
                return JSON.stringify({ status: 'blocked', items: [] });
              }
              return JSON.stringify({ status: 'empty', items: [] });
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
              var url = el.getAttribute('data-url') || '';
              var domain = (el.getAttribute('data-domain') || '').toLowerCase();
              var cleanUrl = url.split('?')[0].split('#')[0].toLowerCase();
              var isSelf = el.classList.contains('self') || domain.indexOf('self.') === 0;
              var isVideo = (
                domain.indexOf('v.redd.it') !== -1 ||
                domain.indexOf('redgifs') !== -1 ||
                domain.indexOf('gfycat') !== -1 ||
                cleanUrl.indexOf('redgifs.com') !== -1 ||
                cleanUrl.indexOf('v.redd.it') !== -1 ||
                /\.(mp4|mov|webm|gifv|gif)$/.test(cleanUrl) ||
                el.getAttribute('data-type') === 'video' ||
                el.getAttribute('data-is-video') === 'true' ||
                el.querySelector('.expando-button.video') !== null
              );
              var isImage = (
                domain === 'i.redd.it' ||
                domain === 'i.imgur.com' ||
                cleanUrl.indexOf('/gallery/') !== -1 ||
                /\.(jpg|jpeg|png|webp|heic)$/.test(cleanUrl)
              );
              items.push({
                permalink: permalink,
                url: url,
                isVideo: isVideo,
                isImage: isImage,
                isSelf: isSelf
              });
            }
            return JSON.stringify({ status: 'ok', items: items });
          } catch (e) {
            return JSON.stringify({ status: 'error', items: [] });
          }
        })();
    """.trimIndent()

    private fun handleExtractionResult(
        rawResult: String?,
        cap: Int,
        videosOnly: Boolean,
        lastMainFrameHttpCode: Int,
        onDone: (ListingResult) -> Unit
    ) {
        if (rawResult.isNullOrBlank() || rawResult == "null") {
            onDone(ListingResult(emptyList(), "0 posts"))
            return
        }

        val jsonText = runCatching {
            val tok = JSONTokener(rawResult).nextValue()
            tok as? String ?: rawResult
        }.getOrDefault(rawResult)

        val root = runCatching { JSONObject(jsonText) }.getOrNull()
        if (root == null) {
            onDone(ListingResult(emptyList(), "error"))
            return
        }

        when (root.optString("status")) {
            // Wait for the next onPageFinished after submitting the over18 interstitial form
            "over18" -> return
            "login" -> {
                onDone(ListingResult(emptyList(), "login"))
                return
            }
            "blocked" -> {
                val label = if (lastMainFrameHttpCode > 0) "HTTP $lastMainFrameHttpCode" else "blocked"
                onDone(ListingResult(emptyList(), label))
                return
            }
            "error" -> {
                onDone(ListingResult(emptyList(), "error"))
                return
            }
            "empty" -> {
                val label = if (lastMainFrameHttpCode in 400..599) "HTTP $lastMainFrameHttpCode" else "0 posts"
                onDone(ListingResult(emptyList(), label))
                return
            }
        }

        val items = root.optJSONArray("items")
        if (items == null || items.length() == 0) {
            onDone(ListingResult(emptyList(), "0 posts"))
            return
        }

        val collected = LinkedHashSet<String>()
        for (i in 0 until items.length()) {
            if (collected.size >= cap) break
            val obj = items.optJSONObject(i) ?: continue
            if (obj.optBoolean("isSelf", false)) continue
            val isVideo = obj.optBoolean("isVideo", false)
            val isImage = obj.optBoolean("isImage", false)
            val accepted = if (videosOnly) isVideo else (isVideo || isImage)
            if (!accepted) continue
            val normalized = BulkImportHelpers.normalizeRedditPermalink(obj.optString("permalink"))
            if (normalized != null) {
                collected.add(normalized)
            }
        }

        if (collected.isEmpty()) {
            onDone(ListingResult(emptyList(), "0 posts"))
        } else {
            onDone(ListingResult(collected.toList(), null))
        }
    }
}
