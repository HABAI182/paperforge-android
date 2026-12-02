package cn.paperforge.app.imaging

import cn.paperforge.app.model.PointN
import cn.paperforge.app.model.Quad
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PageBoundary on synthetic boundary maps shaped like the owner's Ace 5 frames of 2026-12-02 (an open notebook
 * tilted and curled, the facing page cut off by the frame) and like the cases it must leave alone.
 */
class PageBoundaryTest {
    private val size = 160

    private fun map(vararg lines: Pair<PointN, PointN>, value: Float = .9f): FloatArray {
        val m = FloatArray(size * size)
        for ((a, b) in lines) {
            val ax = a.x * size - .5f
            val ay = a.y * size - .5f
            val bx = b.x * size - .5f
            val by = b.y * size - .5f
            val steps = (hypot(bx - ax, by - ay) * 2).toInt() + 1
            for (k in 0..steps) {
                val x = (ax + (bx - ax) * k / steps).toInt().coerceIn(0, size - 1)
                val y = (ay + (by - ay) * k / steps).toInt().coerceIn(0, size - 1)
                // The network's ridges are 2-3 cells wide.
                for ((dx, dy) in listOf(0 to 0, 1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                    val xx = (x + dx).coerceIn(0, size - 1)
                    val yy = (y + dy).coerceIn(0, size - 1)
                    m[yy * size + xx] = maxOf(m[yy * size + xx], value)
                }
            }
        }
        return m
    }

    private fun p(x: Float, y: Float) = PointN(x, y)

    private fun assertNear(expected: Quad, actual: Quad, tolerance: Float = .03f) {
        val e = Quad.ordered(expected.points)
        val a = Quad.ordered(actual.points)
        e.points.zip(a.points).forEach { (u, v) ->
            assertTrue("$e vs $a", abs(u.x - v.x) <= tolerance && abs(u.y - v.y) <= tolerance)
        }
    }

    @Test
    fun aNotebookWithTheFacingPageCutOffAtTheFrameKeepsTheAimedPage() {
        // Shot 4: the mask took the right page and a sliver of the curled left page running off the frame's left
        // edge; the right page's own edges are in the map, its inner edge as a faint line.
        val crop = Quad(listOf(p(.01f, .17f), p(.99f, .31f), p(1f, .83f), p(0f, .79f)))
        val page = Quad(listOf(p(.36f, .22f), p(.99f, .31f), p(1f, .83f), p(.03f, .79f)))
        val edge =
            map(p(.36f, .22f) to p(.99f, .31f), p(1f, .83f) to p(0f, .79f)).also { strong ->
                val faint = map(p(.36f, .22f) to p(.03f, .79f), value = .35f)
                for (i in strong.indices) strong[i] = maxOf(strong[i], faint[i])
            }
        val trimmed = PageBoundary.trim(edge, size, crop, 1264, 1685)
        assertNotNull(trimmed)
        trimmed!!
        assertNear(page, trimmed)
        assertNull("a page cut out is no spread", PageBoundary.gutter(edge, size, trimmed, 1264, 1685))
    }

    @Test
    fun aCreaseAcrossAReceiptRunningOffTheFrameIsNotCut() {
        // The receipt continues past the top of the frame and a crease crosses it: the side that would be cut away
        // is the top, which the facing page of a book never is.
        val crop = Quad(listOf(p(.15f, 0f), p(.85f, 0f), p(.86f, .97f), p(.14f, .97f)))
        val edge =
            map(
                p(.85f, 0f) to p(.86f, .97f),
                p(.86f, .97f) to p(.14f, .97f),
                p(.14f, .97f) to p(.15f, 0f),
                p(.15f, .3f) to p(.85f, .32f),
            )
        assertNull(PageBoundary.trim(edge, size, crop, 1200, 1600))
    }

    @Test
    fun aSpreadWithBothPagesInViewIsMarkedNotCut() {
        // A full spread at the frame's left edge, the left page's outer edge faint: the left page is far more than a
        // sliver, so the crop is a spread and the gutter goes to the chip and the editor.
        // 1.79 times as wide as tall in a 1600 x 1200 frame, within a spread's 1.0-1.9.
        val crop = Quad(listOf(p(.01f, .15f), p(.95f, .15f), p(.95f, .85f), p(.01f, .85f)))
        val edge =
            map(
                p(.01f, .15f) to p(.95f, .15f),
                p(.95f, .15f) to p(.95f, .85f),
                p(.95f, .85f) to p(.01f, .85f),
                p(.49f, .15f) to p(.47f, .85f),
            )
        assertNull(PageBoundary.trim(edge, size, crop, 1600, 1200))
        val gutter = PageBoundary.gutter(edge, size, crop, 1600, 1200)
        assertNotNull(gutter)
        gutter!!
        val (top, bottom) = gutter.split(',').map { it.toFloat() }
        assertEquals(.51f, top, .03f)
        assertEquals(.49f, bottom, .03f)
    }

    @Test
    fun aPortraitSheetWithAPrintedDividerIsNoSpread() {
        // A single portrait sheet with a full-height printed column rule: narrower than a spread, so no gutter.
        val crop = Quad(listOf(p(.2f, .1f), p(.8f, .1f), p(.8f, .9f), p(.2f, .9f)))
        val edge =
            map(
                p(.2f, .1f) to p(.8f, .1f),
                p(.8f, .1f) to p(.8f, .9f),
                p(.8f, .9f) to p(.2f, .9f),
                p(.2f, .9f) to p(.2f, .1f),
                p(.5f, .1f) to p(.5f, .9f),
            )
        assertNull(PageBoundary.gutter(edge, size, crop, 1000, 1000))
        assertNull("every side is a page edge: nothing to cut away", PageBoundary.trim(edge, size, crop, 1000, 1000))
    }

    @Test
    fun sidesAndChordsAreReadOffTheMap() {
        val crop = Quad(listOf(p(.2f, .2f), p(.8f, .2f), p(.8f, .8f), p(.2f, .8f)))
        val edge = map(p(.2f, .2f) to p(.8f, .2f), p(.5f, .2f) to p(.5f, .8f))
        val analysis = PageBoundary.analyze(edge, size, crop)!!
        assertTrue(analysis.sides[0] > .9f)
        assertTrue(analysis.sides[1] < .1f && analysis.sides[2] < .1f && analysis.sides[3] < .1f)
        val chord = analysis.chord!!
        assertEquals(0, chord.sideA)
        assertEquals(2, chord.sideB)
        assertEquals(.5f, chord.a, .03f)
        assertEquals(.5f, chord.b, .03f)
        assertNull("an empty map has no edges", PageBoundary.analyze(FloatArray(size * size), size, crop)!!.chord)
        // The region clockwise from the middle of the top to the middle of the bottom holds the right side.
        assertEquals(1f, PageBoundary.held(0, .5f, 2, .5f, 1), 0f)
        assertEquals(0f, PageBoundary.held(0, .5f, 2, .5f, 3), 0f)
        assertEquals(.5f, PageBoundary.held(0, .5f, 2, .5f, 0), 0f)
    }
}
