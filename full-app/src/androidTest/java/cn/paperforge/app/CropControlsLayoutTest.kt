package cn.paperforge.app

import android.graphics.*
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import cn.paperforge.app.data.PageRow
import cn.paperforge.app.model.*
import cn.paperforge.app.ui.*
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * The crop tool's outline buttons (外扩/内缩/重置) and output shapes (原比例/A4/A5/方形/证件) are drawn whole, as
 * opened from the editor: none is cut by the edge of the area it sits in. Measurements and a screenshot go to
 * <external files>/crop-controls, named by the "shot" instrumentation argument (run it at several font scales).
 */
class CropControlsLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val tag: String
        get() = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("shot", "")

    private val folder
        get() = File(checkNotNull(compose.activity.getExternalFilesDir(null)), "crop-controls").apply { mkdirs() }

    private fun photo(): File =
        File(compose.activity.cacheDir, "crop-controls-${System.nanoTime()}.jpg").also { file ->
            val bitmap = Bitmap.createBitmap(3000, 4000, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).apply {
                drawColor(Color.rgb(70, 58, 50))
                drawRect(400f, 500f, 2600f, 3500f, Paint().apply { color = Color.rgb(244, 242, 236) })
            }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            bitmap.recycle()
        }

    @Test
    fun outlineAndShapeButtonsAreNotClipped() {
        val file = photo()
        val crop = Quad(listOf(PointN(.13f, .125f), PointN(.87f, .125f), PointN(.87f, .875f), PointN(.13f, .875f)))
        val page = PageRow(UUID.randomUUID().toString(), "crop-controls", 0, file.path, corners = crop.encode())
        try {
            compose.activity.setContent { PaperForgeTheme { ScanGeometryDialog(page, onDismiss = {}, onSave = {}) } }
            compose.waitUntil(15_000) { compose.onAllNodesWithText("外扩").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            Thread.sleep(1500) // the photo decodes off the main thread
            compose.waitForIdle()
            val labels = listOf("外扩", "内缩", "重置", "按位置调整", "原比例", "A4/A5", "方形", "证件")
            val report = JSONArray()
            val clipped = mutableListOf<String>()
            for (label in labels) {
                val node = compose.onNodeWithText(label).fetchSemanticsNode()
                val shown = node.boundsInRoot
                val whole = node.size
                report.put(
                    JSONObject()
                        .put("label", label)
                        .put("width", whole.width)
                        .put("height", whole.height)
                        .put("shownWidth", shown.width.toDouble())
                        .put("shownHeight", shown.height.toDouble())
                        .put("top", shown.top.toDouble())
                        .put("bottom", shown.bottom.toDouble())
                )
                // Cut means partly shown: fully hidden controls are reached by scrolling, half a button is a defect.
                if (shown.height > 0f && shown.height < whole.height - 1) clipped += "$label ${shown.height}/${whole.height}"
                if (shown.width > 0f && shown.width < whole.width - 1) clipped += "$label w ${shown.width}/${whole.width}"
            }
            val metrics = compose.activity.resources.displayMetrics
            // The photo keeps a usable size: at least the old minimum of 180 dp, and most of what the old guess gave.
            val canvas = compose.onNodeWithTag("crop-photo-area").fetchSemanticsNode().size.height / metrics.density
            report.put(JSONObject().put("label", "crop-photo-area").put("heightDp", canvas.toDouble()))
            val config = compose.activity.resources.configuration
            File(folder, "${tag}controls.json")
                .writeText(
                    JSONObject()
                        .put("fontScale", config.fontScale.toDouble())
                        .put("density", metrics.density.toDouble())
                        .put("screen", "${metrics.widthPixels}x${metrics.heightPixels}")
                        .put("buttons", report)
                        .put("clipped", JSONArray(clipped))
                        .toString(1)
                )
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { b ->
                try {
                    File(folder, "${tag}controls.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally {
                    b.recycle()
                }
            }
            assertTrue("clipped: $clipped", clipped.isEmpty())
            assertTrue("photo only $canvas dp tall", canvas >= 180f)
        } finally {
            file.delete()
        }
    }
}
