package app.trendwatch

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.*
import com.sun.mail.imap.IMAPFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.*
import java.util.concurrent.TimeUnit
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Session
import javax.mail.search.SubjectTerm

/**
 * Reads the "Dramabox data ..." emails Harvest phones send, turns each one into a categorized
 * file, and drops it in the same folder TrendWatch saves its own daily digests to. Runs every
 * few hours; does nothing until both a save folder and a mailbox app password are set.
 */
class MailWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    companion object {
        fun schedule(c: Context) {
            val req = PeriodicWorkRequestBuilder<MailWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("harvest_mail", ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun runOnceNow(c: Context) {
            WorkManager.getInstance(c).enqueue(OneTimeWorkRequestBuilder<MailWorker>().build())
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext
        val folderUriStr = Prefs.saveFolderUri(c) ?: return@withContext Result.success()
        val password = Prefs.mailboxAppPassword(c)
        if (password.isBlank()) return@withContext Result.success()
        val email = Prefs.mailboxEmail(c)

        val saveFolder = DocumentFile.fromTreeUri(c, Uri.parse(folderUriStr))
        if (saveFolder == null || !saveFolder.canWrite()) return@withContext Result.success()

        val props = Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.host", "imap.gmail.com")
            put("mail.imaps.port", "993")
            put("mail.imaps.ssl.enable", "true")
        }

        try {
            val session = Session.getInstance(props)
            val store = session.getStore("imaps")
            store.connect("imap.gmail.com", email, password)
            val inbox = store.getFolder("INBOX") as IMAPFolder
            inbox.open(Folder.READ_WRITE)

            val processed = Prefs.processedMailUids(c).toMutableList()
            val processedSet = processed.toSet()

            val messages = inbox.search(SubjectTerm("Dramabox data"))
            for (msg in messages) {
                val uid = inbox.getUID(msg).toString()
                if (uid in processedSet) continue

                val subject = msg.subject ?: continue
                val body = extractText(msg).orEmpty()
                val file = HarvestMailParser.toFile(subject, body) ?: continue
                val (name, content) = file

                val doc = saveFolder.createFile("text/markdown", name)
                if (doc != null) {
                    runCatching {
                        c.contentResolver.openOutputStream(doc.uri)?.use { it.write(content.toByteArray()) }
                    }
                }
                processed.add(uid)
            }

            Prefs.setProcessedMailUids(c, processed)
            inbox.close(false)
            store.close()
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    private fun extractText(msg: Message): String? {
        return when (val content = msg.content) {
            is String -> content
            is Multipart -> {
                val sb = StringBuilder()
                for (i in 0 until content.count) {
                    val part = content.getBodyPart(i)
                    if (part.isMimeType("text/plain")) sb.append(part.content as? String ?: "")
                }
                sb.toString()
            }
            else -> null
        }
    }
}
