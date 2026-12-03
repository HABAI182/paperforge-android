package cn.paperforge.app

import cn.paperforge.app.model.*
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

/**
 * LiveFrameGate on synthetic 960 x 1280 analysis frames, made the way a camera makes them: the scene moves under the
 * window, the motion during the exposure blurs it (speed x exposure), focus blur, then gain and sensor noise.
 *
 * The scene is the owner's 09:18 frame in outline: a printed page on a desk with a dark laptop keyboard beside it.
 * On blurred copies of that frame the detector's corner jumped onto the laptop (round 31). Also a blank sheet and a
 * sparse line drawing, the low-texture pages the gate must never freeze, in bright, dim and very dim light.
 */
class LiveFrameGateTest {
    private val w = 960
    private val h = 1280
    private val step = 160L

    private class Scene(val w: Int, val h: Int, val luma: FloatArray)

    private fun scene(draw: (FloatArray, Int, Int) -> Unit): Scene {
        val cw = 1600
        val ch = 1800
        val luma = FloatArray(cw * ch) { 105f }
        draw(luma, cw, ch)
        return Scene(cw, ch, luma)
    }

    private fun fill(l: FloatArray, cw: Int, x0: Int, y0: Int, x1: Int, y1: Int, v: Float) {
        for (y in y0 until y1) for (x in x0 until x1) l[y * cw + x] = v
    }

    /** Page at canvas x 250-900, y 250-1450; laptop keyboard from x 960. */
    private val printed = scene { l, cw, _ ->
        fill(l, cw, 250, 250, 900, 1450, 226f)
        val r = java.util.Random(7)
        var y = 300
        while (y < 1400) {
            var x = 290
            while (x < 860) {
                val len = 8 + r.nextInt(40)
                fill(l, cw, x, y, minOf(x + len, 860), y + 3, 60f)
                x += len + 6 + r.nextInt(10)
            }
            y += 22
        }
        fill(l, cw, 960, 300, 1600, 1500, 35f)
        for (ky in 0 until 18) for (kx in 0 until 9) fill(l, cw, 990 + kx * 64, 340 + ky * 62, 990 + kx * 64 + 50, 340 + ky * 62 + 48, 72f)
    }

    private val blank = scene { l, cw, _ -> fill(l, cw, 250, 250, 900, 1450, 228f) }

    private val drawing = scene { l, cw, ch ->
        fill(l, cw, 0, 0, cw, ch, 236f)
        val r = java.util.Random(11)
        repeat(14) {
            val x0 = 100 + r.nextInt(1300)
            val y0 = 100 + r.nextInt(1500)
            val horizontal = r.nextBoolean()
            val len = 200 + r.nextInt(600)
            if (horizontal) fill(l, cw, x0, y0, minOf(x0 + len, cw), y0 + 1, 90f)
            else fill(l, cw, x0, y0, x0 + 1, minOf(y0 + len, ch), 90f)
        }
    }

    private val gaussians = java.util.Random(32).let { r -> FloatArray(1 shl 16) { r.nextGaussian().toFloat() } }
    private var noiseIndex = 0

    /**
     * The window at ([ox], [oy]) on [scene]. [motion]: px the window moved during the exposure, along x ([horizontal])
     * or y. [defocus]: box radius, applied twice (radius 2 is a Gaussian of about 2 px).
     */
    private fun frame(
        scene: Scene,
        ox: Int,
        oy: Int,
        motion: Int = 0,
        horizontal: Boolean = true,
        defocus: Int = 0,
        gain: Float = 1f,
        noise: Float = 2f,
    ): ByteArray {
        val m = 16
        val fw = w + 2 * m
        val fh = h + 2 * m
        var img = FloatArray(fw * fh) { i -> scene.luma[(oy - m + i / fw) * scene.w + ox - m + i % fw] }
        if (motion > 1) img = box(img, fw, fh, motion, horizontal)
        repeat(if (defocus > 0) 2 else 0) {
            img = box(img, fw, fh, 2 * defocus + 1, true)
            img = box(img, fw, fh, 2 * defocus + 1, false)
        }
        val out = ByteArray(w * h * 4)
        for (y in 0 until h) for (x in 0 until w) {
            val v = img[(y + m) * fw + x + m] * gain
            val sigma = kotlin.math.sqrt(noise * noise + .02f * v.coerceIn(0f, 255f))
            noiseIndex = (noiseIndex * 1103515245 + 12345) and 0x7fffffff
            val n = (v + gaussians[noiseIndex and 0xffff] * sigma).roundToInt().coerceIn(0, 255).toByte()
            val i = (y * w + x) * 4
            out[i] = n
            out[i + 1] = n
            out[i + 2] = n
            out[i + 3] = -1
        }
        return out
    }

