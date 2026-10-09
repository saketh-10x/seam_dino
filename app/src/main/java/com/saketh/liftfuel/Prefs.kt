package com.saketh.liftfuel

import android.content.Context
import com.saketh.liftfuel.core.Json
import java.io.File

/** Small key-value state. Writes use commit() because receivers and jobs may be killed right after. */
class Prefs(context: Context) {
    private val ctx = context.applicationContext
    private val p = ctx.getSharedPreferences("liftfuel", Context.MODE_PRIVATE)

    var spreadsheetId: String
        get() = p.getString("spreadsheet_id", null)?.takeIf { it.isNotBlank() } ?: Config.DEFAULT_SPREADSHEET_ID
        set(v) { p.edit().putString("spreadsheet_id", v.trim()).commit() }

    /** The Settings tab as last read: reminder times, timezone, app_url, rule:<payee>, … */
    var settings: Map<String, String>
        get() = p.getString("settings", null)?.let { s ->
            runCatching { Json.obj(s).mapValues { it.value?.toString() ?: "" } }.getOrNull()
        } ?: emptyMap()
        set(v) { p.edit().putString("settings", Json.stringify(v)).commit() }

    /** SMS received before this moment are only imported on request (set when the app first runs). */
    var inboxCheckpoint: Long
        get() = p.getLong("inbox_checkpoint", 0L)
        set(v) { p.edit().putLong("inbox_checkpoint", v).commit() }

    var lastSyncAt: Long
        get() = p.getLong("last_sync_at", 0L)
        set(v) { p.edit().putLong("last_sync_at", v).commit() }

    var lastSyncOk: Boolean
        get() = p.getBoolean("last_sync_ok", true)
        set(v) { p.edit().putBoolean("last_sync_ok", v).commit() }

    var lastSyncMessage: String
        get() = p.getString("last_sync_message", "") ?: ""
        set(v) { p.edit().putString("last_sync_message", v).commit() }

    /** Start of the current run of failed uploads, 0 when the last one worked. */
    var failingSince: Long
        get() = p.getLong("failing_since", 0L)
        set(v) { p.edit().putLong("failing_since", v).commit() }

    /** How many upload retries in a row have been scheduled; 0 after a success or a reboot. */
    var retryAttempt: Int
        get() = p.getInt("retry_attempt", 0)
        set(v) { p.edit().putInt("retry_attempt", v).commit() }

    /** Human-readable schedule shown on the status screen. */
    var scheduleSummary: String
        get() = p.getString("schedule_summary", "") ?: ""
        set(v) { p.edit().putString("schedule_summary", v).commit() }

    fun firedOn(slot: String): String = p.getString("fired_$slot", "") ?: ""
    fun setFiredOn(slot: String, date: String) { p.edit().putString("fired_$slot", date).commit() }

    private val snapshotFile get() = File(ctx.filesDir, "snapshot.json")

    /** Raw Sheet grids from the last full read, so a reminder can still say something sensible offline. */
    fun saveSnapshot(grids: List<List<List<String>>>) {
        val tmp = File(ctx.filesDir, "snapshot.json.tmp")
        tmp.writeText(Json.stringify(grids))
        tmp.renameTo(snapshotFile)
    }

    fun loadSnapshotTime(): Long? = snapshotFile.takeIf { it.exists() }?.lastModified()

    fun loadSnapshot(): Pair<List<List<List<String>>>, Long>? {
        val f = snapshotFile
        if (!f.exists()) return null
        return runCatching {
            @Suppress("UNCHECKED_CAST")
            val raw = Json.parse(f.readText()) as List<List<List<Any?>>>
            raw.map { grid -> grid.map { row -> row.map { it?.toString() ?: "" } } } to f.lastModified()
        }.getOrNull()
    }
}
