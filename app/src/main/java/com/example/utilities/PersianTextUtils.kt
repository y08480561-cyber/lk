package com.example.utilities

object PersianTextUtils {
    private val persianDigits = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')

    fun toPersianDigits(input: String, enabled: Boolean = true): String {
        if (!enabled) return input
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when {
                ch in '0'..'9' -> sb.append(persianDigits[ch - '0'])
                ch in '٠'..'٩' -> sb.append(persianDigits[ch - '٠'])
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun toEnglishDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when {
                ch in '۰'..'۹' -> sb.append(('0'.code + (ch - '۰')).toChar())
                ch in '٠'..'٩' -> sb.append(('0'.code + (ch - '٠')).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun formatInt(value: Int, usePersianDigits: Boolean = true): String =
        toPersianDigits(value.toString(), usePersianDigits)

    fun formatTime(hour: Int, minute: Int, usePersianDigits: Boolean = true): String {
        val raw = "%02d:%02d".format(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        return toPersianDigits(raw, usePersianDigits)
    }

    fun formatTimeFromMinutes(totalMinutes: Int, usePersianDigits: Boolean = true): String {
        val h = (totalMinutes / 60).coerceIn(0, 23)
        val m = (totalMinutes % 60).coerceIn(0, 59)
        return formatTime(h, m, usePersianDigits)
    }

    fun formatAmount(amount: Double, unit: String = "", usePersianDigits: Boolean = true): String {
        val rounded = amount.toLong()
        val isWhole = kotlin.math.abs(amount - rounded.toDouble()) < 0.001
        val rawNumber = if (isWhole) {
            java.text.NumberFormat.getNumberInstance(java.util.Locale.US).format(rounded)
        } else {
            String.format(java.util.Locale.US, "%,.1f", amount).trimEnd('0').trimEnd('.')
        }
        val digits = toPersianDigits(rawNumber, usePersianDigits)
        val cleanUnit = unit.trim()
        return if (cleanUnit.isNotEmpty()) "$digits $cleanUnit" else digits
    }

    fun formatCompactAmount(amount: Double, unit: String = "", usePersianDigits: Boolean = true): String {
        val abs = kotlin.math.abs(amount)
        val suffix = unit.trim().let { if (it.isNotEmpty()) " $it" else "" }
        val formatted = when {
            abs >= 1_000_000_000.0 -> {
                val v = amount / 1_000_000_000.0
                val str = if (kotlin.math.abs(v - v.toLong()) < 0.01) "${v.toLong()}" else String.format(java.util.Locale.US, "%.1f", v)
                "$str میلیارد$suffix"
            }
            abs >= 1_000_000.0 -> {
                val v = amount / 1_000_000.0
                val str = if (kotlin.math.abs(v - v.toLong()) < 0.01) "${v.toLong()}" else String.format(java.util.Locale.US, "%.1f", v)
                "$str میلیون$suffix"
            }
            else -> return formatAmount(amount, unit, usePersianDigits)
        }
        return toPersianDigits(formatted, usePersianDigits)
    }
}
