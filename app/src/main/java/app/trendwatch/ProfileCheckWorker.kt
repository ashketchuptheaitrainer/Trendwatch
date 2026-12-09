package app.trendwatch

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Checks every saved profile on its own schedule (default every 8 hours, a setting) and records
 * each video's views/likes so growth since the last check can be shown. A small random delay is
 * added each time it's (re)scheduled, so checks don't always land at the exact same minute.
 */
class ProfileCheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    companion object {
        private const val WEEK_MS = 7L * 24 * 3600 * 1000

        fun schedule(c: Context) {
            val hours = Prefs.profileCheckIntervalHours(c).coerceAtLeast(1)
            val jitterMinutes = Random.nextInt(0, 45)
            val req = PeriodicWorkRequestBuilder<ProfileCheckWorker>(hours.toLong(), TimeUnit.HOURS)
                .setInitialDelay(jitterMinutes.toLong(), TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork(
                "profile_check", ExistingPeriodicWorkPolicy.UPDATE, req
            )
        }

        fun runOnceNow(c: Context) {
            WorkManager.getInstance(c).enqueue(OneTimeWorkRequestBuilder<ProfileCheckWorker>().build())
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext
        val runStart = System.currentTimeMillis()
        for (snap in ProfilesStore.load(c)) {
            runCatching {
                when (snap.profile.platform) {
                    Platform.YOUTUBE -> checkYouTube(c, snap)
                    Platform.TIKTOK -> checkTikTok(c, snap)
                    Platform.FACEBOOK -> checkFacebook(c, snap)
                }
            }
            // A single profile failing (blocked, offline, page changed) never stops the others.
        }
        // Add this check's readings to today's Profiles file (never rewrites anything already saved).
        val fresh = ProfilesStore.load(c).mapNotNull { snap ->
            val v = snap.videos.filter { it.lastCheckedAt >= runStart }
            if (v.isEmpty()) null else snap.copy(videos = v)
        }
        if (fresh.isNotEmpty()) ProfilesLog.record(c, ProfilesExport.checkSection(fresh, runStart), runStart)
        ProfilesLog.flush(c)
        Result.success()
    }

    private fun mergeAndSave(c: Context, snap: ProfileSnapshot, idsTitles: List<Triple<String, String, String>>, stats: Map<String, Pair<Long?, Long?>>) {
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
        ProfilesStore.updateVideos(c, snap.profile.id, updated)
    }

    private fun checkYouTube(c: Context, snap: ProfileSnapshot) {
        val channelId = snap.profile.resolvedId ?: YouTubeClient.resolveChannelId(snap.profile.url) ?: return
        if (snap.profile.resolvedId == null) {
            val current = ProfilesStore.load(c)
            val idx = current.indexOfFirst { it.profile.id == snap.profile.id }
            if (idx >= 0) {
                current[idx] = current[idx].copy(profile = current[idx].profile.copy(resolvedId = channelId))
                ProfilesStore.save(c, current)
            }
        }
        val fetched = YouTubeClient.fetchChannelVideos(channelId)
        val stats = fetched.associate { (raw, s) -> raw.id to s }
        val rows = fetched.map { (raw, _) -> Triple(raw.id, raw.title, "https://www.youtube.com/watch?v=${raw.id}") }
        mergeAndSave(c, snap, rows, stats)
    }

    private fun checkTikTok(c: Context, snap: ProfileSnapshot) {
        val fetched = TikTokClient.fetchProfileVideos(snap.profile.url)
        val stats = fetched.associate { it.id to (it.views to it.likes) }
        val rows = fetched.map { Triple(it.id, it.title, "${snap.profile.url.trimEnd('/')}/video/${it.id}") }
        mergeAndSave(c, snap, rows, stats)
    }

    private fun checkFacebook(c: Context, snap: ProfileSnapshot) {
        val fetched = FacebookClient.fetchPageVideos(c, snap.profile.url)
        val stats = fetched.associate { it.id to (it.views to null as Long?) }
        val rows = fetched.map { Triple(it.id, it.title, "https://www.facebook.com/watch/?v=${it.id}") }
        mergeAndSave(c, snap, rows, stats)
    }
}
