package com.saketh.liftfuel.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Real-world shaped bank SMS (Indian banks and card issuers). Each case pins amount, direction, payee,
 * account label and reference so a regex change that breaks one format shows up here.
 */
class BankSmsParserTest {

    private fun txn(sender: String, body: String): ParsedTxn = when (val r = BankSmsParser.parse(sender, body)) {
        is ParseResult.Txn -> r.txn
        is ParseResult.Ignored -> {
            fail("Expected a transaction but was ignored (${r.reason}): $body")
            throw AssertionError()
        }
    }

    private fun check(
        sender: String,
        body: String,
        amount: Double,
        direction: Direction,
        payee: String,
        account: String,
        ref: String = "",
    ) {
        val t = txn(sender, body)
        assertEquals("amount: $body", amount, t.amount, 0.001)
        assertEquals("direction: $body", direction, t.direction)
        assertEquals("payee: $body", payee, t.payee)
        assertEquals("account: $body", account, t.account)
        assertEquals("ref: $body", ref, t.ref)
    }

    private fun ignored(sender: String, body: String, reason: String? = null) {
        when (val r = BankSmsParser.parse(sender, body)) {
            is ParseResult.Txn -> fail("Expected ignore but parsed ${r.txn}: $body")
            is ParseResult.Ignored -> if (reason != null) assertEquals("reason: $body", reason, r.reason)
        }
    }

    // ---- HDFC ----

    @Test fun hdfcUpiSentMultiline() = check(
        "VM-HDFCBK-S",
        "Sent Rs.250.00\nFrom HDFC Bank A/C *1234\nTo SWIGGY\nOn 08/10/26\nRef 627812345678\nNot You?\nCall 18002586161/SMS BLOCK UPI to 7308080808",
        250.0, Direction.DEBIT, "SWIGGY", "HDFC ••1234", "627812345678",
    )

    @Test fun hdfcUpiSentToVpa() = check(
        "VM-HDFCBK-S",
        "Sent Rs.120.00\nFrom HDFC Bank A/C *1234\nTo paytmqr281005050101abc@paytm\nOn 08/10/26\nRef 627812345699\nNot You?\nCall 18002586161/SMS BLOCK UPI to 7308080808",
        120.0, Direction.DEBIT, "paytmqr281005050101abc@paytm", "HDFC ••1234", "627812345699",
    )

    @Test fun hdfcAmtSentVariant() = check(
        "AD-HDFCBK",
        "Amt Sent Rs.250.00\nFrom HDFC Bank A/C *1234\nTo SWIGGY\nOn 08-10\nRef 627812345702\nNot You?\nCall 18002586161/SMS BLOCK UPI to 7308080808",
        250.0, Direction.DEBIT, "SWIGGY", "HDFC ••1234", "627812345702",
    )

    @Test fun hdfcCardSpendOldFormat() = check(
        "VM-HDFCBK",
        "Spent Rs.1,234.00 On HDFC Bank Card 5678 At AMAZON PAY INDIA On 2026-10-08:13:45:10.Not You? To Block+Reissue Call 18002323232/SMS BLOCK CC 5678 to 7308080808",
        1234.0, Direction.DEBIT, "AMAZON PAY INDIA", "HDFC Card ••5678",
    )

    @Test fun hdfcCardSpendNewFormat() = check(
        "JD-HDFCBK-S",
        "Rs.1234.00 spent on HDFC Bank Card x5678 at AMAZON on 2026-10-08 13:45:10. Avl Lmt: Rs.1,23,456.78. Not you? Call 18002586161",
        1234.0, Direction.DEBIT, "AMAZON", "HDFC Card ••5678",
    )

    @Test fun hdfcRupeeSymbolDecimal() = check(
        "VM-HDFCBK",
        "₹1,250.50 spent on HDFC Bank Card x5678 at ZOMATO on 2026-10-08 20:15:00. Avl Lmt: ₹1,22,206.28",
        1250.5, Direction.DEBIT, "ZOMATO", "HDFC Card ••5678",
    )

