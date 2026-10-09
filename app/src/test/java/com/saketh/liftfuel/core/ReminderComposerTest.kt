package com.saketh.liftfuel.core

import com.saketh.liftfuel.core.Fixtures.food
import com.saketh.liftfuel.core.Fixtures.snapshot
import com.saketh.liftfuel.core.Fixtures.tx
import com.saketh.liftfuel.core.Fixtures.workout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class ReminderComposerTest {
    // 2026-10-12 is a Monday (Upper A), 10-13 Tuesday (Lower A), 10-14 Wednesday (rest).
    private val mon = LocalDate.of(2026, 10, 12)
    private val tue = LocalDate.of(2026, 10, 13)
    private val wed = LocalDate.of(2026, 10, 14)

    private val lastMondayBench = listOf(
        workout("2026-10-05", "Bench / Smith press", 1, 60.0, 8),
        workout("2026-10-05", "Bench / Smith press", 2, 60.0, 8),
        workout("2026-10-05", "Bench / Smith press", 3, 60.0, 7),
    )

    @Test fun morningTrainingDayBeatsLastTime() {
        val r = ReminderComposer.compose(Slot.MORNING, snapshot(workouts = lastMondayBench), mon)!!
        assertEquals("Upper A today", r.title)
        assertEquals("8 exercises. First up Bench / Smith press: beat 60 × 8 → 60 × 9.", r.body)
    }

    @Test fun morningGoesUpAWeightWhenEverySetHitTheTop() {
        val topped = (1..3).map { workout("2026-10-05", "Bench / Smith press", it, 60.0, 10) }
        val r = ReminderComposer.compose(Slot.MORNING, snapshot(workouts = topped), mon)!!
        assertEquals("8 exercises. First up Bench / Smith press: beat 60 × 10 → 62.5 × 6+.", r.body)
    }

    @Test fun morningMentionsYesterdaysMissAndNewLift() {
        val r = ReminderComposer.compose(Slot.MORNING, snapshot(), tue)!!
        assertEquals("Lower A today", r.title)
        assertEquals("Missed Upper A yesterday. 6 exercises. First up Hack squat: find a weight for 6–10.", r.body)
    }

    @Test fun morningRestDay() {
        val doneTuesday = listOf(workout("2026-10-13", "Hack squat", 1, 80.0, 8, session = "Lower A"))
        val r = ReminderComposer.compose(Slot.MORNING, snapshot(workouts = doneTuesday), wed)!!
        assertEquals("Rest day", r.title)
        assertEquals("Walk, stretch, eat your protein: 130 g today.", r.body)
    }

    @Test fun morningRestDayAfterMissOffersCatchUp() {
        val r = ReminderComposer.compose(Slot.MORNING, snapshot(), wed)!!
        assertEquals("Rest day. Catch up on Lower A?", r.title)
    }

    @Test fun morningSilentWhenAlreadyTrained() {
        val trained = listOf(workout("2026-10-12", "Bench / Smith press", 1, 60.0, 9))
        assertNull(ReminderComposer.compose(Slot.MORNING, snapshot(workouts = trained), mon))
    }

    @Test fun morningUsesProteinTargetFromSettings() {
        val settings = Fixtures.SETTINGS.map { if (it[0] == "protein_target_g") listOf("protein_target_g", "150") else it }
        val r = ReminderComposer.compose(Slot.MORNING, snapshot(settings = settings, workouts = listOf(workout("2026-10-13", "Hack squat", 1, 80.0, 8))), wed)!!
        assertEquals("Walk, stretch, eat your protein: 150 g today.", r.body)
    }

    @Test fun eveningListsWhatIsStillOpen() {
        val r = ReminderComposer.compose(Slot.EVENING, snapshot(food = listOf(food("2026-10-12", "Lunch", 1, 42), food("2026-10-12", "Egg", 3, 6), food("2026-10-11", "Lunch", 1, 42))), mon)!!
        assertEquals("Upper A not logged yet", r.title)
        assertEquals("Protein 60 / 130 g, 70 g to go", r.body)
    }

    @Test fun eveningOnlyProteinLeft() {
        val trained = listOf(workout("2026-10-12", "Bench / Smith press", 1, 60.0, 9))
        val r = ReminderComposer.compose(Slot.EVENING, snapshot(workouts = trained, food = listOf(food("2026-10-12", "Lunch", 2, 50))), mon)!!
        assertEquals("Protein 100 / 130 g, 30 g to go", r.title)
        assertEquals("Tap to log it in Lift & Fuel.", r.body)
    }

    @Test fun eveningSilentWhenEverythingIsDone() {
        assertNull(ReminderComposer.compose(Slot.EVENING, snapshot(food = listOf(food("2026-10-14", "Lunch", 1, 126))), wed))
    }

    @Test fun summaryCountsTodaysDebitsAndTags() {
        val txs = listOf(
            tx("a", "2026-10-12", "SWIGGY", 250.0, category = "Food"),
            tx("b", "2026-10-12", "ZEPTO", 120.0),
            tx("c", "2026-10-12", "RENT", 1000.0),
            tx("d", "2026-10-12", "SALARY", 50000.0, dir = "credit"),
            tx("e", "2026-10-01", "OLD UNTAGGED", 99.0),
            tx("f", "2026-07-01", "TOO OLD", 99.0),
        )
        val trained = listOf(workout("2026-10-12", "Bench / Smith press", 1, 60.0, 9))
        val r = ReminderComposer.compose(Slot.SUMMARY, snapshot(workouts = trained, tx = txs, food = listOf(food("2026-10-12", "Lunch", 1, 118))), mon)!!
        assertEquals("₹1,370 spent today", r.title)
        assertEquals("3 payments · 3 to tag · Upper A done · protein 118 / 130 g", r.body)
    }

    @Test fun summaryAddsSafeToSpendWhenBudgetIsSet() {
        val settings = Fixtures.SETTINGS.map { if (it[0] == "everyday_budget_inr") listOf("everyday_budget_inr", "20000") else it }
        // October has 31 days; on the 12th there are 19 days left. Everyday spend this month = 250 + 1,200.
        val txs = listOf(
            tx("a", "2026-10-12", "SWIGGY", 250.0, category = "Food"),
            tx("b", "2026-10-03", "AMAZON", 1200.0, category = "Shopping"),
            tx("c", "2026-10-05", "LANDLORD", 15000.0, category = "Rent & bills"),
        )
        val r = ReminderComposer.compose(Slot.SUMMARY, snapshot(settings = settings, tx = txs), mon)!!
        assertEquals("1 payment · Upper A missed · protein 0 / 130 g · safe to spend tomorrow ₹976", r.body)
    }

    @Test fun summaryOnRestDayWithNothing() {
        val r = ReminderComposer.compose(Slot.SUMMARY, snapshot(), wed)!!
        assertEquals("₹0 spent today", r.title)
        assertEquals("0 payments · rest day · protein 0 / 130 g", r.body)
    }

    @Test fun inrUsesIndianGrouping() {
        assertEquals("₹0", Fmt.inr(0.0))
        assertEquals("₹999", Fmt.inr(999.0))
        assertEquals("₹1,000", Fmt.inr(1000.0))
        assertEquals("₹1,23,457", Fmt.inr(123456.7))
        assertEquals("₹1,00,00,000", Fmt.inr(10_000_000.0))
    }

    @Test fun webAppHelpers() {
        assertEquals("2026-10-08", Fmt.normDate("2026-10-08"))
        assertEquals("2026-10-08", Fmt.normDate("8/10/2026"))
        assertEquals(1234.5, Fmt.num("1,234.5")!!, 0.0)
        assertEquals(12.0, Fmt.num("12 g")!!, 0.0)
        assertNull(Fmt.num("abc"))
        assertEquals("62.5", Fmt.kg(62.5))
        assertEquals("60", Fmt.kg(60.0))
    }
}
