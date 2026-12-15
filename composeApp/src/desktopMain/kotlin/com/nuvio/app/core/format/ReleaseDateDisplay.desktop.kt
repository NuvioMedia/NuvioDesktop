package com.nuvio.app.core.format

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal actual fun currentLocaleTag(): String = Locale.getDefault().toLanguageTag()

internal actual fun formatCalendarDate(
    isoDate: String,
    localeTag: String,
    includeYear: Boolean,
    abbreviatedMonth: Boolean,
): String {
    val locale = Locale.forLanguageTag(localeTag)
    val month = if (abbreviatedMonth) "MMM" else "MMMM"
    val pattern = if (includeYear) "d $month yyyy" else "d $month"
    return DateTimeFormatter.ofPattern(pattern, locale).format(LocalDate.parse(isoDate))
}
