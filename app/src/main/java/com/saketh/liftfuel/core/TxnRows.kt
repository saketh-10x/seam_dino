package com.saketh.liftfuel.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A parsed transaction waiting in the outbox. */
data class PendingTxn(
    val id: String,
    val txn: ParsedTxn,
    /** When the bank sent the SMS; decides the row's date and time. */
    val smsTimeMillis: Long,
    /** When the phone logged it; becomes created_at. */
    val loggedAtMillis: Long,
    /** Original SMS text, kept in the note column for audit and re-parsing. */
    val smsText: String,
)

/** Turns outbox entries into Transactions rows, placing each value under its header name. */
object TxnRows {
    const val TAB = "Transactions"
    val REQUIRED = listOf("id", "date", "amount")

    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val TIME = DateTimeFormatter.ofPattern("HH:mm")
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")

    /** Header problems that make writing unsafe, or null when the header is usable. */
    fun headerProblem(header: List<String>): String? {
        val names = header.map { it.trim().lowercase() }
        val missing = REQUIRED.filter { it !in names }
        return if (missing.isEmpty()) null else "Transactions header is missing ${missing.joinToString(", ")}. Found: ${header.joinToString(", ")}"
    }

    /** Column letter for a 0-based index (0 → A, 25 → Z, 26 → AA). */
    fun columnLetter(index: Int): String {
        var n = index + 1
        val sb = StringBuilder()
        while (n > 0) {
            val r = (n - 1) % 26
            sb.insert(0, ('A' + r))
            n = (n - 1) / 26
        }
        return sb.toString()
    }

    fun row(header: List<String>, p: PendingTxn, settings: Map<String, String>, zone: ZoneId): List<Any?> {
        val t = p.txn
        val at = Instant.ofEpochMilli(p.smsTimeMillis).atZone(zone)
        val values = mapOf<String, Any?>(
            "id" to p.id,
            "date" to DATE.format(at),
            "time" to TIME.format(at),
            "payee" to t.payee,
            "amount" to t.amount,
            "direction" to t.direction.sheetValue,
            "dir" to t.direction.sheetValue,
            "account" to t.account,
            "category" to (settings["rule:${t.payee}"]?.takeIf { t.payee.isNotEmpty() } ?: ""),
            "ref" to t.ref,
            "source" to "sms",
            "note" to p.smsText.replace(Regex("\\s+"), " ").trim().take(500),
            "created_at" to STAMP.format(Instant.ofEpochMilli(p.loggedAtMillis).atZone(zone)),
        )
        val names = header.map { it.trim().lowercase() }
        val last = names.indexOfLast { it in values }
        return (0..last).map { i -> values[names[i]] ?: "" }
    }
}
