package cn.paperforge.app.model

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Whether a live analysis frame may move the outline on screen.
 *
 * A blurred preview frame can move the outline a long way. On the owner's 09:18 Ace 5 frame (2026-12-02), blurred
 * copies of the frame took the page mask across the desk, and the outline's corner jumped onto the laptop beside the
 * page. A frame the camera blurred is skipped, so the outline on screen stays where the last sharp frame put it. The
 * gate never looks at the detector's result, and photos are still detected in full, as before.
 *
 * Two signals, both from the analysis frame's own pixels, on a sparse grid:
 * - **Motion:** how far the picture moved since the last analysed frame, from column and row profiles 2 px apart.
 *   Column and row pairs are averaged, so a 1-px line can't flicker in and out with the hand's tremor.
 *   That speed times the exposure time is the blur the motion put into this frame, in pixels of a 1280-px frame. It
 *   needs no texture: a blank sheet on a desk has its own border. [BLUR_PX] or more skips the frame.
 * - **Sharpness:** at real edges only (an 8-px step of at least [EDGE_T] grey levels), the 1-px gradient energy
 *   summed across the step over the step's own energy: about one over the edge's width in pixels, whatever its pixel
 *   phase. It is compared with the median of the last calm frames, not with a fixed level, so a dim room or a
 *   soft lens sets its own level. Under [BLUR_DROP] of that median skips the frame. Flat paper, sparse drawings and
 *   noise-dominated dim frames have fewer than [MIN_EDGES] edge points: no evidence, never skipped for sharpness.
 * - The camera's own autofocus scan, when the session reports it, counts like a sharpness drop.
 *
 * It never stalls the outline:
 * - **After a move,** the sharpness level is learned again from the next calm frames, so a page with softer print
 *   is not judged by the last one.
 * - **Still but soft:** soft or focusing frames at a calm camera are skipped for at most [REBASE_MS]. If the softness
 *   lasts that long, it is taken as the scene's own level and the outline updates again.
 * - **Moving:** a run of motion skips is capped at [MOTION_CAP_MS]. The gate then stands aside until a calm frame
 *   arms it again.
 *
 * How it works with the screen's other rules:
 * - A skipped frame does not count as fresh, so the screen's [STALE_CLEAR_MS] rule takes a held outline off when the
 *   camera keeps moving.
 * - A skipped frame is not given to [OutlineTracker] at all. A pending page switch keeps its own 1.5 s window, and
 *   the tracker treats frames more than 600 ms apart as a fresh start: after a long move, the first sharp frame shows
 *   its outline at once.
 */
class LiveFrameGate {
    enum class Reason { MOTION, BLUR, FOCUS }

    data class Verdict(
        /** Whether this frame may update the outline. */
        val update: Boolean,
        /** Why it was skipped, or why an unsure frame was let through ([fallback]). */
        val reason: Reason?,
        /** Motion blur in this frame, px of a 1280-px frame; 0 without a previous frame to compare. */
        val blurPx: Float,
        /** The edge sharpness, and its calm-frame median (0 while there is none). */
        val sharpness: Float,
        val baseline: Float,
        val edges: Int,
        /** The profiles did not match at any shift: the view changed more than a move explains. */
        val lost: Boolean,
        /** An unsure frame let through: the soft level taken as the scene's own, or the motion cap. */
        val fallback: Boolean = false,
    )

    private var prevCols: FloatArray? = null
    private var prevRows: FloatArray? = null
    private var prevTime = 0L
    private var epoch: Long? = null
    private val base = ArrayDeque<Float>()
    private var skipSince: Long? = null
    private var softSince: Long? = null
    private var aside = false
    private var focusAside = false

