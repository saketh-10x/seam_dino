package com.saketh.liftfuel

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import com.saketh.liftfuel.core.ReminderComposer
import com.saketh.liftfuel.core.Slot
import com.saketh.liftfuel.core.Sms
import kotlin.concurrent.thread

/** Bank SMS arrive here. Parsing and queueing is local and quick; the upload happens in a job. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)?.filterNotNull().orEmpty()
        if (parts.isEmpty()) return
        // Multi-part messages arrive together; join the parts per sender.
        val messages = parts.groupBy { it.displayOriginatingAddress ?: it.originatingAddress ?: "" }.map { (sender, ps) ->
            Sms(sender, ps.joinToString("") { it.displayMessageBody ?: it.messageBody ?: "" }, ps.first().timestampMillis)
        }
        val result = goAsync()
        thread(name = "lf-sms") {
            try {
                val engine = Engine(context)
                if (messages.count { engine.ingest(it, live = true) } > 0) SyncJobService.syncSoon(context)
            } catch (t: Throwable) {
                Log.e(Config.TAG, "SMS handling failed", t)
            } finally {
                result.finish()
            }
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val slot = intent.getStringExtra(ReminderAlarms.EXTRA_SLOT)?.let { runCatching { Slot.valueOf(it) }.getOrNull() } ?: return
        val result = goAsync()
        thread(name = "lf-reminder") {
            try {
                Engine(context).fireReminder(slot)
            } catch (t: Throwable) {
                Log.e(Config.TAG, "reminder ${slot.name} failed", t)
                Notifier.reminder(context, ReminderComposer.offline(slot), Engine(context).appUrl())
            } finally {
                runCatching { ReminderAlarms.scheduleAll(context, justFired = slot) }
                result.finish()
            }
        }
    }
}

/** Boot, app update, clock or timezone change: alarms are cleared or stale, so set them again. */
class SystemEventsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i(Config.TAG, "system event ${intent.action}: rescheduling")
        Prefs(context).retryAttempt = 0  // alarms were wiped or moved; retry promptly again
        ReminderAlarms.scheduleAll(context)
        SyncJobService.ensurePeriodic(context)
        SyncJobService.syncSoon(context)
    }
}
