package cn.paperforge.app

import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.paperforge.app.imaging.PageBoundary
import cn.paperforge.app.imaging.ScanProcessor
import cn.paperforge.app.model.PointN
import cn.paperforge.app.model.Quad
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.imgproc.Imgproc

/**
 * The owner's Ace 5 test of 2026-12-02: an open notebook in 扫描文档 mode, tilted and with the facing page lifted
 * and curled. Five live frames (the viewfinder from the owner's screenshots, the app's overlay painted out) and the
 * photo taken in shot 1. Like the edge-ink repro page they are private and not committed: the test APK packages a
 * copy from the acceptance workspace (work/round30/shots).
 *
 * Expected outlines are the desktop runner's (the same detector sources and network) after the PageBoundary fix:
 * shots 4 and 5 and the photo lock onto the complete right page instead of reaching for the cut-off left page; shot
 * 3 keeps the right page it already found. Shots 1 and 2 are kept as the whole visible spread: in these frames the
 * gutter shows neither a shadow nor an edge in the network's boundary map (known open; the photo of shot 1 does show
 * it and is cut). They are held to that outline so a change to them is seen.
 *
 * Frame 6 (the screenshot at 09:18): an engineering-drawing workbook next to a laptop, its facing page flipped up
 * at the top of the frame. Taken from the attached copy of the screenshot (909 x 2000, scaled to the phone's
 * 1264 x 2780). Held to today's outline like frames 1 and 2: the boundary map draws this page's left, right and
 * bottom edges but not the fold to the flipped page (support 0.04 along it at the faint cut), so there is no line
 * to cut along.
 */
@RunWith(AndroidJUnit4::class)
class Ace5OpenBookTest {
    private val context = ApplicationProvider.getApplicationContext<PaperForgeApp>()

    private fun q(vararg xy: Float) = Quad(List(4) { PointN(xy[2 * it], xy[2 * it + 1]) })

    private val expected =
        linkedMapOf(
            "frame1.jpg" to (q(.2308f, 0f, .9161f, .4728f, .5699f, .9416f, 0f, .5985f) to false),
            "frame2.jpg" to (q(.0045f, .0112f, .9768f, .3918f, .6262f, .9006f, .007f, .5371f) to false),
            "frame3.jpg" to (q(.3226f, .328f, .736f, .2219f, .9852f, .8027f, .2672f, .866f) to false),
            "frame4.jpg" to (q(.3695f, .2188f, .9923f, .3127f, 1f, .8311f, .0373f, .7865f) to true),
            "frame5.jpg" to (q(.3401f, .3359f, .9967f, .3466f, .9751f, .8311f, .0954f, .7969f) to true),
            "capture1-upright.jpg" to (q(.0462f, .5964f, .581f, .2051f, .9421f, .3883f, .5448f, .8936f) to true),
            "frame6.jpg" to (q(.2747f, .0637f, .6668f, .0027f, .4919f, .9107f, .2526f, .9259f) to false),
        )

    private fun iou(a: Quad, b: Quad, w: Int, h: Int): Double {
        fun poly(q: Quad) = MatOfPoint2f(*q.points.map { Point(it.x * w.toDouble(), it.y * h.toDouble()) }.toTypedArray())
        val pa = poly(Quad.ordered(a.points))
        val pb = poly(Quad.ordered(b.points))
        val out = Mat()
        try {
            val inter = Imgproc.intersectConvexConvex(pa, pb, out, true).toDouble()
            val union = Imgproc.contourArea(pa) + Imgproc.contourArea(pb) - inter
            return if (union > 0) inter / union else 0.0
        } finally {
            pa.release()
            pb.release()
            out.release()
        }
    }

    @Test
    fun openNotebookFramesLockOntoTheAimedPage() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val rows = JSONArray()
        val failures = mutableListOf<String>()
        for ((name, pair) in expected) {
            val (want, trimmed) = pair
            val bitmap = assets.open("ace5-1202/$name").use { BitmapFactory.decodeStream(it) }
            assertNotNull("fixture $name is packaged", bitmap)
            val rgba = Mat()
            try {
                Utils.bitmapToMat(bitmap, rgba)
                // The live outline's own path (CameraScreen → EdgeQuad.liveSteady → ScanProcessor.detectFrame).
                val found = ScanProcessor.detectFrame(rgba)
                val quad = found.quad
                val score = quad?.let { iou(it, want, rgba.cols(), rgba.rows()) } ?: 0.0
                rows.put(
                    JSONObject()
                        .put("file", name)
                        .put("method", found.method)
                        .put("iou", score)
                        .put("quad", quad?.let { JSONArray(it.points.flatMap { p -> listOf(p.x.toDouble(), p.y.toDouble()) }) } ?: JSONObject.NULL)
                )
                if (score < .85) failures += "$name: overlap %.3f with the expected outline (%s)".format(score, found.method)
                if (trimmed && !found.method.contains(PageBoundary.VERSION)) failures += "$name: not cut to the page (${found.method})"
            } finally {
                rgba.release()
                bitmap.recycle()
            }
        }
        File(context.getExternalFilesDir(null), "ace5-open-book.json").writeText(rows.toString(1))
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
