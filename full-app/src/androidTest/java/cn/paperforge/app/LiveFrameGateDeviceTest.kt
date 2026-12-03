package cn.paperforge.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.paperforge.app.model.LiveFrameGate
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The live outline gate on the device's own runtime, on the owner's 09:18 Ace 5 frame (frame 6, packaged with the
 * open-book fixtures): the frame as captured keeps updating the outline, a blurred copy of it is skipped, and the cost
 * per 960 x 1280 analysis frame is logged (tag LiveFrameGate).
 */
@RunWith(AndroidJUnit4::class)
class LiveFrameGateDeviceTest {
    private fun rgba(bitmap: Bitmap): ByteArray {
        val buffer = ByteBuffer.allocate(bitmap.byteCount)
        bitmap.copyPixelsToBuffer(buffer)
        return buffer.array()
    }

    @Test
    fun frameSixSharpUpdatesBlurredIsSkippedAndTheCostIsLogged() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val source = assets.open("ace5-1202/frame6.jpg").use { BitmapFactory.decodeStream(it) }
        val sharp = Bitmap.createScaledBitmap(source, 960, 1280, true).copy(Bitmap.Config.ARGB_8888, false)
        // About a 4 px blur: down to a quarter and back up, filtered.
        val blurred =
            Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(sharp, 240, 320, true), 960, 1280, true)
                .copy(Bitmap.Config.ARGB_8888, false)
        val frame = rgba(sharp)
        val soft = rgba(blurred)
        val gate = LiveFrameGate()
        var t = 0L
        repeat(5) {
            assertTrue("sharp frame $it", gate.check(frame, 960, 1280, t, 16f).update)
            t += 160
        }
        val skipped = gate.check(soft, 960, 1280, t, 16f)
        t += 160
        assertFalse("the blurred copy is skipped (${skipped.sharpness} vs ${skipped.baseline})", skipped.update)
        assertEquals(LiveFrameGate.Reason.BLUR, skipped.reason)
        assertTrue("sharp again", gate.check(frame, 960, 1280, t, 16f).update)
        t += 160
        repeat(30) { gate.check(frame, 960, 1280, t + it * 160L, 16f) }
        t += 30 * 160
        val runs = 200
        val start = System.nanoTime()
        repeat(runs) { gate.check(frame, 960, 1280, t + it * 160L, 16f) }
        val ms = (System.nanoTime() - start) / 1e6 / runs
        Log.i("LiveFrameGate", "LiveFrameGate device: %.3f ms per 960 x 1280 frame (frame 6, %d runs)".format(ms, runs))
        assertTrue("$ms ms a frame", ms < 8.0)
    }
}
