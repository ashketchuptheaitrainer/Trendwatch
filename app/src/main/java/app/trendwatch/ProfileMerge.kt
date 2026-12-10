package app.trendwatch

import android.content.Context

/** Stores one round of readings for a profile's videos. Shared by the automatic checks and the Facebook scan. */
object ProfileMerge {
    private const val WEEK_MS = 7L * 24 * 3600 * 1000

    /**
     * Adds a reading for every video in [idsTitles] (id, title, link) and makes them the videos shown
     * for the profile. With [keepUnseen], videos that were not part of this round stay on screen
     * exactly as they were (used when only part of a page was scrolled).
     */
    fun mergeAndSave(
        c: Context, snap: ProfileSnapshot, idsTitles: List<Triple<String, String, String>>,
        stats: Map<String, Pair<Long?, Long?>>, keepUnseen: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        val prevById = snap.videos.associateBy { it.videoId }
        val updated = idsTitles.map { (id, title, url) ->
            val (views, likes) = stats[id] ?: (null to null)
            val prev = prevById[id]
            // Older saved data had no history yet: start it from the last known numbers.
            val old = prev?.readings?.takeIf { it.isNotEmpty() }
                ?: listOfNotNull(prev?.takeIf { it.views != null }?.let { Reading(it.lastCheckedAt, it.views, it.likes) })
            val readings = (old + Reading(now, views, likes)).filter { it.t >= now - WEEK_MS }
            TrackedVideo(id, title, url, views, likes,
                prevViews = prev?.views, firstSeenAt = prev?.firstSeenAt ?: now, lastCheckedAt = now,
                readings = readings)
        }
        val finalList = if (keepUnseen) {
            val seen = updated.map { it.videoId }.toSet()
            updated + snap.videos.filter { it.videoId !in seen }
        } else updated
        ProfilesStore.updateVideos(c, snap.profile.id, finalList)
    }
}
