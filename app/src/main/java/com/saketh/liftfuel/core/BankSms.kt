package com.saketh.liftfuel.core

import java.security.MessageDigest

enum class Direction(val sheetValue: String) { DEBIT("debit"), CREDIT("credit") }

/** One incoming SMS, already reassembled if it arrived in several parts. */
data class Sms(val sender: String, val body: String, val timestampMillis: Long)

data class ParsedTxn(
    val amount: Double,
    val direction: Direction,
    val payee: String,
    /** Display label such as "HDFC ••1234" or "HDFC Card ••5678"; just the bank when no mask is present. */
    val account: String,
    val ref: String,
    val bank: String,
    /** upi, card, atm, neft, imps, rtgs, autopay or blank. Only used to pick a fallback payee. */
    val mode: String,
)

sealed class ParseResult {
    data class Txn(val txn: ParsedTxn) : ParseResult()
    data class Ignored(val reason: String) : ParseResult()
}

/** DLT sender ids look like "VM-HDFCBK-S": operator prefix, 6-char header, optional type suffix. */
object Senders {
    private val PHONE = Regex("^\\+?[0-9][0-9 \\-]{4,}$")

    fun isBusiness(sender: String): Boolean {
        val s = sender.trim()
        return s.isNotEmpty() && !PHONE.matches(s) && s.any { it.isLetter() }
    }

    fun core(sender: String): String {
        var parts = sender.trim().uppercase().split('-').filter { it.isNotBlank() }
        if (parts.size >= 2 && parts[0].length == 2) parts = parts.drop(1)
        if (parts.size >= 2 && parts.last().length == 1) parts = parts.dropLast(1)
        return parts.joinToString("-")
    }
}

object Banks {
    // Ordered: more specific keys first. Keys of 3 characters or fewer must prefix the header.
    private val BY_HEADER = listOf(
        "SBICRD" to "SBI Card", "SBICARD" to "SBI Card", "SBIPSG" to "SBI Card",
        "HDFC" to "HDFC", "ICICI" to "ICICI", "AXIS" to "Axis", "KOTAK" to "Kotak", "KMBL" to "Kotak",
        "IDFC" to "IDFC First", "YESB" to "Yes Bank", "INDUS" to "IndusInd",
        "BOBTXN" to "BoB", "BOBSMS" to "BoB", "BOBCRD" to "BoB", "BARODA" to "BoB",
        "PNB" to "PNB", "CANBNK" to "Canara", "CANARA" to "Canara", "UNIONB" to "Union Bank", "UBOI" to "Union Bank",
        "FEDBNK" to "Federal", "FEDFIB" to "Federal", "AUBANK" to "AU", "AUSFB" to "AU", "RBL" to "RBL",
        "SCBANK" to "StanChart", "STANC" to "StanChart", "HSBC" to "HSBC", "CITI" to "Citi", "AMEX" to "Amex",
        "ONECRD" to "OneCard", "ONECARD" to "OneCard", "DBS" to "DBS", "IDBI" to "IDBI", "UCO" to "UCO",
        "CENTBK" to "Central Bank", "IOB" to "IOB", "INDBNK" to "Indian Bank", "BOIIND" to "BOI", "KVB" to "KVB",
        "SIB" to "South Indian", "CSBBNK" to "CSB", "DCBBNK" to "DCB", "BANDHN" to "Bandhan", "EQUITAS" to "Equitas",
        "UJJIVN" to "Ujjivan", "AIRBNK" to "Airtel Bank", "PAYTMB" to "Paytm Bank", "JUPITR" to "Jupiter",
        "FIMONY" to "Fi", "SLICE" to "Slice", "NIYO" to "Niyo",
        "SBI" to "SBI", "ATMSBI" to "SBI", "CBSSBI" to "SBI",
    )

