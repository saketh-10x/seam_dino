package com.saketh.liftfuel.core

import java.time.LocalDate

/** Helpers that behave like the web app's own (num, normDate, truthy, fmtKg, inr). */
object Fmt {
    private val LEADING_NUMBER = Regex("^\\s*[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?")

    /** Like JS parseFloat(String(v).replace(/,/g, "")): leading number or null. */
    fun num(v: String?): Double? {
        if (v == null) return null
        val m = LEADING_NUMBER.find(v.replace(",", "")) ?: return null
        return m.value.trim().toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }
    }

    fun normDate(raw: String?): String {
        val s = (raw ?: "").trim()
        if (Regex("^\\d{4}-\\d{2}-\\d{2}").containsMatchIn(s)) return s.substring(0, 10)
        val m = Regex("^(\\d{1,2})/(\\d{1,2})/(\\d{4})$").find(s)
        if (m != null) {
            val (d, mo, y) = m.destructured
            return "$y-${mo.padStart(2, '0')}-${d.padStart(2, '0')}"
        }
        return s
    }

    fun truthy(v: String?): Boolean = v != null && v.trim().equals("TRUE", ignoreCase = true)

    fun kg(n: Double): String {
        val r = Math.round(n * 100) / 100.0
        return if (r == Math.rint(r)) r.toLong().toString() else r.toString()
    }

    fun reps(n: Double): String = if (n == Math.rint(n)) n.toLong().toString() else n.toString()

    /** "₹1,23,456" — rounded rupees with Indian digit grouping, like toLocaleString("en-IN"). */
    fun inr(n: Double): String {
        val v = Math.round(n)
        val neg = v < 0
        val digits = Math.abs(v).toString()
        val grouped = if (digits.length <= 3) digits else {
            val head = digits.dropLast(3)
            val tail = digits.takeLast(3)
            head.reversed().chunked(2).joinToString(",").reversed() + "," + tail
        }
        return (if (neg) "-₹" else "₹") + grouped
    }
}

/** Header row as name → index. Unknown names fall back to the column the web app uses. */
class Header(row: List<String>) {
    val names: List<String> = row.map { it.trim().lowercase() }
    private val index: Map<String, Int> = names.withIndex().filter { it.value.isNotEmpty() }.associate { it.value to it.index }

    fun col(name: String, fallback: Int): Int = index[name] ?: fallback
    fun has(name: String) = index.containsKey(name)
}

private fun List<String>.cell(i: Int): String = if (i in indices) this[i] else ""

data class PlanItem(
    val dow: Int, val session: String, val order: Int, val name: String,
    val sets: Int, val lo: Int, val hi: Int, val step: Double, val rest: Int,
)

data class WorkoutSet(
    val date: String, val session: String, val exercise: String, val set: Int,
    val kg: Double?, val reps: Double?, val done: Boolean,
)

data class FoodEntry(val date: String, val item: String, val kind: String, val qty: Double, val each: Double)

data class TxRow(
    val id: String, val date: String, val time: String, val payee: String, val amount: Double,
    val dir: String, val account: String, val category: String,
)

