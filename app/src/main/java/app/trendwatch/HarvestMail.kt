package app.trendwatch

/**
 * One item from a Harvest report. [readings] holds the numbered lines under it in the newer
 * report format ("1st (09:12): 82.1M views | Tags: Mafia"), in order; it is empty for older reports.
 */
data class HarvestItem(
    val source: String,
    val title: String,
    val extra: String,
    val readings: List<String> = emptyList(),
)

/**
 * Sorts a Harvest report into readable groups. Newer reports (format 2) already list each drama
 * once with numbered readings, so dramas are listed by views and notifications are grouped by
 * what they are. Older reports are grouped the way they always were.
 */
object HarvestCategorizer {
    private val episodePattern = Regex(
        """(?i)^(.*?)[\s\-:|]*(?:ep(?:isode)?\.?\s*\d+|part\s*\d+)[\s\-:|]*(.*)$"""
    )
    private val viewsInReading = Regex("""(\d+(?:\.\d+)?)\s?([KMBkmb]) views""")

    fun seriesKey(title: String): String? {
        val m = episodePattern.find(title) ?: return null
        val base = m.groupValues[1].trim().ifBlank { m.groupValues[2].trim() }
        return base.takeIf { it.length >= 3 }
    }

    private fun viewsOf(reading: String): Double? {
        val m = viewsInReading.find(reading) ?: return null
        val n = m.groupValues[1].toDoubleOrNull() ?: return null
        val mult = when (m.groupValues[2].uppercase()) { "K" -> 1e3; "M" -> 1e6; else -> 1e9 }
        return n * mult
    }

    private fun latestViews(item: HarvestItem): Double =
        item.readings.asReversed().firstNotNullOfOrNull { viewsOf(it) } ?: -1.0

    private fun notificationKind(item: HarvestItem): String {
        val text = (item.title + " " + item.extra).lowercase()
        return when {
            "coin" in text -> "Notifications: free-coin reminders"
            "discount" in text || "lower price" in text || "% off" in text -> "Notifications: discount offers"
            "unfinished" in text || "next episode" in text || "ep." in text -> "Notifications: episode alerts"
            else -> "Notifications: story teasers and other"
        }
    }

    /** Older reports: group by series, everything else in two plain buckets. */
    fun categorize(items: List<HarvestItem>): Map<String, List<HarvestItem>> {
        val groups = linkedMapOf<String, MutableList<HarvestItem>>()
        for (item in items) {
            val key = seriesKey(item.title)
            val bucket = when {
                key != null -> key
                item.title.any { it.isLetter() } && item.title.length > 8 -> "Other DramaBox activity"
                else -> "Other signals (views/likes seen while scrolling)"
            }
            groups.getOrPut(bucket) { mutableListOf() }.add(item)
        }
        return groups
    }

    /** Newer reports: dramas by views, notifications by kind, then everything else. */
    fun categorizeV2(items: List<HarvestItem>): Map<String, List<HarvestItem>> {
        val groups = linkedMapOf<String, List<HarvestItem>>()
        val cards = items.filter { it.source == "card" }.sortedByDescending { latestViews(it) }
        if (cards.isNotEmpty()) groups["Dramas seen (most views first)"] = cards
        val notes = items.filter { it.source == "notification" }
        for ((kind, rows) in notes.groupBy { notificationKind(it) }.toSortedMap()) groups[kind] = rows
        val rest = items.filter { it.source != "card" && it.source != "notification" }
        val orphan = Regex("""\|\s*\d+(?:\.\d+)?[KMBkmb]$|^\d+(?:\.\d+)?[KMBkmb]$""")
        val orphans = rest.filter { orphan.containsMatchIn(it.title) }
        val other = rest - orphans.toSet()
        if (orphans.isNotEmpty()) groups["Genres and views seen without a title"] = orphans
        if (other.isNotEmpty()) groups["Other text seen on screen"] = other
        return groups
    }

