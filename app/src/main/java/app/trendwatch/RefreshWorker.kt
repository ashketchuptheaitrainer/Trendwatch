package app.trendwatch

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit

class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        val feed = try { FeedRepo.fetch(c) } catch (e: Exception) { return Result.retry() }
        if (!Prefs.notify(c)) return Result.success()

        val seen = Prefs.notified(c).toMutableSet()
        val limit = Prefs.threshold(c)
        feed.items
            .filter { (it.deltaPct ?: 0.0) >= limit && it.heat >= 50 && it.id !in seen }
            .sortedByDescending { it.deltaPct }
            .take(3)
            .forEach { Notifier.show(c, it); seen += it.id }
        Prefs.setNotified(c, seen)
        return Result.success()
    }

    companion object {
        fun schedule(c: Context) {
            val req = PeriodicWorkRequestBuilder<RefreshWorker>(3, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork("refresh", ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
