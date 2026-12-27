package com.onlyillegal.reelvault.ui.screens

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.onlyillegal.reelvault.data.db.VaultCategory
import com.onlyillegal.reelvault.data.extractor.UrlUtils
import com.onlyillegal.reelvault.ui.components.FormatUtils
import com.onlyillegal.reelvault.ui.components.LocalGlassConfig
import com.onlyillegal.reelvault.ui.theme.VaultColors
import com.onlyillegal.reelvault.ui.theme.VaultShapes
import com.onlyillegal.reelvault.ui.theme.bounceClick
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val MAX_DETECTED_STREAMS = 30
private const val DEFAULT_START_URL = "https://www.google.com"

data class DetectedStream(
    val url: String,
    val cleanUrl: String,
    val badge: String, // YT / MP4 / HLS / DASH / WEBM
    val host: String,
    val filename: String,
    val score: Int = 0,
    val isYouTubePage: Boolean = false,
    val isFromVideoElement: Boolean = false,
    val isPlaying: Boolean = false,
    val durationSec: Double = 0.0,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val readyState: Int = 0,
    val area: Double = 0.0,
    val isVisible: Boolean = false,
    val hintText: String = ""
)

internal fun loadAdblockHosts(context: Context): HashSet<String> {
    val hosts = HashSet<String>(256)
    runCatching {
        context.assets.open("adblock_hosts.txt").bufferedReader().useLines { lines ->
            lines.forEach { raw ->
                val domain = raw.trim().lowercase().removeSuffix(".")
                if (domain.isNotEmpty()) {
                    hosts.add(domain)
                }
            }
        }
    }
    return hosts
}

internal fun isBlockedAdHost(host: String?, blocklist: Set<String>): Boolean {
    if (host.isNullOrBlank() || blocklist.isEmpty()) return false
    var candidate = host.trim().lowercase().removeSuffix(".")
    while (candidate.contains('.')) {
        if (candidate in blocklist) return true
        candidate = candidate.substringAfter('.')
    }
    return false
}

private fun isYouTubeHost(host: String?): Boolean {
    if (host.isNullOrBlank()) return false
    val h = host.trim().lowercase().removeSuffix(".")
    return h == "youtube.com" || h.endsWith(".youtube.com") || h == "youtu.be"
}

private fun isYouTubeAdRequest(host: String?, lowerUrl: String): Boolean {
    val h = host?.trim()?.lowercase()?.removeSuffix(".").orEmpty()
    if (h == "googleads.g.doubleclick.net" ||
        h == "static.doubleclick.net" ||
        h == "ad.youtube.com" ||
        h.endsWith(".googleads.g.doubleclick.net") ||
        h.endsWith(".ad.youtube.com")
    ) {
        return true
    }
    return lowerUrl.contains("/pagead/") ||
        lowerUrl.contains("/api/stats/ads") ||
        lowerUrl.contains("/youtubei/v1/player/ad_break") ||
        lowerUrl.contains("/ptracking")
}

private fun isBlockedAdPath(lowerUrl: String): Boolean {
    val adPathPatterns = listOf(
        "/ads/", "/adserver", "/popunder", "/vast", "/vpaid", "/prebid", "pagead"
    )
    return adPathPatterns.any { lowerUrl.contains(it) }
}

private fun isTemplateOrPlaceholderUrl(rawUrl: String): Boolean {
    val lower = rawUrl.lowercase()
    return lower.contains("_tpl_") ||
        lower.contains("_tpl.") ||
        lower.contains("tpl_") ||
        lower.contains("{") ||
        lower.contains("}") ||
        lower.contains("%7b") ||
        lower.contains("%7d") ||
        lower.contains("\${") ||
        lower.contains("%24%7b") ||
        lower.contains("placeholder") ||
        lower.contains("/template/") ||
        lower.contains("template_")
}

private fun resolveBrowserInput(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return DEFAULT_START_URL
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        return trimmed
    }
    val looksLikeDomain = !trimmed.contains(' ') && trimmed.contains('.')
    return if (looksLikeDomain) {
        "https://$trimmed"
    } else {
        val encoded = runCatching { URLEncoder.encode(trimmed, "UTF-8") }.getOrDefault(trimmed)
        "https://www.google.com/search?q=$encoded"
    }
}

private fun isYouTubeVideoPageUrl(rawUrl: String): Boolean {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
    val host = uri.host?.lowercase()?.removePrefix("www.") ?: return false
    val path = uri.path.orEmpty().lowercase()
    val query = uri.rawQuery.orEmpty().lowercase()
    return when {
        host == "youtu.be" -> path.length > 1
        host == "youtube.com" || host == "m.youtube.com" || host == "music.youtube.com" ->
            (path == "/watch" && query.contains("v=")) ||
                (path.startsWith("/shorts/") && path.length > "/shorts/".length)
        else -> false
    }
}

private fun canonicalYouTubeKey(rawUrl: String): String {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return rawUrl.lowercase()
    val host = uri.host?.lowercase()?.removePrefix("www.").orEmpty()
    val path = uri.path.orEmpty()
    val query = uri.rawQuery.orEmpty()
    val videoId = when {
        host == "youtu.be" -> path.trim('/').substringBefore('/')
        path.startsWith("/shorts/") -> path.removePrefix("/shorts/").substringBefore('/').substringBefore('?')
        else -> query.split('&')
            .firstOrNull { it.startsWith("v=") }
            ?.removePrefix("v=")
            ?.substringBefore('&')
            .orEmpty()
    }
    return if (videoId.isNotBlank()) "yt:$videoId" else rawUrl.substringBefore('#').lowercase()
}

private fun isJunkStreamUrl(lowerFullUrl: String, host: String): Boolean {
    if (host.contains("googlevideo.com")) return true
    if (isTemplateOrPlaceholderUrl(lowerFullUrl)) return true
    val junkTokens = listOf(
        "sprite", "storyboard", "thumb", "thumbnail", "preview", "teaser",
        "trailer", "poster", "avatar", "favicon", "analytics", "beacon",
        "pixel", "1x1", "blank", "placeholder", "doubleclick", "googlesyndication",
        "adserver", "s150x150", "s240x240", "144p", "240p", "160x", "320x"
    )
    return junkTokens.any { lowerFullUrl.contains(it) } ||
        isBlockedAdPath(lowerFullUrl) ||
        isYouTubeAdRequest(host, lowerFullUrl)
}

private fun buildStreamHint(
    isPlaying: Boolean,
    videoHeight: Int,
    durationSec: Double
): String {
    val parts = mutableListOf<String>()
    if (isPlaying) parts.add("Playing")
    if (videoHeight >= 2160) parts.add("4K")
    else if (videoHeight >= 1440) parts.add("1440p")
    else if (videoHeight >= 1000) parts.add("1080p")
    else if (videoHeight >= 700) parts.add("720p")
    else if (videoHeight >= 460) parts.add("480p")
    else if (videoHeight >= 300) parts.add("360p")
    if (durationSec >= 1.0) {
        parts.add(FormatUtils.formatDuration((durationSec * 1000.0).toLong()))
    }
    return parts.joinToString(" · ")
}

private fun computeStreamScore(
    badge: String,
    lowerFullUrl: String,
    filename: String,
    isFromVideoElement: Boolean = false,
    isPlaying: Boolean = false,
    readyState: Int = 0,
    durationSec: Double = 0.0,
    videoHeight: Int = 0,
    area: Double = 0.0,
    isVisible: Boolean = false
): Int {
    if (badge == "YT") return 10_000
    var score = if (isFromVideoElement) 1000 else when (badge) {
        "HLS" -> 520
        "MP4" -> 500
        "WEBM" -> 420
        "DASH" -> 400
        else -> 100
    }
    if (isFromVideoElement) {
        if (isPlaying) score += 1500
        if (isVisible) score += 600
        if (readyState >= 2) score += 400
        if (durationSec > 0.0) {
            score += durationSec.toInt().coerceAtMost(800)
            if (durationSec < 5.0) score -= 700
        }
        score += (area / 500.0).toInt().coerceIn(0, 600)
        score += videoHeight.coerceIn(0, 400)
    }
    val lowerName = filename.lowercase()
    if (lowerName.contains("master") || lowerName.contains("playlist")) score += 80
    if (lowerFullUrl.contains("1080") || lowerFullUrl.contains("2160") || lowerFullUrl.contains("4k")) score += 60
    else if (lowerFullUrl.contains("720") || lowerFullUrl.contains("hd")) score += 40
    else if (lowerFullUrl.contains("480") || lowerFullUrl.contains("360") || lowerFullUrl.contains("low")) score -= 45
    if (lowerFullUrl.contains("clip") || lowerFullUrl.contains("sample") || lowerFullUrl.contains("tiny")) score -= 90
    if (lowerFullUrl.contains("video")) score += 15
    return score
}

