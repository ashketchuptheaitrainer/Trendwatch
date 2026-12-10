package app.trendwatch

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.concurrent.thread

/**
 * Facebook, read by you. This screen is a Facebook browser inside TrendWatch. You open a Page's
 * Reels or Videos tab and scroll; while this screen is open, the video tiles that are on the page
 * (link, caption, view count) are read and kept. When you tap "Save and close" (or leave the
 * screen) they are saved as one reading for that profile. Nothing is read when this screen is
 * closed, nothing is clicked or scrolled for you, and no other app is touched.
 */
class FacebookScanActivity : ComponentActivity() {

    private class Tile(val id: String, var url: String, var title: String, var views: Long?)

    private lateinit var webView: WebView
    private lateinit var status: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val collected = LinkedHashMap<String, Tile>()
    private var profileId = ""
    private var profileName = ""
    private var baseUrl = ""
    private var dirty = false
    private var linksOnPage = 0
    private var polling = false

    private val pollTask = object : Runnable {
        override fun run() {
            if (!polling) return
            webView.evaluateJavascript(READ_JS) { raw -> onRead(raw) }
            handler.postDelayed(this, POLL_MS)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        profileId = intent.getStringExtra("profileId").orEmpty()
        val snap = ProfilesStore.load(this).firstOrNull { it.profile.id == profileId }
        if (snap == null) { finish(); return }
        profileName = snap.profile.name
        baseUrl = snap.profile.url.trim().substringBefore("?").trimEnd('/')
        title = "Scan: $profileName"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val shortcuts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun shortcut(label: String, url: String) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { webView.loadUrl(url) }
        }
        shortcuts.addView(shortcut("Page", snap.profile.url), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (!baseUrl.contains("profile.php")) {
            shortcuts.addView(shortcut("Reels tab", "$baseUrl/reels"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            shortcuts.addView(shortcut("Videos tab", "$baseUrl/videos"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(shortcuts)

        webView = WebView(this)
        root.addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        status = TextView(this).apply {
            setPadding(24, 16, 24, 8)
            setTextColor(Color.BLACK)
            textSize = 13f
            text = "Open the Page's Reels or Videos tab and scroll. Videos are read while this screen is open."
        }
        root.addView(status)
        root.addView(Button(this).apply {
            text = "Save and close"
            isAllCaps = false
            gravity = Gravity.CENTER
            setOnClickListener { saveSession(); finish() }
        })
        setContentView(root)

        CookieManager.getInstance().setAcceptCookie(true)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.userAgentString = webView.settings.userAgentString + " Mobile"
        webView.webViewClient = object : WebViewClient() {
            // Stay inside the page; ignore attempts to open the Facebook app or other schemes.
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme ?: return false
                return scheme != "http" && scheme != "https"
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else { saveSession(); finish() }
            }
        })
        webView.loadUrl(snap.profile.url)
    }

    override fun onResume() {
        super.onResume()
        polling = true
        handler.postDelayed(pollTask, POLL_MS)
    }

    override fun onPause() {
        polling = false
        handler.removeCallbacks(pollTask)
        saveSession()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    /** Keeps what the page just showed. Tiles already seen are updated, never dropped. */
    private fun onRead(raw: String?) {
        if (raw == null || raw == "null") return
        val text = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: return
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
        linksOnPage = obj.optInt("found")
        val tiles = obj.optJSONArray("tiles")
        if (tiles != null) {
            for (i in 0 until tiles.length()) {
                val t = tiles.optJSONObject(i) ?: continue
                val id = t.optString("id")
                if (id.isBlank()) continue
                val views = parseCount(t.optString("views"))
                val caption = t.optString("caption").trim().ifBlank { t.optString("aria").trim() }
                val url = if (t.optString("href").contains("/reel/")) "https://www.facebook.com/reel/$id"
                else "https://www.facebook.com/watch/?v=$id"
                val existing = collected[id]
                if (existing == null) {
                    collected[id] = Tile(id, url, caption.ifBlank { "Facebook video $id" }, views)
                    dirty = true
                } else {
                    if (views != null && views != existing.views) { existing.views = views; dirty = true }
                    if (existing.title.startsWith("Facebook video") && caption.isNotBlank()) {
                        existing.title = caption; dirty = true
                    }
                }
            }
        }
        val withViews = collected.values.count { it.views != null }
        status.text = if (collected.isEmpty())
            "No videos read yet (${linksOnPage} video links on this page). Open a Reels or Videos tab and scroll."
        else "Read ${collected.size} videos, $withViews with views. Keep scrolling, then tap Save and close."
    }

    /** Saves everything read so far as one reading for this profile, then adds it to today's Profiles file. */
    private fun saveSession() {
        if (collected.isEmpty() || !dirty) return
        dirty = false
        val tiles = collected.values.map { Triple(it.id, it.title, it.url) }
        val stats = collected.values.associate { it.id to (it.views to (null as Long?)) }
        val c = applicationContext
        val pid = profileId
        val count = collected.size
        thread {
            val saveStart = System.currentTimeMillis()
            val snap = ProfilesStore.load(c).firstOrNull { it.profile.id == pid } ?: return@thread
            ProfileMerge.mergeAndSave(c, snap, tiles, stats, keepUnseen = true)
            ProfilesStore.setStatus(c, pid, "Scanned: $count videos read")
            val fresh = ProfilesStore.load(c).filter { it.profile.id == pid }.mapNotNull { s ->
                val v = s.videos.filter { it.lastCheckedAt >= saveStart }
                if (v.isEmpty()) null else s.copy(videos = v)
            }
            if (fresh.isNotEmpty()) {
                val t = System.currentTimeMillis()
                ProfilesLog.record(c, ProfilesExport.checkSection(fresh, t), t)
            }
            ProfilesLog.flush(c)
        }
    }

    /** "1.2K" -> 1200, "12,300" -> 12300, "1.5M views" -> 1500000. Null if there is no number. */
    private fun parseCount(text: String): Long? {
        val m = Regex("""([\d.,]+)\s?([KMBkmb]?)""").find(text.trim()) ?: return null
        val num = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val mult = when (m.groupValues[2].uppercase()) { "K" -> 1e3; "M" -> 1e6; "B" -> 1e9; else -> 1.0 }
        return Math.round(num * mult)
    }

    companion object {
        private const val POLL_MS = 2000L

        /**
         * Finds video links on the page (reels, /videos/, watch?v=) and reads the text of each tile:
         * a view count ("12K", "1.2M views", "3,400 plays") and the longest other line as the caption.
         */
        private const val READ_JS = """(function(){
            var tiles = []; var seen = {}; var found = 0;
            var links = document.querySelectorAll('a[href]');
            for (var i = 0; i < links.length; i++) {
                var a = links[i]; var h = a.href || '';
                var m = h.match(/\/reel\/(\d+)/) || h.match(/\/videos\/(?:[^\/?#]+\/)?(\d+)/) || h.match(/[?&]v=(\d+)/);
                if (!m) continue;
                found++;
                var id = m[1];
                if (seen[id]) continue;
                seen[id] = 1;
                var node = a; var text = (a.innerText || '').trim();
                for (var up = 0; up < 4 && text.length < 2 && node.parentElement; up++) {
                    node = node.parentElement; text = (node.innerText || '').trim();
                }
                var lines = text.split('\n').map(function(s){ return s.trim(); }).filter(function(s){ return s.length > 0; });
                var views = ''; var caption = '';
                var inline = text.match(/([\d.,]+\s?[KMBkmb]?)\s+(views|plays|view|play)\b/i);
                if (inline) views = inline[1];
                for (var j = 0; j < lines.length; j++) {
                    var L = lines[j];
                    var isCount = /^[\d.,]+\s?[KMBkmb]?$/.test(L);
                    var isTime = /^\d+:\d{2}$/.test(L);
                    if (!views && isCount) { views = L; continue; }
                    if (isCount || isTime) continue;
                    if (L.length > caption.length) caption = L;
                }
                tiles.push({id: id, href: h, views: views, caption: caption.substring(0, 200), aria: (a.getAttribute('aria-label') || '').substring(0, 200)});
            }
            return JSON.stringify({found: found, tiles: tiles});
        })()"""
    }
}
