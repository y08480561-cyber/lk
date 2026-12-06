package com.example.domain.assistant.action

import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import java.util.Calendar

data class ParsedAmountResult(
    val amount: Double,
    val unit: String,
    val matchedText: String
)

object PersianNumberAndDateParser {

    private val wordNumbers = mapOf(
        "صفر" to 0.0,
        "یک" to 1.0,
        "یه" to 1.0,
        "دو" to 2.0,
        "دوتا" to 2.0,
        "سه" to 3.0,
        "چهار" to 4.0,
        "پنج" to 5.0,
        "شش" to 6.0,
        "شیش" to 6.0,
        "هفت" to 7.0,
        "هشت" to 8.0,
        "نه" to 9.0,
        "ده" to 10.0,
        "یازده" to 11.0,
        "دوازده" to 12.0,
        "سیزده" to 13.0,
        "چهارده" to 14.0,
        "پانزده" to 15.0,
        "پونزده" to 15.0,
        "شانزده" to 16.0,
        "هفده" to 17.0,
        "هجده" to 18.0,
        "نوزده" to 19.0,
        "بیست" to 20.0,
        "بیست و پنج" to 25.0,
        "سی" to 30.0,
        "چهل" to 40.0,
        "پنجاه" to 50.0,
        "شصت" to 60.0,
        "هفتاد" to 70.0,
        "هشتاد" to 80.0,
        "نود" to 90.0,
        "صد" to 100.0,
        "یکصد" to 100.0,
        "دویست" to 200.0,
        "سیصد" to 300.0,
        "چهارصد" to 400.0,
        "پانصد" to 500.0,
        "پونصد" to 500.0,
        "نیم" to 0.5,
        "نصف" to 0.5
    )

    private val jalaliMonths = mapOf(
        "فروردین" to 1, "اردیبهشت" to 2, "خرداد" to 3,
        "تیر" to 4, "مرداد" to 5, "شهریور" to 6,
        "مهر" to 7, "آبان" to 8, "آذر" to 9,
        "دی" to 10, "بهمن" to 11, "اسفند" to 12
    )

    private val unitPattern = "(تومان|تومن|ریال|دلار|یورو|صفحه|کیلوگرم|کیلو|کیلومتر|متر|ساعت|دقیقه|جلسه|کتاب|فصل|واحد|بار|مرتبه)"

