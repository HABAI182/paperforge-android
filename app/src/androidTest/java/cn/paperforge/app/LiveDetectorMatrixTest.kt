package cn.paperforge.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import cn.paperforge.app.imaging.ScanProcessor
import cn.paperforge.app.model.OutlineTracker
import cn.paperforge.app.model.PointN
import cn.paperforge.app.model.Quad
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.imgproc.Imgproc

/**
 * Every paper-detection choice in 设置 · 纸张定位 on the camera's live path: a preview-sized RGBA frame of a single
 * sheet goes through ScanProcessor.detectFrame (CameraScreen → EdgeQuad.liveSteady) with that engine selected, then
 * through OutlineTracker for a run of frames at the analysis interval, and the viewfinder's green rule (confidence
 * ≥ 0.72 to turn green). Each engine offered must show a green outline on the page. Results: files/live-detectors.json.
 */
class LiveDetectorMatrixTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val assets = instrumentation.context.assets
    private val engines = cn.paperforge.app.ui.DetectorChoices.labels.map { it.first }

    private val truth =
        Quad.ordered(listOf(PointN(.2425f, .08f), PointN(.76f, .0967f), PointN(.84f, .91f), PointN(.18f, .9833f)))

    private fun cameraTruth(): Quad {
        val json = JSONObject(assets.open("camera-geometry/fixtures.json").bufferedReader().readText())
        val reference = json.getJSONArray("captures").getJSONObject(0).getJSONObject("reference").getString("quad")
        return Quad.decode(reference)
    }

    /** Standard single-sheet frames with a known page outline, scaled to the camera's analysis size. */
    private fun frames(): List<Triple<String, Bitmap, Quad>> =
        listOf(
            Triple("white-desk", "scan-core/white-desk-0.jpg", truth),
            Triple("dark-desk", "scan-core/dark-desk-0.jpg", truth),
            Triple("camera-frame", "camera-geometry/0.jpg", cameraTruth()),
        ).map { (name, path, quad) ->
            val decoded = assets.open(path).use { BitmapFactory.decodeStream(it) }
            // Portrait analysis frame, long edge 1280 as CameraX delivers it on the phones tested.
            val portrait =
                if (decoded.width > decoded.height) {
                    val m = android.graphics.Matrix().apply { postRotate(90f) }
                    Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true).also { decoded.recycle() }
                } else decoded
            val scale = 1280f / maxOf(portrait.width, portrait.height)
            val sized = Bitmap.createScaledBitmap(portrait, Math.round(portrait.width * scale), Math.round(portrait.height * scale), true)
            if (sized !== portrait) portrait.recycle()
            val rotatedTruth =
                if (path.startsWith("scan-core")) Quad.ordered(quad.points.map { PointN(1f - it.y, it.x) }) else quad
            Triple(name, sized, rotatedTruth)
        }

    private fun iou(a: Quad, b: Quad, w: Int, h: Int): Double {
        fun poly(q: Quad) = MatOfPoint2f(*Quad.ordered(q.points).points.map { Point(it.x * w.toDouble(), it.y * h.toDouble()) }.toTypedArray())
        val pa = poly(a)
        val pb = poly(b)
        val out = Mat()
        return try {
            val inter = Imgproc.intersectConvexConvex(pa, pb, out, true).toDouble()
            val union = Imgproc.contourArea(pa) + Imgproc.contourArea(pb) - inter
            if (union > 0) inter / union else 0.0
        } finally {
            pa.release(); pb.release(); out.release()
        }
    }

    @Test
    fun everyDetectorShowsAGreenLiveOutline() {
        val saved = UserSettings[SettingKeys.Detector]
        val rows = JSONArray()
        val failures = mutableListOf<String>()
        val frames = frames()
        try {
            for (engine in engines) {
                UserSettings.set(SettingKeys.Detector, engine)
                for ((name, bitmap, want) in frames) {
                    val rgba = Mat()
                    try {
                        Utils.bitmapToMat(bitmap, rgba)
                        val tracker = OutlineTracker(UserSettings[SettingKeys.OutlineWeight], UserSettings[SettingKeys.OutlineSwitchFrames].toInt())
                        var green = false
                        var shown: Quad? = null
                        var last: cn.paperforge.app.imaging.DetectionResult? = null
                        var error: String? = null
                        var ms = 0L
                        // Eight analysis frames of a held phone, 160 ms apart.
                        for (i in 0 until 8) {
                            val started = System.nanoTime()
                            val found =
                                try {
                                    ScanProcessor.detectFrame(rgba)
                                } catch (t: Throwable) {
                                    error = "${t.javaClass.simpleName}: ${t.message}"
                                    break
                                }
                            ms = (System.nanoTime() - started) / 1_000_000
                            last = found
                            val frame = tracker.track(found.quad, found.confidence, 1_000L + i * 160L)
                            shown = frame.shown
                            green = shown != null && (if (green) found.confidence >= .64f else found.confidence >= .72f)
                        }
                        val score = last?.quad?.let { iou(it, want, rgba.cols(), rgba.rows()) } ?: 0.0
                        rows.put(
                            JSONObject()
                                .put("engine", engine)
                                .put("frame", name)
                                .put("size", "${rgba.cols()}x${rgba.rows()}")
                                .put("method", last?.method ?: JSONObject.NULL)
                                .put("confidence", last?.confidence?.toDouble() ?: JSONObject.NULL)
                                .put("iou", score)
                                .put("shown", shown != null)
                                .put("green", green)
                                .put("ms", ms)
                                .put("error", error ?: JSONObject.NULL)
                        )
                        val what = "$engine/$name: method=${last?.method} conf=${"%.3f".format(last?.confidence ?: -1f)} iou=${"%.3f".format(score)} shown=${shown != null} green=$green ms=$ms err=$error"
                        android.util.Log.i("LiveDetectorMatrix", what)
                        if (error != null || shown == null || !green || score < .80) failures += what
                    } finally {
                        rgba.release()
                    }
                }
            }
        } finally {
            UserSettings.set(SettingKeys.Detector, saved)
            frames.forEach { it.second.recycle() }
            File(instrumentation.targetContext.filesDir, "live-detectors.json").writeText(rows.toString(1))
        }
        assertTrue("live outline missing or not green:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /** 只找边线 / 角点识别 are no longer offered: a stored choice of either moves to 智能识别纸张 on start, and a settings
     * file carrying one is not applied. */
    @Test
    fun hiddenEnginesMoveToTheDefault() {
        val target = instrumentation.targetContext
        val prefs = target.getSharedPreferences("preferences", 0)
        val saved = prefs.getString("detector", null)
        try {
            for (old in listOf("STANDARD", "INDEPENDENT")) {
                prefs.edit().putString("detector", old).commit()
                UserSettings.initialize(target)
                assertEquals(old, "PAGENET_V2", UserSettings[SettingKeys.Detector])
            }
            prefs.edit().putString("detector", "HYBRID").commit()
            UserSettings.initialize(target)
            assertEquals("HYBRID", UserSettings[SettingKeys.Detector])
            UserSettings.importJson("""{"format":1,"preferences":{"detector":"STANDARD"}}""")
            assertEquals("HYBRID", UserSettings[SettingKeys.Detector])
        } finally {
            prefs.edit().apply { if (saved == null) remove("detector") else putString("detector", saved) }.commit()
            UserSettings.initialize(target)
        }
    }
}