private fun classifyMediaStream(
    rawUrl: String,
    adblockHosts: Set<String>,
    isFromVideoElement: Boolean = false,
    isPlaying: Boolean = false,
    readyState: Int = 0,
    durationSec: Double = 0.0,
    videoWidth: Int = 0,
    videoHeight: Int = 0,
    area: Double = 0.0,
    isVisible: Boolean = false
): DetectedStream? {
    val trimmed = rawUrl.trim()
    if (!trimmed.startsWith("http://", ignoreCase = true) &&
        !trimmed.startsWith("https://", ignoreCase = true)
    ) {
        return null
    }

    // 1. Pin YouTube watch / shorts / youtu.be URLs as Main Video (#1)
    if (isYouTubeVideoPageUrl(trimmed)) {
        val uri = runCatching { URI(trimmed) }.getOrNull()
        val host = uri?.host?.lowercase()?.removePrefix("www.").orEmpty().ifBlank { "youtube.com" }
        return DetectedStream(
            url = trimmed,
            cleanUrl = canonicalYouTubeKey(trimmed),
            badge = "YT",
            host = host,
            filename = "Main Video",
            score = 10_000,
            isYouTubePage = true,
            hintText = "YouTube page"
        )
    }

    val uri = runCatching { URI(trimmed) }.getOrNull()
    val host = uri?.host?.lowercase()?.removePrefix("www.").orEmpty().ifBlank { "stream" }

    // Filter out ad hosts, ad paths, junk URLs, template placeholders, and raw googlevideo.com chunk/playback URLs
    if (isTemplateOrPlaceholderUrl(trimmed)) return null
    if (isBlockedAdHost(host, adblockHosts)) return null

    val lowerFull = trimmed.lowercase()
    if (isJunkStreamUrl(lowerFull, host)) return null

    val cleanUrl = trimmed.substringBefore('#').substringBefore('?')
    val lower = cleanUrl.lowercase()

    // Ignore segments, subtitles, and static images
    if (lower.endsWith(".ts") ||
        lower.endsWith(".m4s") ||
        lower.endsWith(".vtt") ||
        lower.endsWith(".srt") ||
        lower.endsWith(".jpg") ||
        lower.endsWith(".jpeg") ||
        lower.endsWith(".png") ||
        lower.endsWith(".webp") ||
        lower.endsWith(".gif") ||
        lower.endsWith(".svg")
    ) {
        return null
    }

    val badge = when {
        lower.endsWith(".mp4") -> "MP4"
        lower.endsWith(".webm") -> "WEBM"
        lower.endsWith(".m3u8") -> "HLS"
        lower.endsWith(".mpd") -> "DASH"
        isFromVideoElement -> "MP4"
        else -> return null
    }

    val rawName = cleanUrl.substringAfterLast('/').ifBlank { "media.${badge.lowercase()}" }
    if (isTemplateOrPlaceholderUrl(rawName)) return null
    val hint = buildStreamHint(isPlaying, videoHeight, durationSec)
    return DetectedStream(
        url = trimmed,
        cleanUrl = cleanUrl.lowercase(),
        badge = badge,
        host = host,
        filename = rawName.take(64),
        score = computeStreamScore(
            badge = badge,
            lowerFullUrl = lowerFull,
            filename = rawName,
            isFromVideoElement = isFromVideoElement,
            isPlaying = isPlaying,
            readyState = readyState,
            durationSec = durationSec,
            videoHeight = videoHeight,
            area = area,
            isVisible = isVisible
        ),
        isFromVideoElement = isFromVideoElement,
        isPlaying = isPlaying,
        durationSec = durationSec,
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        readyState = readyState,
        area = area,
        isVisible = isVisible,
        hintText = hint
    )
}

