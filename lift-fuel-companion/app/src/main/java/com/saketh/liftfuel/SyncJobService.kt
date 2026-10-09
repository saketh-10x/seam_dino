package com.saketh.liftfuel

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import kotlin.concurrent.thread

/** Uploads and refreshes in the background. JobScheduler supplies the "wait for a network" part. */
class SyncJobService : JobService() {

    override fun onStartJob(params: JobParameters): Boolean {
        thread(name = "lf-sync") {
            val outcome = try {
                Engine(applicationContext).syncAll(forceRefresh = params.jobId == Config.JOB_SYNC_PERIODIC)
            } catch (t: Throwable) {
                Log.e(Config.TAG, "sync crashed", t)
                Engine.Outcome(false, true, t.toString())
            }
            Log.i(Config.TAG, "sync job ${params.jobId}: ${outcome.message}")
            if (outcome.retry) SyncRetry.schedule(applicationContext) else if (outcome.ok) SyncRetry.reset(applicationContext)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true

    companion object {
        fun syncSoon(ctx: Context) {
            val job = JobInfo.Builder(Config.JOB_SYNC_NOW, ComponentName(ctx, SyncJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build()
            ctx.getSystemService(JobScheduler::class.java).schedule(job)
        }

        fun ensurePeriodic(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java)
            if (js.getPendingJob(Config.JOB_SYNC_PERIODIC) != null) return
            val job = JobInfo.Builder(Config.JOB_SYNC_PERIODIC, ComponentName(ctx, SyncJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(6 * Config.HOUR, Config.HOUR)
                .setPersisted(true)
                .build()
            js.schedule(job)
        }
    }
}

/**
 * Retries a failed upload at 30 s, 1, 2, 5, 10, 20, 30 and then every 60 minutes.
 * An exact alarm, because JobScheduler's own backoff rides an inexact alarm that Android may hold
 * for many minutes. The alarm only re-queues the job, which still waits for a network.
 */
object SyncRetry {
    private const val ACTION = "com.saketh.liftfuel.RETRY_SYNC"
    private val DELAYS_SECONDS = longArrayOf(30, 60, 120, 300, 600, 1200, 1800, 3600)

    private fun pendingIntent(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 400, Intent(ctx, RetryReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun schedule(ctx: Context) {
        val prefs = Prefs(ctx)
        val attempt = prefs.retryAttempt
        prefs.retryAttempt = attempt + 1
        val delay = DELAYS_SECONDS[minOf(attempt, DELAYS_SECONDS.lastIndex)] * 1000
        val at = SystemClock.elapsedRealtime() + delay
        val am = ctx.getSystemService(AlarmManager::class.java)
        if (ReminderAlarms.canScheduleExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pendingIntent(ctx))
        else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pendingIntent(ctx))
        Log.i(Config.TAG, "upload retry ${attempt + 1} in ${delay / 1000}s")
    }

    fun reset(ctx: Context) {
        if (Prefs(ctx).retryAttempt == 0) return
        Prefs(ctx).retryAttempt = 0
        ctx.getSystemService(AlarmManager::class.java).cancel(pendingIntent(ctx))
    }
}

class RetryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = SyncJobService.syncSoon(context)
}
