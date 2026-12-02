package cn.paperforge.app.model

import kotlin.math.*

/** Pure math; no Bitmap/OpenCV objects, so these decisions can be tested on the JVM. */
object ImageGeometry {
    data class DecodePlan(
        val sample: Int,
        val sourceLong: Float,
        val requestedLong: Int,
        val memoryLimited: Boolean,
    )

    fun decodePlan(
        width: Int,
        height: Int,
        cropLong: Float,
        target: Int,
        maxPixels: Long = 18_000_000,
    ): DecodePlan {
        require(width > 0 && height > 0 && cropLong > 0 && target > 0 && maxPixels > 0)
        var sample = 1
        while (cropLong / (sample * 2) >= target) sample *= 2
        var limited = false
        while (width.toLong() * height / sample / sample > maxPixels) {
            sample *= 2
            limited = true
        }
        return DecodePlan(sample, cropLong, target, limited)
    }

    fun exif(point: PointN, orientation: Int, inverse: Boolean = false): PointN {
        val mode =
            if (inverse)
                when (orientation) {
                    6 -> 8
                    8 -> 6
                    else -> orientation
                }
            else orientation
        val (x, y) = point
        return when (mode) {
            2 -> PointN(1 - x, y)
            3 -> PointN(1 - x, 1 - y)
            4 -> PointN(x, 1 - y)
            5 -> PointN(y, x)
            6 -> PointN(1 - y, x)
            7 -> PointN(1 - y, 1 - x)
            8 -> PointN(y, 1 - x)
            else -> point
        }
    }

    fun pixelSides(quad: Quad, width: Int, height: Int): Pair<Float, Float> {
        fun distance(a: PointN, b: PointN) =
            hypot((a.x - b.x) * (width - 1), (a.y - b.y) * (height - 1))
        return max(
            distance(quad.points[0], quad.points[1]),
            distance(quad.points[3], quad.points[2]),
        ) to max(distance(quad.points[0], quad.points[3]), distance(quad.points[1], quad.points[2]))
    }

    /** A phone's main camera, 26 mm in 35 mm terms, as a share of the image diagonal (43.27 mm on film). */
    const val TYPICAL_FOCAL_SHARE = 26f / 43.27f

    /** The quad's own focal estimate is trusted within this band around the recorded or typical lens. */
    private const val LENS_AGREEMENT_LOW = .75
    private const val LENS_AGREEMENT_HIGH = 1.33

    /** Homography terms below this (a page tilted under about 1 degree both ways) carry no perspective. */
    private const val AFFINE = .02

    /**
     * The page's true width over height, from the homography columns and a centred pinhole camera. The focal
     * length is estimated from the quad; when that estimate is more than a third away from [focalShare], the focal
     * length as a share of the image diagonal from the photo's EXIF, or else from a typical phone lens, that lens
     * is used instead. On the owner's
     * photos the side lengths, the old stand-in, made an exam page 17% too wide, and snapping within 3% to
     * standard paper sizes made three pages 2-3% too wide: the snap now needs 1%.
     */
    fun aspect(quad: Quad, width: Int, height: Int, focalShare: Float? = null): Float {
        val p =
            quad.points.map {
                doubleArrayOf(it.x.toDouble() * (width - 1), it.y.toDouble() * (height - 1))
            }
        val sides = pixelSides(quad, width, height)
        val fallback = sides.first / sides.second
        val dx1 = p[1][0] - p[2][0]
        val dx2 = p[3][0] - p[2][0]
        val dy1 = p[1][1] - p[2][1]
        val dy2 = p[3][1] - p[2][1]
        val dx3 = p[0][0] - p[1][0] + p[2][0] - p[3][0]
        val dy3 = p[0][1] - p[1][1] + p[2][1] - p[3][1]
        val det = dx1 * dy2 - dx2 * dy1
        if (abs(det) < 1e-6) return fallback
        val g = (dx3 * dy2 - dx2 * dy3) / det
        val h = (dx1 * dy3 - dx3 * dy1) / det
        val cx = (width - 1) / 2.0
        val cy = (height - 1) / 2.0
        val ax = p[1][0] - p[0][0] + g * (p[1][0] - cx)
        val ay = p[1][1] - p[0][1] + g * (p[1][1] - cy)
        val bx = p[3][0] - p[0][0] + h * (p[3][0] - cx)
        val by = p[3][1] - p[0][1] + h * (p[3][1] - cy)
        val diagonal = hypot(width.toDouble(), height.toDouble())
        // A near-affine quad says nothing about the lens, and its sides are its shape.
        if (abs(g) < AFFINE && abs(h) < AFFINE) return fallback
        val expected = (focalShare?.takeIf { it in .2f..3f } ?: TYPICAL_FOCAL_SHARE) * diagonal
        // The quad's own estimate is used when it agrees with the recorded (or a typical) lens: a notebook page
        // that is not quite flat fits the lens it implies better than the recorded one (a page came out 10% too
        // wide with it). Far from that lens the estimate is the corners' error, not the lens: on the DocUNet
        // curled photos it made pages up to 45% too wide, and the expected lens cut pages off by >10% from 17 to
        // 11 of 50. A photo tilted one way only (one vanishing point) cannot estimate a lens at all, and used to
        // fall back to the side lengths, 17% too wide on a page tilted 15 degrees.
        val estimate = if (abs(g * h) < 1e-12) Double.NaN else -(ax * bx + ay * by) / (g * h)
        val focal2 =
            if (estimate.isFinite() && estimate in (expected * LENS_AGREEMENT_LOW).pow(2)..(expected * LENS_AGREEMENT_HIGH).pow(2))
                estimate
            else expected.pow(2)
        val ratio =
            sqrt((ax * ax + ay * ay + g * g * focal2) / (bx * bx + by * by + h * h * focal2))
                .toFloat()
        if (!ratio.isFinite() || ratio !in .1f..10f || ratio / fallback !in .5f..2f) return fallback
        val paperRatios =
            listOf(1.41421356f, 1.29411765f, 1.58518519f).flatMap { listOf(it, 1 / it) }
        return paperRatios
            .minByOrNull { abs(it / ratio - 1) }
            ?.takeIf { abs(it / ratio - 1) < .01f } ?: ratio
    }
}
