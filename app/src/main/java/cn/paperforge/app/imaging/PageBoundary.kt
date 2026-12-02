package cn.paperforge.app.imaging

import cn.paperforge.app.model.PointN
import cn.paperforge.app.model.Quad
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The page network's own sheet-boundary map (PageNet V2, sigmoid, [size]x[size] over the whole frame) read along a
 * crop: how much of each side lies on a page edge, and the strongest page edge running across the crop.
 *
 * An open book or notebook photographed with the neighbouring page lifted or curled: the mask takes both pages as
 * one sheet, but the boundary map draws the target page's inner edge as a sharp line. Under perspective that line
 * runs from one side of the crop to any other side, not always top to bottom, so every chord between two sides is
 * tried. Pure Kotlin on the map, so it is tested on the PC.
 */
object PageBoundary {
    const val VERSION = "page-boundary-1"

    /** A boundary value counts as a page edge from here. */
    const val EDGE = .5f

    /** A chord between [a] on side [sideA] and [b] on side [sideB], in the crop's own unit square, and its support. */
    data class Chord(val sideA: Int, val a: Float, val sideB: Int, val b: Float, val support: Float)

    /**
     * [sides]: share of each side (top, right, bottom, left of the ordered quad) on a page edge. [onFrame]: the side
     * lies along the photo's border (a page cut off there, or one exactly at the border). [chord]: the best page edge
     * across the crop, or null if none runs through its interior.
     */
    class Analysis(val quad: Quad, val sides: FloatArray, val onFrame: BooleanArray, val chord: Chord?)

    /** The faint edge of a lifted page still reads above this, while the inside of a page stays near 0.02. */
    const val FAINT = .2f

    /**
     * The page aimed at, when the crop also holds a sliver of the facing page cut off by the frame's left or right
     * edge: the crop cut along the page's own inner edge, or null to keep it.
     *
     * All of: a page edge (faint counts, [FAINT]) along at least 70 % of a chord across the crop; the piece it cuts
     * away holds most of a side that is not a page edge (under 35 % at [EDGE]), runs more down than across, and lies
     * at the frame's left or right edge; the piece kept is a plausible page (convex, corners 50-130 degrees in
     * pixels) holding the frame's centre and at least 58 % of the crop. A larger piece cut away is the facing page in
     * view: then the crop is a spread, see [gutter].
     *
     * Measured on the owner's Ace 5 frames of 2026-12-02 and the regression corpora: it fixed the shots with the
     * facing page curled off the frame's edge, and the photographed page; it changed no receipt (a crease or rule
     * across a receipt reads as a faint edge too, but the side cut away is the top or bottom, which the facing page
     * never is), none of the owner's 14 photos, the colour-block set or DocUNet, and one SmartDoc frame (better).
     */
    fun trim(edge: FloatArray, size: Int, quad: Quad, width: Int, height: Int): Quad? {
        val faint = analyze(edge, size, quad, FAINT) ?: return null
        val chord = faint.chord?.takeIf { it.support >= .7f } ?: return null
        val p = quad.points
        val w = width.toFloat()
        val h = height.toFloat()
        val strong = FloatArray(4) { support(edge, size, p[it], p[(it + 1) % 4]) }
        fun facing(k: Int): Boolean {
            val a = p[k]
            val b = p[(k + 1) % 4]
            if (strong[k] >= .35f) return false
            if (abs((b.y - a.y) * h) <= abs((b.x - a.x) * w)) return false
            val m = .08f
            return (a.x <= m && b.x <= m) || (a.x >= 1 - m && b.x >= 1 - m) ||
                min(a.x, 1 - a.x) <= .02f || min(b.x, 1 - b.x) <= .02f
        }
        val (first, second) = pieces(quad, chord)
        val whole = pixelArea(quad, w, h)
        if (whole <= 0f) return null
        // Each piece runs clockwise from one end of the chord to the other; the region cut away runs on from there
        // back to where the piece began.
        class Option(val piece: Piece?, val sa: Int, val fa: Float, val sb: Int, val fb: Float)
        val options =
            listOf(
                Option(first, chord.sideB, chord.b, chord.sideA, chord.a),
                Option(second, chord.sideA, chord.a, chord.sideB, chord.b),
            )
        var best: Quad? = null
        for (option in options) {
            val kept = option.piece ?: continue
            val dropsFacing = (0 until 4).any { facing(it) && held(option.sa, option.fa, option.sb, option.fb, it) >= .7f }
            if (!dropsFacing) continue
            if (!plausible(kept.quad, w, h)) continue
            val share = pixelArea(kept.quad, w, h) / whole
            if (share < .58f) continue
            if (!contains(kept.quad, PointN(.5f, .5f))) continue
            if (best == null || share > pixelArea(best, w, h) / whole) best = kept.quad
        }
        return best
    }

