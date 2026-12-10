package app.trendwatch

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class Platform { YOUTUBE, TIKTOK, FACEBOOK }

data class Profile(
    val id: String,          // stable id: platform + url hash
    val platform: Platform,
    val name: String,        // the label the user gave it
    val url: String,         // the link the user pasted
    val resolvedId: String? = null, // e.g. resolved YouTube channel id, filled in after the first check
    val lastStatus: String = "",    // what happened at the last check ("OK: 10 videos", or why it failed)
    val lastStatusAt: Long = 0L,
)

/** One stored reading of a video's numbers at one check. The app keeps the last 7 days of these. */
data class Reading(val t: Long, val views: Long?, val likes: Long?)

data class TrackedVideo(
    val videoId: String,
    val title: String,
    val url: String,
    val views: Long?,
    val likes: Long?,
    val prevViews: Long?,     // views at the previous check, for growth
    val firstSeenAt: Long,
    val lastCheckedAt: Long,
    val readings: List<Reading> = emptyList(),
)

data class ProfileSnapshot(val profile: Profile, val videos: List<TrackedVideo>)

/**
 * All Profiles data lives in one local JSON file: the list of profiles the user added, and the
 * videos tracked for each one (with enough history to tell what's rising since the last check).
 */
object ProfilesStore {
    private fun file(c: Context) = File(c.filesDir, "profiles.json")

    @Synchronized
    fun load(c: Context): MutableList<ProfileSnapshot> {
        val f = file(c)
        if (!f.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { i -> parseSnapshot(arr.getJSONObject(i)) }.toMutableList()
        } catch (e: Exception) { mutableListOf() }
    }

    @Synchronized
    fun save(c: Context, snapshots: List<ProfileSnapshot>) {
        val arr = JSONArray()
        snapshots.forEach { arr.put(toJson(it)) }
        file(c).writeText(arr.toString())
    }

    fun addProfile(c: Context, platform: Platform, name: String, url: String): Profile {
        val id = "${platform.name}:${url.trim().trimEnd('/')}".let {
            platform.name + "-" + Integer.toHexString(it.hashCode())
        }
        val profile = Profile(id, platform, name.trim(), url.trim())
        val current = load(c)
        if (current.none { it.profile.id == id }) {
            current.add(ProfileSnapshot(profile, emptyList()))
            save(c, current)
        }
        return profile
    }

    fun removeProfile(c: Context, id: String) {
        val current = load(c).filterNot { it.profile.id == id }
        save(c, current)
    }

    fun updateVideos(c: Context, profileId: String, videos: List<TrackedVideo>) {
        val current = load(c)
        val idx = current.indexOfFirst { it.profile.id == profileId }
        if (idx >= 0) {
            current[idx] = current[idx].copy(videos = videos)
            save(c, current)
        }
    }

    fun setStatus(c: Context, profileId: String, status: String) {
        val current = load(c)
        val idx = current.indexOfFirst { it.profile.id == profileId }
        if (idx >= 0) {
            val old = current[idx]
            current[idx] = old.copy(profile = old.profile.copy(lastStatus = status, lastStatusAt = System.currentTimeMillis()))
            save(c, current)
        }
    }

    private fun toJson(s: ProfileSnapshot): JSONObject {
        val o = JSONObject()
        o.put("id", s.profile.id)
        o.put("platform", s.profile.platform.name)
        o.put("name", s.profile.name)
        o.put("url", s.profile.url)
        o.put("resolvedId", s.profile.resolvedId)
        o.put("status", s.profile.lastStatus)
        o.put("statusAt", s.profile.lastStatusAt)
        val vids = JSONArray()
        s.videos.forEach { v ->
            val vo = JSONObject()
            vo.put("videoId", v.videoId); vo.put("title", v.title); vo.put("url", v.url)
            vo.put("views", v.views); vo.put("likes", v.likes); vo.put("prevViews", v.prevViews)
            vo.put("firstSeenAt", v.firstSeenAt); vo.put("lastCheckedAt", v.lastCheckedAt)
            val rs = JSONArray()
            v.readings.forEach { r ->
                val ro = JSONObject()
                ro.put("t", r.t); ro.put("v", r.views); ro.put("l", r.likes)
                rs.put(ro)
            }
            vo.put("readings", rs)
            vids.put(vo)
        }
        o.put("videos", vids)
        return o
    }

    private fun parseSnapshot(o: JSONObject): ProfileSnapshot {
        val profile = Profile(
            id = o.getString("id"),
            platform = Platform.valueOf(o.getString("platform")),
            name = o.getString("name"),
            url = o.getString("url"),
            resolvedId = if (o.isNull("resolvedId")) null else o.optString("resolvedId", null),
            lastStatus = o.optString("status", ""),
            lastStatusAt = o.optLong("statusAt", 0L),
        )
        val vids = o.optJSONArray("videos") ?: JSONArray()
        val videos = (0 until vids.length()).map { i ->
            val vo = vids.getJSONObject(i)
            TrackedVideo(
                videoId = vo.getString("videoId"), title = vo.getString("title"), url = vo.getString("url"),
                views = if (vo.isNull("views")) null else vo.getLong("views"),
                likes = if (vo.isNull("likes")) null else vo.getLong("likes"),
                prevViews = if (vo.isNull("prevViews")) null else vo.getLong("prevViews"),
                firstSeenAt = vo.getLong("firstSeenAt"), lastCheckedAt = vo.getLong("lastCheckedAt"),
                readings = parseReadings(vo.optJSONArray("readings")),
            )
        }
        return ProfileSnapshot(profile, videos)
    }

    private fun parseReadings(a: JSONArray?): List<Reading> {
        if (a == null) return emptyList()
        return (0 until a.length()).map { i ->
            val ro = a.getJSONObject(i)
            Reading(
                ro.getLong("t"),
                if (ro.isNull("v")) null else ro.getLong("v"),
                if (ro.isNull("l")) null else ro.getLong("l"),
            )
        }
    }
}
