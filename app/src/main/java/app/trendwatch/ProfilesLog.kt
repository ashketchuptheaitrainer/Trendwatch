package app.trendwatch

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

/**
 * Adds each check's readings to that day's Profiles file in the save folder
 * ("TrendWatch Profiles 2026-12-08 Tue.md"): one file per day, new sections added at the end.
 * Existing text is never rewritten and no file is ever deleted. If the folder isn't set or can't
 * be written yet, the text waits in a private queue on the phone and is added later, in order.
 */
object ProfilesLog {
    private val manila = TimeZone.getTimeZone("Asia/Manila")

    private fun queueDir(c: Context) = File(c.filesDir, "profile_pending").also { it.mkdirs() }

    fun fileNameFor(timeMs: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd EEE", Locale.US).also { it.timeZone = manila }
        return "TrendWatch Profiles ${f.format(Date(timeMs))}.md"
    }

    /** Queue a section for the day of [timeMs]. The first line of the queue file is the target file name. */
    @Synchronized
    fun record(c: Context, text: String, timeMs: Long) {
        File(queueDir(c), "${timeMs}.txt").writeText(fileNameFor(timeMs) + "\n" + text)
    }

    /** Add everything queued to the save folder. Anything that can't be written stays queued. */
    @Synchronized
    fun flush(c: Context) {
        val uriStr = Prefs.saveFolderUri(c) ?: return
        val folder = DocumentFile.fromTreeUri(c, Uri.parse(uriStr))
        if (folder == null || !folder.canWrite()) return
        val files = queueDir(c).listFiles()?.sortedBy { it.name } ?: return
        for (f in files) {
            val raw = runCatching { f.readText() }.getOrNull() ?: continue
            val name = raw.substringBefore("\n")
            val text = raw.substringAfter("\n", "")
            if (appendTo(c, folder, name, text)) f.delete() else break // keep order: stop at the first failure
        }
    }

    private fun appendTo(c: Context, folder: DocumentFile, name: String, text: String): Boolean {
        val existing = folder.findFile(name)
        val doc = existing ?: folder.createFile("text/markdown", name) ?: return false
        val header = if (existing == null || doc.length() == 0L) "# ${name.removeSuffix(".md")}\n\n" else ""
        val added = try {
            c.contentResolver.openOutputStream(doc.uri, "wa")?.use { it.write((header + text).toByteArray()) } != null
        } catch (e: Exception) { false }
        if (added) return true
        // Couldn't add to the existing file: leave it alone and start a new file instead.
        val extra = folder.createFile("text/markdown", name.removeSuffix(".md") + " (more).md") ?: return false
        return try {
            c.contentResolver.openOutputStream(extra.uri)?.use {
                it.write(("# ${name.removeSuffix(".md")} (more)\n\n" + text).toByteArray())
            } != null
        } catch (e: Exception) { false }
    }
}
