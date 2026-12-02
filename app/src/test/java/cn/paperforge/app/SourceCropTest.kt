package cn.paperforge.app

import cn.paperforge.app.model.*
import org.junit.Assert.*
import org.junit.Test

class SourceCropTest {
    private val trapezoid =
        Quad(listOf(PointN(.2f, .1f), PointN(.8f, .15f), PointN(.9f, .9f), PointN(.1f, .85f)))

    private fun near(expected: PointN, actual: PointN, tolerance: Float = 1e-5f) {
        assertEquals(expected.x, actual.x, tolerance)
        assertEquals(expected.y, actual.y, tolerance)
    }

    @Test
    fun unitSquareCornersLandOnTheQuadCorners() {
        Quad.Full.points.zip(trapezoid.points).forEach { (unit, corner) ->
            near(corner, SourceCrop.squareToQuad(trapezoid, unit))
        }
    }

    @Test
    fun squareMapIsProjectiveNotBilinear() {
        // The centre of the square goes to the crossing of the quad's diagonals, as a perspective warp sends it.
        val (a, b, c, d) = trapezoid.points
        fun cross(p: PointN, q: PointN, r: PointN, s: PointN): PointN {
            val den = (p.x - q.x) * (r.y - s.y) - (p.y - q.y) * (r.x - s.x)
            val t = ((p.x - r.x) * (r.y - s.y) - (p.y - r.y) * (r.x - s.x)) / den
            return PointN(p.x + t * (q.x - p.x), p.y + t * (q.y - p.y))
        }
        near(cross(a, c, b, d), SourceCrop.squareToQuad(trapezoid, PointN(.5f, .5f)))
    }

    @Test
    fun turnsAreUndoneBeforeTheWarp() {
        // A turned input's top-left corner is the crop's corner that the turn carried there.
        near(trapezoid.points[3], SourceCrop.onPhoto(PointN(0f, 0f), trapezoid, 90))
        near(trapezoid.points[2], SourceCrop.onPhoto(PointN(0f, 0f), trapezoid, 180))
        near(trapezoid.points[1], SourceCrop.onPhoto(PointN(0f, 0f), trapezoid, 270))
        near(trapezoid.points[1], SourceCrop.onPhoto(PointN(0f, 0f), trapezoid, -90))
        near(trapezoid.points[0], SourceCrop.onPhoto(PointN(0f, 0f), trapezoid, 360))
    }
}
