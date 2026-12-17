package com.wordrecall.app.data

import org.junit.Assert.*
import org.junit.Test

class DailyCardTest {
    @Test fun preservesExplicitBilingualHighlights() {
        assertEquals(MarkedLine("Oceans ", "absorb", " heat."), MarkedLine.parse("Oceans **absorb** heat."))
        assertEquals(MarkedLine("海洋", "吸收", "热量。"), MarkedLine.parse("海洋**吸收**热量。"))
        assertNull(MarkedLine.parse("No highlight"))
        assertNull(MarkedLine.parse("Wrong **highlight"))
        assertNull(MarkedLine.parse("Two **highlights** are **ambiguous**."))
    }

    @Test fun sameWordReentryPicksDifferentCardAndWraps() {
        val line = MarkedLine("", "absorb", "")
        val a = DailyCard("a", "absorb", "新知", line, line, "NASA", "https://science.nasa.gov/")
        val b = a.copy(id = "b")
        val cards = listOf(a, b)
        assertEquals(a, nextDailyCard(cards, null))
        assertEquals(b, nextDailyCard(cards, "a"))
        assertEquals(a, nextDailyCard(cards, "b"))
        assertNull(nextDailyCard(emptyList(), "a"))
    }
}