    /**
     * [rgba]: the frame as the analyser copied it, 4 bytes a pixel, rows packed, [width] x [height] (any rotation;
     * the same for every frame of one [viewport]). [timeMs]: the frame's sensor time. [exposureMs]: its exposure time
     * when the session reports it. [focusing]: the session reports an autofocus scan.
     */
    @Synchronized
    fun check(
        rgba: ByteArray,
        width: Int,
        height: Int,
        timeMs: Long,
        exposureMs: Float? = null,
        focusing: Boolean = false,
        viewport: Long = 0,
    ): Verdict {
        require(rgba.size >= width * height * 4) { "Frame smaller than $width x $height" }
        if (epoch != viewport) {
            reset()
            epoch = viewport
        }
        val (sharpness, edges) = edgeSharpness(rgba, width, height)
        val cols = columnProfile(rgba, width, height)
        val rows = rowProfile(rgba, width, height)
        var blurPx = 0f
        var lost = false
        val previousCols = prevCols
        val previousRows = prevRows
        val dt = timeMs - prevTime
        if (previousCols != null && previousRows != null && dt in 1..MAX_GAP_MS &&
            previousCols.size == cols.size && previousRows.size == rows.size) {
            val sx = bestShift(previousCols, cols)
            val sy = bestShift(previousRows, rows)
            // A faint profile (a sparse drawing in dim light) is mostly noise: its match, or failure to match, is no
            // evidence of motion either way.
            val mx = if (sx.spread >= LOST_SD) sx.shift else 0f
            val my = if (sy.spread >= LOST_SD) sy.shift else 0f
            if ((sx.spread >= LOST_SD && sx.cost > LOST) || (sy.spread >= LOST_SD && sy.cost > LOST)) lost = true
            val scale = 1280f / max(width, height)
            val speed = hypot(mx * PROFILE_STEP, my * PROFILE_STEP) * scale / dt
            blurPx = speed * (exposureMs?.takeIf { it.isFinite() && it > 0f } ?: FALLBACK_EXPOSURE_MS)
        }
        prevCols = cols
        prevRows = rows
        prevTime = timeMs
        val moving = lost || blurPx >= BLUR_PX
        val baseline =
            if (base.size < 3) 0f
            else base.sorted().let { s -> if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }
        val soft = edges >= MIN_EDGES && baseline > 0f && sharpness < BLUR_DROP * baseline
        val calm = !moving && blurPx < STEADY_PX
        // A lens that keeps hunting (a dim, plain page) would otherwise hold the outline back every REBASE_MS: once
        // its scan has been waited out, it no longer counts until it stops.
        if (!focusing) focusAside = false
        val reason = when {
            moving -> Reason.MOTION
            soft -> Reason.BLUR
            focusing && !focusAside -> Reason.FOCUS
            else -> null
        }
        fun verdict(update: Boolean, fallback: Boolean = false) =
            Verdict(update, reason, blurPx, sharpness, baseline, edges, lost, fallback)
        if (reason == null) {
            skipSince = null
            softSince = null
            aside = false
            // A soft frame that stayed above the cut doesn't pull the level down.
            if (edges >= MIN_EDGES && calm && (baseline == 0f || sharpness >= LEARN * baseline)) {
                base.addLast(sharpness)
                while (base.size > HISTORY) base.removeFirst()
            }
            return verdict(true)
        }
        val since = skipSince ?: timeMs.also { skipSince = it }
        if (moving) {
            softSince = null
            // The view may change with the move: its sharpness is learned again from the next calm frames.
            base.clear()
            if (aside || timeMs - since >= MOTION_CAP_MS) {
                aside = true
                return verdict(true, fallback = true)
            }
            return verdict(false)
        }
        val softFrom = softSince ?: timeMs.also { softSince = it }
        if (timeMs - softFrom >= REBASE_MS) {
            // Still soft with the camera still: this is the scene's own sharpness now.
            if (reason == Reason.FOCUS) focusAside = true
            base.clear()
            if (edges >= MIN_EDGES) base.addLast(sharpness)
            skipSince = null
            softSince = null
            return verdict(true, fallback = true)
        }
        return verdict(false)
    }

    @Synchronized
    fun reset() {
        prevCols = null
        prevRows = null
        prevTime = 0L
        epoch = null
        base.clear()
        skipSince = null
        softSince = null
        aside = false
        focusAside = false
    }

    private class Shift(val shift: Float, val cost: Float, val flat: Boolean, val spread: Float = 0f)

