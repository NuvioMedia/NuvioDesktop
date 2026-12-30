package com.nuvio.app.core.format

import kotlin.test.Test
import kotlin.test.assertEquals

class DateSkeletonDisplayTest {
    @Test
    fun calendarLabelsUseTheRequestedFieldsAndWidths() {
        fun label(skeleton: String) = formatDateSkeleton("2026-12-13", "en-US", skeleton)

        assertEquals("Sun", label("EEE"))
        assertEquals("Dec", label("MMM"))
        assertEquals("December 2026", label("MMMMy"))
        assertEquals("Sun, Dec 13", label("EEEMMMd"))
        assertEquals("Sunday, December 13", label("EEEEMMMMd"))
    }

    @Test
    fun monthHeadingFollowsTheLocaleOrder() {
        assertEquals("2026年12月", formatDateSkeleton("2026-12-13", "ja-JP", "MMMMy"))
    }
}
