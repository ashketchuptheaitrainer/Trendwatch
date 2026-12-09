package app.trendwatch

/** Works out which tracked videos grew the most between the stored checks (readings). */
object GrowthCalc {
    enum class Window(val label: String, val ms: Long?) {
        LAST_CHECK("Last check", null),
        DAY("Last 24 hours", 24L * 3600 * 1000),
        WEEK("Last 7 days", 7L * 24 * 3600 * 1000),
    }

    data class Row(
        val profile: Profile, val video: TrackedVideo,
        val gainedViews: Long, val gainedLikes: Long?, val perHour: Double, val pct: Double?, val hours: Double,
    )

    /** Videos with fewer views than this are ignored, so tiny jumps (10 to 100) don't crowd the top. */
    const val MIN_VIEWS = 100L

    fun rows(snaps: List<ProfileSnapshot>, platform: Platform, window: Window, now: Long = System.currentTimeMillis()): List<Row> {
        val out = mutableListOf<Row>()
        for (snap in snaps) {
            if (snap.profile.platform != platform) continue
            for (v in snap.videos) {
                val rs = v.readings.filter { it.views != null }.sortedBy { it.t }
                if (rs.size < 2) continue
                val last = rs.last()
                val base = if (window.ms == null) rs[rs.size - 2]
                else {
                    if (last.t < now - window.ms) continue
                    rs.filter { it.t >= now - window.ms }.firstOrNull() ?: continue
                }
                if (base === last) continue
                val lastViews = last.views ?: continue
                val baseViews = base.views ?: continue
                if (lastViews < MIN_VIEWS) continue
                val gained = lastViews - baseViews
                if (gained <= 0) continue
                val hours = ((last.t - base.t) / 3_600_000.0).coerceAtLeast(0.01)
                val likesGain = if (last.likes != null && base.likes != null) last.likes - base.likes else null
                val pct = if (baseViews > 0) gained * 100.0 / baseViews else null
                out.add(Row(snap.profile, v, gained, likesGain, gained / hours, pct, hours))
            }
        }
        return out.sortedByDescending { it.perHour }
    }
}