    /**
     * An open spread's gutter from the boundary map: a page edge along at least 70 % of a chord from the crop's top
     * side to its bottom side, between 20 and 80 % across at both ends and leaning at most 35 % of the width, in a
     * crop 1.0-1.9 times as wide as tall (as [SpreadGutter.mark]); "top,bottom" fractions of the width, or null.
     * Curled and lifted books show no shadow in the gutter but a sharp inner page edge. On Commons spreads it found
     * 13 gutters the shadow search missed; on the 649 single sheets, none.
     */
    fun gutter(edge: FloatArray, size: Int, quad: Quad, width: Int, height: Int): String? {
        val strong = analyze(edge, size, quad) ?: return null
        val chord = strong.chord?.takeIf { it.support >= .7f && it.sideA == 0 && it.sideB == 2 } ?: return null
        val top = chord.a
        val bottom = 1 - chord.b
        if (top !in .2f..0.8f || bottom !in .2f..0.8f || abs(top - bottom) > .35f) return null
        val p = quad.points.map { PointN(it.x * width, it.y * height) }
        fun len(a: PointN, b: PointN) = hypot(a.x - b.x, a.y - b.y)
        val down = max(len(p[0], p[3]), len(p[1], p[2]))
        if (down < 1) return null
        val aspect = max(len(p[0], p[1]), len(p[3], p[2])) / down
        if (aspect < 1f || aspect > 1.9f) return null
        return "%.4f,%.4f".format(java.util.Locale.ROOT, top, bottom)
    }

    /** Share of side [s] in the region running clockwise from ([sa], [fa]) to ([sb], [fb]) around the unit square. */
    internal fun held(sa: Int, fa: Float, sb: Int, fb: Float, s: Int): Float {
        if (sa == sb) return 0f
        if (s == sa) return 1 - fa
        if (s == sb) return fb
        var k = sa
        while (true) {
            k = (k + 1) % 4
            if (k == sb) return 0f
            if (k == s) return 1f
        }
    }

    private fun pixelArea(q: Quad, w: Float, h: Float): Float {
        var twice = 0f
        for (i in 0 until 4) {
            val a = q.points[i]
            val b = q.points[(i + 1) % 4]
            twice += a.x * w * b.y * h - b.x * w * a.y * h
        }
        return abs(twice) / 2
    }

    /** Convex, every corner between 50 and 130 degrees, measured in pixels. */
    internal fun plausible(q: Quad, w: Float, h: Float): Boolean {
        var sign = 0
        for (i in 0 until 4) {
            val a = q.points[(i + 3) % 4]
            val b = q.points[i]
            val c = q.points[(i + 1) % 4]
            val ux = (a.x - b.x) * w
            val uy = (a.y - b.y) * h
            val vx = (c.x - b.x) * w
            val vy = (c.y - b.y) * h
            val cross = ux * vy - uy * vx
            val s = if (cross > 0) 1 else if (cross < 0) -1 else 0
            if (s == 0 || (sign != 0 && s != sign)) return false
            sign = s
            val cos = (ux * vx + uy * vy) / max(1e-6f, hypot(ux, uy) * hypot(vx, vy))
            val angle = Math.toDegrees(kotlin.math.acos(cos.coerceIn(-1f, 1f).toDouble()))
            if (angle < 50 || angle > 130) return false
        }
        return true
    }

    private fun contains(q: Quad, p: PointN): Boolean {
        var sign = 0
        for (i in 0 until 4) {
            val a = q.points[i]
            val b = q.points[(i + 1) % 4]
            val cross = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
            val s = if (cross > 0) 1 else if (cross < 0) -1 else 0
            if (s != 0 && sign != 0 && s != sign) return false
            if (s != 0) sign = s
        }
        return true
    }

