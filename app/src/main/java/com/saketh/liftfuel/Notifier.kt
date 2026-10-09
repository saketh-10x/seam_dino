package com.saketh.liftfuel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.saketh.liftfuel.core.Reminder
import com.saketh.liftfuel.core.Slot

object Notifier {
    private const val GROUP_REMINDER = "com.saketh.liftfuel.reminder"
    private const val GROUP_PROBLEM = "com.saketh.liftfuel.problem"
    private const val NOTIFICATION_PREVIEW = 20

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(Config.CHANNEL_REMINDERS, "Reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Morning plan, evening check and daily summary"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(Config.CHANNEL_STATUS, "Problems", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown only when SMS can't reach the Sheet"
            },
        )
    }

    private fun openWebApp(ctx: Context, url: String, requestCode: Int): PendingIntent {
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(ctx, requestCode, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * Tapping a reminder opens the web app (Claude app or browser, whichever handles the link).
     * Only the latest reminder stays: the evening check supersedes the morning plan, the summary both.
     * The explicit group stops Android from bundling notifications, because tapping such a bundle opens
     * the companion instead of the web app.
     */
    fun reminder(ctx: Context, r: Reminder, url: String) {
        ensureChannels(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        Slot.values().filter { it != r.slot }.forEach { nm.cancel(10 + it.ordinal) }
        nm.cancel(NOTIFICATION_PREVIEW)
        val n = Notification.Builder(ctx, Config.CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_lf)
            .setContentTitle(r.title)
            .setContentText(r.body)
            .setStyle(Notification.BigTextStyle().bigText(r.body))
            .setContentIntent(openWebApp(ctx, url, 200 + r.slot.ordinal))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setGroup(GROUP_REMINDER)
            .setColor(0xFF2949B8.toInt())
            .build()
        nm.notify(10 + r.slot.ordinal, n)
    }

    /** "Send test reminders": one notification with what each reminder would say right now. */
    fun preview(ctx: Context, reminders: List<Reminder>, url: String) {
        ensureChannels(ctx)
        val text = reminders.joinToString("\n\n") { "${it.slot.label}: ${it.title}\n${it.body}" }
        val n = Notification.Builder(ctx, Config.CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_lf)
            .setContentTitle("Test: what each reminder says now")
            .setContentText(reminders.joinToString(" · ") { it.title })
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openWebApp(ctx, url, 299))
            .setAutoCancel(true)
            .setGroup(GROUP_REMINDER)
            .setColor(0xFF2949B8.toInt())
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_PREVIEW, n)
    }

    /** One quiet notification for setup or sync trouble; tapping opens the status screen. */
    fun problem(ctx: Context, text: String) {
        ensureChannels(ctx)
        val pi = PendingIntent.getActivity(
            ctx, 300, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(ctx, Config.CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_lf)
            .setContentTitle("Lift & Fuel companion needs a look")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setOnlyAlertOnce(true)
            .setGroup(GROUP_PROBLEM)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(Config.NOTIFICATION_PROBLEM, n)
    }

    fun clearProblem(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).cancel(Config.NOTIFICATION_PROBLEM)
    }
}