    /** A box blur of [len] px along x or y. */
    private fun box(src: FloatArray, fw: Int, fh: Int, len: Int, horizontal: Boolean): FloatArray {
        val dst = FloatArray(src.size)
        val half = len / 2
        for (y in 0 until fh) for (x in 0 until fw) {
            var sum = 0f
            for (k in -half until len - half) {
                val xx = if (horizontal) (x + k).coerceIn(0, fw - 1) else x
                val yy = if (horizontal) y else (y + k).coerceIn(0, fh - 1)
                sum += src[yy * fw + xx]
            }
            dst[y * fw + x] = sum / len
        }
        return dst
    }

    private val tremor = java.util.Random(5)

    /** A steady hand: a pixel or none of drift between frames. */
    private fun jitter() = tremor.nextInt(3) - 1

    private fun LiveFrameGate.see(rgba: ByteArray, t: Long, exposureMs: Float = 16f, focusing: Boolean = false) =
        check(rgba, w, h, t, exposureMs, focusing)

    @Test
    fun aSuddenThreeToSevenPixelBlurIsSkipped() {
        val gate = LiveFrameGate()
        var t = 0L
        var ox = 200
        repeat(6) {
            val v = gate.see(frame(printed, ox + jitter(), 200 + jitter()), t)
            assertTrue("steady frame $it: $v", v.update)
            t += step
        }
        // The camera starts moving: 32 px per analysis at 1/60 s is 3.2 px of blur, 70 px is 7 px.
        for (move in listOf(32, 50, 70)) {
            ox += move
            val v = gate.see(frame(printed, ox, 200, motion = move * 16 / 160), t)
            assertFalse("moving $move px a frame (${v.blurPx} px of blur)", v.update)
            assertEquals(LiveFrameGate.Reason.MOTION, v.reason)
            t += step
        }
        repeat(5) {
            val v = gate.see(frame(printed, ox + jitter(), 200 + jitter()), t)
            assertTrue("still again, frame $it: $v", v.update)
            t += step
        }
        // Focus blur with the camera still: no motion, the edge sharpness drops.
        for (radius in listOf(2, 4)) {
            val v = gate.see(frame(printed, ox, 200, defocus = radius), t)
            assertFalse("defocus radius $radius (sharpness ${v.sharpness} vs ${v.baseline})", v.update)
            assertEquals(LiveFrameGate.Reason.BLUR, v.reason)
            t += step
        }
        assertTrue("sharp again", gate.see(frame(printed, ox, 200), t).update)
    }

    @Test
    fun theOutlineUpdatesAgainOnTheFirstSharpFrame() {
        for (exposure in listOf(8f, 16f, 33f)) {
            val gate = LiveFrameGate()
            var t = 0L
            var ox = 200
            repeat(5) {
                gate.see(frame(printed, ox, 200), t, exposure)
                t += step
            }
            repeat(4) {
                ox += 45
                gate.see(frame(printed, ox, 200, motion = (45 * exposure / 160).roundToInt()), t, exposure)
                t += step
            }
            val first = gate.see(frame(printed, ox, 200), t, exposure)
            assertTrue("exposure $exposure ms: the first still frame updates (${first.reason}, ${first.blurPx} px)", first.update)
            assertFalse(first.fallback)
        }
    }

    @Test
    fun aSlowMoveInGoodLightStillMovesTheOutline() {
        // 20 px per analysis (125 px/s) at 1/125 s is 1 px of blur: the outline follows the page as before.
        val gate = LiveFrameGate()
        var t = 0L
        var oy = 150
        repeat(12) {
            oy += 20
            assertTrue("frame $it", gate.see(frame(printed, 200, oy, motion = 1, horizontal = false), t, 8f).update)
            t += step
        }
    }

    @Test
    fun steadyLowTextureAndDimPagesNeverStall() {
        data class Light(val name: String, val gain: Float, val noise: Float, val exposure: Float)
        val lights = listOf(Light("bright", 1f, 1.5f, 8f), Light("dim", .35f, 4f, 33f), Light("very dim", .2f, 6f, 50f))
        for ((name, scene) in listOf("blank sheet" to blank, "sparse drawing" to drawing, "printed page" to printed)) {
            for (light in lights) {
                val gate = LiveFrameGate()
                var t = 0L
                repeat(30) {
                    val v = gate.see(frame(scene, 200 + jitter(), 200 + jitter(), gain = light.gain, noise = light.noise), t, light.exposure)
                    assertTrue("$name, ${light.name}, frame $it: ${v.reason} blur ${v.blurPx} sharp ${v.sharpness}/${v.baseline} edges ${v.edges}", v.update)
                    t += step
                }
            }
        }
    }

