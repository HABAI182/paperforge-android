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
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * The crop editor's 不裁切（全图） chip: one tap keeps the whole photo, a second tap puts the crop back, and
 * 应用 saves what is shown. Screenshots of the thinner outline and hollow rings go to <external files>/crop-ui.
 */
class CropFullFrameUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val folder
        get() = File(checkNotNull(compose.activity.getExternalFilesDir(null)), "crop-ui").apply { mkdirs() }

    private fun shot(name: String) {
        val b =
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                ?: return
        try {
            File(folder, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            b.recycle()
        }
    }

    private fun photo(): File =
        File(compose.activity.cacheDir, "crop-ui-${System.nanoTime()}.jpg").also { file ->
            val bitmap = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(70, 58, 50))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = Color.rgb(244, 242, 236)
            canvas.drawPath(
                Path().apply {
                    moveTo(180f, 200f)
                    lineTo(1030f, 160f)
                    lineTo(1080f, 1440f)
                    lineTo(140f, 1400f)
                    close()
                },
                paint,
            )
            paint.color = Color.rgb(36, 36, 40)
            for (line in 0 until 24) canvas.drawRect(260f, 300f + line * 44f, 960f - (line % 4) * 80f, 312f + line * 44f, paint)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            bitmap.recycle()
        }

    @Test
    fun oneTapKeepsTheWholePhotoAndASecondTapRestoresTheCrop() {
        val file = photo()
        val crop = Quad(listOf(PointN(.15f, .125f), PointN(.858f, .1f), PointN(.9f, .9f), PointN(.117f, .875f)))
        val page = PageRow(UUID.randomUUID().toString(), "crop-ui", 0, file.path, corners = crop.encode())
        var saved: Quad? = null
        try {
            compose.activity.setContent {
                PaperForgeTheme { CropDialog(page, onDismiss = {}, onSave = { quad, _ -> saved = quad }) }
            }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("应用").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            Thread.sleep(1500) // the photo decodes off the main thread
            shot(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("shot", "") + "1-crop.png")

            compose.onNodeWithTag("crop-full-frame").assertIsNotSelected().performClick()
            compose.onNodeWithText("整张照片，不裁切。再点一次恢复裁剪框。").assertExists()
            compose.onNodeWithTag("crop-full-frame").assertIsSelected()
            compose.waitForIdle()
            shot("2-full-frame.png")

            compose.onNodeWithTag("crop-full-frame").performClick()
            compose.onNodeWithText("已恢复裁剪框。").assertExists()
            compose.onNodeWithTag("crop-full-frame").assertIsNotSelected()
            compose.onNodeWithText("应用").performClick()
            compose.waitForIdle()
            assertEquals(crop.encode(), saved?.encode())

            compose.onNodeWithTag("crop-full-frame").performClick()
            compose.onNodeWithText("应用").performClick()
            compose.waitForIdle()
            assertTrue(saved!!.encode(), CropGeometry.fullFrame(saved!!))
        } finally {
            file.delete()
        }
    }
}