    private val BY_BODY = listOf(
        "SBI CARD" to "SBI Card", "SBI CREDIT CARD" to "SBI Card", "HDFC" to "HDFC", "ICICI" to "ICICI",
        "AXIS BANK" to "Axis", "KOTAK" to "Kotak", "IDFC FIRST" to "IDFC First", "YES BANK" to "Yes Bank",
        "INDUSIND" to "IndusInd", "BANK OF BARODA" to "BoB", "-BOB" to "BoB", "PUNJAB NATIONAL" to "PNB",
        "CANARA" to "Canara", "UNION BANK" to "Union Bank", "FEDERAL BANK" to "Federal", "AU SMALL FINANCE" to "AU",
        "AU BANK" to "AU", "RBL BANK" to "RBL", "STANDARD CHARTERED" to "StanChart", "HSBC" to "HSBC",
        "CITIBANK" to "Citi", "AMEX" to "Amex", "AMERICAN EXPRESS" to "Amex", "ONECARD" to "OneCard",
        "IDBI" to "IDBI", "UCO BANK" to "UCO", "CENTRAL BANK" to "Central Bank", "INDIAN OVERSEAS" to "IOB",
        "INDIAN BANK" to "Indian Bank", "BANK OF INDIA" to "BOI", "KARUR VYSYA" to "KVB", "SOUTH INDIAN BANK" to "South Indian",
        "CSB BANK" to "CSB", "DCB BANK" to "DCB", "BANDHAN" to "Bandhan", "EQUITAS" to "Equitas", "UJJIVAN" to "Ujjivan",
        "AIRTEL PAYMENTS" to "Airtel Bank", "JUPITER" to "Jupiter", "SBI" to "SBI",
    )

    /** Bank recognised from the sender header alone (this is what lets a message without a mask through). */
    fun fromHeader(core: String): String? = BY_HEADER.firstOrNull { (k, _) ->
        if (k.length <= 3) core.startsWith(k) else core.contains(k)
    }?.second

    fun fromBody(body: String): String? {
        val up = body.uppercase()
        return BY_BODY.firstOrNull { (k, _) -> Regex("(?<![A-Z])" + Regex.escape(k) + "(?![A-Z])").containsMatchIn(up) }?.second
    }
}

object BankSmsParser {
    private val I = RegexOption.IGNORE_CASE
    private const val VPA = "[A-Za-z0-9._\\-]{2,}@[A-Za-z][A-Za-z0-9.\\-]{1,}"

    private val OTP_WORD = Regex("\\b(?:otp|one[ -]?time[ -]?pass(?:word|code)|verification code|security code)\\b", I)
    private val OTP_WARNING = Regex("\\b(?:share|sharing|never|not|don'?t|disclose|anyone|ask|asks|asking|beware|fraud)\\b", I)
    private val REQUEST = Regex(
        "\\bhas requested\\b|\\brequested (?:money|rs|inr|₹|payment|a payment)\\b|\\bcollect request\\b|\\bpayment request\\b|\\bon approv(?:al|ing)\\b|\\bapprove (?:the|this) (?:request|payment)\\b",
        I,
    )
    private val FAILED = Regex(
        "\\bfail(?:ed|ure)\\b|\\bdeclined\\b|\\bunsuccessful\\b|\\bcould not be (?:processed|completed)\\b|\\bnot (?:been )?(?:processed|completed|successful)\\b|\\brejected\\b|\\binsufficient (?:funds|balance)\\b",
        I,
    )
    private val PAST_REVERSAL = Regex("\\b(?:reversed|refunded|credited back)\\b", I)
    private val FUTURE = Regex(
        "\\bwill be (?:auto[- ]?)?(?:debited|charged|deducted|credited|processed|paid|refunded|reversed)\\b|\\bto be (?:debited|charged|deducted)\\b|\\bwould be (?:debited|charged|refunded|reversed)\\b" +
            "|\\bscheduled (?:for|on)\\b|\\bupcoming\\b|\\bpre[- ]?debit\\b|\\bdue for (?:debit|payment)\\b|\\breminder\\b|\\bis due\\b|\\bdue (?:date|on|by)\\b",
        I,
    )
    private val PROMO = Regex(
        "\\bpre[- ]?approved\\b|\\bapply now\\b|\\beligible (?:for|to)\\b|\\blimited[- ]period\\b|\\bexclusive offer\\b|\\bspecial offer\\b|\\bvoucher\\b|\\bcoupon\\b|\\bwin (?:a|up to)\\b",
        I,
    )

