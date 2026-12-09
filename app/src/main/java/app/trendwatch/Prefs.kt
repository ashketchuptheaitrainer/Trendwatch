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

    // --- Auto-save to a phone folder ---

    /** The folder the user picked ("Choose save folder"), as a persisted tree URI string. Null = not chosen yet. */
    fun saveFolderUri(c: Context): String? = p(c).getString("save_folder_uri", null)
    fun setSaveFolderUri(c: Context, v: String?) = p(c).edit().putString("save_folder_uri", v).apply()

    /** Every date ("yyyy-MM-dd") that has already been written locally, so it is never saved twice. */
    fun savedDates(c: Context): Set<String> = p(c).getStringSet("saved_dates", emptySet()) ?: emptySet()
    fun setSavedDates(c: Context, v: Set<String>) = p(c).edit().putStringSet("saved_dates", v).apply()

    /**
     * The physical files currently kept in the save folder, oldest first, so the oldest can be
     * deleted once there are more than 7. Stored as "date|documentUri" pairs, one per line.
     */
    fun savedFiles(c: Context): List<Pair<String, String>> =
        (p(c).getString("saved_files", null) ?: "").lines().filter { it.isNotBlank() }
            .mapNotNull { line -> line.split("|", limit = 2).let { if (it.size == 2) it[0] to it[1] else null } }

    fun setSavedFiles(c: Context, v: List<Pair<String, String>>) =
        p(c).edit().putString("saved_files", v.joinToString("\n") { "${it.first}|${it.second}" }).apply()

    // --- Harvest mailbox (reads the emails Harvest phones send) ---

    fun mailboxEmail(c: Context): String =
        p(c).getString("mailbox_email", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.HARVEST_MAILBOX_EMAIL
    fun setMailboxEmail(c: Context, v: String) = p(c).edit().putString("mailbox_email", v.trim()).apply()

    /** The Gmail app password for the mailbox above. Stored locally on this phone only. */
    fun mailboxAppPassword(c: Context): String = p(c).getString("mailbox_app_password", "") ?: ""
    fun setMailboxAppPassword(c: Context, v: String) = p(c).edit().putString("mailbox_app_password", v.trim()).apply()

    /** IMAP UIDs of Harvest emails already turned into a saved file, oldest first, so none are processed twice. */
    fun processedMailUids(c: Context): List<String> =
        (p(c).getString("processed_mail_uids", null) ?: "").split(",").filter { it.isNotBlank() }
    fun setProcessedMailUids(c: Context, v: List<String>) =
        p(c).edit().putString("processed_mail_uids", (if (v.size > 2000) v.takeLast(1000) else v).joinToString(",")).apply()

    // --- Profiles (YouTube/TikTok/Facebook tracking) ---

    fun profileCheckIntervalHours(c: Context): Int = p(c).getInt("profile_check_hours", 8)
    fun setProfileCheckIntervalHours(c: Context, v: Int) = p(c).edit().putInt("profile_check_hours", v).apply()
}
