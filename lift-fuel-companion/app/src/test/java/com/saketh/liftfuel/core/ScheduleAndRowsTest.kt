package com.saketh.liftfuel.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

class ScheduleAndRowsTest {
    private val ist = ZoneId.of("Asia/Kolkata")

    @Test fun parsesTheWaysTimesShowUpInSettings() {
        assertEquals(LocalTime.of(8, 32), Schedule.parseTime("8:32"))
        assertEquals(LocalTime.of(8, 32), Schedule.parseTime("08:32"))
        assertEquals(LocalTime.of(19, 30), Schedule.parseTime("19:30"))
        assertEquals(LocalTime.of(8, 32), Schedule.parseTime("8:32:00"))
        assertEquals(LocalTime.of(20, 32), Schedule.parseTime("8:32 PM"))
        assertEquals(LocalTime.of(0, 5), Schedule.parseTime("12:05 am"))
        assertEquals(LocalTime.of(12, 30), Schedule.parseTime("12:30 pm"))
        assertEquals(LocalTime.of(8, 32), Schedule.parseTime("0.35555555555555557"))
        assertNull(Schedule.parseTime("25:00"))
        assertNull(Schedule.parseTime("13:00 pm"))
        assertNull(Schedule.parseTime("soon"))
    }

    @Test fun slotTimesComeFromSettingsWithDefaultsAndOff() {
        val s = mapOf("morning_reminder" to "8:32", "evening_check" to "off", "daily_summary" to "whenever")
        assertEquals(LocalTime.of(8, 32), Schedule.timeFor(Slot.MORNING, s))
        assertNull(Schedule.timeFor(Slot.EVENING, s))
        assertEquals(LocalTime.of(21, 0), Schedule.timeFor(Slot.SUMMARY, s))
        assertEquals(LocalTime.of(8, 30), Schedule.timeFor(Slot.MORNING, emptyMap()))
    }

    @Test fun nextTriggerIsInTheSheetTimezone() {
        // 07:30 IST → 08:32 IST the same day.
        assertEquals(Instant.parse("2026-10-09T03:02:00Z"), Schedule.next(Instant.parse("2026-10-09T02:00:00Z"), LocalTime.of(8, 32), ist))
        // Exactly at the time → tomorrow, so an alarm that just fired never re-fires.
        assertEquals(Instant.parse("2026-10-10T03:02:00Z"), Schedule.next(Instant.parse("2026-10-09T03:02:00Z"), LocalTime.of(8, 32), ist))
        // 20:30 IST → 19:30 IST tomorrow.
        assertEquals(Instant.parse("2026-10-10T14:00:00Z"), Schedule.next(Instant.parse("2026-10-09T15:00:00Z"), LocalTime.of(19, 30), ist))
    }

    @Test fun zoneFallsBackToKolkata() {
        assertEquals(ist, Schedule.zone(mapOf("timezone" to "Asia/Kolkata")))
        assertEquals(ZoneId.of("Europe/London"), Schedule.zone(mapOf("timezone" to "Europe/London")))
        assertEquals(ist, Schedule.zone(mapOf("timezone" to "Mars/Base")))
        assertEquals(ist, Schedule.zone(emptyMap()))
    }

    private val parsed = ParsedTxn(250.0, Direction.DEBIT, "SWIGGY", "HDFC ••1234", "627812345678", "HDFC", "upi")
    private val pending = PendingTxn(
        id = "sms-0123456789abcdef",
        txn = parsed,
        smsTimeMillis = Instant.parse("2026-10-08T18:40:00Z").toEpochMilli(), // 00:10 IST on the 9th
        loggedAtMillis = Instant.parse("2026-10-08T18:40:05Z").toEpochMilli(),
        smsText = "Sent Rs.250.00\nFrom HDFC Bank A/C *1234\nTo SWIGGY",
    )

    @Test fun rowMatchesTheWebAppColumns() {
        val row = TxnRows.row(Fixtures.TX_HEADER, pending, mapOf("rule:SWIGGY" to "Food"), ist)
        assertEquals(
            listOf<Any?>(
                "sms-0123456789abcdef", "2026-10-09", "00:10", "SWIGGY", 250.0, "debit", "HDFC ••1234", "Food",
                "627812345678", "sms", "Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY", "2026-10-09T00:10:05+05:30",
            ),
            row,
        )
    }

    @Test fun rowFollowsReorderedAndExtraColumns() {
        val header = listOf("date", "Amount", "id", "my notes", "payee")
        val row = TxnRows.row(header, pending, emptyMap(), ist)
        assertEquals(listOf<Any?>("2026-10-09", 250.0, "sms-0123456789abcdef", "", "SWIGGY"), row)
    }

    @Test fun rowWithoutRuleLeavesCategoryBlankForTagging() {
        val row = TxnRows.row(Fixtures.TX_HEADER, pending, mapOf("rule:ZOMATO" to "Food"), ist)
        assertEquals("", row[7])
    }

    @Test fun headerProblems() {
        assertNull(TxnRows.headerProblem(Fixtures.TX_HEADER))
        assertNotNull(TxnRows.headerProblem(listOf("id", "date", "payee")))
        assertNotNull(TxnRows.headerProblem(emptyList()))
    }

    @Test fun columnLetters() {
        assertEquals("A", TxnRows.columnLetter(0))
        assertEquals("L", TxnRows.columnLetter(11))
        assertEquals("Z", TxnRows.columnLetter(25))
        assertEquals("AA", TxnRows.columnLetter(26))
        assertEquals("AB", TxnRows.columnLetter(27))
    }

    @Test fun jsonRoundTrip() {
        val text = """{"a":[1,2.5,"x\"y",true,null],"b":{"c":"₹ ₹\n"},"n":-3e2}"""
        val m = Json.obj(text)
        assertEquals(listOf(1L, 2.5, "x\"y", true, null), m["a"])
        assertEquals("₹ ₹\n", m.objOf("b")!!.str("c"))
        assertEquals(-300.0, m.num("n")!!, 0.0)
        assertEquals("""{"v":[250,1234.5,"a\"b\\c\n"]}""", Json.stringify(mapOf("v" to listOf(250.0, 1234.5, "a\"b\\c\n"))))
        // Integral doubles are written without ".0" (so 250.0 lands in the Sheet as 250); text round-trips exactly.
        assertEquals(Json.stringify(m), Json.stringify(Json.obj(Json.stringify(m))))
    }
}
