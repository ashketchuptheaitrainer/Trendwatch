package app.trendwatch

data class HarvestItem(val source: String, val title: String, val extra: String)

/**
 * Groups DramaBox items the same way TrendWatch groups its Profiles data: titles that share
 * an "Ep 12" / "Part 3" style pattern are treated as the same series. Anything that doesn't
 * match a pattern, and short non-title signals like a bare view count, are kept in their own
 * buckets instead of being guessed at.
 */
object HarvestCategorizer {
    private val episodePattern = Regex(
        """(?i)^(.*?)[\s\-:|]*(?:ep(?:isode)?\.?\s*\d+|part\s*\d+)[\s\-:|]*(.*)$"""
    )

    fun seriesKey(title: String): String? {
        val m = episodePattern.find(title) ?: return null
        val base = m.groupValues[1].trim().ifBlank { m.groupValues[2].trim() }
        return base.takeIf { it.length >= 3 }
    }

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

    fun toMarkdown(heading: String, items: List<HarvestItem>): String {
        val sb = StringBuilder()
        sb.append("# $heading\n\n")
        if (items.isEmpty()) {
            sb.append("No data was collected.\n")
            return sb.toString()
        }
        sb.append("Items collected: ${items.size}\n\n")
        for ((category, rows) in categorize(items)) {
            sb.append("## $category (${rows.size})\n\n")
            for (r in rows) {
                sb.append("- [${r.source}] ${r.title}")
                if (r.extra.isNotBlank()) sb.append(" — ${r.extra}")
                sb.append("\n")
            }
            sb.append("\n")
        }
        return sb.toString()
    }
}

object HarvestMailParser {
    private val subjectPattern = Regex("""Dramabox data \((.*?)\)\s*(.*)""")
    private val itemLinePattern = Regex("""^\d+\.\s*\[(\w+)]\s*(.*)$""")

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

    fun parseItems(body: String): List<HarvestItem> {
        val items = mutableListOf<HarvestItem>()
        for (rawLine in body.lines()) {
            val line = rawLine.trim()
            val m = itemLinePattern.find(line) ?: continue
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
            if (title.isNotBlank()) items.add(HarvestItem(source, title, extra))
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
            name to HarvestCategorizer.toMarkdown(subject, items)
        }
    }
}
