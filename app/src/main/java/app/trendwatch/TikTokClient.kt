package app.trendwatch

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Reads a public TikTok profile page directly — there is no official API for this. TikTok embeds
 * its video data as JSON inside the page itself; this looks for any object that looks like a
 * video entry (has an id, a caption, and play/like counts) wherever it happens to sit in that
 * JSON, so a small layout change on TikTok's end is less likely to break this entirely.
 *
 * Only shows the videos TikTok includes on the first load of the profile page (its most recent
 * ones). There is no way to reach a channel's full history or an "all-time top videos" list this
 * way. This can stop working at any time if TikTok changes the page or blocks the request.
 */
object TikTokClient {
    private const val UA = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    data class RawVideo(val id: String, val title: String, val views: Long?, val likes: Long?)

    fun fetchProfileVideos(profileUrl: String): List<RawVideo> {
        val html = downloadHtml(profileUrl) // a blocked or failed request is reported, not hidden
        val found = mutableListOf<RawVideo>()
        val seen = mutableSetOf<String>()

        for (scriptJson in extractScriptJsons(html)) {
            val root = try { JSONObject(scriptJson) } catch (e: Exception) { continue }
            collectVideoLike(root, found, seen)
        }
        return found
    }

    private fun downloadHtml(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", UA)
        conn.connectTimeout = 15000; conn.readTimeout = 20000
        try {
            if (conn.responseCode != 200) error("TikTok HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }

    /** Pulls out the contents of every <script> tag that looks like it carries TikTok's page data. */
    private fun extractScriptJsons(html: String): List<String> {
        val ids = listOf("__UNIVERSAL_DATA_FOR_REHYDRATION__", "SIGI_STATE")
        val out = mutableListOf<String>()
        for (id in ids) {
            val re = Regex("""<script id="$id"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            re.find(html)?.let { out.add(it.groupValues[1]) }
        }
        return out
    }

    /** Recursively looks for objects shaped like a TikTok video entry, anywhere in the tree. */
    private fun collectVideoLike(node: Any?, out: MutableList<RawVideo>, seen: MutableSet<String>) {
        when (node) {
            is JSONObject -> {
                val id = node.optString("id", "")
                val desc = if (node.has("desc")) node.optString("desc") else null
                val stats = node.optJSONObject("stats")
                if (id.isNotBlank() && desc != null && stats != null && id !in seen) {
                    seen.add(id)
                    val views = stats.optString("playCount").toLongOrNull()
                    val likes = stats.optString("diggCount").toLongOrNull()
                    out.add(RawVideo(id, desc, views, likes))
                }
                node.keys().forEach { k -> collectVideoLike(node.opt(k), out, seen) }
            }
            is JSONArray -> for (i in 0 until node.length()) collectVideoLike(node.opt(i), out, seen)
            else -> {}
        }
    }
}
