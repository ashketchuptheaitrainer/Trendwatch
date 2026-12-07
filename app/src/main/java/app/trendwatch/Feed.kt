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
    val summary: String? = null, val firstSeen: String? = null,
)

data class Feed(
    val generatedAt: String, val items: List<Item>, val sources: Map<String, String>,
    val date: String? = null, val runs: Int = 0,
)

/** Category keys used by the collector, in the order they are shown, with their display names. */
val CATEGORY_LABELS = linkedMapOf(
    "stories" to "News stories",
    "products" to "Products & shopping",
    "videos" to "Videos",
    "topics" to "Trending topics",
    "science" to "Science & space",
    "business" to "Business & companies",
    "safety" to "Recalls & safety",
)

private fun JSONObject.str(k: String): String? = if (isNull(k)) null else getString(k)
private fun JSONObject.num(k: String): Double? = if (isNull(k)) null else getDouble(k)

/** The daily digest as Markdown, grouped by category, every entry with its link. Used by Share / Save. */
fun digestMarkdown(f: Feed): String {
    val sb = StringBuilder()
    sb.append("# TrendWatch daily digest: ${f.date ?: f.generatedAt}\n\n")
    sb.append("Collected over ${f.runs} runs; ${f.items.size} unique items. Every entry links to its original page. ")
    sb.append("Heat is the best rank (0-100) the item reached during the day within its own source.\n\n")
    val by = f.items.groupBy { it.category }
    val order = CATEGORY_LABELS.keys.toList() + by.keys.filter { it !in CATEGORY_LABELS }
    for (cat in order) {
        val rows = by[cat]?.sortedByDescending { it.heat } ?: continue
        sb.append("## ${CATEGORY_LABELS[cat] ?: cat} (${rows.size})\n\n")
        for (i in rows) {
            val t = i.title.replace('[', '(').replace(']', ')').replace('\n', ' ')
            sb.append("- [$t](${i.url}) | ${i.source} | heat ${i.heat}")
            if (i.metrics.isNotEmpty()) sb.append(" | " + i.metrics.entries.joinToString(", ") { "${it.key} ${fmt(it.value)}" })
            sb.append('\n')
            i.summary?.let { sb.append("  ${it.replace('\n', ' ')}\n") }
        }
        sb.append('\n')
    }
    return sb.toString()
}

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
                summary = j.str("summary"), firstSeen = j.str("first_seen"),
            )
        }
        val s = o.optJSONObject("sources")
        val sources = s?.keys()?.asSequence()?.associateWith { s.getString(it) } ?: emptyMap()
        return Feed(
            o.getString("generated_at"), items, sources,
            date = o.optString("date", "").takeIf { it.isNotBlank() }, runs = o.optInt("runs", 0),
        )
    }

    private fun download(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("Cache-Control", "no-cache")
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode} from the server")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally { conn.disconnect() }
    }

    suspend fun fetch(c: Context): Feed = withContext(Dispatchers.IO) {
        val text = download(Prefs.feedUrl(c))
        val feed = parse(text)          // parse first so a bad download never overwrites the cache
        cache(c).writeText(text)
        feed
    }

    suspend fun cached(c: Context): Feed? = withContext(Dispatchers.IO) {
        runCatching { parse(cache(c).readText()) }.getOrNull()
    }

    /** The daily files live next to feed.json, in a "daily" folder (…/docs/feed.json -> …/docs/daily/). */
    private fun dailyBase(c: Context) = Prefs.feedUrl(c).substringBeforeLast("/") + "/daily/"

    /** Days that have a digest, newest first. */
    suspend fun digestDates(c: Context): List<String> = withContext(Dispatchers.IO) {
        val a = JSONObject(download(dailyBase(c) + "index.json")).getJSONArray("dates")
        (0 until a.length()).map { a.getString(it) }
    }

    /** One day's digest (null = the running digest for today) and its raw JSON text, for exporting. */
    suspend fun digest(c: Context, date: String?): Pair<Feed, String> = withContext(Dispatchers.IO) {
        val text = download(dailyBase(c) + (date ?: "latest") + ".json")
        parse(text) to text
    }
}
