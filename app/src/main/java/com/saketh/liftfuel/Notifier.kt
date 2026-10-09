package com.saketh.liftfuel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.saketh.liftfuel.core.Reminder

object Notifier {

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

    /** Tapping a reminder opens the web app (Claude app or browser, whichever handles the link). */
    fun reminder(ctx: Context, r: Reminder, url: String) {
        ensureChannels(ctx)
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(ctx, 200 + r.slot.ordinal, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, Config.CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_lf)
            .setContentTitle(r.title)
            .setContentText(r.body)
            .setStyle(Notification.BigTextStyle().bigText(r.body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setColor(0xFF2949B8.toInt())
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(10 + r.slot.ordinal, n)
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
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(Config.NOTIFICATION_PROBLEM, n)
    }

    fun clearProblem(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).cancel(Config.NOTIFICATION_PROBLEM)
    }
}