/** Everything the reminders need, read with the same ranges and rules as the web app. */
data class SheetSnapshot(
    val settings: Map<String, String>,
    val plan: List<PlanItem>,
    val workouts: List<WorkoutSet>,
    val food: List<FoodEntry>,
    val tx: List<TxRow>,
) {
    companion object {
        val RANGES = listOf(
            "Settings!A1:B1000", "Plan!A1:Z500", "Workouts!A1:Z20000", "Food!A1:Z20000", "Transactions!A1:Z20000",
        )

        /** [values] is one grid per entry of [RANGES], in order. */
        fun fromRanges(values: List<List<List<String>>>): SheetSnapshot = SheetSnapshot(
            settings = parseSettings(values.getOrElse(0) { emptyList() }),
            plan = parsePlan(values.getOrElse(1) { emptyList() }),
            workouts = parseWorkouts(values.getOrElse(2) { emptyList() }),
            food = parseFood(values.getOrElse(3) { emptyList() }),
            tx = parseTx(values.getOrElse(4) { emptyList() }),
        )

        fun parseSettings(v: List<List<String>>): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            v.drop(1).forEach { r ->
                val k = r.cell(0).trim()
                if (k.isNotEmpty()) out[k] = r.cell(1).trim()
            }
            return out
        }

        fun parsePlan(v: List<List<String>>): List<PlanItem> {
            if (v.isEmpty()) return emptyList()
            val h = Header(v[0])
            val cDow = h.col("dow", 0); val cSession = h.col("session", 1); val cOrder = h.col("order", 2)
            val cName = h.col("exercise", 3); val cSets = h.col("sets", 4); val cLo = h.col("rep_low", 5)
            val cHi = h.col("rep_high", 6); val cStep = h.col("step_kg", 7); val cRest = h.col("rest_s", 8)
            return v.drop(1).filter { it.cell(cName).isNotBlank() }.map { r ->
                PlanItem(
                    dow = Fmt.num(r.cell(cDow))?.toInt() ?: -1,
                    session = r.cell(cSession),
                    order = Fmt.num(r.cell(cOrder))?.toInt() ?: 0,
                    name = r.cell(cName),
                    sets = Fmt.num(r.cell(cSets))?.toInt()?.takeIf { it != 0 } ?: 3,
                    lo = Fmt.num(r.cell(cLo))?.toInt()?.takeIf { it != 0 } ?: 8,
                    hi = Fmt.num(r.cell(cHi))?.toInt()?.takeIf { it != 0 } ?: 12,
                    step = Fmt.num(r.cell(cStep)) ?: 0.0,
                    rest = Fmt.num(r.cell(cRest))?.toInt()?.takeIf { it != 0 } ?: 90,
                )
            }
        }

        fun parseWorkouts(v: List<List<String>>): List<WorkoutSet> {
            if (v.isEmpty()) return emptyList()
            val h = Header(v[0])
            val cDate = h.col("date", 0); val cSession = h.col("session", 1); val cEx = h.col("exercise", 2)
            val cSet = h.col("set", 3); val cKg = h.col("kg", 4); val cReps = h.col("reps", 5); val cDone = h.col("done", 6)
            return v.drop(1).filter { it.cell(cEx).isNotBlank() }.map { r ->
                WorkoutSet(
                    date = Fmt.normDate(r.cell(cDate)),
                    session = r.cell(cSession),
                    exercise = r.cell(cEx),
                    set = Fmt.num(r.cell(cSet))?.toInt()?.takeIf { it != 0 } ?: 1,
                    kg = Fmt.num(r.cell(cKg)),
                    reps = Fmt.num(r.cell(cReps)),
                    done = Fmt.truthy(r.cell(cDone)),
                )
            }
        }

        fun parseFood(v: List<List<String>>): List<FoodEntry> {
            if (v.isEmpty()) return emptyList()
            val h = Header(v[0])
            val cDate = h.col("date", 0); val cItem = h.col("item", 1); val cKind = h.col("kind", 2)
            val cQty = h.col("qty", 3); val cEach = h.col("protein_each_g", 4)
            return v.drop(1).filter { it.cell(cItem).isNotBlank() }.map { r ->
                FoodEntry(
                    date = Fmt.normDate(r.cell(cDate)),
                    item = r.cell(cItem),
                    kind = r.cell(cKind),
                    qty = Fmt.num(r.cell(cQty)) ?: 0.0,
                    each = Fmt.num(r.cell(cEach)) ?: 0.0,
                )
            }
        }

        fun parseTx(v: List<List<String>>): List<TxRow> {
            if (v.isEmpty()) return emptyList()
            val h = Header(v[0])
            val cId = h.col("id", 0); val cDate = h.col("date", 1); val cTime = h.col("time", 2)
            val cPayee = h.col("payee", 3); val cAmount = h.col("amount", 4)
            val cDir = if (h.has("direction")) h.col("direction", 5) else h.col("dir", 5)
            val cAccount = h.col("account", 6); val cCategory = h.col("category", 7)
            return v.drop(1).map { r ->
                TxRow(
                    id = r.cell(cId),
                    date = Fmt.normDate(r.cell(cDate)),
                    time = r.cell(cTime),
                    payee = r.cell(cPayee),
                    amount = Fmt.num(r.cell(cAmount)) ?: 0.0,
                    dir = r.cell(cDir).ifBlank { "debit" }.lowercase(),
                    account = r.cell(cAccount),
                    category = r.cell(cCategory),
                )
            }.filter { it.date.isNotEmpty() }
        }
    }
}