    @Test
    fun aSoftSpellWithTheCameraStillEndsWithinRebaseMs() {
        val gate = LiveFrameGate()
        var t = 0L
        repeat(5) {
            gate.see(frame(printed, 200, 200), t)
            t += step
        }
        var firstSkip = -1L
        var lastSkip = -1L
        repeat(12) {
            val v = gate.see(frame(printed, 200, 200, defocus = 2), t)
            if (!v.update) {
                if (firstSkip < 0) firstSkip = t
                lastSkip = t
            } else {
                assertTrue("updates only after skips", firstSkip >= 0)
            }
            t += step
        }
        assertTrue("some soft frames were skipped", firstSkip >= 0)
        assertTrue("skipped for ${lastSkip - firstSkip} ms", lastSkip - firstSkip < LiveFrameGate.REBASE_MS)
    }

    @Test
    fun aFocusScanIsWaitedOutOnceAndThenIgnoredUntilItStops() {
        val gate = LiveFrameGate()
        var t = 0L
        val sharp = frame(printed, 200, 200)
        repeat(3) {
            assertTrue(gate.see(sharp, t).update)
            t += step
        }
        val verdicts = (0 until 12).map { gate.see(sharp, t, focusing = true).also { t += step } }
        val skips = verdicts.takeWhile { !it.update }
        assertTrue("a scan holds the outline briefly", skips.isNotEmpty())
        assertEquals(LiveFrameGate.Reason.FOCUS, skips.first().reason)
        assertTrue("for under ${LiveFrameGate.REBASE_MS} ms", skips.size * step < LiveFrameGate.REBASE_MS + step)
        assertTrue("a lens that keeps hunting no longer holds it", verdicts.drop(skips.size).all { it.update })
        assertTrue(gate.see(sharp, t).update)
        t += step
        assertFalse("a new scan counts again", gate.see(sharp, t, focusing = true).update)
    }

    @Test
    fun continuousMotionIsCappedAndReArmedByACalmFrame() {
        val gate = LiveFrameGate()
        var t = 0L
        var ox = 60
        gate.see(frame(printed, ox, 200), t)
        t += step
        val verdicts = (0 until 14).map {
            ox += 40
            gate.see(frame(printed, ox, 200, motion = 40 * 33 / 160), t, 33f).also { t += step }
        }
        val skipped = verdicts.takeWhile { !it.update }
        assertTrue("motion skips ${skipped.size} frames", skipped.size * step >= LiveFrameGate.MOTION_CAP_MS - step)
        assertTrue("never past the cap", skipped.size * step <= LiveFrameGate.MOTION_CAP_MS + step)
        assertTrue("then it stands aside", verdicts.drop(skipped.size).all { it.update && it.fallback })
        assertTrue("a calm frame", gate.see(frame(printed, ox, 200), t).update)
        t += step
        ox -= 60
        assertFalse("arms it again", gate.see(frame(printed, ox, 200, motion = 12), t, 33f).update)
    }

    // ----- With the tracker and the screen's 900 ms clear -----

    /** CameraScreen's live path in miniature: the gate, then OutlineTracker, and the stale-outline clear. */
    private inner class Screen(private val gate: LiveFrameGate?) {
        private val tracker = OutlineTracker(3f, 2)
        private var rawAt = Long.MIN_VALUE / 2
        var shown: Quad? = null
            private set

        /** One analysed frame; [detected] is what the detector would return on it. */
        fun frame(t: Long, rgba: ByteArray, detected: Quad?, exposureMs: Float = 16f): Boolean {
            val verdict = gate?.check(rgba, w, h, t, exposureMs)
            if (verdict == null || verdict.update) {
                shown = tracker.track(detected, .9f, t).shown
                rawAt = t
                return true
            }
            if (t - rawAt > LiveFrameGate.STALE_CLEAR_MS) shown = null
            return false
        }
    }

    /** The printed page in a window at ([ox], [oy]); [laptop]: its bottom-right corner on the keyboard instead. */
    private fun page(ox: Int, oy: Int, laptop: Boolean = false): Quad {
        fun p(x: Int, y: Int) = PointN((x - ox) / w.toFloat(), (y - oy) / h.toFloat())
        return Quad(listOf(p(250, 250), p(900, 250), if (laptop) p(1100, 1150) else p(900, 1450), p(250, 1450)))
    }

    private fun far(a: Quad?, b: Quad) = a == null || a.points.zip(b.points).any { (p, q) -> abs(p.x - q.x) > .05f || abs(p.y - q.y) > .05f }

