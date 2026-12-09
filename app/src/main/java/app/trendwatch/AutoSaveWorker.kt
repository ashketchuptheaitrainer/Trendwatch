package app.trendwatch

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

/**
 * Writes each finished day's digest to the folder the user picked ("Choose save folder"),
 * one file per day. Files already saved are never deleted or changed. Runs on its own every few hours, and once immediately whenever the
 * app opens or the folder/password just changed, so nothing waits on an exact midnight.
 */
class AutoSaveWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    companion object {
        private const val COMBINE_AFTER_DAYS = 7
        private val manila = TimeZone.getTimeZone("Asia/Manila")

        fun schedule(c: Context) {
            val req = PeriodicWorkRequestBuilder<AutoSaveWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("autosave", ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun runOnceNow(c: Context) {
            WorkManager.getInstance(c).enqueue(OneTimeWorkRequestBuilder<AutoSaveWorker>().build())
        }

        fun todayManila(): String {
            val f = SimpleDateFormat("yyyy-MM-dd", Locale.US); f.timeZone = manila
            return f.format(Date())
        }

        fun dayLabel(dayKey: String): String = try {
            val parse = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(dayKey)
            val out = SimpleDateFormat("yyyy-MM-dd EEE", Locale.US); out.timeZone = manila
            out.format(parse!!)
        } catch (e: Exception) { dayKey }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext
        val folderUriStr = Prefs.saveFolderUri(c) ?: return@withContext Result.success()
        val folder = DocumentFile.fromTreeUri(c, Uri.parse(folderUriStr))
        if (folder == null || !folder.canWrite()) return@withContext Result.success() // permission lost; nothing we can do until re-chosen

        val remoteDates = try { FeedRepo.digestDates(c) } catch (e: Exception) { return@withContext Result.retry() }
        val today = todayManila()
        val already = Prefs.savedDates(c)
        val eligible = remoteDates.filter { it < today && it !in already }.sorted() // oldest first

        if (eligible.isEmpty()) {
            ProfilesLog.flush(c) // add any waiting Profiles readings even when there is no new day to save
            return@withContext Result.success()
        }

        var savedFiles = Prefs.savedFiles(c)
        var savedDates = already

        if (eligible.size > COMBINE_AFTER_DAYS) {
            // Rare: the phone was off/offline for a long stretch. One combined file instead of a flood.
            val name = "TrendWatch ${eligible.first()} to ${eligible.last()}.md"
            val sb = StringBuilder()
            sb.append("# TrendWatch combined digest: ${eligible.first()} to ${eligible.last()}\n\n")
            for (day in eligible) {
                val (feed, _) = try { FeedRepo.digest(c, day) } catch (e: Exception) { continue }
                sb.append("## ${dayLabel(day)}\n\n")
                sb.append(digestMarkdown(feed))
                sb.append("\n")
            }
            val doc = folder.createFile("text/markdown", name) ?: return@withContext Result.retry()
            val ok = writeDoc(c, doc.uri, sb.toString())
            if (!ok) return@withContext Result.retry()
            savedDates = savedDates + eligible
            savedFiles = savedFiles + (eligible.last() to doc.uri.toString())
        } else {
            for (day in eligible) {
                val (feed, _) = try { FeedRepo.digest(c, day) } catch (e: Exception) { continue }
                val name = "TrendWatch ${dayLabel(day)}.md"
                val doc = folder.createFile("text/markdown", name) ?: continue
                val ok = writeDoc(c, doc.uri, digestMarkdown(feed))
                if (!ok) continue
                savedDates = savedDates + day
                savedFiles = savedFiles + (day to doc.uri.toString())
            }
        }

        Prefs.setSavedDates(c, savedDates)
        Prefs.setSavedFiles(c, savedFiles)
        ProfilesLog.flush(c)
        Result.success()
    }

    private fun writeDoc(c: Context, uri: Uri, text: String): Boolean = try {
        c.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
        true
    } catch (e: Exception) { false }
}
