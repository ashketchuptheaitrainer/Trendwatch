package app.trendwatch

/**
 * Groups video titles that look like episodes of the same AI drama series, e.g. "Ep 12" or
 * "Part 3". This is a best guess from the title text alone, and works better the more
 * consistent a creator's titles are. Used for both Harvest's DramaBox items and Profiles' videos.
 */
object SeriesGrouping {
    private val episodePattern = Regex(
        """(?i)^(.*?)[\s\-:|]*(?:ep(?:isode)?\.?\s*(\d+)|part\s*(\d+))[\s\-:|]*(.*)$"""
    )

    /** The series name this title belongs to, or null if it doesn't look like a numbered episode. */
    fun seriesKey(title: String): String? {
        val m = episodePattern.find(title) ?: return null
        val base = m.groupValues[1].trim().ifBlank { m.groupValues[4].trim() }
        return base.takeIf { it.length >= 3 }
    }

    /** The episode/part number, for sorting within a series. Null if none was found. */
    fun episodeNumber(title: String): Int? {
        val m = episodePattern.find(title) ?: return null
        val n = m.groupValues[2].ifBlank { m.groupValues[3] }
        return n.toIntOrNull()
    }
}
