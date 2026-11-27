package cn.paperforge.app

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import cn.paperforge.app.data.LocalTaskRow
import cn.paperforge.app.data.LocalTaskState
import cn.paperforge.app.model.CropGeometry
import cn.paperforge.app.model.Quad
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * 默认不裁切: with the setting on, an imported photo keeps its whole frame, no detection runs, and the task reports
 * success (not "未找到完整纸边"). With it off (the default) the same photo is cropped to its paper as before.
 */
class KeepFullFrameTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PaperForgeApp
    private val repo get() = app.repository

    /** A white sheet with lines of "text", tilted a little, on a dark desk: a page any detector finds. */
    private fun sample(): File =
        File(app.cacheDir, "full-frame-${System.nanoTime()}.jpg").also { file ->
            val bitmap = android.graphics.Bitmap.createBitmap(1600, 1200, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.rgb(52, 44, 38))
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            canvas.rotate(4f, 800f, 600f)
            paint.color = android.graphics.Color.rgb(242, 240, 232)
            canvas.drawRect(420f, 140f, 1180f, 1080f, paint)
            paint.color = android.graphics.Color.rgb(40, 40, 46)
            for (line in 0 until 18) canvas.drawRect(480f, 210f + line * 46f, 1110f - (line % 3) * 90f, 224f + line * 46f, paint)
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
            bitmap.recycle()
        }

    private suspend fun importOne(): Pair<cn.paperforge.app.data.PageRow, LocalTaskRow> {
        val draft = repo.draftScan()
        val image = sample()
        try {
            repo.importImages(draft.id, listOf(Uri.fromFile(image)))
            val limit = System.nanoTime() + 180_000_000_000L
            while (repo.dao.allTasks().any { it.documentId == draft.id && it.state in LocalTaskRow.active }) {
                assertTrue("import did not finish", System.nanoTime() < limit)
                delay(300)
            }
            val page = repo.dao.pages(draft.id).single()
            val task = repo.dao.allTasks().filter { it.documentId == draft.id }.maxBy { it.updated }
            return page to task
        } finally {
            image.delete()
            repo.dao.document(draft.id)?.let { repo.deleteDocument(it) }
        }
    }

    @Test
    fun onKeepsTheWholePhotoAndOffCropsAsBefore() = runBlocking {
        val before = UserSettings[SettingKeys.KeepFullFrame]
        try {
            UserSettings.set(SettingKeys.KeepFullFrame.name, true)
            val (whole, task) = importOne()
            assertTrue(whole.corners, CropGeometry.fullFrame(Quad.decode(whole.corners)))
            assertEquals("full-frame-setting", whole.detectionMethod)
            assertEquals(LocalTaskState.SUCCEEDED, task.state)
            assertEquals("已按设置保留全图（未裁切）", task.detail)

            UserSettings.set(SettingKeys.KeepFullFrame.name, false)
            val (cropped, again) = importOne()
            // The sheet on the desk is found when detection runs (flattened or cropped).
            assertNotEquals("full-frame-setting", cropped.detectionMethod)
            assertNotEquals("已按设置保留全图（未裁切）", again.detail)
            assertTrue(
                cropped.corners,
                cropped.detectionMethod == "flat-document" || !CropGeometry.fullFrame(Quad.decode(cropped.corners)),
            )
        } finally {
            UserSettings.set(SettingKeys.KeepFullFrame.name, before)
        }
    }
}
