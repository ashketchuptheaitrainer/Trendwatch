package app.trendwatch

import java.text.SimpleDateFormat
import java.util.*

/**
 * Text for the Profiles save files. Each check produces one new section that is ADDED to that
 * day's file; nothing already saved is ever rewritten.
 */
object ProfilesExport {
    private val manila = TimeZone.getTimeZone("Asia/Manila")

    fun checkSection(snapshots: List<ProfileSnapshot>, timeMs: Long): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).also { it.timeZone = manila }.format(Date(timeMs))
        val sb = StringBuilder()
        sb.append("## Check $stamp (Manila time)\n\n")
        for (snap in snapshots) {
            sb.append("### ${snap.profile.name} (${snap.profile.platform.name.lowercase().replaceFirstChar { it.uppercase() }})\n\n")
            sb.append("${snap.profile.url}\n\n")
            val groups = linkedMapOf<String, MutableList<TrackedVideo>>()
            for (v in snap.videos) {
                val key = SeriesGrouping.seriesKey(v.title) ?: "Other videos"
                groups.getOrPut(key) { mutableListOf() }.add(v)
            }
            for ((series, vids) in groups) {
                sb.append("#### $series (${vids.size})\n\n")
                for (v in vids.sortedByDescending { it.views ?: 0 }) {
                    val views = v.views?.let { "${fmt(it.toDouble())} views" }
                    val likes = v.likes?.let { "${fmt(it.toDouble())} likes" }
                    val growth = if (v.views != null && v.prevViews != null && v.views > v.prevViews)
                        "▲ +${fmt((v.views - v.prevViews).toDouble())} since previous check" else null
                    val parts = listOfNotNull(views, likes, growth).joinToString(" · ")
                    sb.append("- [${v.title.replace('[', '(').replace(']', ')').replace('\n', ' ')}](${v.url})")
                    if (parts.isNotEmpty()) sb.append(" — $parts")
                    sb.append("\n")
                }
                sb.append("\n")
            }
        }
        return sb.toString()
    }
}
