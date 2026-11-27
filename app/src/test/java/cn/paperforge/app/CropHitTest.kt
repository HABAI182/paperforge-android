package cn.paperforge.app

import cn.paperforge.app.model.*
import org.junit.Assert.*
import org.junit.Test

/** The crop editor's touch targets stay as large as before while the drawing got thinner. */
class CropHitTest {
    private val quad = Quad(listOf(PointN(.1f, .1f), PointN(.9f, .1f), PointN(.9f, .9f), PointN(.1f, .9f)))

    private fun hit(x: Float, y: Float) = CropGeometry.hit(quad, 1000f, 1000f, x, y, 36f, 24f)

    @Test
    fun cornersWinWithinTheirRadius() {
        assertEquals(0, hit(100f, 100f))
        assertEquals(1, hit(925f, 75f)) // 35 px away
        assertEquals(2, hit(900f, 935f))
        assertEquals(3, hit(75f, 920f)) // 32 px away
    }

    @Test
    fun edgesAnswerAlongTheirLengthAndWithinTheirBand() {
        assertEquals(4, hit(500f, 110f)) // top
        assertEquals(5, hit(880f, 500f)) // right
        assertEquals(6, hit(300f, 923f)) // bottom, 23 px off
        assertEquals(7, hit(120f, 600f)) // left
    }

    @Test
    fun aCornerBeatsItsEdgesNearIt() {
        // 30 px along the top edge from the top-left corner: within both radii, the corner wins.
        assertEquals(0, hit(130f, 100f))
    }

    @Test
    fun farFromEveryHandleIsNothing() {
        assertEquals(-1, hit(500f, 500f))
        assertEquals(-1, hit(500f, 140f)) // 40 px inside the top edge
    }

    @Test
    fun fullFrameIsRecognisedWithinATinyTolerance() {
        assertTrue(CropGeometry.fullFrame(Quad.Full))
        assertTrue(CropGeometry.fullFrame(Quad(listOf(PointN(.001f, 0f), PointN(1f, .001f), PointN(1f, 1f), PointN(0f, .999f)))))
        assertFalse(CropGeometry.fullFrame(quad))
        assertFalse(CropGeometry.fullFrame(Quad(listOf(PointN(.01f, 0f), PointN(1f, 0f), PointN(1f, 1f), PointN(0f, 1f)))))
    }
}
