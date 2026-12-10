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
 * Every <script> block on the page is checked (not just the two known script IDs), since
 * TikTok sometimes reorders attributes or renames that ID — scanning everything is slower
 * but far less likely to come back empty just because one specific tag shape changed.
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

        if (found.isEmpty()) {
            error("TikTok page loaded but no video data was found in it (page shape may have changed, or this wasn't a real profile page)")
        }
        return found
    }

    private fun downloadHtml(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 15000; conn.readTimeout = 20000
        try {
            if (conn.responseCode != 200) error("TikTok HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }

    /**
     * Pulls the inner content of every <script> tag on the page that looks like a JSON object
     * (starts with "{"), regardless of its id or attribute order. Script bodies that are plain
     * JavaScript, not JSON, are skipped by this filter before anything tries to parse them.
     */
    private fun extractScriptJsons(html: String): List<String> {
        val re = Regex("""<script[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
        return re.findAll(html)
            .map { it.groupValues[1].trim() }
            .filter { it.startsWith("{") }
            .toList()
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