    @Test fun hdfcImpsDebitInfoLine() = check(
        "VM-HDFCBK",
        "Update! INR 15,000.00 debited from HDFC Bank XX1234 on 08-OCT-26. Info: IMPS-627812345680-RAHUL KUMAR-HDFC-xxxxxxx1234-RENT. Avl bal:INR 45,678.90",
        15000.0, Direction.DEBIT, "RAHUL KUMAR", "HDFC ••1234", "627812345680",
    )

    @Test fun hdfcMoneyTransferred() = check(
        "VM-HDFCBK",
        "Money Transferred - INR 2,000.00 from HDFC Bank A/c **1234 on 08-10-26 to RAHUL KUMAR (IMPS Ref No. 627812345701). Avl bal: INR 12,345.00",
        2000.0, Direction.DEBIT, "RAHUL KUMAR", "HDFC ••1234", "627812345701",
    )

    @Test fun hdfcSalaryNeftCredit() = check(
        "VM-HDFCBK",
        "Update! INR 85,000.00 deposited in HDFC Bank A/c XX1234 on 01-OCT-26 for NEFT Cr-CITI0000001-ORIGIN TECH PVT LTD-SAKETH-CITIN26123456789. Avl bal INR 1,30,678.90. Cheque deposits in A/C are subject to clearing",
        85000.0, Direction.CREDIT, "ORIGIN TECH PVT LTD", "HDFC ••1234",
    )

    @Test fun hdfcUpiCreditAlert() = check(
        "VM-HDFCBK",
        "Credit Alert!\nRs.500.00 credited to HDFC Bank A/c XX1234 on 08-10-26 from VPA rahul@oksbi (UPI 627812345679)",
        500.0, Direction.CREDIT, "rahul@oksbi", "HDFC ••1234", "627812345679",
    )

    @Test fun hdfcAtmWithdrawal() = check(
        "VM-HDFCBK",
        "Rs.2000 withdrawn from HDFC Bank Card x5678 at ATM BLR MG ROAD on 2026-10-08:18:30:00. Avl bal: Rs.43,678.90",
        2000.0, Direction.DEBIT, "ATM BLR MG ROAD", "HDFC Card ••5678",
    )

    @Test fun hdfcCardBillPaymentIsCredit() = check(
        "VM-HDFCBK",
        "Payment of Rs.12,345.00 has been credited to your HDFC Bank Credit Card XX5678 on 05-10-26. Thank you.",
        12345.0, Direction.CREDIT, "", "HDFC Card ••5678",
    )

    @Test fun debitWithFootnoteAboutNextEmiStillCounts() = check(
        "VM-HDFCBK",
        "Rs.5,000.00 debited from HDFC Bank A/c XX1234 on 05-10-26 towards EMI for Loan XX9876. Next EMI will be debited on 05-11-26.",
        5000.0, Direction.DEBIT, "EMI for Loan", "HDFC ••1234",
    )

    @Test fun reversalAfterFailureIsCredit() = check(
        "VM-HDFCBK",
        "Your UPI txn of Rs.250.00 to SWIGGY failed. Amount has been reversed to your HDFC Bank A/c XX1234. Ref 627812345700",
        250.0, Direction.CREDIT, "SWIGGY", "HDFC ••1234", "627812345700",
    )

    @Test fun lowercaseEverything() = check(
        "VM-HDFCBK",
        "rs 99 debited from a/c xx1234 to vpa jio@paytm ref 123456789012",
        99.0, Direction.DEBIT, "jio@paytm", "HDFC ••1234", "123456789012",
    )

    // ---- ICICI ----

    @Test fun iciciUpiDebit() = check(
        "VM-ICICIT",
        "ICICI Bank Acct XX123 debited for Rs 250.00 on 08-Oct-26; SWIGGY credited. UPI:627812345681. Call 18002662 for dispute. SMS BLOCK 123 to 9215676766.",
        250.0, Direction.DEBIT, "SWIGGY", "ICICI ••123", "627812345681",
    )