    private val STRONG_DEBIT = Regex(
        "\\b(?:debited|spent|sent|paid|withdrawn|deducted|charged|purchased)\\b|\\bdebit (?:of|for|by|with)\\b" +
            "|\\bmoney transferred\\b|\\btransferred from\\b|\\btransferred to (?!your\\b|ur\\b)",
        I,
    )
    private val STRONG_CREDIT = Regex(
        "\\b(?:credited|received|deposited|refunded|reversed)\\b|\\b(?:refund|reversal|credit) (?:of|for|by|with)\\b|\\btransferred to (?:your|ur)\\b",
        I,
    )
    private val WEAK_DEBIT = Regex("\\b(?:txn|transaction|purchase|withdrawal|transfer|payment) (?:of|for)\\b|\\bdr\\.?(?= (?:from|to)\\b)|\\bused (?:at|for)\\b", I)
    private val WEAK_CREDIT = Regex("\\bcr\\.?(?= (?:to|in|from)\\b)|\\badded to\\b", I)

    private val CURRENCY_AMT = Regex("(?:\\brs\\.?|\\binr|₹)\\s*:?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)", I)
    private val VERB_AMT = Regex("\\b(?:debited|credited)\\s+(?:by|for|with)\\s+(?:rs\\.?|inr|₹)?\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)", I)
    private val NOT_TXN_AMOUNT = Regex("(?:bal(?:ance)?|limit|lmt|avl|avail(?:able)?|due|outstanding|o/s)[^a-z0-9]{0,6}(?:is|of|:)?[^a-z0-9]{0,3}$", I)

    private val ACCT = Regex(
        "(?:\\ba/c|\\bacct\\b|\\bac\\b|\\baccount\\b)\\.?\\s*(?:no\\.?|number|num)?\\s*[:\\-]?\\s*(?:ending\\s*(?:with|in)?\\s*)?[xX*•.\\s]*?(\\d{3,6})(?!\\d)",
        I,
    )
    private val CARD = Regex(
        "card\\b\\s*(?:no\\.?|number|num|ending with|ending in|ending|xx|x|\\*+)?\\s*[:\\-]?\\s*[xX*•.\\s]*?(\\d{4,5})(?!\\d)",
        I,
    )
    private val BANK_MASK = Regex("\\bbank\\s+[xX*•]{2,}(\\d{3,6})(?!\\d)", I)

    private val DEBIT_PAYEE = listOf(
        Regex("\\bto\\s+vpa\\s+($VPA)", I),
        Regex("\\b(?:trf to|transfer(?:red)? to|sent to|paid to|payment to|cr\\.? to|to)\\s+($VPA)", I),
        Regex(";\\s*([^;\\n]{2,40}?)\\s+credited\\b", I),
        Regex("\\bupi/(?:p2[am]|[a-z]{2,6})/\\d{6,}/([^/\\n]{2,40})", I),
        Regex("\\bupi/\\d{6,}/([^/\\n.]{2,40})", I),
        Regex("\\b(?:imps|neft|rtgs)(?:\\s*(?:dr|cr))?\\s*[-/]\\s*[A-Za-z0-9]+\\s*[-/]\\s*([^-/\\n]{2,40})", I),
        Regex("(?m)^\\s*to\\s+(.{2,40}?)\\s*$", I),
        Regex("\\bat\\s+([A-Za-z].{1,39}?)(?=\\s+on\\b|\\s+for\\b|\\s+via\\b|\\.\\s|\\.$|\\s+avl\\b|\\s+ref\\b|[\\n;,(]|$)", I),
        Regex("\\bon\\s+\\d{1,2}[-/ ]?[A-Za-z0-9]{2,9}[-/ ]?\\d{2,4}\\s+on\\s+([^.\\n]{2,40})", I),
        Regex("\\btowards\\s+([A-Za-z].{1,39}?)(?=\\s+on\\b|\\s+via\\b|[.;,\\n]|$)", I),
        Regex(
            "\\b(?:trf to|transfer(?:red)? to|sent to|paid to|payment to|to)\\s+([A-Za-z][A-Za-z0-9 &.'\\-]{1,40}?)" +
                "(?=\\s+(?:on|ref|refno|upi|via|from|avl|for|using|not|is|has|was|failed|got)\\b|\\s*\\(|[.;,\\n]|$)",
            I,
        ),
    )