    fun normalizeForParsing(raw: String): String {
        return PersianTextUtils.toEnglishDigits(raw)
            .replace("ي", "ی")
            .replace("ك", "ک")
            .replace('\u200C', ' ')
            .replace("،", ",")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun parseNumericTarget(raw: String): ParsedAmountResult? {
        val norm = normalizeForParsing(raw)

        // 1. Numeric + optional scale (میلیارد / میلیون / هزار) + optional unit
        val numericScaledRegex = Regex(
            "(\\d+(?:[.,]\\d+)?)\\s*(میلیارد|میلیون|ملیون|هزار)?\\s*$unitPattern?",
            RegexOption.IGNORE_CASE
        )
        val matches = numericScaledRegex.findAll(norm).toList()
        val bestScaled = matches.firstOrNull { m ->
            m.groupValues[2].isNotBlank() || m.groupValues[3].isNotBlank()
        }
        if (bestScaled != null) {
            val baseStr = bestScaled.groupValues[1].replace(",", "")
            val baseVal = baseStr.toDoubleOrNull()
            if (baseVal != null && baseVal > 0.0) {
                val multiplier = scaleMultiplier(bestScaled.groupValues[2])
                val unit = normalizeUnit(bestScaled.groupValues[3], hasMoneyScale = multiplier >= 1_000.0)
                return ParsedAmountResult(
                    amount = baseVal * multiplier,
                    unit = unit,
                    matchedText = bestScaled.value.trim()
                )
            }
        }

        // 2. Compound Persian word + scale: "دو و نیم میلیون تومان", "پنج میلیون", "ده میلیون تومان"
        val wordKeys = wordNumbers.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        val wordScaledRegex = Regex(
            "($wordKeys)(?:\\s+و\\s+(نیم|نصف))?\\s*(میلیارد|میلیون|ملیون|هزار)\\s*$unitPattern?"
        )
        val wordScaledMatch = wordScaledRegex.find(norm)
        if (wordScaledMatch != null) {
            val baseVal = wordNumbers[wordScaledMatch.groupValues[1]] ?: 0.0
            val halfBonus = if (wordScaledMatch.groupValues[2].isNotBlank()) 0.5 else 0.0
            val multiplier = scaleMultiplier(wordScaledMatch.groupValues[3])
            val unit = normalizeUnit(wordScaledMatch.groupValues[4], hasMoneyScale = true)
            val total = (baseVal + halfBonus) * multiplier
            if (total > 0.0) {
                return ParsedAmountResult(
                    amount = total,
                    unit = unit,
                    matchedText = wordScaledMatch.value.trim()
                )
            }
        }

        // 3. Bare large number with separator/digits when money or target keyword is nearby (e.g. "10,000,000" or "15000000")
        val formattedNumberRegex = Regex("\\b(\\d{1,3}(?:,\\d{3})+|\\d{5,12})\\b")
        formattedNumberRegex.find(norm)?.let { m ->
            val v = m.groupValues[1].replace(",", "").toDoubleOrNull()
            if (v != null && v > 0.0) {
                val unit = when {
                    norm.contains("تومان") || norm.contains("تومن") || norm.contains("پس انداز") || norm.contains("پسانداز") -> "تومان"
                    norm.contains("ریال") -> "ریال"
                    norm.contains("دلار") -> "دلار"
                    else -> ""
                }
                return ParsedAmountResult(amount = v, unit = unit, matchedText = m.value)
            }
        }

        // 4. Word number + explicit unit (without میلیون/هزار), e.g., "صد صفحه"
        val wordWithUnitRegex = Regex("($wordKeys)\\s+$unitPattern")
        wordWithUnitRegex.find(norm)?.let { m ->
            val v = wordNumbers[m.groupValues[1]]
            val u = normalizeUnit(m.groupValues[2], hasMoneyScale = false)
            if (v != null && v > 0.0) {
                return ParsedAmountResult(amount = v, unit = u, matchedText = m.value.trim())
            }
        }

        return null
    }

    fun parseDeadlineDaysOffset(raw: String, todayEpochDay: Long = JalaliCalendar.todayEpochDay()): Long? {
        val norm = normalizeForParsing(raw)

        // Explicit Jalali date: "20 آذر 1405" or "20 آذر"
        val monthKeys = jalaliMonths.keys.joinToString("|")
        Regex("(\\d{1,2})\\s+($monthKeys)(?:\\s+(\\d{4}))?").find(norm)?.let { match ->
            val day = match.groupValues[1].toIntOrNull()?.coerceIn(1, 31) ?: return@let
            val month = jalaliMonths[match.groupValues[2]] ?: return@let
            val todayJalali = JalaliCalendar.epochDayToJalali(todayEpochDay)
            val year = match.groupValues[3].toIntOrNull()
                ?: if (month < todayJalali.month) todayJalali.year + 1 else todayJalali.year
            val targetCal = Calendar.getInstance()
            val safeDay = day.coerceAtMost(JalaliCalendar.daysInJalaliMonth(year, month))
            val (gy, gm, gd) = JalaliCalendar.jalaliToGregorian(year, month, safeDay)
            targetCal.set(gy, gm - 1, gd, 0, 0, 0)
            return (JalaliCalendar.calendarToEpochDay(targetCal) - todayEpochDay).coerceAtLeast(1L)
        }

        // Explicit slash Jalali date: "1405/09/20"
        Regex("(1[34]\\d{2})/(\\d{1,2})/(\\d{1,2})").find(norm)?.let { match ->
            val year = match.groupValues[1].toIntOrNull() ?: return@let
            val month = match.groupValues[2].toIntOrNull()?.coerceIn(1, 12) ?: return@let
            val day = match.groupValues[3].toIntOrNull()?.coerceIn(1, 31) ?: return@let
            val targetCal = Calendar.getInstance()
            val safeDay = day.coerceAtMost(JalaliCalendar.daysInJalaliMonth(year, month))
            val (gy, gm, gd) = JalaliCalendar.jalaliToGregorian(year, month, safeDay)
            targetCal.set(gy, gm - 1, gd, 0, 0, 0)
            return (JalaliCalendar.calendarToEpochDay(targetCal) - todayEpochDay).coerceAtLeast(1L)
        }

        if (norm.contains("پس فردا") || norm.contains("پس‌فردا")) return 2L
        if (norm.contains("فردا") || norm.lowercase().contains("tomorrow")) return 1L

        val numOrWord = "(?:(\\d+)|(${wordNumbers.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }}))"

        Regex("$numOrWord\\s*سال(?:\\s+(?:دیگه|دیگر|آینده))?").find(norm)?.let { m ->
            val count = extractCount(m.groupValues[1], m.groupValues[2]) ?: 1
            return (count * 365L).coerceIn(1L, 3650L)
        }

        Regex("$numOrWord\\s*ماه(?:\\s+(?:دیگه|دیگر|آینده|بعد))?").find(norm)?.let { m ->
            val count = extractCount(m.groupValues[1], m.groupValues[2]) ?: 1
            return (count * 30L).coerceIn(1L, 3650L)
        }

        Regex("$numOrWord\\s*هفته(?:\\s+(?:دیگه|دیگر|آینده|بعد))?").find(norm)?.let { m ->
            val count = extractCount(m.groupValues[1], m.groupValues[2]) ?: 1
            return (count * 7L).coerceIn(1L, 365L)
        }

        Regex("$numOrWord\\s*روز(?:\\s+(?:دیگه|دیگر|آینده|بعد))?").find(norm)?.let { m ->
            val count = extractCount(m.groupValues[1], m.groupValues[2]) ?: 1
            return count.toLong().coerceIn(1L, 3650L)
        }

        // English duration expressions
        Regex("(\\d+)\\s*months?", RegexOption.IGNORE_CASE).find(norm)?.let {
            return ((it.groupValues[1].toLongOrNull() ?: 1L) * 30L).coerceIn(1L, 3650L)
        }
        Regex("(\\d+)\\s*weeks?", RegexOption.IGNORE_CASE).find(norm)?.let {
            return ((it.groupValues[1].toLongOrNull() ?: 1L) * 7L).coerceIn(1L, 365L)
        }
        Regex("(\\d+)\\s*days?", RegexOption.IGNORE_CASE).find(norm)?.let {
            return (it.groupValues[1].toLongOrNull() ?: 1L).coerceIn(1L, 3650L)
        }

        return null
    }

    fun extractTitleForGoal(raw: String): String {
        val norm = normalizeForParsing(raw)
        val parsedAmount = parseNumericTarget(raw)

        // If user says "میخوام تا سه ماه دیگه ۱۰ میلیون تومان پسانداز کنم. این رو به عنوان هدف ذخیره کن."
        val isSavings = norm.contains("پس انداز") || norm.contains("پسانداز") || norm.contains("ذخیره پول")
        if (isSavings) {
            return if (parsedAmount != null) {
                "پس‌انداز ${PersianTextUtils.formatCompactAmount(parsedAmount.amount, parsedAmount.unit, true)}"
            } else {
                "پس‌انداز مالی"
            }
        }

        var cleaned = norm
            .replace(Regex("(?:این\\s+رو|این\\s+را|اینو)?\\s*به\\s+عنوان\\s+هدف\\s*(?:ذخیره|ثبت|اضافه|ایجاد)?\\s*کن\\.?"), " ")
            .replace(Regex("^(?:ساخت|ایجاد|افزودن|ثبت)\\s*هدف\\s*(?:جدید)?[:：]?\\s*"), "")
            .replace(Regex("^هدف\\s*(?:جدید)?[:：]?\\s*"), "")
            .replace(Regex("(?:برام|برای من|لطفا|لطفاً|میخوام|می‌خواهم|می خواهم|تصمیم دارم|قصد دارم|یک|یه)\\s*"), " ")
            .replace(Regex("(?:ثبت کن|ذخیره کن|بساز|اضافه کن|ایجاد کن|تنظیم کن)"), " ")
            .replace(Regex("تا\\s+(?:\\d+|یک|دو|سه|چهار|پنج|شش|هفت|هشت|نه|ده|دوازده)\\s+(?:روز|هفته|ماه|سال)\\s*(?:دیگه|دیگر|آینده|بعد)?"), " ")
            .replace(Regex("تا\\s+\\d{1,2}\\s+(?:فروردین|اردیبهشت|خرداد|تیر|مرداد|شهریور|مهر|آبان|آذر|دی|بهمن|اسفند)(?:\\s+\\d{4})?"), " ")
            .replace(Regex("تا\\s*ماه\\s*آینده|تا\\s*هفته\\s*آینده|تا\\s*فردا"), " ")
            .replace(".", " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (cleaned.length < 2 && parsedAmount != null) {
            cleaned = "هدف ${PersianTextUtils.formatCompactAmount(parsedAmount.amount, parsedAmount.unit, true)}"
        }
        return cleaned
    }

    fun isExplicitGoalSaveCommand(raw: String): Boolean {
        val norm = normalizeForParsing(raw)
        val lower = norm.lowercase()
        val explicitPhrases = listOf(
            "به عنوان هدف", "بعنوان هدف", "هدف ذخیره", "هدف ثبت", "ثبت هدف",
            "ساخت هدف", "ایجاد هدف", "هدف جدید", "هدف بساز", "هدف بذار",
            "هدف اضافه کن", "save as goal", "create goal", "add goal", "set goal"
        )
        if (explicitPhrases.any { lower.contains(it) }) return true
        // Also accept direct "هدف <عنوان>" commands
        if (norm.startsWith("هدف ") && (norm.contains("کن") || norm.contains("بساز") || norm.contains("بذار") || norm.contains("تا "))) {
            return true
        }
        return false
    }

    private fun scaleMultiplier(scale: String): Double = when (scale.trim()) {
        "میلیارد" -> 1_000_000_000.0
        "میلیون", "ملیون" -> 1_000_000.0
        "هزار" -> 1_000.0
        else -> 1.0
    }

    private fun normalizeUnit(rawUnit: String, hasMoneyScale: Boolean): String {
        val u = rawUnit.trim()
        return when {
            u == "تومن" || u == "تومان" -> "تومان"
            u.isNotBlank() -> u
            hasMoneyScale -> "تومان"
            else -> ""
        }
    }

    private fun extractCount(digitGroup: String, wordGroup: String): Int? {
        digitGroup.toIntOrNull()?.let { return it }
        return wordNumbers[wordGroup]?.toInt()
    }
}