    fun analyze(edge: FloatArray, size: Int, quad: Quad, cut: Float = EDGE): Analysis? {
        if (edge.size != size * size || !quad.valid()) return null
        val map = Mapping.of(quad) ?: return null
        val corners = listOf(PointN(0f, 0f), PointN(1f, 0f), PointN(1f, 1f), PointN(0f, 1f))
        val sides = FloatArray(4) { support(edge, size, quad.points[it], quad.points[(it + 1) % 4], cut) }
        val onFrame = BooleanArray(4) { frameSide(quad.points[it], quad.points[(it + 1) % 4]) }
        fun at(side: Int, f: Float): PointN {
            val p = corners[side]
            val q = corners[(side + 1) % 4]
            return PointN(p.x + (q.x - p.x) * f, p.y + (q.y - p.y) * f)
        }
        fun score(sa: Int, fa: Float, sb: Int, fb: Float): Float {
            val a = at(sa, fa)
            val b = at(sb, fb)
            // Through the interior: most of the chord at least 6 % from the crop's own sides, so neither a side
            // itself nor a cut-off corner counts.
            var inner = 0
            for (k in 0 until 25) {
                val t = .04f + .92f * k / 24
                val x = a.x + (b.x - a.x) * t
                val y = a.y + (b.y - a.y) * t
                if (min(min(x, 1 - x), min(y, 1 - y)) >= .06f) inner++
            }
            if (inner < 18) return -1f
            return support(edge, size, map.point(a), map.point(b), cut)
        }
        val steps = 24
        var best: Chord? = null
        for (sa in 0 until 4) for (sb in sa + 1 until 4) {
            for (i in 0 until steps) for (j in 0 until steps) {
                val fa = (i + .5f) / steps
                val fb = (j + .5f) / steps
                val s = score(sa, fa, sb, fb)
                if (s > (best?.support ?: 0f)) best = Chord(sa, fa, sb, fb, s)
            }
        }
        // Refine both ends to a quarter of a step.
        best?.let { coarse ->
            var refined = coarse
            for (di in -4..4) for (dj in -4..4) {
                val fa = (coarse.a + di / (4f * steps)).coerceIn(0f, 1f)
                val fb = (coarse.b + dj / (4f * steps)).coerceIn(0f, 1f)
                val s = score(coarse.sideA, fa, coarse.sideB, fb)
                if (s > refined.support) refined = Chord(coarse.sideA, fa, coarse.sideB, fb, s)
            }
            best = refined
        }
        return Analysis(quad, sides, onFrame, best)
    }

    /**
     * The two pieces [chord] cuts [quad] into, each as a quad in photo coordinates (null for a piece that is only a
     * corner), with the original sides each keeps. A piece holding three of the crop's corners is a pentagon; its
     * shorter cut side is dropped and its neighbours extended, which is the page's own corner when the chord ends
     * near the crop's corner.
     */
    class Piece(val quad: Quad, val sides: List<Int>)