    private val CREDIT_PAYEE = listOf(
        Regex("\\bfrom\\s+vpa\\s+($VPA)", I),
        Regex("\\b(?:from|by)\\s+($VPA)", I),
        Regex("\\bupi/(?:p2[am]|[a-z]{2,6})/\\d{6,}/([^/\\n]{2,40})", I),
        Regex("\\bupi/\\d{6,}/([^/\\n.]{2,40})", I),
        Regex("\\b(?:imps|neft|rtgs)(?:\\s*(?:dr|cr))?\\s*[-/]\\s*[A-Za-z0-9]+\\s*[-/]\\s*([^-/\\n]{2,40})", I),
        Regex("(?m)^\\s*from\\s+(.{2,40}?)\\s*$", I),
        Regex("\\bfrom\\s+([A-Za-z][A-Za-z0-9 &.'\\-]{1,40}?)(?=\\s+(?:on|ref|upi|via|avl|for|into|in)\\b|\\s*\\(|[.;,\\n]|$)", I),
        Regex("\\bby\\s+([A-Za-z][A-Za-z0-9 &.'\\-]{1,40}?)(?=\\s+(?:on|ref|upi|via|avl|for)\\b|\\s*\\(|[.;,\\n]|$)", I),
    )

    private val REFS = listOf(
        Regex("\\b(?:upi\\s*ref(?:erence)?|ref(?:erence)?|rrn|utr|txn|transaction)\\s*(?:no\\.?|number|num|id|#)?\\s*[:.#\\-]?\\s*([A-Za-z0-9]*\\d[A-Za-z0-9]{5,})", I),
        Regex("\\bupi\\s*[:\\-]?\\s*(\\d{9,})", I),
        Regex("\\bupi/(?:p2[am]/)?(\\d{9,})/", I),
        Regex("\\b(?:imps|neft|rtgs)(?:\\s*(?:dr|cr))?\\s*[-/]\\s*(\\d{9,})", I),
    )

    private val STOP_LINE = Regex(
        "\\b(?:bank|card|a/c|acct|avl|avail|limit|lmt|bal|not you|sms|block|call|inr|rs|ist|dear|update|alert|upi|ref|spent|debited|credited|sent|received|info)\\b",
        I,
    )
    private val PAYEE_START_NOISE = Regex("^(?:your|ur|the|a/c|ac|acct|account|card|bank|beneficiary)\\b", I)
    private val PAYEE_MASKY = Regex("\\b(?:a/c|acct|account)\\b", I)
    private val MASK_TOKEN = Regex("(?<![A-Za-z0-9])[xX*•]{2,}\\d{2,}(?![A-Za-z0-9])")
    private val PAYEE_AMOUNT = Regex("^(?:rs\\.?|inr|₹)\\s*\\d", I)
    private val PAYEE_TRAILING = Regex("(?i)\\s+(?:on|via|ref|refno|upi|avl|bal|not|is|has|thru|dt|date)$")
    private val MODE_WORDS = setOf("neft", "imps", "upi", "rtgs", "nach", "ecs", "atm", "cash", "mob bk", "net banking", "netbanking", "transfer")

