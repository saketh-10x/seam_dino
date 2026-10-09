package com.saketh.liftfuel

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.saketh.liftfuel.core.Schedule
import com.saketh.liftfuel.core.Slot
import java.time.Instant
import java.time.format.DateTimeFormatter

/** One exact alarm per reminder slot, at the times in the Sheet's Settings tab. */
object ReminderAlarms {
    const val ACTION = "com.saketh.liftfuel.REMINDER"
    const val EXTRA_SLOT = "slot"
    private val HM = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY_HM = DateTimeFormatter.ofPattern("EEE HH:mm")

    private fun pendingIntent(ctx: Context, slot: Slot): PendingIntent = PendingIntent.getBroadcast(
        ctx,
        100 + slot.ordinal,
        Intent(ctx, ReminderReceiver::class.java).setAction(ACTION).putExtra(EXTRA_SLOT, slot.name),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun canScheduleExact(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /**
     * (Re)sets every slot's next alarm. The slot that [justFired] is pushed a couple of minutes ahead first,
     * so an alarm delivered a moment early can never schedule itself again for the same minute.
     */
    fun scheduleAll(context: Context, justFired: Slot? = null) {
        val ctx = context.applicationContext
        val am = ctx.getSystemService(AlarmManager::class.java)
        val settings = Prefs(ctx).settings
        val zone = Schedule.zone(settings)
        val now = Instant.now()
        val exact = canScheduleExact(ctx)
        val summary = ArrayList<String>()
        for (slot in Slot.values()) {
            val pi = pendingIntent(ctx, slot)
            val time = Schedule.timeFor(slot, settings)
            if (time == null) {
                am.cancel(pi)
                summary += "${slot.label} off"
                continue
            }
            val from = if (slot == justFired) now.plusSeconds(120) else now
            val at = Schedule.next(from, time, zone)
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), pi)
            summary += "${slot.label} ${HM.format(time)} (next ${DAY_HM.format(at.atZone(zone))})"
        }
        val text = summary.joinToString("\n") + "\nTimezone ${zone.id}" + if (exact) "" else " · inexact (exact alarms not allowed)"
        Prefs(ctx).scheduleSummary = text
        Log.i(Config.TAG, "alarms set: " + text.replace('\n', ';'))
    }
}
