package com.saketh.liftfuel

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.saketh.liftfuel.core.Schedule
import com.saketh.liftfuel.core.Slot
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** The companion's only screen: is everything set up, and a few buttons to test it. */
class MainActivity : Activity() {
    private lateinit var engine: Engine
    private val stamp = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        engine = Engine(this)
        applyInsets(findViewById(R.id.root))
        Notifier.ensureChannels(this)

        // From the first launch on, new bank SMS are logged; older ones only on request.
        if (engine.prefs.inboxCheckpoint == 0L) engine.prefs.inboxCheckpoint = System.currentTimeMillis()
        ReminderAlarms.scheduleAll(this)
        SyncJobService.ensurePeriodic(this)

        findViewById<Button>(R.id.grant).setOnClickListener { requestRuntimePermissions() }
        findViewById<Button>(R.id.exactAlarms).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 31) startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        }
        findViewById<Button>(R.id.importKey).setOnClickListener {
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            startActivityForResult(pick, REQ_KEY)
        }
        findViewById<Button>(R.id.saveSheet).setOnClickListener { saveSheetId() }
        findViewById<Button>(R.id.syncNow).setOnClickListener { syncNow() }
        findViewById<Button>(R.id.backfill).setOnClickListener { confirmBackfill() }
        findViewById<Button>(R.id.testReminders).setOnClickListener { testReminders() }
        findViewById<Button>(R.id.openWebApp).setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(engine.appUrl()))) }
                .onFailure { toast("No app can open ${engine.appUrl()}") }
        }
        findViewById<EditText>(R.id.sheetId).setText(engine.prefs.spreadsheetId)
    }

    override fun onResume() {
        super.onResume()
        background {
            val key = runCatching { KeyFile.importDropIn(this) }.getOrElse { e -> ui { toast("Key not imported: ${e.message}") }; null }
            if (key != null) {
                SyncJobService.syncSoon(this)
                ui { toast("Imported key for ${key.clientEmail}") }
            }
            ui { refresh() }
        }
    }

    private fun refresh() {
        val p = engine.prefs
        val key = KeyFile.load(this)
        val (waiting, done) = Store.get(this).counts()
        val sync = when {
            p.lastSyncAt == 0L -> "Not synced yet"
            p.lastSyncOk -> "Last sync ${stamp.format(Date(p.lastSyncAt))}: ${p.lastSyncMessage}"
            else -> "Last sync FAILED ${stamp.format(Date(p.lastSyncAt))}: ${p.lastSyncMessage}"
        }
        findViewById<TextView>(R.id.status).text = listOf(
            "Google key: ${key?.clientEmail ?: "not imported yet"}",
            "Sheet: ${p.spreadsheetId}",
            sync,
            "Waiting to upload: $waiting · uploaded: $done",
            "",
            p.scheduleSummary.ifEmpty { "Reminders not scheduled yet" },
        ).joinToString("\n")

        val sms = granted(Manifest.permission.RECEIVE_SMS) && granted(Manifest.permission.READ_SMS)
        val notif = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)
        val exact = ReminderAlarms.canScheduleExact(this)
        findViewById<TextView>(R.id.permissions).text = listOf(
            "${mark(sms)} Read and receive SMS",
            "${mark(notif)} Show notifications",
            "${mark(exact)} Exact alarms",
        ).joinToString("\n")
        findViewById<Button>(R.id.grant).visibility = if (sms && notif) View.GONE else View.VISIBLE
        findViewById<Button>(R.id.exactAlarms).visibility = if (exact) View.GONE else View.VISIBLE

        findViewById<TextView>(R.id.log).text = Store.get(this).recentLog(40)
            .joinToString("\n") { (ts, line) -> "${stamp.format(Date(ts))}  $line" }
            .ifEmpty { "Nothing yet. Bank SMS and reminders show up here." }
    }

    private fun requestRuntimePermissions() {
        val wanted = mutableListOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions(wanted.filterNot { granted(it) }.toTypedArray(), REQ_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    @Deprecated("Platform Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != REQ_KEY || resultCode != RESULT_OK || uri == null) return
        background {
            try {
                val json = contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                val key = KeyFile.save(this, json)
                SyncJobService.syncSoon(this)
                ui { toast("Imported key for ${key.clientEmail}"); refresh() }
            } catch (e: Exception) {
                ui { toast("That file isn't a service-account key: ${e.message}") }
            }
        }
    }

    private fun saveSheetId() {
        val id = findViewById<EditText>(R.id.sheetId).text.toString().trim()
        if (!Regex("^[A-Za-z0-9_-]{20,}$").matches(id)) {
            toast("That doesn't look like a spreadsheet id")
            return
        }
        engine.prefs.spreadsheetId = id
        SyncJobService.syncSoon(this)
        toast("Saved")
        refresh()
    }

    private fun syncNow() {
        toast("Syncing…")
        background {
            val outcome = engine.syncAll()
            ui { toast(if (outcome.ok) outcome.message else "Sync failed: ${outcome.message}"); refresh() }
        }
    }

    private fun confirmBackfill() {
        val zone = Schedule.zone(engine.prefs.settings)
        val first = LocalDate.now(zone).withDayOfMonth(1)
        AlertDialog.Builder(this)
            .setTitle("Import this month's bank SMS?")
            .setMessage("Reads bank SMS since $first and adds any transaction that isn't in the Sheet yet. Rows already there are skipped.")
            .setPositiveButton("Import") { _, _ ->
                background {
                    val n = engine.scanInbox(first.atStartOfDay(zone).toInstant().toEpochMilli())
                    SyncJobService.syncSoon(this)
                    ui { toast("Queued $n transaction${if (n == 1) "" else "s"}"); refresh() }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun testReminders() {
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            toast("Allow notifications first")
            return
        }
        toast("Reading the Sheet…")
        background {
            Slot.values().forEach { engine.fireReminder(it, test = true) }
            ui { toast("Sent 3 test reminders. Tap one to open the web app."); refresh() }
        }
    }

    private fun applyInsets(root: View) {
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    private fun mark(ok: Boolean) = if (ok) "✓" else "✗"
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    private fun background(block: () -> Unit) { thread(name = "lf-ui") { block() } }
    private fun ui(block: () -> Unit) = runOnUiThread { if (!isFinishing && !isDestroyed) block() }

    companion object {
        private const val REQ_KEY = 1
        private const val REQ_PERMISSIONS = 2
    }
}