    @Test fun iciciNachDebit() = check(
        "VM-ICICIT",
        "ICICI Bank Acct XX123 debited for Rs 5,000.00 on 05-Oct-26; NACH-ZERODHA credited. Avl Bal Rs 12,345.67",
        5000.0, Direction.DEBIT, "NACH-ZERODHA", "ICICI ••123",
    )

    @Test fun iciciUpiCredit() = check(
        "VM-ICICIT",
        "Dear Customer, Acct XX123 is credited with Rs 500.00 on 08-Oct-26 from RAHUL KUMAR. UPI:627812345682-ICICI Bank.",
        500.0, Direction.CREDIT, "RAHUL KUMAR", "ICICI ••123", "627812345682",
    )

    @Test fun iciciCreditCardSpend() = check(
        "AD-ICICIB",
        "INR 1,234.00 spent using ICICI Bank Card XX9012 on 08-Oct-26 on AMAZON. Avl Limit: INR 2,34,567.00. If not you, call 1800 2662/SMS BLOCK 9012 to 9215676766",
        1234.0, Direction.DEBIT, "AMAZON", "ICICI Card ••9012",
    )

    @Test fun iciciRefundToCard() = check(
        "VM-ICICIT",
        "Dear Customer, a refund of INR 499.00 has been credited to your ICICI Bank Credit Card XX9012 on 08-Oct-26 from MYNTRA.",
        499.0, Direction.CREDIT, "MYNTRA", "ICICI Card ••9012",
    )

    // ---- SBI ----

    @Test fun sbiUpiDebitWithoutCurrency() = check(
        "JM-SBIUPI-S",
        "Dear UPI user A/C X1234 debited by 250.0 on date 08Oct26 trf to SWIGGY Refno 627812345683. If not u? call 1800111109. -SBI",
        250.0, Direction.DEBIT, "SWIGGY", "SBI ••1234", "627812345683",
    )

    @Test fun sbiUpiCreditGluedMask() = check(
        "JM-SBIUPI-S",
        "Dear SBI UPI User, ur A/cX1234 credited by Rs500 on 08Oct26 by  (Ref no 627812345684)",
        500.0, Direction.CREDIT, "", "SBI ••1234", "627812345684",
    )

    @Test fun sbiInterestCredit() = check(
        "VM-SBIINB",
        "Dear Customer, interest of Rs 1,234.00 has been credited to your A/c XX1234 on 30-09-26.",
        1234.0, Direction.CREDIT, "", "SBI ••1234",
    )

    @Test fun sbiCardSpend() = check(
        "VM-SBICRD",
        "Rs.1,234.00 spent on your SBI Credit Card ending 4321 at AMAZON on 08/10/26. Trxn. not done by you? Report at https://sbicard.com/Dispute",
        1234.0, Direction.DEBIT, "AMAZON", "SBI Card ••4321",
    )

    // ---- Axis ----

    @Test fun axisUpiDebitMultiline() = check(
        "AX-AXISBK-S",
        "INR 250.00 debited\nA/c no. XX1234\n08-10-26, 13:45:10\nUPI/P2M/627812345686/SWIGGY\nNot you? SMS BLOCKUPI Cust ID to 919951860002\nAxis Bank",
        250.0, Direction.DEBIT, "SWIGGY", "Axis ••1234", "627812345686",
    )

    @Test fun axisUpiCreditMultiline() = check(
        "AX-AXISBK-S",
        "INR 500.00 credited\nA/c no. XX1234\n08-10-26, 13:45:10 IST\nUPI/P2A/627812345687/RAHUL KUMAR\nAxis Bank",
        500.0, Direction.CREDIT, "RAHUL KUMAR", "Axis ••1234", "627812345687",
    )

