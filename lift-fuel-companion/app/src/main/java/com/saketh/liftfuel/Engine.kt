package com.saketh.liftfuel

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Telephony
import android.util.Log
import com.saketh.liftfuel.core.BankSmsParser
import com.saketh.liftfuel.core.Fmt
import com.saketh.liftfuel.core.ParseResult
import com.saketh.liftfuel.core.PendingTxn
import com.saketh.liftfuel.core.Reminder
import com.saketh.liftfuel.core.ReminderComposer
import com.saketh.liftfuel.core.Schedule
import com.saketh.liftfuel.core.SheetSnapshot
import com.saketh.liftfuel.core.SheetsClient
import com.saketh.liftfuel.core.SheetsException
import com.saketh.liftfuel.core.Slot
import com.saketh.liftfuel.core.Sms
import com.saketh.liftfuel.core.TokenSource
import com.saketh.liftfuel.core.TxnRows
import java.time.LocalDate

/** One access token per process, reused until it expires. */
object TokenCache {
    @Volatile private var cached: Pair<String, TokenSource>? = null

    fun get(key: com.saketh.liftfuel.core.ServiceAccountKey, http: com.saketh.liftfuel.core.Http): TokenSource {
        val id = key.clientEmail + "|" + key.tokenUri
        cached?.let { if (it.first == id) return it.second }
        return TokenSource(http, key) { System.currentTimeMillis() }.also { cached = id to it }
    }

    fun clear() { cached = null }
}

/** Everything the receivers, the job and the screen do, in one place. */
class Engine(context: Context) {
    private val ctx = context.applicationContext
    val prefs = Prefs(ctx)
    private val store = Store.get(ctx)

    data class Outcome(val ok: Boolean, val retry: Boolean, val message: String)

    companion object {
        /** One upload at a time, so two triggers can never append the same rows twice. */
        private val UPLOAD_LOCK = Any()
    }

