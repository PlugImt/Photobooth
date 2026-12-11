package com.photobooth.core

import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Event dates are calendar days stored as UTC midnight, which is what the Material date picker returns. */
object EventDates {
    fun todayUtc(): Long = LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    /** Wall-clock time of an instant, on the tablet's time zone. */
    fun formatTime(millis: Long): String = SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date(millis))

    /** "aujourd'hui à 14:05" or "12 déc. à 14:05", on the tablet's time zone. */
    fun formatMoment(millis: Long): String {
        val day = SimpleDateFormat("yyyyMMdd", Locale.FRANCE)
        val prefix = if (day.format(Date(millis)) == day.format(Date())) "aujourd'hui" else SimpleDateFormat("d MMM", Locale.FRANCE).format(Date(millis))
        return "$prefix à ${formatTime(millis)}"
    }

    fun format(utcMillis: Long, pattern: String = "d MMM yyyy", locale: Locale = Locale.FRANCE): String =
        SimpleDateFormat(pattern, locale).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(utcMillis))
}