/** Ports of the web app's gym, food and money logic, used to decide what a reminder says. */
class Coach(private val s: SheetSnapshot) {
    data class History(val best: WorkoutSet?, val last: List<WorkoutSet>)
    data class Suggestion(val kg: Double?, val goal: String)

    val proteinTarget: Int = Fmt.num(s.settings["protein_target_g"])?.toInt()?.takeIf { it > 0 } ?: 130

    private val everyday = setOf("Food", "Groceries", "Split with friends", "Travel", "Shopping", "Subscriptions", "Health", "Other", "")

    /** 0 = Sunday … 6 = Saturday, like JS getUTCDay(). */
    private fun dow(d: LocalDate) = d.dayOfWeek.value % 7

    private fun sessionsByDow(): Map<Int, String> {
        val m = LinkedHashMap<Int, String>()
        s.plan.forEach { p -> if (!m.containsKey(p.dow)) m[p.dow] = p.session }
        return m
    }

    fun plannedFor(d: LocalDate): String? = sessionsByDow()[dow(d)]

    fun exercisesOf(session: String): List<PlanItem> = s.plan.filter { it.session == session }.sortedBy { it.order }

    fun doneOn(d: LocalDate): Boolean = d.toString().let { iso -> s.workouts.any { it.date == iso && it.done } }

    private fun e1rm(kg: Double, reps: Double) = kg * (1 + reps / 30)

    fun history(name: String, before: LocalDate): History {
        val iso = before.toString()
        val h = s.workouts.filter { it.exercise == name && it.date < iso && it.done && it.kg != null && it.reps != null }
        var best: WorkoutSet? = null
        var lastDate: String? = null
        h.forEach { w ->
            if (best == null || e1rm(w.kg!!, w.reps!!) > e1rm(best!!.kg!!, best!!.reps!!)) best = w
            if (lastDate == null || w.date > lastDate!!) lastDate = w.date
        }
        val last = if (lastDate == null) emptyList() else h.filter { it.date == lastDate }.sortedBy { it.set }
        return History(best, last)
    }

    fun suggestion(ex: PlanItem, h: History): Suggestion {
        if (h.last.isEmpty()) return Suggestion(null, "find a weight for ${ex.lo}–${ex.hi}")
        val topKg = h.last.maxOf { it.kg!! }
        val allTop = h.last.size >= ex.sets && h.last.all { it.reps!! >= ex.hi }
        if (allTop && ex.step > 0) {
            val nk = topKg + ex.step
            return Suggestion(nk, "${Fmt.kg(nk)} × ${ex.lo}+")
        }
        val first = h.last[0]
        val r = minOf(ex.hi.toDouble(), first.reps!! + 1)
        return Suggestion(first.kg, "${Fmt.kg(first.kg!!)} × ${Fmt.reps(r)}")
    }

    fun proteinOn(d: LocalDate): Double = d.toString().let { iso -> s.food.filter { it.date == iso }.sumOf { it.qty * it.each } }

    private fun debits() = s.tx.filter { it.dir != "credit" }

    fun paymentsOn(d: LocalDate): List<TxRow> = d.toString().let { iso -> debits().filter { it.date == iso } }

    fun untagged(today: LocalDate): List<TxRow> {
        val from = today.minusDays(45).toString()
        return debits().filter { it.category.isBlank() && it.date >= from }
    }

    fun everydayMonth(today: LocalDate): Double {
        val m = today.toString().substring(0, 7)
        return debits().filter { it.date.startsWith(m) && it.category in everyday }.sumOf { it.amount }
    }

    /** Safe to spend per remaining day this month, or null when no budget is set. */
    fun safeToSpend(today: LocalDate): Double? {
        val budget = Fmt.num(s.settings["everyday_budget_inr"])?.takeIf { it > 0 } ?: return null
        val daysLeft = today.lengthOfMonth() - today.dayOfMonth
        return maxOf(0.0, (budget - everydayMonth(today)) / maxOf(1, daysLeft))
    }
}
