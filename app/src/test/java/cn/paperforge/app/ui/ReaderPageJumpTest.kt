package cn.paperforge.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderPageJumpTest {
    private val labels = listOf("i", "ii", "iii", "1", "2", "A-1")

    @Test
    fun numbersArePhysicalPages() {
        assertEquals(5, pageJumpTarget("5", labels))
        assertEquals(1, pageJumpTarget(" 1 ", labels))
    }

    @Test
    fun labelsMatchWithEitherColonOrNoPrefix() {
        // A Chinese keyboard types the full-width colon; it used to match nothing.
        assertEquals(3, pageJumpTarget("标签：iii", labels))
        assertEquals(3, pageJumpTarget("标签:iii", labels))
        assertEquals(3, pageJumpTarget("标签： III", labels))
        assertEquals(3, pageJumpTarget("iii", labels))
        assertEquals(6, pageJumpTarget("a-1", labels))
    }

    @Test
    fun aPrefixedNumberIsALabelAndUnknownTextIsNothing() {
        // 标签:1 is the page labelled "1" (physical page 4), not physical page 1.
        assertEquals(4, pageJumpTarget("标签：1", labels))
        assertNull(pageJumpTarget("标签：xx", labels))
        assertNull(pageJumpTarget("xx", labels))
        assertNull(pageJumpTarget("", labels))
    }
}