    fun toMarkdown(heading: String, items: List<HarvestItem>, v2: Boolean = false): String {
        val sb = StringBuilder()
        sb.append("# $heading\n\n")
        if (items.isEmpty()) {
            sb.append("No data was collected.\n")
            return sb.toString()
        }
        sb.append("Items collected: ${items.size}\n\n")
        val groups = if (v2) categorizeV2(items) else categorize(items)
        for ((category, rows) in groups) {
            sb.append("## $category (${rows.size})\n\n")
            for (r in rows) {
                if (v2) {
                    sb.append("- **${r.title}**")
                    if (r.extra.isNotBlank()) sb.append(" — ${r.extra}")
                    sb.append("\n")
                    for (reading in r.readings) sb.append("  - $reading\n")
                } else {
                    sb.append("- [${r.source}] ${r.title}")
                    if (r.extra.isNotBlank()) sb.append(" — ${r.extra}")
                    sb.append("\n")
                }
            }
            sb.append("\n")
        }
        return sb.toString()
    }
}

object HarvestMailParser {
    private val subjectPattern = Regex("""Dramabox data \((.*?)\)\s*(.*)""")
    private val itemLinePattern = Regex("""^\d+\.\s*\[(\w+)]\s*(.*)$""")
    private val readingLinePattern = Regex("""^\d+(?:st|nd|rd|th) \(\d{1,2}:\d{2}\).*$""")
    private val accountIdPattern = Regex("""(?i)^ID\s*:?\s*\d+$""")
    private val phoneLabels = setOf("phone", "messages", "chrome", "camera")

    data class ParsedSubject(val harvestId: String, val dayOrRange: String, val isCombined: Boolean)

    fun parseSubject(subject: String): ParsedSubject? {
        val m = subjectPattern.find(subject.trim()) ?: return null
        val rest = m.groupValues[2].trim()
        return ParsedSubject(
            harvestId = m.groupValues[1].trim(),
            dayOrRange = rest,
            isCombined = rest.contains("MULTIPLE", ignoreCase = true),
        )
    }

    fun isFormat2(body: String): Boolean = body.lineSequence().take(5).any { it.trim().startsWith("Harvest report format: 2") }

    fun parseItems(body: String): List<HarvestItem> {
        val items = mutableListOf<HarvestItem>()
        for (rawLine in body.lines()) {
            val line = rawLine.trim()
            val m = itemLinePattern.find(line)
            if (m == null) {
                // A numbered reading under the item above it (format 2).
                if (items.isNotEmpty() && readingLinePattern.matches(line)) {
                    val last = items.removeAt(items.size - 1)
                    items.add(last.copy(readings = last.readings + line))
                }
                continue
            }
            val source = m.groupValues[1]
            val rest = m.groupValues[2]
            val dashIdx = rest.indexOf(" — ").takeIf { it >= 0 } ?: rest.indexOf(" - ")
            val title: String
            val extra: String
            if (dashIdx >= 0) {
                title = rest.substring(0, dashIdx).trim()
                extra = rest.substring(dashIdx + 3).trim()
            } else {
                title = rest.trim(); extra = ""
            }
            if (title.isBlank()) continue
            // Older reports could include the phone's own home-screen words and the account ID.
            if (accountIdPattern.matches(title) || title.lowercase() in phoneLabels) continue
            items.add(HarvestItem(source, title, extra))
        }
        return items
    }

    /** Turns one Harvest email into a (file name, file content) pair ready to save. */
    fun toFile(subject: String, body: String): Pair<String, String>? {
        val parsed = parseSubject(subject) ?: return null
        return if (parsed.isCombined) {
            // Rare multi-day catch-up report: keep it as Harvest already laid it out, just filed.
            val safeRange = parsed.dayOrRange.replace(Regex("""[\\/:*?"<>|]"""), "_")
            val name = "Harvest $safeRange (${parsed.harvestId}).md"
            name to "# $subject\n\n$body"
        } else {
            val items = parseItems(body)
            val name = "Harvest ${parsed.dayOrRange} (${parsed.harvestId}).md"
            name to HarvestCategorizer.toMarkdown(subject, items, isFormat2(body))
        }
    }
}