    fun parse(sender: String, rawBody: String): ParseResult {
        if (!Senders.isBusiness(sender)) return ParseResult.Ignored("personal sender")
        val core = Senders.core(sender)
        val text = rawBody.replace("\r\n", "\n").replace('\r', '\n').replace('\u00A0', ' ')
            .lines().joinToString("\n") { it.trim().replace(Regex("[ \\t]+"), " ") }.trim()
        val flat = text.replace('\n', ' ')

        if (isOtp(flat)) return ParseResult.Ignored("otp")
        if (REQUEST.containsMatchIn(flat)) return ParseResult.Ignored("payment request")
        if (PROMO.containsMatchIn(flat)) return ParseResult.Ignored("promotion")

        val strongCredit = STRONG_CREDIT.find(flat)
        val firstVerb = listOfNotNull(STRONG_DEBIT.find(flat)?.range?.first, strongCredit?.range?.first).minOrNull()
        val future = FUTURE.find(flat)
        val failed = FAILED.find(flat)
        var direction: Direction? = null
        if (failed != null) {
            // A failure notice only becomes a row when it says the money already came back.
            if (future == null && PAST_REVERSAL.containsMatchIn(flat)) direction = Direction.CREDIT
            else return ParseResult.Ignored("failed")
        } else if (future != null && (firstVerb == null || future.range.first < firstVerb)) {
            // "will be debited", "is due on", reminders. A completed debit with a footnote about the next one still counts.
            return ParseResult.Ignored("future or reminder")
        }

        direction = direction ?: direction(flat, strongCredit) ?: return ParseResult.Ignored("no debit or credit")
        val amount = amount(flat) ?: return ParseResult.Ignored("no amount")
        if (amount <= 0.0) return ParseResult.Ignored("zero amount")

        val headerBank = Banks.fromHeader(core)
        val mask = mask(flat)
        if (headerBank == null && mask == null) return ParseResult.Ignored("not a bank message")
        val bank = headerBank ?: Banks.fromBody(flat) ?: core

        val account = when {
            mask == null -> bank
            mask.second && !bank.endsWith("Card") -> "$bank Card ••${mask.first.takeLast(4)}"
            else -> "$bank ••${mask.first.takeLast(4)}"
        }
        val mode = mode(flat, mask?.second == true)
        val payee = payee(text, direction) ?: when (mode) {
            "atm" -> "ATM withdrawal"
            else -> ""
        }
        val ref = REFS.firstNotNullOfOrNull { rx -> rx.find(flat)?.groupValues?.get(1) } ?: ""
        return ParseResult.Txn(ParsedTxn(amount, direction, payee, account, ref, bank, mode))
    }

    /** An OTP word counts only outside "never share your OTP" style warnings that real alerts carry as footers. */
    private fun isOtp(flat: String): Boolean = OTP_WORD.findAll(flat).any { m ->
        val before = flat.substring(maxOf(0, m.range.first - 25), m.range.first)
        val after = flat.substring(m.range.last + 1, minOf(flat.length, m.range.last + 26))
        !OTP_WARNING.containsMatchIn(before) && !OTP_WARNING.containsMatchIn(after)
    }

    private fun direction(flat: String, strongCredit: MatchResult?): Direction? {
        val sd = STRONG_DEBIT.find(flat)?.range?.first
        val sc = strongCredit?.range?.first
        if (sd != null || sc != null) {
            return if (sc == null || (sd != null && sd < sc)) Direction.DEBIT else Direction.CREDIT
        }
        val wd = WEAK_DEBIT.find(flat)?.range?.first
        val wc = WEAK_CREDIT.find(flat)?.range?.first
        if (wd != null || wc != null) {
            return if (wc == null || (wd != null && wd < wc)) Direction.DEBIT else Direction.CREDIT
        }
        return null
    }

    private fun amount(flat: String): Double? {
        val candidates = (CURRENCY_AMT.findAll(flat) + VERB_AMT.findAll(flat))
            .filter { m ->
                val tokenStart = m.range.first
                val window = flat.substring(maxOf(0, tokenStart - 24), tokenStart)
                // VERB_AMT starts at the verb, so only currency matches need the balance check.
                !NOT_TXN_AMOUNT.containsMatchIn(window)
            }
            .map { m -> m.groups[1]!!.range.first to m.groupValues[1] }
            .sortedBy { it.first }
        val raw = candidates.firstOrNull()?.second ?: return null
        return raw.replace(",", "").toDoubleOrNull()
    }

