package cn.paperforge.app

import cn.paperforge.app.model.*
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class ImageGeometryTest {
    @Test
    fun powerOfTwoSamplingKeepsRequestedCropPixels() {
        assertEquals(1, ImageGeometry.decodePlan(3024, 4032, 3950f, 3508).sample)
        assertEquals(1, ImageGeometry.decodePlan(3456, 4608, 4200f, 3508).sample)
        assertEquals(2, ImageGeometry.decodePlan(3024, 4032, 3950f, 1754).sample)
        assertEquals(1, ImageGeometry.decodePlan(900, 1800, 1600f, 3508).sample)
        assertEquals(2, ImageGeometry.decodePlan(8192, 6144, 8000f, 3508).sample)
        assertTrue(ImageGeometry.decodePlan(8192, 6144, 6500f, 3508).memoryLimited)
    }

    @Test
    fun allExifOrientationsInvertInNormalizedSpace() {
        for (mode in 1..8) for (point in
            listOf(PointN(.12f, .75f), PointN(0f, 1f), PointN(.5f, .5f))) {
            val restored = ImageGeometry.exif(ImageGeometry.exif(point, mode), mode, inverse = true)
            assertEquals(point.x, restored.x, 1e-6f)
            assertEquals(point.y, restored.y, 1e-6f)
        }
    }

    @Test
    fun projectiveAspectRecoversKnownPaperWithoutForcingReceipts() {
        val yaw = Math.toRadians(26.0)
        val pitch = Math.toRadians(17.0)
        val points =
            listOf(-105.0 to -148.5, 105.0 to -148.5, 105.0 to 148.5, -105.0 to 148.5).map { (x, y)
                ->
                val xx = x * cos(yaw)
                val zz = -x * sin(yaw)
                val yy = y * cos(pitch) - zz * sin(pitch)
                val z = 850 + y * sin(pitch) + zz * cos(pitch)
                PointN(
                    ((640 + 900 * xx / z) / 1279).toFloat(),
                    ((480 + 900 * yy / z) / 959).toFloat(),
                )
            }
        assertEquals(210f / 297, ImageGeometry.aspect(Quad(points), 1280, 960), .025f)
        val receipt =
            Quad(listOf(PointN(.4f, .1f), PointN(.6f, .1f), PointN(.6f, .9f), PointN(.4f, .9f)))
        assertEquals((.2f * 1599) / (.8f * 1199), ImageGeometry.aspect(receipt, 1600, 1200), .001f)
    }

    /** A flat [w] x [h] mm page photographed by a pinhole camera of focal [share] x the diagonal of a 4000 x 3000 photo. */
    private fun photographed(yawDeg: Double, pitchDeg: Double, share: Double, w: Double, h: Double): Quad {
        val f = share * hypot(4000.0, 3000.0)
        val distance = f * h / (3000 * .8)
        val yaw = Math.toRadians(yawDeg)
        val pitch = Math.toRadians(pitchDeg)
        return Quad(
            listOf(-w / 2 to -h / 2, w / 2 to -h / 2, w / 2 to h / 2, -w / 2 to h / 2).map { (x, y) ->
                val xx = x * cos(yaw)
                val zz = -x * sin(yaw)
                val yy = y * cos(pitch) - zz * sin(pitch)
                val z = distance + y * sin(pitch) + zz * cos(pitch)
                PointN(((2000 + f * xx / z) / 3999).toFloat(), ((1500 + f * yy / z) / 2999).toFloat())
            }
        )
    }

    @Test
    fun pageTiltedOneWayUsesTheExpectedLensInsteadOfItsSides() {
        // One vanishing point: no lens estimate. The side lengths made such a page 17% too wide.
        val quad = photographed(0.0, 18.0, ImageGeometry.TYPICAL_FOCAL_SHARE.toDouble(), 180.0, 250.0)
        assertEquals(180f / 250, ImageGeometry.aspect(quad, 4000, 3000), .006f)
    }

    @Test
    fun quadLensIsTrustedOnlyNearTheRecordedLens() {
        val typical = ImageGeometry.TYPICAL_FOCAL_SHARE.toDouble()
        // A slightly longer lens than typical, no EXIF: the quad's own estimate is used and is exact.
        assertEquals(180f / 250, ImageGeometry.aspect(photographed(22.0, 16.0, typical * 1.2, 180.0, 250.0), 4000, 3000), .003f)
        // A 2.5x lens recorded in EXIF: the estimate agrees with the recorded lens.
        val tele = photographed(22.0, 16.0, typical * 2.5, 180.0, 250.0)
        assertEquals(180f / 250, ImageGeometry.aspect(tele, 4000, 3000, (typical * 2.5).toFloat()), .003f)
        // DocUNet 17_2 (Nexus 5X, 26 mm), detected corners: the quad implied a lens 2.3x too long and a page 45% too
        // wide (true 0.776); the expected lens keeps it within 5%.
        val curled =
            Quad(listOf(PointN(.25531f, .28698f), PointN(.66981f, .3287f), PointN(.77686f, .70149f), PointN(.36162f, .70699f)))
        assertEquals(.776f, ImageGeometry.aspect(curled, 3024, 4032), .04f)
    }
}
