package app.trendwatch

import android.content.Context

object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("trendwatch", Context.MODE_PRIVATE)

    fun feedUrl(c: Context): String = p(c).getString("feed_url", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.FEED_URL
    fun setFeedUrl(c: Context, v: String) = p(c).edit().putString("feed_url", v.trim()).apply()

    fun notify(c: Context): Boolean = p(c).getBoolean("notify", true)
    fun setNotify(c: Context, v: Boolean) = p(c).edit().putBoolean("notify", v).apply()

    /** Minimum % growth in an item's main metric (since the previous collector run) to trigger an alert. */
    fun threshold(c: Context): Double = p(c).getFloat("threshold", 100f).toDouble()
    fun setThreshold(c: Context, v: Double) = p(c).edit().putFloat("threshold", v.toFloat()).apply()

    fun notified(c: Context): Set<String> = p(c).getStringSet("notified", emptySet()) ?: emptySet()
    fun setNotified(c: Context, v: Set<String>) =
        p(c).edit().putStringSet("notified", if (v.size > 800) emptySet() else v).apply()
}