    /** Returns (digits, isCard) for the earliest account or card mask. */
    private fun mask(flat: String): Pair<String, Boolean>? {
        val found = listOfNotNull(
            ACCT.find(flat)?.let { Triple(it.range.first, it.groupValues[1], false) },
            CARD.find(flat)?.let { Triple(it.range.first, it.groupValues[1], true) },
            BANK_MASK.find(flat)?.let { Triple(it.range.first, it.groupValues[1], false) },
        )
        return found.minByOrNull { it.first }?.let { it.second to it.third }
    }

    private fun mode(flat: String, card: Boolean): String {
        val l = flat.lowercase()
        return when {
            Regex("\\batm\\b").containsMatchIn(l) -> "atm"
            Regex("\\bupi\\b").containsMatchIn(l) || Regex(VPA).containsMatchIn(flat) -> "upi"
            card -> "card"
            Regex("\\bneft\\b").containsMatchIn(l) -> "neft"
            Regex("\\bimps\\b").containsMatchIn(l) -> "imps"
            Regex("\\brtgs\\b").containsMatchIn(l) -> "rtgs"
            Regex("\\b(?:nach|ecs|mandate|autopay|auto pay)\\b").containsMatchIn(l) -> "autopay"
            else -> ""
        }
    }

    private fun payee(text: String, direction: Direction): String? {
        val rules = if (direction == Direction.DEBIT) DEBIT_PAYEE else CREDIT_PAYEE
        firstPayee(text, rules)?.let { return it }
        // A refund or reversal names the merchant the original payment went "to".
        if (direction == Direction.CREDIT && PAST_REVERSAL.containsMatchIn(text)) firstPayee(text, DEBIT_PAYEE)?.let { return it }
        // Multi-line card alerts (Axis style) put the merchant alone on a line.
        val lines = text.lines()
        if (lines.size >= 3) {
            for (line in lines.drop(1)) {
                val t = line.trim()
                if (Regex("^[A-Za-z][A-Za-z0-9 &.'*\\-]{1,38}$").matches(t) && !STOP_LINE.containsMatchIn(t)) {
                    cleanPayee(t)?.let { return it }
                }
            }
        }
        return null
    }

    private fun firstPayee(text: String, rules: List<Regex>): String? {
        for (rx in rules) {
            for (m in rx.findAll(text)) {
                cleanPayee(m.groupValues[1])?.let { return it }
            }
        }
        return null
    }

    internal fun cleanPayee(raw: String): String? {
        // "EMI for Loan XX9876" keeps its words but loses the masked number.
        var s = raw.replace(MASK_TOKEN, " ").trim().replace(Regex("\\s+"), " ")
        repeat(3) {
            s = s.trimEnd('.', ',', ';', ':', '-', ')', '(', '/').trim()
            s = s.replace(PAYEE_TRAILING, "").trim()
        }
        if (s.length < 2) return null
        val lower = s.lowercase()
        if (PAYEE_START_NOISE.containsMatchIn(lower)) return null
        if (PAYEE_MASKY.containsMatchIn(lower)) return null
        if (PAYEE_AMOUNT.containsMatchIn(lower)) return null
        if (Regex("^[\\d\\s\\-/:.,]+$").matches(s)) return null
        if (lower in MODE_WORDS) return null
        if (s.contains('@')) s = s.lowercase()
        return s.take(40).trim()
    }

    /** Stable id: the same SMS seen by the broadcast receiver and by an inbox scan maps to one row. */
    fun idFor(sender: String, body: String): String {
        val norm = body.replace(Regex("\\s+"), " ").trim()
        val digest = MessageDigest.getInstance("SHA-256").digest((Senders.core(sender) + "\n" + norm).toByteArray(Charsets.UTF_8))
        return "sms-" + digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    /** Two different SMS describing one transaction share direction, amount and reference. */
    fun dedupeKey(t: ParsedTxn): String? =
        if (t.ref.length >= 6) "${t.direction.sheetValue}|${Math.round(t.amount * 100)}|${t.ref.uppercase()}" else null
}