    @Test fun axisCardMerchantOnItsOwnLine() = check(
        "AX-AXISBK",
        "Spent INR 1,234.00\nAxis Bank Card no. XX5678\n08-10-26 13:45:10 IST\nAMAZON\nAvl Limit: INR 98,765.00\nNot you? SMS BLOCK 5678 to 919951860002",
        1234.0, Direction.DEBIT, "AMAZON", "Axis Card ••5678",
    )

    // ---- Kotak, IDFC, Yes, IndusInd, BoB, PNB, Canara, Federal, Union, AU ----

    @Test fun kotakUpiDebit() = check(
        "VK-KOTAKB-S",
        "Sent Rs.250.00 from Kotak Bank AC X1234 to swiggy@icici on 08-10-26.UPI Ref 627812345688. Not you, https://kotak.com/KBANKT/Fraud",
        250.0, Direction.DEBIT, "swiggy@icici", "Kotak ••1234", "627812345688",
    )

    @Test fun kotakUpiCredit() = check(
        "VK-KOTAKB-S",
        "Received Rs.500.00 in your Kotak Bank AC X1234 from rahul@oksbi on 08-10-26.UPI Ref:627812345689.",
        500.0, Direction.CREDIT, "rahul@oksbi", "Kotak ••1234", "627812345689",
    )

    @Test fun idfcDebitNoPayee() = check(
        "AD-IDFCFB-S",
        "Your A/C XXXXXXX1234 has been debited by INR 250.00 on 08/10/2026 12:34. UPI Ref No 627812345690. Avl Bal: INR 12,345.67. Not you? Call 1800 10 888 - IDFC FIRST Bank",
        250.0, Direction.DEBIT, "", "IDFC First ••1234", "627812345690",
    )

    @Test fun yesBankUpiTxnTo() = check(
        "VM-YESBNK",
        "INR 250.00 has been debited from your YES BANK A/c XXXX1234 on 08-10-2026 for UPI txn to SWIGGY. UPI Ref:627812345691. Avl Bal INR 1,234.00",
        250.0, Direction.DEBIT, "SWIGGY", "Yes Bank ••1234", "627812345691",
    )

    @Test fun indusIndTowardsUpiPath() = check(
        "BP-INDUSB",
        "Your IndusInd Bank A/C ***1234 is debited for INR 250.00 towards UPI/627812345692/SWIGGY. Avl Bal INR 1,234.00",
        250.0, Direction.DEBIT, "SWIGGY", "IndusInd ••1234", "627812345692",
    )

    @Test fun bobDrCrAbbreviations() = check(
        "VM-BOBTXN",
        "Rs.250.00 Dr. from A/C XXXXXX1234 and Cr. to swiggy@icici. Ref:627812345693. AvlBal:Rs1234.00(2026:10:08 13:45:10). Not you? Call 18005700-BOB",
        250.0, Direction.DEBIT, "swiggy@icici", "BoB ••1234", "627812345693",
    )

    @Test fun pnbThruUpi() = check(
        "AD-PNBSMS",
        "Your A/c XX1234 debited INR 250.00 on 08-10-26 thru UPI:627812345694. Avl Bal INR 1234.00 -PNB",
        250.0, Direction.DEBIT, "", "PNB ••1234", "627812345694",
    )

    @Test fun canaraUppercaseDebited() = check(
        "AD-CANBNK",
        "An amount of INR 250.00 has been DEBITED to your account XXX1234 on 08/10/2026 towards UPI/627812345695/SWIGGY. Total Avail.bal INR 1,234.00 - Canara Bank",
        250.0, Direction.DEBIT, "SWIGGY", "Canara ••1234", "627812345695",
    )

    @Test fun federalToVpa() = check(
        "VM-FEDBNK",
        "Rs 250.00 debited from your A/c XX1234 using UPI on 08-10-2026 13:45:10 to VPA swiggy@icici - (UPI Ref No 627812345696)-Federal Bank",
        250.0, Direction.DEBIT, "swiggy@icici", "Federal ••1234", "627812345696",
    )

