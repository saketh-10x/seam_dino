package com.saketh.liftfuel.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** The three fixed reminders. [key] is the Settings key that holds the time. */
enum class Slot(val key: String, val label: String, val defaultTime: LocalTime) {
    MORNING("morning_reminder", "Morning", LocalTime.of(8, 30)),
    EVENING("evening_check", "Evening check", LocalTime.of(19, 30)),
    SUMMARY("daily_summary", "Daily summary", LocalTime.of(21, 0)),
}

data class Reminder(val slot: Slot, val title: String, val body: String)

/** Decides what each reminder says from the Sheet. Null means "nothing worth saying". */
object ReminderComposer {

    fun compose(slot: Slot, snap: SheetSnapshot, today: LocalDate): Reminder? = when (slot) {
        Slot.MORNING -> morning(snap, today)
        Slot.EVENING -> evening(snap, today)
        Slot.SUMMARY -> summary(snap, today)
    }

    private fun morning(snap: SheetSnapshot, today: LocalDate): Reminder? {
        val c = Coach(snap)
        if (c.doneOn(today)) return null
        val planned = c.plannedFor(today)
        val yesterday = today.minusDays(1)
        val missed = c.plannedFor(yesterday)?.takeIf { !c.doneOn(yesterday) }
        if (planned == null) {
            return if (missed != null) {
                Reminder(Slot.MORNING, "Rest day. Catch up on $missed?", "Missed it yesterday. Do it today and slide the week, or walk, stretch and eat ${c.proteinTarget} g protein.")
            } else {
                Reminder(Slot.MORNING, "Rest day", "Walk, stretch, eat your protein: ${c.proteinTarget} g today.")
            }
        }
        val exs = c.exercisesOf(planned)
        val first = exs.firstOrNull()
        val firstLine = if (first == null) "" else {
            val h = c.history(first.name, today)
            val goal = c.suggestion(first, h).goal
            val best = h.best
            if (best != null) "First up ${first.name}: beat ${Fmt.kg(best.kg!!)} × ${Fmt.reps(best.reps!!)} → $goal."
            else "First up ${first.name}: $goal."
        }
        val count = "${exs.size} exercise${if (exs.size == 1) "" else "s"}."
        val missedLine = if (missed != null) "Missed $missed yesterday. " else ""
        return Reminder(Slot.MORNING, "$planned today", "$missedLine$count $firstLine".trim())
    }

    private fun evening(snap: SheetSnapshot, today: LocalDate): Reminder? {
        val c = Coach(snap)
        val items = ArrayList<String>()
        val planned = c.plannedFor(today)
        if (planned != null && !c.doneOn(today)) items += "$planned not logged yet"
        val p = Math.round(c.proteinOn(today)).toInt()
        val target = c.proteinTarget
        if (p < target - 5) items += "Protein $p / $target g, ${target - p} g to go"
        if (items.isEmpty()) return null
        val body = if (items.size > 1) items.drop(1).joinToString(" · ") else "Tap to log it in Lift & Fuel."
        return Reminder(Slot.EVENING, items[0], body)
    }

    private fun summary(snap: SheetSnapshot, today: LocalDate): Reminder {
        val c = Coach(snap)
        val pays = c.paymentsOn(today)
        val spent = pays.sumOf { it.amount }
        val parts = ArrayList<String>()
        parts += "${pays.size} payment${if (pays.size == 1) "" else "s"}"
        val toTag = c.untagged(today).size
        if (toTag > 0) parts += "$toTag to tag"
        val planned = c.plannedFor(today)
        parts += when {
            planned != null && c.doneOn(today) -> "$planned done"
            planned != null -> "$planned missed"
            c.doneOn(today) -> "trained"
            else -> "rest day"
        }
        parts += "protein ${Math.round(c.proteinOn(today))} / ${c.proteinTarget} g"
        c.safeToSpend(today)?.let { parts += "safe to spend tomorrow ${Fmt.inr(it)}" }
        return Reminder(Slot.SUMMARY, "${Fmt.inr(spent)} spent today", parts.joinToString(" · "))
    }

    /** Shown when the Sheet can't be reached: still useful, never wrong. */
    fun offline(slot: Slot): Reminder = when (slot) {
        Slot.MORNING -> Reminder(slot, "Lift & Fuel", "Morning check-in. Tap to see today's plan.")
        Slot.EVENING -> Reminder(slot, "Lift & Fuel", "Evening check. Tap to log training and food.")
        Slot.SUMMARY -> Reminder(slot, "Lift & Fuel", "Daily summary. Tap to review today's money and food.")
    }
}

object Schedule {
    private val DISABLED = setOf("off", "none", "disabled", "no", "-")

    /** Accepts "8:32", "08:32", "19:30", "8:32:00", "8:32 PM", "12:05 am" and day fractions like "0.3555". */
    fun parseTime(raw: String?): LocalTime? {
        val s = raw?.trim()?.lowercase() ?: return null
        if (s.isEmpty()) return null
        Regex("^(\\d{1,2})[:.](\\d{2})(?::(\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)?$").find(s)?.let { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            val ampm = m.groupValues[4]
            if (ampm.isNotEmpty()) {
                if (h !in 1..12) return null
                if (ampm.startsWith("a") && h == 12) h = 0
                if (ampm.startsWith("p") && h != 12) h += 12
            }
            if (h !in 0..23 || min !in 0..59) return null
            return LocalTime.of(h, min)
        }
        val frac = s.toDoubleOrNull() ?: return null
        if (frac < 0 || frac >= 1) return null
        val minutes = Math.round(frac * 24 * 60).toInt().coerceAtMost(24 * 60 - 1)
        return LocalTime.of(minutes / 60, minutes % 60)
    }

    /** Time for a slot from Settings: missing or unreadable uses the default, "off" disables it. */
    fun timeFor(slot: Slot, settings: Map<String, String>): LocalTime? {
        val raw = settings[slot.key]?.trim() ?: return slot.defaultTime
        if (raw.lowercase() in DISABLED) return null
        return parseTime(raw) ?: slot.defaultTime
    }

    fun zone(settings: Map<String, String>): ZoneId =
        settings["timezone"]?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { ZoneId.of(it) }.getOrNull() }
            ?: ZoneId.of("Asia/Kolkata")

    /** Next moment strictly after [now] when the wall clock in [zone] reads [time]. */
    fun next(now: Instant, time: LocalTime, zone: ZoneId): Instant {
        val local = now.atZone(zone)
        var candidate = ZonedDateTime.of(local.toLocalDate(), time, zone)
        if (!candidate.toInstant().isAfter(now)) candidate = ZonedDateTime.of(local.toLocalDate().plusDays(1), time, zone)
        return candidate.toInstant()
    }
}