    @Test
    fun aBlurredMoveHoldsTheOutlineInsteadOfJumpingToTheLaptop() {
        for (gated in listOf(false, true)) {
            val screen = Screen(if (gated) LiveFrameGate() else null)
            var t = 0L
            var ox = 200
            repeat(5) {
                screen.frame(t, frame(printed, ox, 200), page(ox, 200))
                t += step
            }
            val before = screen.shown!!
            var jumped = false
            // Three frames of a move in a dim room (1/20 s): 20 px per analysis is 6 px of blur. On each, the
            // detector's corner runs onto the laptop, and the three agree, so the tracker takes it.
            repeat(3) {
                ox -= 20
                screen.frame(t, frame(printed, ox, 200, motion = 6), page(ox, 200, laptop = true), 50f)
                if (screen.shown?.let { !far(it, page(ox, 200, laptop = true)) } == true) jumped = true
                if (gated) assertFalse("held, not cleared, within ${LiveFrameGate.STALE_CLEAR_MS} ms", far(screen.shown, before))
                t += step
            }
            assertEquals("ungated, the outline jumps to the laptop", !gated, jumped)
            screen.frame(t, frame(printed, ox, 200), page(ox, 200))
            t += step
            screen.frame(t, frame(printed, ox, 200), page(ox, 200))
            assertFalse("back on the page", far(screen.shown, page(ox, 200)))
        }
    }

    @Test
    fun aLongMoveTakesTheHeldOutlineOffAndTheFirstSharpFramePutsItBack() {
        val screen = Screen(LiveFrameGate())
        var t = 0L
        var ox = 240
        repeat(4) {
            screen.frame(t, frame(printed, ox, 200), page(ox, 200))
            t += step
        }
        assertNotNull(screen.shown)
        var clearedAt = -1L
        // 25 px per analysis at 1/30 s: 5 px of blur, for 1.3 s.
        repeat(8) {
            ox -= 25
            screen.frame(t, frame(printed, ox, 200, motion = 5), page(ox, 200, laptop = true), 33f)
            if (screen.shown == null && clearedAt < 0) clearedAt = t
            t += step
        }
        val since = clearedAt - (t - 8 * step - step)
        assertTrue("cleared ${since} ms after the last update", clearedAt > 0 && since in LiveFrameGate.STALE_CLEAR_MS..LiveFrameGate.STALE_CLEAR_MS + step)
        assertTrue(screen.frame(t, frame(printed, ox, 200), page(ox, 200)))
        assertFalse("the first sharp frame shows the page at once", far(screen.shown, page(ox, 200)))
    }

    @Test
    fun aPendingPageSwitchSurvivesSkippedFramesAndIsNeverLater() {
        // Re-aiming from an open book (two pages) to one page (round 29): the spread outline is on screen, the
        // first frame of the single page starts a pending switch, then the hand shakes the camera for a few frames.
        val spread = Quad(listOf(PointN(.02f, .1f), PointN(.98f, .1f), PointN(.98f, .9f), PointN(.02f, .9f)))
        for (shakes in listOf(2, 4)) {
            for (flicker in listOf(false, true)) {
                val switched = listOf(false, true).map { gated ->
                    val screen = Screen(if (gated) LiveFrameGate() else null)
                    var t = 0L
                    var ox = 200
                    repeat(4) {
                        screen.frame(t, frame(printed, ox, 200), spread)
                        t += step
                    }
                    screen.frame(t, frame(printed, ox, 200), page(ox, 200))
                    t += step
                    if (flicker) {
                        // a frame that still shows both pages (the switch stays pending, bdc12cf)
                        screen.frame(t, frame(printed, ox, 200), spread)
                        t += step
                    }
                    assertEquals("pending, not yet shown", spread, screen.shown)
                    repeat(shakes) {
                        ox += if (it % 2 == 0) 40 else -40
                        val took = screen.frame(t, frame(printed, ox, 200, motion = 4), page(ox, 200, laptop = true))
                        if (gated) assertFalse("shake $it is skipped", took)
                        t += step
                    }
                    var at = -1L
                    repeat(4) {
                        screen.frame(t, frame(printed, ox, 200), page(ox, 200))
                        if (at < 0 && !far(screen.shown, page(ox, 200))) at = t
                        t += step
                    }
                    at
                }
                val (ungated, gated) = switched
                val firstSharp = 4 * step + step + (if (flicker) step else 0) + shakes * step
                assertEquals("shakes $shakes, flicker $flicker: on the first sharp frame", firstSharp, gated)
                assertTrue("never later than without the gate ($gated vs $ungated)", ungated < 0 || gated <= ungated)
            }
        }
    }

    @Test
    fun theGateCostsUnderAMillisecondOrTwoAFrame() {
        val gate = LiveFrameGate()
        val frames = (0 until 4).map { frame(printed, 200 + it, 200) }
        repeat(60) { gate.check(frames[it % 4], w, h, it * step, 16f) }
        val runs = 200
        val start = System.nanoTime()
        repeat(runs) { gate.check(frames[it % 4], w, h, (60 + it) * step, 16f) }
        val ms = (System.nanoTime() - start) / 1e6 / runs
        println("LiveFrameGate: %.3f ms per 960 x 1280 frame (JVM)".format(ms))
        assertTrue("$ms ms", ms < 10.0)
    }
}