    @Test fun unionBankColonAmount() = check(
        "VM-UNIONB",
        "A/c *1234 Debited for Rs:250.00 on 08-10-2026 13:45:10 by Mob Bk ref no 627812345697 Avl Bal Rs:1234.00",
        250.0, Direction.DEBIT, "", "Union Bank ••1234", "627812345697",
    )

    @Test fun auBankUpiPath() = check(
        "AX-AUBANK",
        "Debited INR 250.00 from A/c XX1234 on 08-10-26 UPI/627812345698/SWIGGY. Bal INR 1,234.00",
        250.0, Direction.DEBIT, "SWIGGY", "AU ••1234", "627812345698",
    )

    // ---- Card issuers ----

    @Test fun amexFiveDigitMask() = check(
        "AD-AMEXIN",
        "Alert: You've spent INR 1,234.00 on your AMEX card ** 12345 at AMAZON on 08 October 2026 at 01:45 PM IST.",
        1234.0, Direction.DEBIT, "AMAZON", "Amex Card ••2345",
    )

    @Test fun oneCardGluedWord() = check(
        "VM-ONECRD",
        "Rs. 1,234 spent at AMAZON on OneCard ending 1234. Available limit Rs. 50,000",
        1234.0, Direction.DEBIT, "AMAZON", "OneCard ••1234",
    )

    @Test fun unknownBankWithMaskUsesBodyName() = check(
        "VM-XYZFIN",
        "Rs.300.00 debited from your Karur Vysya Bank A/c XX4321 on 08-10-26 to VPA shop@ybl",
        300.0, Direction.DEBIT, "shop@ybl", "KVB ••4321",
    )

    // ---- Not transactions ----

    @Test fun otpWithAmountIsIgnored() = ignored(
        "VM-HDFCBK",
        "OTP is 123456 for txn of INR 1,234.00 at AMAZON on HDFC Bank card ending 5678. Valid till 13:50. Do not share OTP for security reasons",
        "otp",
    )

    @Test fun otpCodeFirstIsIgnored() = ignored(
        "VM-ICICIT",
        "482913 is your one time password for txn of Rs 2,500 at AMAZON on ICICI Bank Card XX9012. Never share it with anyone.",
        "otp",
    )

    @Test fun otpForTxnIsIgnored() = ignored(
        "VM-HDFCBK",
        "OTP for txn of Rs 2,500 at FLIPKART is 482913. Valid for 5 mins.",
        "otp",
    )

    @Test fun neverShareOtpFooterDoesNotBlockRealDebit() = check(
        "VM-HDFCBK",
        "Rs.99.00 debited from HDFC Bank A/c XX1234 to VPA jio@paytm. Never share your OTP with anyone.",
        99.0, Direction.DEBIT, "jio@paytm", "HDFC ••1234",
    )

    @Test fun collectRequestIsIgnored() = ignored(
        "VM-HDFCBK",
        "rahul@oksbi has requested money from you on Google Pay. On approving, Rs.500.00 will be debited from your A/c XX1234",
        "payment request",
    )

    @Test fun failedUpiIsIgnored() = ignored(
        "VM-SBIUPI",
        "Your UPI transaction of Rs.250.00 to SWIGGY has failed. Any amount debited will be refunded within 3 working days.",
        "failed",
    )

    @Test fun declinedCardIsIgnored() = ignored(
        "VM-ICICIT",
        "Txn of INR 1,234.00 on ICICI Bank Card XX9012 at AMAZON has been declined due to insufficient balance.",
        "failed",
    )

    @Test fun preDebitMandateNoticeIsIgnored() = ignored(
        "VM-HDFCBK",
        "Dear Customer, Rs.199.00 will be debited from your HDFC Bank Card XX5678 towards NETFLIX on 10-10-26 as per your e-mandate.",
        "future or reminder",
    )

    @Test fun statementIsIgnored() = ignored(
        "VM-HDFCBK",
        "Your HDFC Bank Credit Card XX5678 statement is generated. Total Amt Due: Rs.12,345.00, Min Amt Due: Rs.617.00. Due Date: 25-10-26.",
    )