    private val debuggable get() = (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun hasSmsPermission(): Boolean =
        ctx.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    fun client(): SheetsClient? {
        val key = KeyFile.load(ctx) ?: return null
        val http = AndroidHttp()
        // Tests point a debug build at a local fake Google; release builds always use the real API.
        val base = key.testSheetsBase?.takeIf { debuggable } ?: Config.SHEETS_BASE
        return SheetsClient(http, TokenCache.get(key, http), prefs.spreadsheetId, base)
    }

    fun appUrl(settings: Map<String, String> = prefs.settings): String =
        settings["app_url"]?.trim()?.takeIf { it.startsWith("https://") } ?: Config.DEFAULT_APP_URL

    /** Parses one SMS and queues it if it is a new transaction. Returns true when queued. */
    fun ingest(sms: Sms, live: Boolean): Boolean {
        return when (val r = BankSmsParser.parse(sms.sender, sms.body)) {
            is ParseResult.Ignored -> {
                // Personal SMS are never recorded; bank-looking ones get a one-line note to explain skips.
                if (live && r.reason != "personal sender") store.log("${sms.sender}: skipped (${r.reason})")
                false
            }
            is ParseResult.Txn -> {
                val t = r.txn
                val p = PendingTxn(BankSmsParser.idFor(sms.sender, sms.body), t, sms.timestampMillis, System.currentTimeMillis(), sms.body)
                val added = store.insert(p, sms.sender, BankSmsParser.dedupeKey(t))
                val what = "${Fmt.inr(t.amount)} ${t.direction.sheetValue}${if (t.payee.isNotEmpty()) " · ${t.payee}" else ""}"
                if (added) store.log("${sms.sender}: $what queued")
                else if (live) store.log("${sms.sender}: $what already logged")
                added
            }
        }
    }

    /** Re-reads the SMS inbox from [sinceMillis]; catches anything the live receiver missed. */
    fun scanInbox(sinceMillis: Long): Int {
        if (ctx.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return 0
        var added = 0
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.DATE_SENT),
            "${Telephony.Sms.DATE} >= ?",
            arrayOf(sinceMillis.toString()),
            "${Telephony.Sms.DATE} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val sender = c.getString(0) ?: continue
                val body = c.getString(1) ?: continue
                val sent = c.getLong(3)
                if (ingest(Sms(sender, body, if (sent > 0) sent else c.getLong(2)), live = false)) added++
            }
        }
        if (added > 0) store.log("Inbox scan queued $added")
        return added
    }

    /** Appends queued rows to Transactions. Throws SheetsException; returns rows added. */
    fun upload(): Int = synchronized(UPLOAD_LOCK) {
        val pending = store.pending()
        if (pending.isEmpty()) return 0
        val c = client() ?: throw SheetsException(0, "Import the Google service-account key to start uploading.", false)
        val grids = c.batchGet(listOf("${TxnRows.TAB}!1:1", "Settings!A1:B1000"))
        val header = grids[0].firstOrNull() ?: emptyList()
        TxnRows.headerProblem(header)?.let { throw SheetsException(0, it, false) }
        val settings = SheetSnapshot.parseSettings(grids[1])
        saveSettings(settings)

        // Rows whose id is already in the Sheet were written by an earlier attempt that lost its reply.
        val idCol = TxnRows.columnLetter(header.indexOfFirst { it.trim().lowercase() == "id" })
        val existing = c.batchGet(listOf("${TxnRows.TAB}!${idCol}2:$idCol"))[0].mapNotNull { it.firstOrNull() }.toHashSet()
        val (already, fresh) = pending.partition { it.id in existing }
        if (already.isNotEmpty()) store.mark(already.map { it.id }, Store.ALREADY_IN_SHEET, null)
        if (fresh.isEmpty()) return 0

        store.bumpAttempts(fresh.map { it.id })
        val zone = Schedule.zone(settings)
        val res = c.append("${TxnRows.TAB}!A1", fresh.map { TxnRows.row(header, it, settings, zone) })
        store.mark(fresh.map { it.id }, Store.SENT, res.updatedRange)
        store.log("Added ${fresh.size} row${if (fresh.size == 1) "" else "s"} to the Sheet (${res.updatedRange})")
        return fresh.size
    }

    /** Reads everything reminders need and caches it. */
    fun refreshSnapshot(): SheetSnapshot {
        val c = client() ?: throw SheetsException(0, "No Google key imported yet.", false)
        val grids = c.batchGet(SheetSnapshot.RANGES)
        prefs.saveSnapshot(grids)
        val snap = SheetSnapshot.fromRanges(grids)
        saveSettings(snap.settings)
        return snap
    }

    private fun cachedSnapshot(maxAgeMillis: Long): SheetSnapshot? {
        val (grids, at) = prefs.loadSnapshot() ?: return null
        if (System.currentTimeMillis() - at > maxAgeMillis) return null
        return SheetSnapshot.fromRanges(grids)
    }

    /** Stores Settings and moves the alarms if a reminder time or the timezone changed. */
    private fun saveSettings(settings: Map<String, String>) {
        val before = prefs.settings
        prefs.settings = settings
        val keys = Slot.values().map { it.key } + "timezone"
        if (keys.any { before[it] != settings[it] }) ReminderAlarms.scheduleAll(ctx)
    }

    /**
     * Everything a background sync does: import a dropped key, catch up on the inbox, upload, refresh.
     * The full Sheet read is skipped after an SMS-triggered upload unless the cached copy is over 30 minutes old.
     */
    fun syncAll(forceRefresh: Boolean = true): Outcome {
        runCatching { KeyFile.importDropIn(ctx) }.onFailure { store.log("Key import failed: ${it.message}") }
        val since = maxOf(prefs.inboxCheckpoint, System.currentTimeMillis() - 3 * Config.DAY)
        runCatching { scanInbox(since) }.onFailure { Log.w(Config.TAG, "inbox scan failed", it) }
        return try {
            val added = upload()
            val stale = System.currentTimeMillis() - (prefs.loadSnapshotTime() ?: 0L) > 30 * Config.MINUTE
            if (client() != null && (forceRefresh || stale)) {
                runCatching { refreshSnapshot() }.onFailure { Log.w(Config.TAG, "snapshot refresh failed: ${it.message}") }
            }
            recordSuccess(if (added > 0) "Added $added row${if (added == 1) "" else "s"}" else "Up to date")
            Outcome(true, false, prefs.lastSyncMessage)
        } catch (e: SheetsException) {
            recordFailure(e)
            Outcome(false, e.retryable && store.counts().first > 0, e.message ?: "Sync failed")
        }
    }

    private fun recordSuccess(message: String) {
        prefs.lastSyncAt = System.currentTimeMillis()
        prefs.lastSyncOk = true
        prefs.lastSyncMessage = message
        prefs.failingSince = 0
        Notifier.clearProblem(ctx)
    }

    private fun recordFailure(e: SheetsException) {
        val now = System.currentTimeMillis()
        prefs.lastSyncAt = now
        prefs.lastSyncOk = false
        prefs.lastSyncMessage = e.message ?: "Sync failed"
        if (prefs.failingSince == 0L) prefs.failingSince = now
        Log.w(Config.TAG, "sync failed: ${e.message}")
        // Setup problems show at once; network trouble only after six hours of queued rows.
        val stuck = store.counts().first > 0 && now - prefs.failingSince > 6 * Config.HOUR
        if (!e.retryable || stuck) Notifier.problem(ctx, prefs.lastSyncMessage)
    }

    /** Upload first (so today's money is complete), then read the Sheet; falls back to a recent cached read. */
    private fun freshSnapshot(why: String): SheetSnapshot? {
        runCatching { upload() }
        return try {
            refreshSnapshot()
        } catch (e: Exception) {
            Log.w(Config.TAG, "$why: Sheet unreachable, using cache (${e.message})")
            cachedSnapshot(6 * Config.HOUR)
        }
    }

    /** Fires one reminder: read the Sheet, decide, notify (or stay silent when there is nothing to say). */
    fun fireReminder(slot: Slot): Reminder? {
        // A slot speaks at most once a day, even if its alarm is delivered twice.
        if (prefs.firedOn(slot.name) == LocalDate.now(Schedule.zone(prefs.settings)).toString()) return null
        val snap = freshSnapshot("reminder ${slot.name}")
        val settings = prefs.settings
        val today = LocalDate.now(Schedule.zone(settings))
        val r = if (snap != null) ReminderComposer.compose(slot, snap, today) else ReminderComposer.offline(slot)
        prefs.setFiredOn(slot.name, today.toString())
        if (r != null) Notifier.reminder(ctx, r, appUrl(settings))
        store.log("${slot.label} reminder: ${r?.title ?: "nothing to say, stayed silent"}")
        if (!hasSmsPermission()) Notifier.problem(ctx, "SMS permission is off, so bank SMS aren't being logged. Tap to fix.")
        return r
    }

    /** What each reminder would say right now, for the "Send test reminders" button. */
    fun previewReminders(): List<Reminder> {
        val snap = freshSnapshot("reminder preview")
        val today = LocalDate.now(Schedule.zone(prefs.settings))
        val list = Slot.values().map { slot ->
            when {
                snap == null -> ReminderComposer.offline(slot)
                else -> ReminderComposer.compose(slot, snap, today)
                    ?: Reminder(slot, "nothing to say", "Stays silent right now: everything is done.")
            }
        }
        Notifier.preview(ctx, list, appUrl())
        store.log("Test reminders: " + list.joinToString(" · ") { "${it.slot.label}: ${it.title}" })
        return list
    }
}
