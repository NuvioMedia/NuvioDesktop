package com.nuvio.app.core.format

import java.time.LocalDate
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.WeekFields
import java.util.Locale

private const val TemplateOrder = "yMEd"
private val MonthName = Regex("M{3,}|L{3,}")
private val Weekday = Regex("E+|c{3,}")

internal actual fun formatDateSkeleton(isoDate: String, localeTag: String, skeleton: String): String {
    val locale = Locale.forLanguageTag(localeTag)
    val template = skeleton.toList().sortedBy(TemplateOrder::indexOf).joinToString("")
    val months = skeleton.count { it == 'M' }
    val weekdays = skeleton.count { it == 'E' }
    val pattern = DateTimeFormatterBuilder
        .getLocalizedDateTimePattern(template, IsoChronology.INSTANCE, locale)
        .replace(MonthName) { it.value.take(1).repeat(months) }
        .replace(Weekday) { it.value.take(1).repeat(weekdays) }
    return DateTimeFormatter.ofPattern(pattern, locale).format(LocalDate.parse(isoDate))
}

internal actual fun firstDayOfWeek(): Int = WeekFields.of(Locale.getDefault()).firstDayOfWeek.value