    @Test fun billDueReminderIsIgnored() = ignored(
        "VM-ICICIT",
        "Reminder: Payment of Rs.12,345 on your ICICI Bank Credit Card XX9012 is due on 25-10-26. Pay now to avoid charges.",
        "future or reminder",
    )

    @Test fun loanPromoIsIgnored() = ignored(
        "VM-HDFCBK",
        "Dear Customer, you are pre-approved for a Personal Loan of Rs.5,00,000 credited instantly. Apply now: hdfc.bank/xyz",
        "promotion",
    )

    @Test fun balanceOnlyIsIgnored() = ignored(
        "VM-SBIINB",
        "Avl Bal in your A/c XX1234 is Rs.12,345.67 as on 08-10-26.",
        "no debit or credit",
    )

    @Test fun personalNumberIsIgnored() = ignored("+919876543210", "Sent Rs.500 to you, check A/c XX1234", "personal sender")

    @Test fun merchantConfirmationIsIgnored() = ignored(
        "VM-SWIGGY",
        "Your order is confirmed! Rs.250 paid via UPI. Track at swiggy.in",
        "not a bank message",
    )

    @Test fun chequeClearedWithoutVerbIsIgnored() = ignored(
        "VM-HDFCBK",
        "Dear Customer, your cheque no 123456 for Rs 5000 has been cleared",
    )

    // ---- ids and helpers ----

    @Test fun senderCoreStripsOperatorAndType() {
        assertEquals("HDFCBK", Senders.core("VM-HDFCBK-S"))
        assertEquals("ICICIT", Senders.core("ad-icicit"))
        assertEquals("HDFCBK", Senders.core("HDFCBK"))
        assertTrue(Senders.isBusiness("JD-AXISBK-S"))
        assertTrue(!Senders.isBusiness("+91 98765 43210"))
        assertTrue(!Senders.isBusiness("9876543210"))
    }

    @Test fun idIgnoresWhitespaceAndOperatorPrefix() {
        val a = BankSmsParser.idFor("VM-HDFCBK-S", "Sent Rs.250.00\nFrom HDFC Bank A/C *1234\nTo SWIGGY")
        val b = BankSmsParser.idFor("AD-HDFCBK", "Sent Rs.250.00  From HDFC Bank A/C *1234 To SWIGGY ")
        val c = BankSmsParser.idFor("VM-HDFCBK-S", "Sent Rs.251.00\nFrom HDFC Bank A/C *1234\nTo SWIGGY")
        assertEquals(a, b)
        assertNotEquals(a, c)
        assertTrue(a.matches(Regex("sms-[0-9a-f]{16}")))
    }

    @Test fun dedupeKeyNeedsARealReference() {
        val withRef = txn("VM-HDFCBK", "Sent Rs.250.00\nFrom HDFC Bank A/C *1234\nTo SWIGGY\nRef 627812345678")
        assertEquals("debit|25000|627812345678", BankSmsParser.dedupeKey(withRef))
        val noRef = txn("VM-HDFCBK", "Rs.1234.00 spent on HDFC Bank Card x5678 at AMAZON on 2026-10-08 13:45:10.")
        assertNull(BankSmsParser.dedupeKey(noRef))
    }

    @Test fun cleanPayeeRejectsNoise() {
        assertNull(BankSmsParser.cleanPayee("your A/c XX1234"))
        assertNull(BankSmsParser.cleanPayee("Rs500"))
        assertNull(BankSmsParser.cleanPayee("NEFT"))
        assertNull(BankSmsParser.cleanPayee("7308080808"))
        assertEquals("swiggy@icici", BankSmsParser.cleanPayee("SWIGGY@ICICI."))
        assertEquals("AMAZON PAY INDIA", BankSmsParser.cleanPayee("  AMAZON   PAY INDIA on"))
    }
}
