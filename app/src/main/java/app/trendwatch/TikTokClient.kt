package app.trendwatch

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Reads a public TikTok profile (no login needed). TikTok recognises plain web requests as bots
 * and sends a page with no video data, so the profile is opened in a hidden in-app browser
 * (WebView) instead, which loads it like a normal visit.
 *
 * Once the page has loaded, two things are read from it:
 *  1. The video data TikTok embeds as JSON in the page (views, likes, caption), if present.
 *  2. The video grid shown on the page (video link, view count, caption), as a fallback.
 *
 * Only the videos TikTok shows first on the profile (its most recent ones) are available; there
 * is no way to reach a profile's full history or "most popular" list this way. TikTok can change
 * its page or block this at any time.
 */
object TikTokClient {
    data class RawVideo(val id: String, val title: String, val views: Long?, val likes: Long?)

    private const val POLL_MS = 2000L
    private const val MAX_POLLS = 12
    private const val TOTAL_TIMEOUT_MS = 60_000L

    /** Small check run repeatedly: how many video links are on the page, and is embedded data there. */
    private const val STATE_JS = """(function(){
        var n = document.querySelectorAll('a[href*="/video/"]').length;
        var d = document.documentElement.innerHTML.indexOf('playCount') > -1;
        return JSON.stringify({n:n, d:d});
    })()"""

    /** Reads the video grid and the whole page once it has loaded. */
    private const val READ_JS = """(function(){
        var cards = []; var seen = {};
        document.querySelectorAll('a[href*="/video/"]').forEach(function(a){
            var m = a.href.match(/\/video\/(\d+)/);
            if (!m || seen[m[1]]) return;
            seen[m[1]] = 1;
            var box = a.closest('[data-e2e="user-post-item"]') || a.parentElement || a;
            var v = box.querySelector('[data-e2e="video-views"]');
            var img = a.querySelector('img');
            cards.push({id: m[1], views: v ? v.textContent : '', title: (img && img.alt) || a.getAttribute('title') || ''});
        });
        return JSON.stringify({cards: cards, html: document.documentElement.outerHTML});
    })()"""

    suspend fun fetchProfileVideos(c: Context, profileUrl: String): List<RawVideo> {
        // Share links carry tracking after "?"; the page itself doesn't need it.
        val clean = profileUrl.trim().substringBefore("?")
        val handle = Regex("""/@([\w.\-]+)""").find(clean)?.groupValues?.get(1)?.lowercase()
        val (cardsJson, html) = loadInWebView(c.applicationContext, clean)

        val found = mutableListOf<RawVideo>()
        val seen = mutableSetOf<String>()

        for (scriptJson in extractScriptJsons(html)) {
            val root = try { JSONObject(scriptJson) } catch (e: Exception) { continue }
            collectVideoLike(root, handle, found, seen)
        }

        // Fallback / top-up: the grid shown on the page (views only, no likes).
        val cards = runCatching { JSONArray(cardsJson) }.getOrNull()
        if (cards != null) {
            for (i in 0 until cards.length()) {
                val o = cards.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isBlank() || id in seen) continue
                seen.add(id)
                found.add(RawVideo(id, o.optString("title").ifBlank { "TikTok video $id" }, parseCount(o.optString("views")), null))
            }
        }

