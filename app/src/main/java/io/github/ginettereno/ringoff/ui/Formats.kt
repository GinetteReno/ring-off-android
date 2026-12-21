package io.github.ginettereno.ringoff.ui

import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.Duration
import java.time.Instant
import java.util.Locale

/** Wording shared with the iPhone app: ages, sizes and counts. */
object Formats {
    /** "just now", "5 mins ago", "2 hrs ago"; with [wide], "5 minutes ago" for TalkBack. */
    fun age(of: Instant, now: Instant = Instant.now(), wide: Boolean = false): String {
        val seconds = Duration.between(of, now).seconds
        if (seconds < 60) return "just now"
        val minutes = seconds / 60
        val hours = minutes / 60
        val days = hours / 24
        val (value, unit) = when {
            minutes < 60 -> minutes to if (wide) "minute" else "min"
            hours < 24 -> hours to if (wide) "hour" else "hr"
            days < 7 -> days to "day"
            days < 30 -> days / 7 to if (wide) "week" else "wk"
            days < 365 -> (days / 30).coerceAtLeast(1) to if (wide) "month" else "mo"
            else -> days / 365 to if (wide) "year" else "yr"
        }
        return "$value $unit${if (value == 1L) "" else "s"} ago"
    }

    /**
     * File sizes in decimal units as the iPhone shows them: "812 KB", "33.7 MB", "1.21 GB".
     * No decimals for KB, one for MB, two from GB up, trailing zeros dropped.
     */
    fun bytes(count: Long, locale: Locale = Locale.getDefault()): String {
        if (count < 1000) return if (count == 1L) "1 byte" else "${count.coerceAtLeast(0)} bytes"
        val units = listOf("KB" to 0, "MB" to 1, "GB" to 2, "TB" to 2, "PB" to 2)
        var value = count / 1000.0
        for ((index, unit) in units.withIndex()) {
            val (name, decimals) = unit
            val rounded = value.toBigDecimal().setScale(decimals, RoundingMode.HALF_UP)
            if (rounded.toDouble() < 1000 || index == units.lastIndex) {
                val format = DecimalFormat("0", DecimalFormatSymbols.getInstance(locale)).apply {
                    maximumFractionDigits = decimals
                    roundingMode = RoundingMode.HALF_UP
                    isGroupingUsed = false
                }
                return format.format(value) + " " + name
            }
            value /= 1000
        }
        error("unreachable")
    }

    /** "1 clip", "2 clips". */
    fun count(count: Int, noun: String): String = "$count $noun" + if (count == 1) "" else "s"
}