    companion object {
        /** A [SCALE]-px step of this many grey levels is an edge (a contrast, not a sharpness). */
        const val EDGE_T = 24
        /** Edge points needed before sharpness counts as evidence. */
        const val MIN_EDGES = 100
        /** Skipped under this share of the calm-frame median. */
        const val BLUR_DROP = .75f
        /** A calm frame sets the level only within this share of it, so a soft frame above the cut doesn't lower it. */
        const val LEARN = .9f
        /** The coarse step the 1-px gradient is compared with. */
        const val SCALE = 8
        /** Motion blur, px of a 1280-px frame, that skips a frame. */
        const val BLUR_PX = 3f
        /** Motion blur under which a frame is calm enough to set the sharpness level. */
        const val STEADY_PX = 1.5f
        /** Soft frames at a still camera are skipped this long at most. */
        const val REBASE_MS = 600L
        /** A run of motion skips is capped here. */
        const val MOTION_CAP_MS = 1500L
        /** Frames further apart than this are not compared. */
        const val MAX_GAP_MS = 400L
        /** Profile samples searched each way (2 px each, so 160 px). */
        const val SEARCH = 80
        /** Normalised profile difference above which nothing matched. */
        const val LOST = .6f
        /** Grey levels of profile variation needed before its match, or failure to match ([LOST]), counts. */
        const val LOST_SD = 6f
        const val HISTORY = 5
        /** Exposure assumed when the session doesn't report one: 1/30 s, a dim room's. */
        const val FALLBACK_EXPOSURE_MS = 33f
        /** The screen takes an outline off after this long without an analysed frame (CameraScreen). */
        const val STALE_CLEAR_MS = 900L
        private const val PROFILE_STEP = 2
        /** The edge grid: every 8th row, every 4th column. */
        private const val ROW_STEP = 8
        private const val COL_STEP = 4
        /** Matches within this (normalised) of the best count as equally good; the smallest move among them wins. */
        private const val TIE = .05f

        /** The green byte: one read a pixel, and most of a camera's luma. */
        private fun luma(rgba: ByteArray, i: Int): Int = rgba[i + 1].toInt() and 0xff

        /** Sharpness at edges (see the class comment) and the number of edge points. */
        fun edgeSharpness(rgba: ByteArray, width: Int, height: Int): Pair<Float, Int> {
            var fine = 0L
            var coarse = 0L
            var count = 0
            val t2 = EDGE_T * EDGE_T
            val stride = width * 4
            var y = SCALE
            while (y < height - SCALE) {
                val row = y * stride
                var x = SCALE
                while (x < width - SCALE) {
                    val i = row + x * 4
                    val c = luma(rgba, i)
                    val dxs = luma(rgba, i + 4 * SCALE) - c
                    val dys = luma(rgba, i + SCALE * stride) - c
                    val g = dxs * dxs + dys * dys
                    if (g >= t2) {
                        // Every 1-px step across the span, so the edge's pixel phase doesn't matter.
                        var a = c
                        var b = c
                        for (k in 1..SCALE) {
                            val nx = luma(rgba, i + 4 * k)
                            val ny = luma(rgba, i + k * stride)
                            fine += (nx - a) * (nx - a) + (ny - b) * (ny - b)
                            a = nx
                            b = ny
                        }
                        coarse += g
                        count++
                    }
                    x += COL_STEP
                }
                y += ROW_STEP
            }
            return (if (count == 0) 0f else fine.toFloat() / coarse) to count
        }

        /**
         * Mean luma of every 16th row, over column pairs (2k, 2k + 1): a 1-px line falls in one bin whatever its
         * pixel phase, so a still camera's tremor doesn't read as a jump.
         */
        fun columnProfile(rgba: ByteArray, width: Int, height: Int): FloatArray {
            val n = width / 2
            val sums = LongArray(n)
            var rows = 0
            var y = 0
            while (y < height) {
                val row = y * width * 4
                for (k in 0 until n) sums[k] += (luma(rgba, row + k * 8) + luma(rgba, row + k * 8 + 4)).toLong()
                rows++
                y += 16
            }
            return FloatArray(n) { sums[it].toFloat() / (2 * rows) }
        }

        /** Mean luma of every 16th column, over row pairs (2k, 2k + 1). */
        fun rowProfile(rgba: ByteArray, width: Int, height: Int): FloatArray {
            val n = height / 2
            val cols = (width + 15) / 16
            val stride = width * 4
            return FloatArray(n) { k ->
                val row = k * 2 * stride
                var sum = 0L
                var x = 0
                while (x < width) {
                    sum += luma(rgba, row + x * 4) + luma(rgba, row + stride + x * 4)
                    x += 16
                }
                sum.toFloat() / (2 * cols)
            }
        }

        private fun spread(p: FloatArray): Float {
            val mean = p.average().toFloat()
            var v = 0.0
            for (x in p) v += ((x - mean) * (x - mean)).toDouble()
            return sqrt(v / p.size).toFloat()
        }

        private fun normalised(p: FloatArray): FloatArray? {
            val mean = p.average().toFloat()
            val sd = spread(p)
            if (sd < 1f) return null
            return FloatArray(p.size) { (p[it] - mean) / sd }
        }

        /** The shift s, in samples, with b[i + s] matching a[i]; its mean absolute difference; flat profiles; the
         *  smaller profile's spread in grey levels. */
        private fun bestShift(a: FloatArray, b: FloatArray): Shift {
            val na = normalised(a) ?: return Shift(0f, 0f, true)
            val nb = normalised(b) ?: return Shift(0f, 0f, true)
            val n = na.size
            val costs = FloatArray(2 * SEARCH + 1) { Float.POSITIVE_INFINITY }
            for (k in costs.indices) {
                val s = k - SEARCH
                val lo = max(0, -s)
                val hi = min(n, n - s)
                if (hi - lo < n / 2) continue
                var sum = 0f
                for (i in lo until hi) sum += abs(na[i] - nb[i + s])
                costs[k] = sum / (hi - lo)
            }
            var best = 0
            for (k in costs.indices) if (costs[k] < costs[best]) best = k
            // Of the matches about as good as the best, the smallest move: a page of evenly spaced lines matches a
            // line further on too. When it is unclear, no motion is assumed, which never holds the outline back.
            // Only the bottom of each dip counts, so the pick is never on the slope of the real one.
            val limit = costs[best] + TIE
            var near = best
            for (k in costs.indices) {
                val bottom = (k == 0 || costs[k] <= costs[k - 1]) && (k == costs.size - 1 || costs[k] <= costs[k + 1])
                if (costs[k] <= limit && bottom && abs(k - SEARCH) < abs(near - SEARCH)) near = k
            }
            best = near
            val c0 = costs[best]
            var frac = 0f
            if (best > 0 && best < costs.size - 1 && costs[best - 1].isFinite() && costs[best + 1].isFinite()) {
                val d = costs[best - 1] - 2 * c0 + costs[best + 1]
                if (d > 0f) frac = .5f * (costs[best - 1] - costs[best + 1]) / d
            }
            return Shift(best - SEARCH + frac, c0, false, min(spread(a), spread(b)))
        }
    }
}