        if (found.isEmpty()) {
            error("TikTok opened in the in-app browser but no videos were found (it may be showing a check page, or the layout changed)")
        }
        return found
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun loadInWebView(ctx: Context, url: String): Pair<String, String> {
        try {
            return withTimeout(TOTAL_TIMEOUT_MS) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine<Pair<String, String>> { cont ->
                        val handler = Handler(Looper.getMainLooper())
                        val wv = WebView(ctx)
                        var done = false

                        fun cleanup() {
                            try { wv.stopLoading(); wv.destroy() } catch (e: Exception) { /* already gone */ }
                        }
                        fun finish(cards: String, html: String) {
                            if (done) return
                            done = true
                            cleanup()
                            if (cont.isActive) cont.resume(Pair(cards, html))
                        }
                        fun fail(message: String) {
                            if (done) return
                            done = true
                            cleanup()
                            if (cont.isActive) cont.resumeWithException(RuntimeException(message))
                        }
                        fun readAll() {
                            if (done) return
                            wv.evaluateJavascript(READ_JS) { raw ->
                                val json = decodeJs(raw)?.let { runCatching { JSONObject(it) }.getOrNull() }
                                finish(json?.optJSONArray("cards")?.toString() ?: "[]", json?.optString("html").orEmpty())
                            }
                        }
                        var polls = 0
                        fun poll() {
                            if (done) return
                            wv.evaluateJavascript(STATE_JS) { raw ->
                                if (!done) {
                                    val state = decodeJs(raw)?.let { runCatching { JSONObject(it) }.getOrNull() }
                                    val ready = state != null && (state.optInt("n") > 0 || state.optBoolean("d"))
                                    polls++
                                    if (ready || polls >= MAX_POLLS) {
                                        // Let the rest of the grid fill in before reading it.
                                        handler.postDelayed({ readAll() }, if (ready) 1500L else 0L)
                                    } else {
                                        handler.postDelayed({ poll() }, POLL_MS)
                                    }
                                }
                            }
                        }

                        wv.settings.javaScriptEnabled = true
                        wv.settings.domStorageEnabled = true
                        CookieManager.getInstance().setAcceptCookie(true)
                        wv.webViewClient = object : WebViewClient() {
                            private var started = false
                            override fun onPageFinished(view: WebView?, u: String?) {
                                if (!started) {
                                    started = true
                                    handler.postDelayed({ poll() }, 1500L)
                                }
                            }
                            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                                if (request?.isForMainFrame == true) {
                                    fail("TikTok page failed to load: ${error?.description ?: "unknown error"}")
                                }
                            }
                        }
                        cont.invokeOnCancellation {
                            handler.post {
                                if (!done) { done = true; cleanup() }
                            }
                        }
                        wv.loadUrl(url)
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            error("TikTok page didn't finish loading within 60 seconds")
        }
    }

    /** evaluateJavascript hands back the script's result as a JSON-quoted string; unwrap it. */
    private fun decodeJs(raw: String?): String? {
        if (raw == null || raw == "null") return null
        return runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
    }

    /** "1.2M" -> 1200000, "5231" -> 5231, "12,300" -> 12300. Null if it isn't a number. */
    private fun parseCount(text: String): Long? {
        val t = text.trim().replace(",", "")
        if (t.isEmpty()) return null
        val mult = when (t.last().uppercaseChar()) { 'K' -> 1_000.0; 'M' -> 1_000_000.0; 'B' -> 1_000_000_000.0; else -> 1.0 }
        val num = (if (mult == 1.0) t else t.dropLast(1)).toDoubleOrNull() ?: return null
        return Math.round(num * mult)
    }

    /**
     * Inner content of every <script> tag that looks like a JSON object (starts with "{"),
     * whatever its id or attribute order.
     */
    private fun extractScriptJsons(html: String): List<String> {
        val re = Regex("""<script[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
        return re.findAll(html)
            .map { it.groupValues[1].trim() }
            .filter { it.startsWith("{") }
            .toList()
    }

    /** Recursively looks for objects shaped like a TikTok video entry, anywhere in the tree. */
    private fun collectVideoLike(node: Any?, handle: String?, out: MutableList<RawVideo>, seen: MutableSet<String>) {
        when (node) {
            is JSONObject -> {
                val id = node.optString("id", "")
                val desc = if (node.has("desc")) node.optString("desc") else null
                val stats = node.optJSONObject("stats")
                if (id.isNotBlank() && desc != null && stats != null && id !in seen && isByHandle(node, handle)) {
                    seen.add(id)
                    val views = stats.optString("playCount").toLongOrNull()
                    val likes = stats.optString("diggCount").toLongOrNull()
                    out.add(RawVideo(id, desc.ifBlank { "TikTok video $id" }, views, likes))
                }
                node.keys().forEach { k -> collectVideoLike(node.opt(k), handle, out, seen) }
            }
            is JSONArray -> for (i in 0 until node.length()) collectVideoLike(node.opt(i), handle, out, seen)
            else -> {}
        }
    }

    /** Skips videos from other accounts (suggestions on the page). Accepts when the author isn't stated. */
    private fun isByHandle(video: JSONObject, handle: String?): Boolean {
        if (handle == null) return true
        val author = video.opt("author")
        val name = when (author) {
            is String -> author
            is JSONObject -> author.optString("uniqueId", "")
            else -> ""
        }
        return name.isBlank() || name.lowercase() == handle
    }
}