    fun pieces(quad: Quad, chord: Chord): Pair<Piece?, Piece?> {
        val map = Mapping.of(quad) ?: return null to null
        val corners = listOf(PointN(0f, 0f), PointN(1f, 0f), PointN(1f, 1f), PointN(0f, 1f))
        fun at(side: Int, f: Float): PointN {
            val p = corners[side]
            val q = corners[(side + 1) % 4]
            return PointN(p.x + (q.x - p.x) * f, p.y + (q.y - p.y) * f)
        }
        val a = map.point(at(chord.sideA, chord.a))
        val b = map.point(at(chord.sideB, chord.b))
        // Clockwise from a to b, then from b to a: the sides each piece touches, with the length it keeps of each.
        fun piece(from: Int, fromF: Float, to: Int, toF: Float): Piece? {
            val touched = ArrayList<Pair<Int, Float>>()
            var s = from
            touched += s to (1 - fromF)
            while (s != to) {
                s = (s + 1) % 4
                touched += s to (if (s == to) toF else 1f)
            }
            if (touched.size < 3) return null
            val kept = if (touched.size == 4) {
                // Pentagon: drop the cut side with the shorter part.
                if (touched.first().second <= touched.last().second) touched.drop(1) else touched.dropLast(1)
            } else touched
            if (kept.size != 3) return null
            val lines = listOf(a to b) + kept.map { (side, _) -> quad.points[side] to quad.points[(side + 1) % 4] }
            // In order around the piece: chord, then its sides clockwise; corners where consecutive lines meet.
            val points = (0 until 4).map { k -> intersect(lines[k], lines[(k + 1) % 4]) ?: return null }
            if (points.any { !it.x.isFinite() || !it.y.isFinite() || it.x < -.05f || it.x > 1.05f || it.y < -.05f || it.y > 1.05f }) return null
            val q = Quad.ordered(points.map { PointN(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f)) })
            return if (q.valid()) Piece(q, kept.map { it.first }) else null
        }
        return piece(chord.sideA, chord.a, chord.sideB, chord.b) to piece(chord.sideB, chord.b, chord.sideA, chord.a)
    }

    private fun intersect(p: Pair<PointN, PointN>, q: Pair<PointN, PointN>): PointN? {
        val (a, b) = p
        val (c, d) = q
        val rx = b.x - a.x
        val ry = b.y - a.y
        val sx = d.x - c.x
        val sy = d.y - c.y
        val den = rx * sy - ry * sx
        if (abs(den) < 1e-7f) return null
        val t = ((c.x - a.x) * sy - (c.y - a.y) * sx) / den
        return PointN(a.x + rx * t, a.y + ry * t)
    }

    /** Both ends of a..b within 2 % of the same border of the photo. */
    fun frameSide(a: PointN, b: PointN, margin: Float = .02f): Boolean =
        (a.x <= margin && b.x <= margin) || (a.x >= 1 - margin && b.x >= 1 - margin) ||
            (a.y <= margin && b.y <= margin) || (a.y >= 1 - margin && b.y >= 1 - margin)

    /** Per sample along a..b (photo-normalised, [samples] evenly from end to end): whether it is on a page edge. */
    fun profile(edge: FloatArray, size: Int, a: PointN, b: PointN, cut: Float = EDGE, samples: Int = 24): BooleanArray {
        val ax = a.x * size - .5f
        val ay = a.y * size - .5f
        val bx = b.x * size - .5f
        val by = b.y * size - .5f
        val length = hypot(bx - ax, by - ay)
        if (length < 2f) return BooleanArray(samples)
        val nx = -(by - ay) / length
        val ny = (bx - ax) / length
        return BooleanArray(samples) { k ->
            val t = (k + .5f) / samples
            val x = ax + (bx - ax) * t
            val y = ay + (by - ay) * t
            var v = 0f
            for (o in -1..1) v = max(v, bilinear(edge, size, x + nx * o, y + ny * o))
            v > cut
        }
    }

    /** Share of a..b (photo-normalised) whose boundary value, at most one cell across, is a page edge. */
    fun support(edge: FloatArray, size: Int, a: PointN, b: PointN, cut: Float = EDGE, samples: Int = 48): Float {
        val ax = a.x * size - .5f
        val ay = a.y * size - .5f
        val bx = b.x * size - .5f
        val by = b.y * size - .5f
        val length = hypot(bx - ax, by - ay)
        if (length < 2f) return 0f
        val nx = -(by - ay) / length
        val ny = (bx - ax) / length
        var hit = 0
        for (k in 0 until samples) {
            val t = .05f + .9f * k / (samples - 1)
            val x = ax + (bx - ax) * t
            val y = ay + (by - ay) * t
            var v = 0f
            for (o in -1..1) v = max(v, bilinear(edge, size, x + nx * o, y + ny * o))
            if (v > cut) hit++
        }
        return hit.toFloat() / samples
    }

    private fun bilinear(m: FloatArray, size: Int, x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, size - 1f)
        val cy = y.coerceIn(0f, size - 1f)
        val x0 = min(size - 2, floor(cx).toInt()).coerceAtLeast(0)
        val y0 = min(size - 2, floor(cy).toInt()).coerceAtLeast(0)
        val fx = cx - x0
        val fy = cy - y0
        val i = y0 * size + x0
        return (m[i] * (1 - fx) + m[i + 1] * fx) * (1 - fy) + (m[i + size] * (1 - fx) + m[i + size + 1] * fx) * fy
    }

    /** The crop's unit square onto the photo (perspective), corners clockwise from top left. */
    class Mapping(private val h: DoubleArray) {
        fun point(u: PointN): PointN {
            val x = u.x.toDouble()
            val y = u.y.toDouble()
            val w = h[6] * x + h[7] * y + 1
            return PointN(((h[0] * x + h[1] * y + h[2]) / w).toFloat(), ((h[3] * x + h[4] * y + h[5]) / w).toFloat())
        }

        companion object {
            fun of(quad: Quad): Mapping? {
                val (x0, y0) = quad.points[0].let { it.x.toDouble() to it.y.toDouble() }
                val (x1, y1) = quad.points[1].let { it.x.toDouble() to it.y.toDouble() }
                val (x2, y2) = quad.points[2].let { it.x.toDouble() to it.y.toDouble() }
                val (x3, y3) = quad.points[3].let { it.x.toDouble() to it.y.toDouble() }
                val dx1 = x1 - x2
                val dx2 = x3 - x2
                val dx3 = x0 - x1 + x2 - x3
                val dy1 = y1 - y2
                val dy2 = y3 - y2
                val dy3 = y0 - y1 + y2 - y3
                val det = dx1 * dy2 - dx2 * dy1
                if (abs(det) < 1e-12) return null
                val g = (dx3 * dy2 - dx2 * dy3) / det
                val h = (dx1 * dy3 - dx3 * dy1) / det
                return Mapping(doubleArrayOf(x1 - x0 + g * x1, x3 - x0 + h * x3, x0, y1 - y0 + g * y1, y3 - y0 + h * y3, y0, g, h))
            }
        }
    }
}
