package app.trendwatch

import android.content.Context
import android.webkit.CookieManager
import java.net.HttpURLConnection
import java.net.URL

/**
 * Reads a Facebook page using the session saved by FacebookLoginActivity. There is no official
 * way to do this for an arbitrary page's videos without Facebook's own ad-platform APIs, so this
 * reads the plain mobile site directly, the same way a logged-in browser would. Facebook's markup
 * changes often and automated visits carry a real risk of the account being flagged — this is the
 * most fragile part of Profiles, and may need adjusting once tried for real.
 */
object FacebookClient {
    private const val UA = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    data class RawVideo(val id: String, val title: String, val views: Long?)

    fun isLoggedIn(): Boolean {
        val cookie = CookieManager.getInstance().getCookie("https://m.facebook.com")
        return cookie != null && cookie.contains("c_user=")
    }

    fun fetchPageVideos(c: Context, pageUrl: String): List<RawVideo> {
        if (!isLoggedIn()) return emptyList()
        val html = try { download(pageUrl) } catch (e: Exception) { return emptyList() }
        return parseVideos(html)
    }

    private fun download(url: String): String {
        val cookie = CookieManager.getInstance().getCookie(url) ?: CookieManager.getInstance().getCookie("https://m.facebook.com")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", UA)
        if (cookie != null) conn.setRequestProperty("Cookie", cookie)
        conn.connectTimeout = 15000; conn.readTimeout = 20000
        try {
            if (conn.responseCode != 200) error("Facebook HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }

    /** Best-effort: looks for video permalinks and whatever view-count text sits near them. */
    private fun parseVideos(html: String): List<RawVideo> {
        val linkPattern = Regex("""href="(/[^"]*?/videos/(\d+)[^"]*)"""")
        val seen = mutableSetOf<String>()
        val out = mutableListOf<RawVideo>()
        for (m in linkPattern.findAll(html)) {
            val id = m.groupValues[2]
            if (id in seen) continue
            seen.add(id)
            val windowStart = (m.range.first - 400).coerceAtLeast(0)
            val nearby = html.substring(windowStart, m.range.first)
            val title = Regex("""aria-label="([^"]{3,120})"""").findAll(nearby).lastOrNull()?.groupValues?.get(1) ?: "(untitled video)"
            val views = Regex("""([\d.,]+[KM]?)\s*views""", RegexOption.IGNORE_CASE).findAll(nearby).lastOrNull()
                ?.groupValues?.get(1)?.let(::parseCount)
            out.add(RawVideo(id, title, views))
        }
        return out
    }

    private fun parseCount(s: String): Long? {
        val t = s.trim().replace(",", "")
        return when {
            t.endsWith("K", true) -> t.dropLast(1).toDoubleOrNull()?.times(1_000)?.toLong()
            t.endsWith("M", true) -> t.dropLast(1).toDoubleOrNull()?.times(1_000_000)?.toLong()
            else -> t.toDoubleOrNull()?.toLong()
        }
    }
}
