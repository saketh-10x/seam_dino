package com.saketh.liftfuel

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.saketh.liftfuel.core.Direction
import com.saketh.liftfuel.core.ParsedTxn
import com.saketh.liftfuel.core.PendingTxn

/**
 * Outbox of parsed transactions plus a short activity log.
 * A row's id is its SMS hash (primary key) and its (direction, amount, ref) key is unique too,
 * so seeing the same SMS twice, or two SMS about one payment, queues one row.
 */
class Store private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "liftfuel.db", null, 1) {

    companion object {
        const val PENDING = 0
        const val SENT = 1
        const val ALREADY_IN_SHEET = 2

        @Volatile private var instance: Store? = null

        fun get(ctx: Context): Store =
            instance ?: synchronized(this) { instance ?: Store(ctx.applicationContext).also { instance = it } }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE outbox (
                id TEXT PRIMARY KEY,
                dedupe TEXT UNIQUE,
                sender TEXT NOT NULL,
                body TEXT NOT NULL,
                sms_time INTEGER NOT NULL,
                logged_at INTEGER NOT NULL,
                amount REAL NOT NULL,
                direction TEXT NOT NULL,
                payee TEXT NOT NULL,
                account TEXT NOT NULL,
                ref TEXT NOT NULL,
                bank TEXT NOT NULL,
                mode TEXT NOT NULL,
                state INTEGER NOT NULL DEFAULT 0,
                attempts INTEGER NOT NULL DEFAULT 0,
                sheet_range TEXT
            )""",
        )
        db.execSQL("CREATE INDEX outbox_state ON outbox(state)")
        db.execSQL("CREATE TABLE log (ts INTEGER NOT NULL, line TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** True when the transaction was new and is now queued. */
    fun insert(p: PendingTxn, sender: String, dedupe: String?): Boolean {
        val cv = ContentValues().apply {
            put("id", p.id)
            if (dedupe != null) put("dedupe", dedupe) else putNull("dedupe")
            put("sender", sender)
            put("body", p.smsText)
            put("sms_time", p.smsTimeMillis)
            put("logged_at", p.loggedAtMillis)
            put("amount", p.txn.amount)
            put("direction", p.txn.direction.sheetValue)
            put("payee", p.txn.payee)
            put("account", p.txn.account)
            put("ref", p.txn.ref)
            put("bank", p.txn.bank)
            put("mode", p.txn.mode)
            put("state", PENDING)
        }
        return writableDatabase.insertWithOnConflict("outbox", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    fun pending(): List<PendingTxn> =
        readableDatabase.query("outbox", null, "state = $PENDING", null, null, null, "sms_time ASC").use { c ->
            val out = ArrayList<PendingTxn>()
            while (c.moveToNext()) {
                fun s(col: String) = c.getString(c.getColumnIndexOrThrow(col)) ?: ""
                fun l(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
                val txn = ParsedTxn(
                    amount = c.getDouble(c.getColumnIndexOrThrow("amount")),
                    direction = if (s("direction") == "credit") Direction.CREDIT else Direction.DEBIT,
                    payee = s("payee"),
                    account = s("account"),
                    ref = s("ref"),
                    bank = s("bank"),
                    mode = s("mode"),
                )
                out += PendingTxn(s("id"), txn, l("sms_time"), l("logged_at"), s("body"))
            }
            out
        }

    fun mark(ids: List<String>, state: Int, range: String?) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            ids.forEach { id ->
                val cv = ContentValues().apply { put("state", state); put("sheet_range", range) }
                db.update("outbox", cv, "id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun bumpAttempts(ids: List<String>) {
        ids.forEach { writableDatabase.execSQL("UPDATE outbox SET attempts = attempts + 1 WHERE id = ?", arrayOf(it)) }
    }

    /** (waiting to upload, uploaded) */
    fun counts(): Pair<Int, Int> = readableDatabase.rawQuery(
        "SELECT SUM(state = $PENDING), SUM(state != $PENDING) FROM outbox", null,
    ).use { c -> if (c.moveToFirst()) c.getInt(0) to c.getInt(1) else 0 to 0 }

    /** Activity log shown on the status screen, mirrored to logcat (tag LiftFuel). */
    fun log(line: String) {
        android.util.Log.i(Config.TAG, line)
        val db = writableDatabase
        db.execSQL("INSERT INTO log (ts, line) VALUES (?, ?)", arrayOf<Any>(System.currentTimeMillis(), line))
        db.execSQL("DELETE FROM log WHERE rowid NOT IN (SELECT rowid FROM log ORDER BY ts DESC, rowid DESC LIMIT 300)")
    }

    fun recentLog(limit: Int): List<Pair<Long, String>> =
        readableDatabase.rawQuery("SELECT ts, line FROM log ORDER BY ts DESC, rowid DESC LIMIT $limit", null).use { c ->
            val out = ArrayList<Pair<Long, String>>()
            while (c.moveToNext()) out += c.getLong(0) to (c.getString(1) ?: "")
            out
        }
}
