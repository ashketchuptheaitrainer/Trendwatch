package app.trendwatch

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Talks to the official YouTube Data API v3, using the same key already set up as a GitHub
 * secret for the collector (baked into this app at build time — see BuildConfig.YOUTUBE_API_KEY).
 * No login needed; this only reads public channel data.
 */
object YouTubeClient {
    private const val BASE = "https://www.googleapis.com/youtube/v3"

    private fun get(path: String, params: Map<String, String>): JSONObject {
        val key = BuildConfig.YOUTUBE_API_KEY
        if (key.isBlank()) error("No YouTube key was built into this app")
        val query = (params + ("key" to key)).entries.joinToString("&") {
            "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        val conn = URL("$BASE/$path?$query").openConnection() as HttpURLConnection
        conn.connectTimeout = 15000; conn.readTimeout = 20000
        try {
            if (conn.responseCode != 200) {
                val body = try { conn.errorStream?.bufferedReader()?.use { it.readText() } } catch (e: Exception) { null }
                val msg = body?.let { runCatching { JSONObject(it).getJSONObject("error").optString("message") }.getOrNull() }
                error("YouTube API HTTP ${conn.responseCode}" + if (!msg.isNullOrBlank()) ": $msg" else "")
            }
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally { conn.disconnect() }
    }

    /** Resolves a channel/handle/legacy-username URL to a channel ID. Null if it can't be resolved. */
    fun resolveChannelId(url: String): String? {
        val u = url.trim()
        Regex("""/channel/([\w-]+)""").find(u)?.let { return it.groupValues[1] }

        Regex("""/@([\w.-]+)""").find(u)?.let { handle ->
            val r = get("channels", mapOf("part" to "id", "forHandle" to "@${handle.groupValues[1]}"))
            r.optJSONArray("items")?.optJSONObject(0)?.optString("id")?.let { return it }
        }
        Regex("""/user/([\w.-]+)""").find(u)?.let { user ->
            val r = get("channels", mapOf("part" to "id", "forUsername" to user.groupValues[1]))
            r.optJSONArray("items")?.optJSONObject(0)?.optString("id")?.let { return it }
        }
        // Fallback: search by whatever name-like text is in the URL.
        val guess = u.substringAfterLast("/").ifBlank { u }
        val r = get("search", mapOf("part" to "snippet", "type" to "channel", "q" to guess, "maxResults" to "1"))
        return r.optJSONArray("items")?.optJSONObject(0)?.optJSONObject("id")?.optString("channelId")
    }

    private fun uploadsPlaylistId(channelId: String): String? {
        val r = get("channels", mapOf("part" to "contentDetails", "id" to channelId))
        return r.optJSONArray("items")?.optJSONObject(0)
            ?.optJSONObject("contentDetails")?.optJSONObject("relatedPlaylists")?.optString("uploads")
    }

    private fun statsFor(videoIds: List<String>): Map<String, Pair<Long?, Long?>> {
        if (videoIds.isEmpty()) return emptyMap()
        val r = get("videos", mapOf("part" to "statistics", "id" to videoIds.joinToString(",")))
        val out = mutableMapOf<String, Pair<Long?, Long?>>()
        val items = r.optJSONArray("items") ?: return out
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            val id = it.getString("id")
            val stats = it.optJSONObject("statistics")
            val views = stats?.optString("viewCount")?.toLongOrNull()
            val likes = stats?.optString("likeCount")?.toLongOrNull()
            out[id] = views to likes
        }
        return out
    }

    data class RawVideo(val id: String, val title: String)

    /** The channel's most recent uploads (no stats yet — call statsFor separately or use fetchAll). */
    private fun latestVideos(uploadsPlaylistId: String, max: Int = 10): List<RawVideo> {
        val r = get("playlistItems", mapOf("part" to "snippet", "playlistId" to uploadsPlaylistId, "maxResults" to max.toString()))
        val items = r.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val sn = items.getJSONObject(i).optJSONObject("snippet") ?: return@mapNotNull null
            val vid = sn.optJSONObject("resourceId")?.optString("videoId") ?: return@mapNotNull null
            RawVideo(vid, sn.optString("title", ""))
        }
    }

    /** The channel's most-viewed videos of all time. Costs more quota than the other calls. */
    private fun topViewedVideos(channelId: String, max: Int = 10): List<RawVideo> {
        val r = get("search", mapOf(
            "part" to "snippet", "channelId" to channelId, "type" to "video",
            "order" to "viewCount", "maxResults" to max.toString(),
        ))
        val items = r.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val o = items.getJSONObject(i)
            val vid = o.optJSONObject("id")?.optString("videoId") ?: return@mapNotNull null
            RawVideo(vid, o.optJSONObject("snippet")?.optString("title", "") ?: "")
        }
    }

    /** Fetches latest + top-viewed for a channel, with stats, merging duplicates. Null channelId -> empty. */
    fun fetchChannelVideos(channelId: String): List<Pair<RawVideo, Pair<Long?, Long?>>> {
        val uploads = uploadsPlaylistId(channelId)
        val latest = uploads?.let { runCatching { latestVideos(it) }.getOrDefault(emptyList()) } ?: emptyList()
        val top = runCatching { topViewedVideos(channelId) }.getOrDefault(emptyList())
        val merged = (latest + top).distinctBy { it.id }
        val stats = statsFor(merged.map { it.id })
        return merged.map { v -> v to (stats[v.id] ?: (null to null)) }
    }
}