private val HLS_EXTINF_REGEX = Regex("""^#EXTINF:\s*([0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE)
private val HLS_BANDWIDTH_REGEX = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
private const val HLS_MAX_BYTES = 262_144

private fun fetchTextSnippet(
    urlStr: String,
    referer: String?,
    userAgent: String?,
    cookieHeader: String?
): String? {
    var conn: HttpURLConnection? = null
    return runCatching {
        conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 4000
            readTimeout = 4000
            instanceFollowRedirects = true
            requestMethod = "GET"
            if (!userAgent.isNullOrBlank()) setRequestProperty("User-Agent", userAgent)
            if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
            if (!cookieHeader.isNullOrBlank()) setRequestProperty("Cookie", cookieHeader)
        }
        val code = conn!!.responseCode
        if (code !in 200..299) return@runCatching null
        val sb = StringBuilder()
        BufferedReader(InputStreamReader(conn!!.inputStream, Charsets.UTF_8)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null && sb.length < HLS_MAX_BYTES) {
                sb.append(line).append('\n')
            }
        }
        sb.toString()
    }.getOrNull().also {
        runCatching { conn?.disconnect() }
    }
}

private fun fetchHlsDurationSec(
    playlistUrl: String,
    referer: String?,
    userAgent: String?,
    cookieHeader: String?,
    depth: Int = 0
): Double {
    val body = fetchTextSnippet(playlistUrl, referer, userAgent, cookieHeader) ?: return 0.0
    var totalSec = 0.0
    var sawExtInf = false
    var pendingBandwidth = -1L
    var bestBandwidth = -1L
    var bestVariantUrl: String? = null

    body.lineSequence().forEach { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty()) return@forEach
        if (line.startsWith("#EXTINF:", ignoreCase = true)) {
            val match = HLS_EXTINF_REGEX.find(line)
            val sec = match?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            if (sec != null && sec.isFinite() && sec > 0.0) {
                totalSec += sec
                sawExtInf = true
            }
        } else if (depth == 0 && line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
            pendingBandwidth = HLS_BANDWIDTH_REGEX.find(line)
                ?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        } else if (depth == 0 && pendingBandwidth >= 0L && !line.startsWith("#")) {
            val resolved = runCatching { URI(playlistUrl).resolve(line).toString() }.getOrNull()
            if (!resolved.isNullOrBlank() && pendingBandwidth >= bestBandwidth) {
                bestBandwidth = pendingBandwidth
                bestVariantUrl = resolved
            }
            pendingBandwidth = -1L
        }
    }

    if (sawExtInf && totalSec > 0.0) return totalSec
    if (depth == 0 && !bestVariantUrl.isNullOrBlank()) {
        return fetchHlsDurationSec(bestVariantUrl!!, referer, userAgent, cookieHeader, depth = 1)
    }
    return 0.0
}

private class GrabberJsBridge(
    private val onUrlFound: (String) -> Unit,
    private val onVideoMeta: (String) -> Unit,
    private val onCopiedText: (String) -> Unit
) {
    @JavascriptInterface
    fun reportMedia(url: String?) {
        if (!url.isNullOrBlank()) {
            onUrlFound(url)
        }
    }

    @JavascriptInterface
    fun reportVideoMeta(json: String?) {
        if (!json.isNullOrBlank()) {
            onVideoMeta(json)
        }
    }

    @JavascriptInterface
    fun reportCopiedUrl(text: String?) {
        if (!text.isNullOrBlank()) {
            onCopiedText(text)
        }
    }
}

private const val MEDIA_SCAN_JS = """
(function() {
  try {
    function scan() {
      var href = window.location ? window.location.href : '';
      if (href && window.ReelVaultGrabber) {
        var h = href.toLowerCase();
        if (h.indexOf('youtube.com/watch') !== -1 ||
            h.indexOf('m.youtube.com/watch') !== -1 ||
            h.indexOf('youtube.com/shorts/') !== -1 ||
            h.indexOf('m.youtube.com/shorts/') !== -1 ||
            h.indexOf('youtu.be/') !== -1) {
          window.ReelVaultGrabber.reportMedia(href);
        }
      }
      var vids = document.querySelectorAll('video');
      var vw = window.innerWidth || document.documentElement.clientWidth || 1000;
      var vh = window.innerHeight || document.documentElement.clientHeight || 1000;
      for (var i = 0; i < vids.length; i++) {
        var v = vids[i];
        var src = v.currentSrc || v.src || v.getAttribute('src');
        if (!src) {
          var sEl = v.querySelector('source[src]');
          if (sEl) src = sEl.src || sEl.getAttribute('src');
        }
        if (src && src.indexOf('http') === 0 && src.indexOf('googlevideo.com') === -1 && window.ReelVaultGrabber) {
          var isMutedLoop = Boolean(v.muted && v.loop);
          if (!isMutedLoop) {
            var rect = v.getBoundingClientRect ? v.getBoundingClientRect() : { width: 0, height: 0, top: 0, left: 0, bottom: 0, right: 0 };
            var area = Math.max(0, rect.width) * Math.max(0, rect.height);
            var visible = rect.width >= 80 && rect.height >= 50 && rect.bottom > 0 && rect.right > 0 && rect.top < vh && rect.left < vw;
            var dur = (typeof v.duration === 'number' && isFinite(v.duration) && v.duration > 0) ? v.duration : 0;
            var payload = {
              url: src,
              isPlaying: Boolean(!v.paused && !v.ended && (v.readyState || 0) >= 2),
              readyState: v.readyState || 0,
              duration: dur,
              width: v.videoWidth || 0,
              height: v.videoHeight || 0,
              area: area,
              visible: visible,
              isMutedLoop: false
            };
            window.ReelVaultGrabber.reportVideoMeta(JSON.stringify(payload));
          }
        }
      }
      var sources = document.querySelectorAll('source');
      for (var j = 0; j < sources.length; j++) {
        var se = sources[j];
        var p = se.parentElement;
        if (p && p.tagName && p.tagName.toLowerCase() === 'video') continue;
        var ssrc = se.src || se.getAttribute('src');
        if (ssrc && ssrc.indexOf('http') === 0 && ssrc.indexOf('googlevideo.com') === -1 && window.ReelVaultGrabber) {
          window.ReelVaultGrabber.reportMedia(ssrc);
        }
      }
    }

    function isYtHost() {
      try {
        var host = (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase();
        return host === 'youtube.com' || host.endsWith('.youtube.com') || host === 'youtu.be';
      } catch (e) {
        return false;
      }
    }

    function hideAdOverlays() {
      if (isYtHost()) return;
      try {
        var candidates = document.querySelectorAll('div, a, section, aside');
        var vw = window.innerWidth || 1000;
        var vh = window.innerHeight || 1000;
        for (var i = 0; i < candidates.length; i++) {
          var el = candidates[i];
          if (el.querySelector && el.querySelector('video')) continue;
          var st = window.getComputedStyle ? window.getComputedStyle(el) : null;
          if (!st) continue;
          if (st.position === 'fixed') {
            var z = parseInt(st.zIndex, 10);
            if (!isNaN(z) && z >= 9999) {
              var r = el.getBoundingClientRect();
              if (r.width >= vw * 0.75 && r.height >= vh * 0.75) {
                var bg = st.backgroundColor || '';
                var op = parseFloat(st.opacity || '1');
                if (op === 0 || bg === 'transparent' || bg.indexOf('rgba') === 0 && bg.indexOf(', 0)') !== -1) {
                  el.style.setProperty('display', 'none', 'important');
                  el.style.setProperty('pointer-events', 'none', 'important');
                }
              }
            }
          }
        }
      } catch (e) {}
    }

    if (!window.__rvAdStyleInjected) {
      window.__rvAdStyleInjected = true;
      try {
        window.open = function() { return null; };
      } catch (e) {}
      var style = document.createElement('style');
      style.id = 'rv-adblock-style';
      style.textContent = 'ins.adsbygoogle, [id^="div-gpt-ad"], [class*="ad-banner"], [class*="popunder"], [id*="popunder"], [class*="ad-overlay"] { display: none !important; visibility: hidden !important; pointer-events: none !important; }';
      (document.head || document.documentElement).appendChild(style);
    }

    if (!window.__rvClipboardHooked) {
      window.__rvClipboardHooked = true;
      function notifyCopied(raw) {
        try {
          if (raw && window.ReelVaultGrabber) {
            var str = String(raw);
            setTimeout(function() {
              try {
                if (window.ReelVaultGrabber) {
                  window.ReelVaultGrabber.reportCopiedUrl(str);
                }
              } catch (e2) {}
            }, 0);
          }
        } catch (e) {}
      }
      if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
        var origWrite = navigator.clipboard.writeText.bind(navigator.clipboard);
        navigator.clipboard.writeText = function(text) {
          notifyCopied(text);
          try {
            var ret = origWrite(text);
            if (ret && typeof ret.then === 'function') {
              return ret.catch(function() { return undefined; });
            }
          } catch (e) {}
          return Promise.resolve();
        };
      }
      if (typeof document.execCommand === 'function') {
        var origExec = document.execCommand.bind(document);
        document.execCommand = function(cmd) {
          var res = false;
          try {
            res = origExec.apply(document, arguments);
          } catch (e) {}
          try {
            if (String(cmd).toLowerCase() === 'copy') {
              var sel = window.getSelection ? String(window.getSelection()) : '';
              if (sel) notifyCopied(sel);
            }
          } catch (e) {}
          return res;
        };
      }
    }

    scan();
    if (!isYtHost()) {
      hideAdOverlays();
    }

    if (!window.__rvEventsInstalled) {
      window.__rvEventsInstalled = true;
      window.addEventListener('yt-navigate-finish', scan);
      window.addEventListener('popstate', scan);
      document.addEventListener('play', scan, true);
      document.addEventListener('loadedmetadata', scan, true);
    }

    if (!isYtHost() && !window.__rvObserverInstalled && document.body && window.MutationObserver) {
      window.__rvObserverInstalled = true;
      var moTimer = null;
      var scheduleScan = function() {
        if (moTimer !== null) return;
        moTimer = setTimeout(function() {
          moTimer = null;
          var runWork = function() {
            scan();
            hideAdOverlays();
          };
          if (window.requestAnimationFrame) {
            window.requestAnimationFrame(runWork);
          } else {
            runWork();
          }
        }, 450);
      };
      var mo = new MutationObserver(scheduleScan);
      mo.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
    }
  } catch (e) {}
})();
"""

private const val YOUTUBE_ADBLOCK_JS = """
(function() {
  try {
    var host = (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase();
    if (host !== 'youtube.com' && !host.endsWith('.youtube.com')) return;
    window.__rvYtAdblockEnabled = true;

    if (!document.getElementById('rv-yt-adblock-style')) {
      var ytStyle = document.createElement('style');
      ytStyle.id = 'rv-yt-adblock-style';
      ytStyle.textContent = 'ytm-promoted-sparkles-web-renderer, ytm-ad-slot-renderer, ytm-companion-slot-renderer, ytm-promoted-video-renderer, .ytp-ad-overlay-container { display: none !important; visibility: hidden !important; pointer-events: none !important; }';
      (document.head || document.documentElement).appendChild(ytStyle);
    }

    if (window.__rvYtAdblockInstalled) return;
    window.__rvYtAdblockInstalled = true;

    function isPlayerApiUrl(u) {
      if (!u) return false;
      var s = String(u);
      return s.indexOf('/youtubei/v1/player') !== -1 && s.indexOf('/ad_break') === -1;
    }

    function stripPlayerAdsObj(obj) {
      if (!obj || typeof obj !== 'object') return obj;
      try { delete obj.adPlacements; } catch (e) {}
      try { delete obj.playerAds; } catch (e) {}
      try { delete obj.adSlots; } catch (e) {}
      return obj;
    }

    function stripPlayerAdsText(text) {
      if (!text || typeof text !== 'string') return text;
      if (text.indexOf('adPlacements') === -1 &&
          text.indexOf('playerAds') === -1 &&
          text.indexOf('adSlots') === -1) {
        return text;
      }
      try {
        var parsed = JSON.parse(text);
        stripPlayerAdsObj(parsed);
        return JSON.stringify(parsed);
      } catch (e) {
        return text;
      }
    }

    if (typeof window.fetch === 'function') {
      var origFetch = window.fetch.bind(window);
      window.fetch = function(input, init) {
        var reqUrl = '';
        try {
          reqUrl = typeof input === 'string' ? input : (input && input.url ? input.url : '');
        } catch (e) {}
        if (!window.__rvYtAdblockEnabled || !isPlayerApiUrl(reqUrl)) {
          return origFetch(input, init);
        }
        return origFetch(input, init).then(function(resp) {
          try {
            if (!resp || !resp.ok) return resp;
            return resp.clone().text().then(function(bodyText) {
              var cleaned = stripPlayerAdsText(bodyText);
              if (cleaned === bodyText) return resp;
              var headers = new Headers();
              if (resp.headers && resp.headers.forEach) {
                resp.headers.forEach(function(val, key) {
                  var lk = String(key).toLowerCase();
                  if (lk !== 'content-length' && lk !== 'content-encoding') {
                    headers.append(key, val);
                  }
                });
              }
              return new Response(cleaned, {
                status: resp.status,
                statusText: resp.statusText,
                headers: headers
              });
            }).catch(function() { return resp; });
          } catch (e) {
            return resp;
          }
        });
      };
    }

    if (window.XMLHttpRequest && window.XMLHttpRequest.prototype) {
      var origOpen = window.XMLHttpRequest.prototype.open;
      window.XMLHttpRequest.prototype.open = function(method, url) {
        try {
          this.__rvReqUrl = url ? String(url) : '';
          if (isPlayerApiUrl(this.__rvReqUrl) && !this.__rvXhrWrapped) {
            this.__rvXhrWrapped = true;
            var xhr = this;
            var textDesc = Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype, 'responseText');
            var respDesc = Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype, 'response');
            if (textDesc && textDesc.get) {
              Object.defineProperty(xhr, 'responseText', {
                configurable: true,
                get: function() {
                  var raw = textDesc.get.call(xhr);
                  if (!window.__rvYtAdblockEnabled || xhr.readyState !== 4) return raw;
                  return stripPlayerAdsText(raw);
                }
              });
            }
            if (respDesc && respDesc.get) {
              Object.defineProperty(xhr, 'response', {
                configurable: true,
                get: function() {
                  var raw = respDesc.get.call(xhr);
                  if (!window.__rvYtAdblockEnabled || xhr.readyState !== 4) return raw;
                  if (typeof raw === 'string') return stripPlayerAdsText(raw);
                  if (raw && typeof raw === 'object' && (!xhr.responseType || xhr.responseType === 'json')) {
                    return stripPlayerAdsObj(raw);
                  }
                  return raw;
                }
              });
            }
          }
        } catch (e) {}
        return origOpen.apply(this, arguments);
      };
    }

    setInterval(function() {
      try {
        if (!window.__rvYtAdblockEnabled) return;
        var adShowing = document.querySelector('.ad-showing');
        var v = document.querySelector('#movie_player video') || document.querySelector('video');
        if (adShowing) {
          if (v) {
            if (!v.muted) {
              window.__rvMutedByAdblock = true;
              v.muted = true;
            }
            if (typeof v.duration === 'number' && isFinite(v.duration) && v.duration > 0 && v.currentTime < v.duration - 0.1) {
              v.currentTime = v.duration;
            }
          }
          var skipBtns = document.querySelectorAll('.ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern');
          for (var i = 0; i < skipBtns.length; i++) {
            try { skipBtns[i].click(); } catch (eClick) {}
          }
        } else if (window.__rvMutedByAdblock && v) {
          window.__rvMutedByAdblock = false;
          v.muted = false;
        }
      } catch (e) {}
    }, 500);
  } catch (e) {}
})();
"""

private const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
private const val BROWSER_PREFS = "reelvault_browser_prefs"
private const val KEY_BOOKMARKS = "bookmarks_json"
private const val KEY_HISTORY = "history_json"
private const val MAX_HISTORY_ITEMS = 100
private const val MAX_BOOKMARKS_ITEMS = 100
private const val COPY_COOLDOWN_MS = 1000L

private data class BrowserEntry(
    val url: String,
    val title: String,
    val timestamp: Long = System.currentTimeMillis()
)

private object BrowserStorage {
    fun loadBookmarks(context: Context): List<BrowserEntry> = loadList(context, KEY_BOOKMARKS)
    fun loadHistory(context: Context): List<BrowserEntry> = loadList(context, KEY_HISTORY)

    fun saveBookmarks(context: Context, items: List<BrowserEntry>) {
        saveList(context, KEY_BOOKMARKS, items.take(MAX_BOOKMARKS_ITEMS))
    }

    fun saveHistory(context: Context, items: List<BrowserEntry>) {
        saveList(context, KEY_HISTORY, items.take(MAX_HISTORY_ITEMS))
    }

    private fun loadList(context: Context, key: String): List<BrowserEntry> {
        val prefs = context.getSharedPreferences(BROWSER_PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val u = obj.optString("u").trim()
                    if (u.isNotBlank()) {
                        add(
                            BrowserEntry(
                                url = u,
                                title = obj.optString("t").ifBlank { u },
                                timestamp = obj.optLong("ts", 0L)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveList(context: Context, key: String, items: List<BrowserEntry>) {
        val arr = JSONArray()
        items.forEach { entry ->
            arr.put(
                JSONObject()
                    .put("u", entry.url)
                    .put("t", entry.title.take(120))
                    .put("ts", entry.timestamp)
            )
        }
        context.getSharedPreferences(BROWSER_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(key, arr.toString())
            .apply()
    }
}

private class BrowserTabState(
    val id: String = UUID.randomUUID().toString(),
    initialUrl: String
) {
    var url by mutableStateOf(initialUrl)
    var title by mutableStateOf(initialUrl)
    var desktopMode by mutableStateOf(false)
    var defaultUserAgent by mutableStateOf<String?>(null)
    var loadProgress by mutableIntStateOf(0)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    val detectedStreams: SnapshotStateList<DetectedStream> = mutableStateListOf()
    var webView: WebView? = null
}

/**
 * Multi-tab dark AMOLED In-App Browser with:
 * - Preserved per-tab WebView state (scroll/playback/history) + tab switcher sheet
 * - Bookmarks & recent History persisted locally, Desktop-site toggle, Home, Reload/Stop, Open in external browser
 * - Strengthened host, path, redirect, popunder, and CSS/overlay adblocker (ON by default)
 * - Freeze-free Copy-Link-to-Save prompt (async JS clipboard hooks + 1s dedupe cooldown)
 * - Optional chromeless YouTube app mode (youtubeAppMode = true) keeping the bottom dock visible
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InAppBrowserScreen(
    initialUrl: String = DEFAULT_START_URL,
    youtubeAppMode: Boolean = false,
    onClose: () -> Unit,
    onDownloadStream: (
        streamUrl: String,
        category: VaultCategory,
        referer: String?,
        userAgent: String?,
        cookieHeader: String?,
        exportToGalleryOnly: Boolean
    ) -> Unit
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val config = LocalGlassConfig.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val adblockHosts = remember(context) { loadAdblockHosts(context) }
    var adblockEnabled by remember { mutableStateOf(true) }
    val adblockEnabledRef = remember { AtomicBoolean(true) }
    val hlsProbeExecutor = remember { Executors.newFixedThreadPool(2) }
    val hlsProbedUrls = remember { Collections.synchronizedSet(HashSet<String>()) }

    val tabs = remember { mutableStateListOf(BrowserTabState(initialUrl = initialUrl)) }
    var activeTabId by remember { mutableStateOf(tabs.first().id) }
    val activeTab = tabs.firstOrNull { it.id == activeTabId } ?: tabs.first()

    var urlInput by remember(activeTab.id) { mutableStateOf(activeTab.url) }
    var showStreamsSheet by remember { mutableStateOf(false) }
    var showExtraStreams by remember { mutableStateOf(false) }
    var showTabsSheet by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showLibrarySheet by remember { mutableStateOf(false) }
    var libraryShowHistory by remember { mutableStateOf(false) }

    var copyPromptUrl by remember { mutableStateOf<String?>(null) }
    var lastPromptedUrl by remember { mutableStateOf<String?>(null) }
    var lastPromptTimeMs by remember { mutableLongStateOf(0L) }

    val bookmarks = remember(context) {
        mutableStateListOf<BrowserEntry>().apply { addAll(BrowserStorage.loadBookmarks(context)) }
    }
    val history = remember(context) {
        mutableStateListOf<BrowserEntry>().apply { addAll(BrowserStorage.loadHistory(context)) }
    }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val currentPageUrl = activeTab.url
    val detectedStreams = activeTab.detectedStreams
    val isCurrentBookmarked = bookmarks.any { it.url.equals(activeTab.url, ignoreCase = true) }

    fun sortAndCapStreams(list: SnapshotStateList<DetectedStream>) {
        list.sortWith(
            compareByDescending<DetectedStream> { it.isYouTubePage }
                .thenByDescending { it.durationSec > 0.0 }
                .thenByDescending { it.durationSec }
                .thenByDescending { it.score }
        )
        while (list.size > MAX_DETECTED_STREAMS) {
            list.removeAt(list.lastIndex)
        }
    }

    fun scheduleHlsDurationProbe(tab: BrowserTabState, stream: DetectedStream) {
        if (stream.badge != "HLS" || stream.durationSec > 0.0) return
        if (!hlsProbedUrls.add(stream.cleanUrl)) return
        val referer = tab.url
        val ua = tab.webView?.settings?.userAgentString ?: tab.defaultUserAgent
        val cookieHeader = runCatching {
            CookieManager.getInstance().getCookie(stream.url)
        }.getOrNull()
        runCatching {
            hlsProbeExecutor.execute {
                val dur = fetchHlsDurationSec(
                    playlistUrl = stream.url,
                    referer = referer,
                    userAgent = ua,
                    cookieHeader = cookieHeader
                )
                if (dur > 0.0) {
                    mainHandler.post {
                        val list = tab.detectedStreams
                        val idx = list.indexOfFirst { it.cleanUrl == stream.cleanUrl }
                        if (idx >= 0) {
                            val prev = list[idx]
                            if (dur > prev.durationSec) {
                                list[idx] = prev.copy(
                                    durationSec = dur,
                                    hintText = buildStreamHint(prev.isPlaying, prev.videoHeight, dur),
                                    score = prev.score + dur.toInt().coerceAtMost(800)
                                )
                                sortAndCapStreams(list)
                            }
                        }
                    }
                }
            }
        }
    }

    fun mergeStreamForTab(tab: BrowserTabState, stream: DetectedStream) {
        mainHandler.post {
            val list = tab.detectedStreams
            val existingIdx = list.indexOfFirst { it.cleanUrl == stream.cleanUrl }
            if (existingIdx >= 0) {
                val prev = list[existingIdx]
                val mergedDuration = maxOf(prev.durationSec, stream.durationSec)
                val mergedStream = if (mergedDuration > stream.durationSec) {
                    stream.copy(
                        durationSec = mergedDuration,
                        hintText = buildStreamHint(
                            isPlaying = stream.isPlaying || prev.isPlaying,
                            videoHeight = maxOf(stream.videoHeight, prev.videoHeight),
                            durationSec = mergedDuration
                        )
                    )
                } else {
                    stream
                }
                val shouldReplace = when {
                    mergedStream.isYouTubePage && prev.url != mergedStream.url -> true
                    mergedStream.durationSec > prev.durationSec -> true
                    mergedStream.isFromVideoElement && (!prev.isFromVideoElement || mergedStream.score >= prev.score || mergedStream.isPlaying != prev.isPlaying) -> true
                    else -> mergedStream.score > prev.score
                }
                if (shouldReplace) {
                    list[existingIdx] = mergedStream
                    sortAndCapStreams(list)
                }
                if (mergedStream.badge == "HLS" && mergedStream.durationSec <= 0.0) {
                    scheduleHlsDurationProbe(tab, mergedStream)
                }
                return@post
            }
            if (stream.isYouTubePage) {
                list.removeAll { it.isYouTubePage }
            }
            list.add(stream)
            sortAndCapStreams(list)
            if (stream.badge == "HLS" && stream.durationSec <= 0.0) {
                scheduleHlsDurationProbe(tab, stream)
            }
        }
    }

    fun recordStreamForTab(tab: BrowserTabState, rawUrl: String) {
        val stream = classifyMediaStream(rawUrl, adblockHosts) ?: return
        mergeStreamForTab(tab, stream)
    }

    fun recordVideoMetaForTab(tab: BrowserTabState, rawJson: String) {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
        if (obj.optBoolean("isMutedLoop", false)) return
        val url = obj.optString("url")
        val stream = classifyMediaStream(
            rawUrl = url,
            adblockHosts = adblockHosts,
            isFromVideoElement = true,
            isPlaying = obj.optBoolean("isPlaying", false),
            readyState = obj.optInt("readyState", 0),
            durationSec = obj.optDouble("duration", 0.0).let { if (it.isFinite() && it > 0.0) it else 0.0 },
            videoWidth = obj.optInt("width", 0),
            videoHeight = obj.optInt("height", 0),
            area = obj.optDouble("area", 0.0).let { if (it.isFinite() && it > 0.0) it else 0.0 },
            isVisible = obj.optBoolean("visible", false)
        ) ?: return
        mergeStreamForTab(tab, stream)
    }

    fun pushHistory(url: String, title: String) {
        if (!UrlUtils.isValidHttpUrl(url)) return
        val cleanTitle = title.trim().ifBlank { url }
        history.removeAll { it.url == url }
        history.add(0, BrowserEntry(url = url, title = cleanTitle, timestamp = System.currentTimeMillis()))
        while (history.size > MAX_HISTORY_ITEMS) {
            history.removeAt(history.lastIndex)
        }
        BrowserStorage.saveHistory(context, history.toList())
    }

    fun toggleBookmark() {
        val url = activeTab.url.trim()
        if (!UrlUtils.isValidHttpUrl(url)) return
        val existingIdx = bookmarks.indexOfFirst { it.url.equals(url, ignoreCase = true) }
        if (existingIdx >= 0) {
            bookmarks.removeAt(existingIdx)
        } else {
            bookmarks.add(
                0,
                BrowserEntry(
                    url = url,
                    title = activeTab.title.ifBlank { url },
                    timestamp = System.currentTimeMillis()
                )
            )
            while (bookmarks.size > MAX_BOOKMARKS_ITEMS) {
                bookmarks.removeAt(bookmarks.lastIndex)
            }
        }
        BrowserStorage.saveBookmarks(context, bookmarks.toList())
    }

    fun maybePromptCopiedUrl(rawText: String?, force: Boolean = false) {
        val url = UrlUtils.extractFirstUrl(rawText) ?: return
        if (!UrlUtils.isValidHttpUrl(url)) return
        mainHandler.post {
            val now = System.currentTimeMillis()
            if (!force && url == lastPromptedUrl && (now - lastPromptTimeMs) < COPY_COOLDOWN_MS) {
                return@post
            }
            if (!force && url == copyPromptUrl) return@post
            lastPromptedUrl = url
            lastPromptTimeMs = now
            keyboard?.hide()
            webViewRef?.clearFocus()
            copyPromptUrl = url
        }
    }

    fun injectYouTubeAdblockIfNeeded(view: WebView?, url: String?) {
        val host = runCatching { URI(url.orEmpty()).host }.getOrNull()
        if (!isYouTubeHost(host)) return
        if (adblockEnabledRef.get()) {
            view?.evaluateJavascript(YOUTUBE_ADBLOCK_JS, null)
        } else {
            view?.evaluateJavascript("window.__rvYtAdblockEnabled = false;", null)
        }
    }

    fun destroyTabWebView(tab: BrowserTabState) {
        runCatching {
            tab.webView?.let { wv ->
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.removeJavascriptInterface("ReelVaultGrabber")
                wv.destroy()
            }
        }
        tab.webView = null
    }

    fun createWebViewForTab(ctx: Context, tab: BrowserTabState): WebView {
        return WebView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(android.graphics.Color.BLACK)
            // Keep hardware acceleration active (never LAYER_TYPE_SOFTWARE) and clean overscroll
            setLayerType(View.LAYER_TYPE_NONE, null)
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
            isFocusable = true
            isFocusableInTouchMode = true
            // Claim vertical touch gestures so parent containers never steal/cancel scroll drags
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                false
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                setSupportMultipleWindows(true) // Routed to onCreateWindow -> false to block ad popups
                javaScriptCanOpenWindowsAutomatically = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                tab.defaultUserAgent = userAgentString
                if (tab.desktopMode) {
                    userAgentString = DESKTOP_USER_AGENT
                }
            }
            addJavascriptInterface(
                GrabberJsBridge(
                    onUrlFound = { foundUrl -> recordStreamForTab(tab, foundUrl) },
                    onVideoMeta = { json -> recordVideoMetaForTab(tab, json) },
                    onCopiedText = { copied -> maybePromptCopiedUrl(copied, force = false) }
                ),
                "ReelVaultGrabber"
            )
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    mainHandler.post {
                        tab.loadProgress = newProgress.coerceIn(0, 100)
                    }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        mainHandler.post {
                            tab.title = title
                        }
                    }
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?
                ): Boolean = false
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val reqUri = request?.url ?: return null
                    val host = reqUri.host
                    val reqStr = reqUri.toString()
                    val lowerReq = reqStr.lowercase()
                    if (adblockEnabledRef.get() &&
                        (isBlockedAdHost(host, adblockHosts) ||
                            isBlockedAdPath(lowerReq) ||
                            isYouTubeAdRequest(host, lowerReq))
                    ) {
                        return WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            ByteArrayInputStream(ByteArray(0))
                        )
                    }
                    recordStreamForTab(tab, reqStr)
                    return null
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val reqUri = request?.url ?: return false
                    val scheme = reqUri.scheme?.lowercase().orEmpty()
                    if (scheme != "http" && scheme != "https") {
                        return true // Block intent:// and spam schemes
                    }
                    if (adblockEnabledRef.get() && isBlockedAdHost(reqUri.host, adblockHosts)) {
                        return true // Block redirects to ad/popunder hosts
                    }
                    return false
                }

                override fun doUpdateVisitedHistory(
                    view: WebView?,
                    url: String?,
                    isReload: Boolean
                ) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    val newUrl = url ?: return
                    mainHandler.post {
                        val changedPage = newUrl.substringBefore('#') != tab.url.substringBefore('#')
                        tab.url = newUrl
                        if (tab.id == activeTabId) {
                            urlInput = newUrl
                        }
                        tab.canGoBack = view?.canGoBack() == true
                        tab.canGoForward = view?.canGoForward() == true
                        if (isYouTubeVideoPageUrl(newUrl)) {
                            if (changedPage) {
                                tab.detectedStreams.clear()
                                if (tab.id == activeTabId) showExtraStreams = false
                            }
                            recordStreamForTab(tab, newUrl)
                        }
                        injectYouTubeAdblockIfNeeded(view, newUrl)
                        view?.evaluateJavascript(MEDIA_SCAN_JS, null)
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    val newUrl = url ?: return
                    mainHandler.post {
                        tab.url = newUrl
                        if (tab.id == activeTabId) {
                            urlInput = newUrl
                            showExtraStreams = false
                        }
                        tab.canGoBack = view?.canGoBack() == true
                        tab.canGoForward = view?.canGoForward() == true
                        tab.detectedStreams.clear()
                        if (isYouTubeVideoPageUrl(newUrl)) {
                            recordStreamForTab(tab, newUrl)
                        }
                        injectYouTubeAdblockIfNeeded(view, newUrl)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    mainHandler.post {
                        if (!url.isNullOrBlank()) {
                            tab.url = url
                            if (tab.id == activeTabId) {
                                urlInput = url
                            }
                            val pageTitle = view?.title?.takeIf { it.isNotBlank() } ?: url
                            tab.title = pageTitle
                            pushHistory(url, pageTitle)
                            if (isYouTubeVideoPageUrl(url)) {
                                recordStreamForTab(tab, url)
                            }
                        }
                        tab.canGoBack = view?.canGoBack() == true
                        tab.canGoForward = view?.canGoForward() == true
                        tab.loadProgress = 100
                        injectYouTubeAdblockIfNeeded(view, url)
                        view?.evaluateJavascript(MEDIA_SCAN_JS, null)
                    }
                }
            }
            tab.webView = this
            loadUrl(tab.url)
        }
    }

    fun openNewTab(url: String = DEFAULT_START_URL) {
        val newTab = BrowserTabState(initialUrl = url)
        tabs.add(newTab)
        activeTabId = newTab.id
        urlInput = newTab.url
        showTabsSheet = false
    }

    fun closeTab(tab: BrowserTabState) {
        val idx = tabs.indexOfFirst { it.id == tab.id }
        if (idx < 0) return
        destroyTabWebView(tab)
        tabs.removeAt(idx)
        if (tabs.isEmpty()) {
            val replacement = BrowserTabState(initialUrl = DEFAULT_START_URL)
            tabs.add(replacement)
            activeTabId = replacement.id
            urlInput = replacement.url
        } else if (activeTabId == tab.id) {
            val next = tabs[idx.coerceAtMost(tabs.lastIndex)]
            activeTabId = next.id
            urlInput = next.url
        }
    }

    fun navigateToInput() {
        val target = resolveBrowserInput(urlInput)
        urlInput = target
        activeTab.url = target
        keyboard?.hide()
        activeTab.webView?.loadUrl(target)
    }

    fun toggleDesktopMode() {
        val next = !activeTab.desktopMode
        activeTab.desktopMode = next
        activeTab.webView?.let { wv ->
            wv.settings.userAgentString = if (next) DESKTOP_USER_AGENT else activeTab.defaultUserAgent
            wv.reload()
        }
    }

    LaunchedEffect(activeTab.id) {
        urlInput = activeTab.url
        webViewRef = activeTab.webView
    }

    // Observe newly copied http(s) URLs while the browser is active
    DisposableEffect(context) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            val clipText = runCatching {
                cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
            }.getOrNull()
            maybePromptCopiedUrl(clipText, force = false)
        }
        runCatching { cm?.addPrimaryClipChangedListener(listener) }
        onDispose {
            runCatching { cm?.removePrimaryClipChangedListener(listener) }
        }
    }

    BackHandler(enabled = true) {
        when {
            copyPromptUrl != null -> copyPromptUrl = null
            showStreamsSheet -> {
                showExtraStreams = false
                showStreamsSheet = false
            }
            showTabsSheet -> showTabsSheet = false
            showLibrarySheet -> showLibrarySheet = false
            activeTab.webView?.canGoBack() == true -> activeTab.webView?.goBack()
            else -> onClose()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { hlsProbeExecutor.shutdownNow() }
            tabs.toList().forEach { destroyTabWebView(it) }
            webViewRef = null
        }
    }

    val isLoading = activeTab.loadProgress in 1..99

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VaultColors.PitchBlack)
            .statusBarsPadding()
            .then(
                if (youtubeAppMode) Modifier
                else Modifier.navigationBarsPadding()
            )
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Minimal dark browser toolbar (completely hidden in chromeless YouTube app mode)
            if (!youtubeAppMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(VaultColors.CharcoalDock)
                        .padding(horizontal = 4.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    ToolbarIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        enabled = activeTab.canGoBack,
                        onClick = { activeTab.webView?.goBack() }
                    )
                    ToolbarIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = "Forward",
                        enabled = activeTab.canGoForward,
                        onClick = { activeTab.webView?.goForward() }
                    )
                    ToolbarIconButton(
                        icon = if (isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                        contentDescription = if (isLoading) "Stop" else "Reload",
                        onClick = {
                            if (isLoading) activeTab.webView?.stopLoading()
                            else activeTab.webView?.reload()
                        }
                    )

                    // Editable URL / search bar
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp)
                            .clip(CircleShape)
                            .background(VaultColors.CharcoalCard)
                            .border(1.dp, config.defaultBorderColor, CircleShape)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        BasicTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                color = VaultColors.TextPrimary,
                                fontSize = 12.sp
                            ),
                            cursorBrush = SolidColor(VaultColors.TextPrimary),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Go
                            ),
                            keyboardActions = KeyboardActions(
                                onGo = { navigateToInput() }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // Share / Save current page link button
                    ToolbarIconButton(
                        icon = Icons.Rounded.Share,
                        contentDescription = "Save current link",
                        onClick = {
                            val active = activeTab.webView?.url?.takeIf { it.isNotBlank() } ?: activeTab.url
                            maybePromptCopiedUrl(active, force = true)
                        }
                    )

                    // Tab switcher badge
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showTabsSheet = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .border(1.5.dp, VaultColors.TextPrimary, RoundedCornerShape(5.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tabs.size.coerceAtMost(99).toString(),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = VaultColors.TextPrimary
                            )
                        }
                    }

                    // Adblock shield toggle (ON by default)
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(
                                if (adblockEnabled) VaultColors.SavedCheck.copy(alpha = 0.16f)
                                else Color.Transparent
                            )
                            .clickable {
                                val next = !adblockEnabled
                                adblockEnabled = next
                                adblockEnabledRef.set(next)
                                injectYouTubeAdblockIfNeeded(activeTab.webView, activeTab.url)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = if (adblockEnabled) "Adblock ON" else "Adblock OFF",
                            tint = if (adblockEnabled) VaultColors.SavedCheck else VaultColors.TextTertiary,
                            modifier = Modifier.size(17.dp)
                        )
                    }

                    // Compact ⋮ overflow menu
                    Box {
                        ToolbarIconButton(
                            icon = Icons.Rounded.MoreVert,
                            contentDescription = "Browser menu",
                            onClick = { showOverflowMenu = true }
                        )
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false },
                            containerColor = VaultColors.ElevatedSheet
                        ) {
                            DropdownMenuItem(
                                leadingIcon = {
                                    Icon(Icons.Rounded.Home, contentDescription = null, tint = VaultColors.TextPrimary)
                                },
                                text = { Text("Home", color = VaultColors.TextPrimary) },
                                onClick = {
                                    showOverflowMenu = false
                                    activeTab.url = DEFAULT_START_URL
                                    urlInput = DEFAULT_START_URL
                                    activeTab.webView?.loadUrl(DEFAULT_START_URL)
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = {
                                    Icon(
                                        if (isCurrentBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                        contentDescription = null,
                                        tint = if (isCurrentBookmarked) VaultColors.SavedCheck else VaultColors.TextPrimary
                                    )
                                },
                                text = {
                                    Text(
                                        if (isCurrentBookmarked) "Remove bookmark" else "Bookmark page",
                                        color = VaultColors.TextPrimary
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    toggleBookmark()
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = {
                                    Icon(Icons.Rounded.History, contentDescription = null, tint = VaultColors.TextPrimary)
                                },
                                text = { Text("Bookmarks & History", color = VaultColors.TextPrimary) },
                                onClick = {
                                    showOverflowMenu = false
                                    showLibrarySheet = true
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.DesktopWindows,
                                        contentDescription = null,
                                        tint = if (activeTab.desktopMode) VaultColors.SavedCheck else VaultColors.TextPrimary
                                    )
                                },
                                text = {
                                    Text(
                                        if (activeTab.desktopMode) "Desktop site: ON" else "Desktop site: OFF",
                                        color = if (activeTab.desktopMode) VaultColors.SavedCheck else VaultColors.TextPrimary
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    toggleDesktopMode()
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = {
                                    Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, tint = VaultColors.TextPrimary)
                                },
                                text = { Text("Open in external browser", color = VaultColors.TextPrimary) },
                                onClick = {
                                    showOverflowMenu = false
                                    runCatching {
                                        val external = Intent(Intent.ACTION_VIEW, Uri.parse(activeTab.url))
                                        context.startActivity(external)
                                    }
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = {
                                    Icon(Icons.Rounded.Close, contentDescription = null, tint = VaultColors.SubtleDanger)
                                },
                                text = { Text("Close browser", color = VaultColors.SubtleDanger) },
                                onClick = {
                                    showOverflowMenu = false
                                    onClose()
                                }
                            )
                        }
                    }
                }
            }

            // Thin loading progress bar under toolbar (also shown subtly in YouTube mode while loading)
            if (isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(Color.White.copy(alpha = 0.10f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(activeTab.loadProgress / 100f)
                            .height(2.dp)
                            .background(VaultColors.PopIndigo)
                    )
                }
            } else if (!youtubeAppMode) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
            }

            // Multi-tab WebView host container (preserves WebView state/scroll/playback across tab switches)
            AndroidView(
                factory = { ctx ->
                    FrameLayout(ctx).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                    }
                },
                update = { container ->
                    val wv = activeTab.webView ?: createWebViewForTab(container.context, activeTab)
                    webViewRef = wv
                    if (container.childCount != 1 || container.getChildAt(0) !== wv) {
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        container.removeAllViews()
                        container.addView(wv)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .then(
                        if (youtubeAppMode) Modifier.navigationBarsPadding().padding(bottom = 78.dp)
                        else Modifier
                    )
            )
        }

        // Floating Download Grabber Pill
        AnimatedVisibility(
            visible = detectedStreams.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .then(if (youtubeAppMode) Modifier.navigationBarsPadding() else Modifier)
                .padding(bottom = if (youtubeAppMode) 90.dp else 22.dp)
        ) {
            Box(
                modifier = Modifier
                    .bounceClick(pressedScale = 0.94f, haptic = true) {
                        showExtraStreams = false
                        showStreamsSheet = true
                    }
                    .clip(CircleShape)
                    .background(VaultColors.PopIndigo)
                    .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = VaultColors.LightInk,
                        modifier = Modifier.size(19.dp)
                    )
                    Text(
                        text = "DOWNLOAD (${detectedStreams.size})",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.5.sp,
                            fontFeatureSettings = "tnum"
                        ),
                        color = VaultColors.LightInk
                    )
                }
            }
        }
    }

    // Tab switcher sheet
    if (showTabsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTabsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = VaultShapes.SheetTop,
            containerColor = VaultColors.CharcoalElevated,
            contentColor = VaultColors.LightInk
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Open Tabs (${tabs.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = VaultColors.TextPrimary
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable { openNewTab(DEFAULT_START_URL) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "New Tab",
                            tint = VaultColors.TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "New Tab",
                            style = MaterialTheme.typography.labelMedium,
                            color = VaultColors.TextPrimary
                        )
                    }
                }
                HorizontalDivider(color = config.defaultBorderColor)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(tabs, key = { it.id }) { tab ->
                        val isActive = tab.id == activeTabId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isActive) Color(0xFF1F1F24) else Color(0xFF141417))
                                .border(
                                    width = 1.dp,
                                    color = if (isActive) VaultColors.SavedCheck else config.defaultBorderColor,
                                    shape = RoundedCornerShape(14.dp)
                                )
                                .clickable {
                                    activeTabId = tab.id
                                    urlInput = tab.url
                                    showTabsSheet = false
                                }
                                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tab.title.ifBlank { tab.url },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                    color = VaultColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = tab.url,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = VaultColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .clickable { closeTab(tab) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Close tab",
                                    tint = VaultColors.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Bookmarks & History sheet
    if (showLibrarySheet) {
        val entries = if (libraryShowHistory) history else bookmarks
        ModalBottomSheet(
            onDismissRequest = { showLibrarySheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = VaultShapes.SheetTop,
            containerColor = VaultColors.CharcoalElevated,
            contentColor = VaultColors.LightInk
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (!libraryShowHistory) VaultColors.TextPrimary else Color.White.copy(alpha = 0.08f))
                            .clickable { libraryShowHistory = false }
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = "Bookmarks (${bookmarks.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (!libraryShowHistory) VaultColors.PitchBlack else VaultColors.TextPrimary
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (libraryShowHistory) VaultColors.TextPrimary else Color.White.copy(alpha = 0.08f))
                            .clickable { libraryShowHistory = true }
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = "History (${history.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (libraryShowHistory) VaultColors.PitchBlack else VaultColors.TextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (libraryShowHistory && history.isNotEmpty()) {
                        Text(
                            text = "Clear",
                            style = MaterialTheme.typography.labelMedium,
                            color = VaultColors.SubtleDanger,
                            modifier = Modifier
                                .clickable {
                                    history.clear()
                                    BrowserStorage.saveHistory(context, emptyList())
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                }
                HorizontalDivider(color = config.defaultBorderColor)
                if (entries.isEmpty()) {
                    Text(
                        text = if (libraryShowHistory) "No browsing history yet." else "No bookmarks saved yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = VaultColors.TextTertiary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(320.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(entries, key = { "${libraryShowHistory}_${it.url}_${it.timestamp}" }) { entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF141417))
                                    .clickable {
                                        showLibrarySheet = false
                                        activeTab.url = entry.url
                                        urlInput = entry.url
                                        activeTab.webView?.loadUrl(entry.url)
                                    }
                                    .padding(start = 12.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.title,
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                        color = VaultColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = entry.url,
                                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                        color = VaultColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (!libraryShowHistory) {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                bookmarks.removeAll { it.url == entry.url }
                                                BrowserStorage.saveBookmarks(context, bookmarks.toList())
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "Remove bookmark",
                                            tint = VaultColors.TextSecondary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Detected streams & destination picker sheet
    if (showStreamsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val topStream = detectedStreams.firstOrNull()
        val extraStreams = if (detectedStreams.size > 1) detectedStreams.drop(1) else emptyList()
        val visibleStreams = remember(detectedStreams.toList(), showExtraStreams) {
            when {
                topStream == null -> emptyList()
                showExtraStreams -> listOf(topStream) + extraStreams
                else -> listOf(topStream)
            }
        }
        ModalBottomSheet(
            onDismissRequest = {
                showExtraStreams = false
                showStreamsSheet = false
            },
            sheetState = sheetState,
            shape = VaultShapes.SheetTop,
            containerColor = VaultColors.CharcoalElevated,
            contentColor = VaultColors.LightInk,
            scrimColor = Color.Black.copy(alpha = 0.68f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Detected Streams (${detectedStreams.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = VaultColors.TextPrimary
                    )
                    Text(
                        text = "Clear",
                        style = MaterialTheme.typography.labelMedium,
                        color = VaultColors.TextSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                detectedStreams.clear()
                                showExtraStreams = false
                                showStreamsSheet = false
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                HorizontalDivider(color = config.defaultBorderColor)

                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (UrlUtils.isValidHttpUrl(currentPageUrl)) {
                        item(key = "save_current_page_url") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(VaultShapes.BentoTile)
                                    .background(VaultColors.CharcoalCard)
                                    .border(
                                        1.dp,
                                        VaultColors.PopSage.copy(alpha = 0.55f),
                                        VaultShapes.BentoTile
                                    )
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(VaultColors.PopSage)
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = "PAGE",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.ExtraBold
                                            ),
                                            color = VaultColors.DarkInk
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Save Current Page URL",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = VaultColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = currentPageUrl,
                                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                            color = VaultColors.TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        StreamDestButton(
                                            icon = Icons.Rounded.SmartDisplay,
                                            label = "Vault",
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                val pageUrl = webViewRef?.url?.takeIf { it.isNotBlank() } ?: currentPageUrl
                                                val ua = webViewRef?.settings?.userAgentString
                                                val cookie = runCatching {
                                                    CookieManager.getInstance().getCookie(pageUrl)
                                                }.getOrNull()
                                                showStreamsSheet = false
                                                onDownloadStream(pageUrl, VaultCategory.SFW, pageUrl, ua, cookie, false)
                                            }
                                        )
                                        StreamDestButton(
                                            icon = Icons.Rounded.Lock,
                                            label = "Private",
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                val pageUrl = webViewRef?.url?.takeIf { it.isNotBlank() } ?: currentPageUrl
                                                val ua = webViewRef?.settings?.userAgentString
                                                val cookie = runCatching {
                                                    CookieManager.getInstance().getCookie(pageUrl)
                                                }.getOrNull()
                                                showStreamsSheet = false
                                                onDownloadStream(pageUrl, VaultCategory.NSFW, pageUrl, ua, cookie, false)
                                            }
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        StreamDestButton(
                                            icon = Icons.Rounded.MusicNote,
                                            label = "Music",
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                val pageUrl = webViewRef?.url?.takeIf { it.isNotBlank() } ?: currentPageUrl
                                                val ua = webViewRef?.settings?.userAgentString
                                                val cookie = runCatching {
                                                    CookieManager.getInstance().getCookie(pageUrl)
                                                }.getOrNull()
                                                showStreamsSheet = false
                                                onDownloadStream(pageUrl, VaultCategory.MUSIC, pageUrl, ua, cookie, false)
                                            }
                                        )
                                        StreamDestButton(
                                            icon = Icons.Rounded.Download,
                                            label = "Gallery",
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                val pageUrl = webViewRef?.url?.takeIf { it.isNotBlank() } ?: currentPageUrl
                                                val ua = webViewRef?.settings?.userAgentString
                                                val cookie = runCatching {
                                                    CookieManager.getInstance().getCookie(pageUrl)
                                                }.getOrNull()
                                                showStreamsSheet = false
                                                onDownloadStream(pageUrl, VaultCategory.SFW, pageUrl, ua, cookie, true)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    items(
                        items = visibleStreams,
                        key = { it.cleanUrl }
                    ) { stream ->
                        val isMain = topStream?.cleanUrl == stream.cleanUrl
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isMain) Color(0xFF19191E) else Color(0xFF141417))
                                .border(
                                    1.dp,
                                    if (isMain) config.specularBorderColor else config.defaultBorderColor,
                                    RoundedCornerShape(14.dp)
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(
                                            if (stream.isYouTubePage) VaultColors.PopCoral
                                            else VaultColors.PopIceBlue
                                        )
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = stream.badge,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.ExtraBold
                                        ),
                                        color = VaultColors.DarkInk
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        val isRealMain = isMain && (stream.isYouTubePage || stream.isFromVideoElement)
                                        Text(
                                            text = if (isRealMain) "Main Video" else stream.filename,
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = VaultColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (isMain && !stream.isYouTubePage) {
                                            Text(
                                                text = "Top",
                                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                                                color = VaultColors.SavedCheck
                                            )
                                        }
                                    }
                                    val subtitle = buildString {
                                        append(stream.host)
                                        if (stream.hintText.isNotBlank()) {
                                            append(" · ")
                                            append(stream.hintText)
                                        } else if (isMain && stream.isFromVideoElement) {
                                            append(" · ")
                                            append(stream.filename)
                                        }
                                    }
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                        color = if (stream.isPlaying) VaultColors.SavedCheck else VaultColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    StreamDestButton(
                                        icon = Icons.Rounded.SmartDisplay,
                                        label = "Vault",
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            val ref = webViewRef?.url ?: currentPageUrl
                                            val ua = webViewRef?.settings?.userAgentString
                                            val cookie = runCatching {
                                                CookieManager.getInstance().getCookie(stream.url)
                                            }.getOrNull()
                                            showStreamsSheet = false
                                            onDownloadStream(stream.url, VaultCategory.SFW, ref, ua, cookie, false)
                                        }
                                    )
                                    StreamDestButton(
                                        icon = Icons.Rounded.Lock,
                                        label = "Private",
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            val ref = webViewRef?.url ?: currentPageUrl
                                            val ua = webViewRef?.settings?.userAgentString
                                            val cookie = runCatching {
                                                CookieManager.getInstance().getCookie(stream.url)
                                            }.getOrNull()
                                            showStreamsSheet = false
                                            onDownloadStream(stream.url, VaultCategory.NSFW, ref, ua, cookie, false)
                                        }
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    StreamDestButton(
                                        icon = Icons.Rounded.MusicNote,
                                        label = "Music",
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            val ref = webViewRef?.url ?: currentPageUrl
                                            val ua = webViewRef?.settings?.userAgentString
                                            val cookie = runCatching {
                                                CookieManager.getInstance().getCookie(stream.url)
                                            }.getOrNull()
                                            showStreamsSheet = false
                                            onDownloadStream(stream.url, VaultCategory.MUSIC, ref, ua, cookie, false)
                                        }
                                    )
                                    StreamDestButton(
                                        icon = Icons.Rounded.Download,
                                        label = "Gallery",
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            val ref = webViewRef?.url ?: currentPageUrl
                                            val ua = webViewRef?.settings?.userAgentString
                                            val cookie = runCatching {
                                                CookieManager.getInstance().getCookie(stream.url)
                                            }.getOrNull()
                                            showStreamsSheet = false
                                            onDownloadStream(stream.url, VaultCategory.SFW, ref, ua, cookie, true)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    if (extraStreams.isNotEmpty()) {
                        item(key = "toggle_extra_streams") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .border(1.dp, config.defaultBorderColor, RoundedCornerShape(12.dp))
                                    .clickable { showExtraStreams = !showExtraStreams }
                                    .padding(vertical = 11.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (showExtraStreams) {
                                        "Hide extra streams"
                                    } else {
                                        "Show ${extraStreams.size} more ${if (extraStreams.size == 1) "stream" else "streams"}"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = VaultColors.TextSecondary
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    // Copy-Link-to-Save / Share-Current-Link prompt sheet
    copyPromptUrl?.let { targetUrl ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val isYtMusicPlaylist = UrlUtils.isYouTubePlaylistUrl(targetUrl) && UrlUtils.isMusicYouTubeUrl(targetUrl)
        ModalBottomSheet(
            onDismissRequest = { copyPromptUrl = null },
            sheetState = sheetState,
            shape = VaultShapes.SheetTop,
            containerColor = VaultColors.CharcoalElevated,
            contentColor = VaultColors.LightInk,
            scrimColor = Color.Black.copy(alpha = 0.68f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Save link to:",
                    style = MaterialTheme.typography.titleMedium,
                    color = VaultColors.TextPrimary
                )
                Text(
                    text = targetUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = VaultColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (isYtMusicPlaylist) {
                    Text(
                        text = "YouTube Music playlist · defaults to Music",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                        color = VaultColors.SavedCheck
                    )
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StreamDestButton(
                            icon = Icons.Rounded.SmartDisplay,
                            label = "Vault",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val ref = webViewRef?.url ?: currentPageUrl
                                val ua = webViewRef?.settings?.userAgentString
                                val cookie = runCatching {
                                    CookieManager.getInstance().getCookie(targetUrl)
                                }.getOrNull()
                                val dest = if (isYtMusicPlaylist) VaultCategory.MUSIC else VaultCategory.SFW
                                copyPromptUrl = null
                                onDownloadStream(targetUrl, dest, ref, ua, cookie, false)
                            }
                        )
                        StreamDestButton(
                            icon = Icons.Rounded.Lock,
                            label = "Private",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val ref = webViewRef?.url ?: currentPageUrl
                                val ua = webViewRef?.settings?.userAgentString
                                val cookie = runCatching {
                                    CookieManager.getInstance().getCookie(targetUrl)
                                }.getOrNull()
                                copyPromptUrl = null
                                onDownloadStream(targetUrl, VaultCategory.NSFW, ref, ua, cookie, false)
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StreamDestButton(
                            icon = Icons.Rounded.MusicNote,
                            label = "Music",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val ref = webViewRef?.url ?: currentPageUrl
                                val ua = webViewRef?.settings?.userAgentString
                                val cookie = runCatching {
                                    CookieManager.getInstance().getCookie(targetUrl)
                                }.getOrNull()
                                copyPromptUrl = null
                                onDownloadStream(targetUrl, VaultCategory.MUSIC, ref, ua, cookie, false)
                            }
                        )
                        StreamDestButton(
                            icon = Icons.Rounded.Download,
                            label = "Save to Gallery",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val ref = webViewRef?.url ?: currentPageUrl
                                val ua = webViewRef?.settings?.userAgentString
                                val cookie = runCatching {
                                    CookieManager.getInstance().getCookie(targetUrl)
                                }.getOrNull()
                                copyPromptUrl = null
                                onDownloadStream(targetUrl, VaultCategory.SFW, ref, ua, cookie, true)
                            }
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { copyPromptUrl = null }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelMedium,
                        color = VaultColors.TextSecondary
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun ToolbarIconButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) VaultColors.TextPrimary else VaultColors.TextTertiary.copy(alpha = 0.5f),
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun StreamDestButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val (bg, fg) = when {
        label.equals("Vault", ignoreCase = true) -> VaultColors.PopIndigo to VaultColors.LightInk
        label.equals("Private", ignoreCase = true) -> VaultColors.PopCoral to VaultColors.DarkInk
        label.equals("Music", ignoreCase = true) -> VaultColors.PopMarigold to VaultColors.DarkInk
        else -> VaultColors.PopSage to VaultColors.DarkInk
    }
    Row(
        modifier = modifier
            .height(40.dp)
            .bounceClick(pressedScale = 0.95f, onClick = onClick)
            .clip(CircleShape)
            .background(bg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = fg,
            modifier = Modifier.size(15.dp)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            ),
            color = fg
        )
    }
}
