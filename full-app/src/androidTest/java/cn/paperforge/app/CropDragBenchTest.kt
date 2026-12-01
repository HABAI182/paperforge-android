package cn.paperforge.app

import android.graphics.*
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.toSize
import cn.paperforge.app.data.PageRow
import cn.paperforge.app.model.*
import cn.paperforge.app.ui.*
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * How smoothly a crop corner follows the finger. A real drag is injected through the input system (120 move
 * events a second for 2 s, as a 120 Hz touch panel reports them) on the crop editor, standalone and embedded as
 * the editor hosts it (ScanGeometryDialog), and every frame the app drew meanwhile is counted with `dumpsys gfxinfo`
 * (all windows: the crop editor is a dialog window of its own).
 * Report: <external files>/crop-drag/<label>.json (`label` argument; frames, p50/p90/p99 ms, frames over 16.7 ms).
 * Emulator numbers compare builds with each other only; they are not phone frame times.
 */
class CropDragBenchTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun photo(): File =
        File(compose.activity.cacheDir, "crop-drag-${System.nanoTime()}.jpg").also { file ->
            val bitmap = Bitmap.createBitmap(3000, 4000, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(70, 58, 50))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(244, 242, 236) }
            canvas.drawRect(400f, 450f, 2600f, 3550f, paint)
            paint.color = Color.rgb(36, 36, 40)
            for (line in 0 until 60) canvas.drawRect(560f, 620f + line * 46f, 2400f - (line % 4) * 200f, 634f + line * 46f, paint)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            bitmap.recycle()
        }

    private fun drag(embedded: Boolean): JSONObject {
        val file = photo()
        val quad = Quad(listOf(PointN(.133f, .112f), PointN(.867f, .112f), PointN(.867f, .888f), PointN(.133f, .888f)))
        val page = PageRow(UUID.randomUUID().toString(), "crop-drag", 0, file.path, corners = quad.encode())
        var saved: PageRow? = null
        var applied: Quad? = null
        try {
            compose.activity.setContent {
                PaperForgeTheme {
                    if (embedded) ScanGeometryDialog(page, {}, { saved = it })
                    else CropDialog(page, onDismiss = {}, onSave = { q, _ -> applied = q })
                }
            }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("crop-canvas").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            Thread.sleep(2500) // both photo decodes (view and loupe) finish off the main thread
            // The crop editor is a dialog window of its own: screen coordinates come from the node itself.
            val node = compose.onNodeWithTag("crop-canvas").fetchSemanticsNode()
            val bounds = androidx.compose.ui.geometry.Rect(node.positionOnScreen, node.size.toSize())
            // The top-left corner of the crop, in screen pixels.
            val startX = bounds.left + bounds.width * quad.points[0].x
            val startY = bounds.top + bounds.height * quad.points[0].y

            val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
            fun shell(command: String): String =
                automation.executeShellCommand(command).let { fd ->
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
                }
            val pkg = compose.activity.packageName
            shell("dumpsys gfxinfo $pkg reset")
            val down = SystemClock.uptimeMillis()
            fun inject(action: Int, x: Float, y: Float, at: Long) {
                val event = MotionEvent.obtain(down, at, action, x, y, 0)
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                automation.injectInputEvent(event, false)
                event.recycle()
            }
            inject(MotionEvent.ACTION_DOWN, startX, startY, down)
            Thread.sleep(120)
            val moves = 240
            var loupeSeen = false
            val started = SystemClock.uptimeMillis()
            for (i in 1..moves) {
                // A wandering path that ends 15 % of the view to the right of where it started (a closed loop would
                // put the corner back and hide whether the drag reached 保存/应用).
                val f = i / moves.toFloat()
                val x = startX + bounds.width * .15f * f
                val y = startY + (bounds.height * .08f * Math.sin(f * 2 * Math.PI)).toFloat()
                val due = started + (i * 1000L / 120)
                val wait = due - SystemClock.uptimeMillis()
                if (wait > 0) Thread.sleep(wait)
                inject(MotionEvent.ACTION_MOVE, x, y, SystemClock.uptimeMillis())
                if (i == moves / 2)
                    loupeSeen =
                        compose.onAllNodesWithTag("crop-loupe").fetchSemanticsNodes(false).any {
                            it.config.contains(LoupeSpot)
                        }
            }
            inject(MotionEvent.ACTION_UP, startX + bounds.width * .15f, startY, SystemClock.uptimeMillis())
            Thread.sleep(400)
            // Main-thread time per frame (input handling to sync queued: composition, layout and draw recording), from
            // framestats. It separates the work this change targets from the emulator's software rendering.
            val framestats = shell("dumpsys gfxinfo $pkg framestats")
            val uiMs = mutableListOf<Double>()
            var columns: List<String> = emptyList()
            for (line in framestats.lines()) {
                val cells = line.trim().trimEnd(',').split(',')
                if (cells.firstOrNull() == "Flags") {
                    columns = cells
                    continue
                }
                if (columns.isEmpty() || cells.size < columns.size || cells[0] != "0") continue
                val start = cells[columns.indexOf("HandleInputStart")].toLongOrNull() ?: continue
                val queued = cells[columns.indexOf("SyncQueued")].toLongOrNull() ?: continue
                if (start > 0 && queued > start) uiMs += (queued - start) / 1e6
            }
            uiMs.sort()
            fun uiPct(p: Double) = if (uiMs.isEmpty()) -1.0 else Math.round(uiMs[((uiMs.size - 1) * p).toInt()] * 100) / 100.0
            val stats = shell("dumpsys gfxinfo $pkg")
            // The drag reached the host: 保存 returns the corner where the finger left it, not where it started.
            compose.onNodeWithText(if (embedded) "保存" else "应用").performClick()
            compose.waitForIdle()
            val after =
                if (embedded) Quad.decode(checkNotNull(saved) { "保存 returned nothing" }.corners).points[0]
                else checkNotNull(applied) { "应用 returned nothing" }.points[0]
            val moved = Math.hypot((after.x - quad.points[0].x).toDouble(), (after.y - quad.points[0].y).toDouble())
            fun number(label: String): Double =
                Regex(Regex.escape(label) + """\s*([0-9.]+)""").find(stats)?.groupValues?.get(1)?.toDouble() ?: -1.0
            return JSONObject()
                .put("embedded", embedded)
                .put("moves", moves)
                .put("frames", number("Total frames rendered:").toInt())
                .put("janky", number("Janky frames:").toInt())
                .put("p50Ms", number("50th percentile:"))
                .put("p90Ms", number("90th percentile:"))
                .put("p95Ms", number("95th percentile:"))
                .put("p99Ms", number("99th percentile:"))
                .put("slowUiThread", number("Number Slow UI thread:").toInt())
                .put("cornerMoved", moved)
                .put("uiFrames", uiMs.size)
                .put("uiP50Ms", uiPct(.5))
                .put("uiP90Ms", uiPct(.9))
                .put("uiP99Ms", uiPct(.99))
                .put("uiTotalMs", Math.round(uiMs.sum()))
                .put("loupeSeen", loupeSeen)
                .put("gfxinfo", stats.substringBefore("Profile data in ms:").take(4000))
        } finally {
            file.delete()
        }
    }

    @Test
    fun dragAcornerStandaloneAndEmbedded() {
        val label = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("label") ?: "run"
        val result = JSONObject().put("label", label).put("standalone", drag(false)).put("embedded", drag(true))
        val out = File(checkNotNull(compose.activity.getExternalFilesDir(null)), "crop-drag").apply { mkdirs() }
        File(out, "$label-${System.currentTimeMillis()}.json").writeText(result.toString(1))
        for (mode in listOf("standalone", "embedded"))
            assertTrue("$mode: the dragged corner did not move: $result", result.getJSONObject(mode).getDouble("cornerMoved") > .01)
    }
}
