package cn.paperforge.app.model

import kotlin.math.abs

/**
 * 扫描文档 mode, an open book or notebook in view: which page to keep. The camera shows a chip, 只要这一页 / 两页都要,
 * whenever the live outline is an open spread (the detector's strict gutter mark, "top,bottom" as fractions of the
 * crop's width). It is preselected by aim: the page the frame centre is on, or both pages when the centre is within
 * [MARGIN] of the gutter. Nothing is cut by a guess: the captured photo is split only where its gutter is certain,
 * as in 书本 mode, and otherwise kept whole for the editor's split.
 *
 * On real photos the strict mark also fired on 2 of 649 single sheets (a printed column rule, a colour band), and
 * a silent cut would have split them; the chip shows the choice before anything is cut, and 两页都要 undoes it.
 */
object SpreadPick {
    const val PAGE = "PAGE"
    const val BOTH = "BOTH"
    const val LEFT = "LEFT"
    const val RIGHT = "RIGHT"

    /** A frame centre closer to the gutter than this share of the spread's width keeps both pages by default. */
    const val MARGIN = .06f

    /**
     * A spread seen live: its two pages, the page aimed at ([LEFT]/[RIGHT], null at the gutter) and the centre's side.
     * [sure]: the strict gutter mark. An offered gutter (SpreadGutter.offer, which also fired on a few single sheets)
     * shows the chip with 两页都要 preselected, so nothing changes unless the user asks for one page.
     */
    data class Live(val spread: Quad, val left: Quad, val right: Quad, val aimed: String?, val centreSide: String, val sure: Boolean = true)

    /** What the camera last saw, so a frame that misses the mark can reuse it while the outline stays put. */
    data class Seen(val gutter: String, val sure: Boolean, val quad: Quad, val at: Long)

    /** [spread] cut at [gutter] ("top,bottom"), aimed from the frame centre (.5, .5); null if either is unusable. */
    fun of(spread: Quad, gutter: String, margin: Float = MARGIN, sure: Boolean = true): Live? {
        val parts = gutter.split(',').mapNotNull { it.trim().toFloatOrNull() }
        if (parts.size != 2 || parts.any { it !in .05f..0.95f }) return null
        val (t, b) = parts
        val q = spread.points
        fun at(a: PointN, z: PointN, f: Float) = PointN(a.x + (z.x - a.x) * f, a.y + (z.y - a.y) * f)
        val top = at(q[0], q[1], t)
        val bottom = at(q[3], q[2], b)
        val left = Quad(listOf(q[0], top, bottom, q[3]))
        val right = Quad(listOf(top, q[1], q[2], bottom))
        if (!left.valid() || !right.valid()) return null
        val u = unit(spread, PointN(.5f, .5f)) ?: return null
        val d = u.x - (t + (b - t) * u.y)
        val side = if (d < 0) LEFT else RIGHT
        val inside = u.x in 0f..1f && u.y in 0f..1f
        return Live(spread, left, right, side.takeIf { inside && abs(d) >= margin }, side, sure)
    }

    /** [LEFT], [RIGHT] or [BOTH] for a [choice] of [PAGE], [BOTH] or none yet (then by aim). */
    fun effective(live: Live, choice: String?): String =
        when (choice) {
            BOTH -> BOTH
            PAGE -> live.aimed ?: live.centreSide
            else -> if (live.sure) live.aimed ?: BOTH else BOTH
        }

    /** The outline the viewfinder shows and a capture uses as its reference. */
    fun shown(live: Live, choice: String?): Quad =
        when (effective(live, choice)) {
            LEFT -> live.left
            RIGHT -> live.right
            else -> live.spread
        }

    /** The page a capture keeps ([LEFT]/[RIGHT]), or null to keep the whole spread. */
    fun capture(live: Live, choice: String?): String? = effective(live, choice).takeIf { it != BOTH }

    /** Where [p] lies in [quad]'s own unit square (corners clockwise from top left), by the inverse perspective map. */
    fun unit(quad: Quad, p: PointN): PointN? {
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
        // square -> quad: [a b c; d e f; g h 1]
        val a = x1 - x0 + g * x1
        val b = x3 - x0 + h * x3
        val c = x0
        val d = y1 - y0 + g * y1
        val e = y3 - y0 + h * y3
        val f = y0
        // Its inverse (adjugate; the scale cancels).
        val A = e - f * h
        val B = c * h - b
        val C = b * f - c * e
        val D = f * g - d
        val E = a - c * g
        val F = c * d - a * f
        val G = d * h - e * g
        val H = b * g - a * h
        val I = a * e - b * d
        val x = p.x.toDouble()
        val y = p.y.toDouble()
        val w = G * x + H * y + I
        if (abs(w) < 1e-12) return null
        return PointN(((A * x + B * y + C) / w).toFloat(), ((D * x + E * y + F) / w).toFloat())
    }
}
