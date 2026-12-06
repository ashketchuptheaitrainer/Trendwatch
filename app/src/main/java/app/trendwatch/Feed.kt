package app.trendwatch

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Item(
    val id: String, val category: String, val source: String, val title: String, val url: String,
    val thumb: String?, val published: String?, val metrics: Map<String, Double>,
    val velocity: Double?, val velocityUnit: String?, val heat: Int,
    val deltaPct: Double?, val isNew: Boolean, val history: List<Double>,
)

data class Feed(val generatedAt: String, val items: List<Item>, val sources: Map<String, String>)

private fun JSONObject.str(k: String): String? = if (isNull(k)) null else getString(k)
private fun JSONObject.num(k: String): Double? = if (isNull(k)) null else getDouble(k)

object FeedRepo {
    private fun cache(c: Context) = File(c.filesDir, "feed.json")

    fun parse(text: String): Feed {
        val o = JSONObject(text)
        val arr = o.getJSONArray("items")
        val items = (0 until arr.length()).map { i ->
            val j = arr.getJSONObject(i)
            val m = j.getJSONObject("metrics")
            val h = j.optJSONArray("history")
            Item(
                id = j.getString("id"), category = j.getString("category"),
                source = j.getString("source"), title = j.getString("title"), url = j.getString("url"),
                thumb = j.str("thumb"), published = j.str("published"),
                metrics = m.keys().asSequence().associateWith { m.getDouble(it) },
                velocity = j.num("velocity"), velocityUnit = j.str("velocity_unit"),
                heat = j.optInt("heat", 0), deltaPct = j.num("delta_pct"),
                isNew = j.optBoolean("is_new", false),
                history = if (h == null) emptyList() else (0 until h.length()).map { h.getDouble(it) },
            )
        }
        val s = o.optJSONObject("sources")
        val sources = s?.keys()?.asSequence()?.associateWith { s.getString(it) } ?: emptyMap()
        return Feed(o.getString("generated_at"), items, sources)
    }

    suspend fun fetch(c: Context): Feed = withContext(Dispatchers.IO) {
        val conn = URL(Prefs.feedUrl(c)).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("Cache-Control", "no-cache")
        if (conn.responseCode != 200) error("HTTP ${conn.responseCode} from feed URL")
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        val feed = parse(text)          // parse first so a bad download never overwrites the cache
        cache(c).writeText(text)
        feed
    }

    suspend fun cached(c: Context): Feed? = withContext(Dispatchers.IO) {
        runCatching { parse(cache(c).readText()) }.getOrNull()
    }
}
