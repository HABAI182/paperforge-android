package cn.paperforge.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import cn.paperforge.app.data.*
import cn.paperforge.app.imaging.*
import cn.paperforge.app.model.*
import cn.paperforge.app.ui.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * 扫描文档 mode with an open book in view. The chip 只要这一页 / 两页都要 is preselected by aim and a tap changes it;
 * a capture made with 只要这一页 keeps that page through the real capture worker, one without it keeps the whole
 * spread, and a single sheet is never cut. The photos are drawn on the device (as in BookCaptureTest).
 */
class SpreadPickFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val repo
        get() = (compose.activity.applicationContext as PaperForgeApp).repository

    @Test
    fun chipIsPreselectedByAimAndATapChangesIt() {
        // The frame centre on the right page, then at the gutter.
        val aimedRight = checkNotNull(SpreadPick.of(Quad(listOf(PointN(0f, .25f), PointN(.7f, .28f), PointN(.68f, .8f), PointN(.02f, .78f))), ".5,.5"))
        val atGutter = checkNotNull(SpreadPick.of(Quad(listOf(PointN(.05f, .25f), PointN(.95f, .3f), PointN(.92f, .78f), PointN(.08f, .8f))), ".5,.5"))
        var live by mutableStateOf(aimedRight)
        var choice by mutableStateOf<String?>(null)
        compose.activity.setContent { PaperForgeTheme { SpreadPickChips(live, choice) { choice = it } } }
        compose.onNodeWithTag("spread-page").assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "保留右页"))
        compose.onNodeWithTag("spread-both").assertIsNotSelected().performClick()
        assertEquals(SpreadPick.BOTH, choice)
        compose.onNodeWithTag("spread-both").assertIsSelected()
        assertNull(SpreadPick.capture(live, choice))
        compose.runOnIdle {
            live = atGutter
            choice = null
        }
        compose.onNodeWithTag("spread-both").assertIsSelected()
        compose.onNodeWithTag("spread-page").performClick()
        assertEquals(SpreadPick.PAGE, choice)
        assertEquals(atGutter.centreSide, SpreadPick.capture(live, choice))
    }

    /**
     * A page with part of its neighbour: the gutter shadow at about 78 % of the paper's width, beyond the strict
     * search, which the offer finds. A plain sheet of the same shape and a portrait page are not offered.
     */
    @Test
    fun aHalfVisibleNeighbourIsOfferedNotMarked() {
        fun photo(gutter: Boolean, w: Int = 1600, h: Int = 1400): Bitmap {
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(58, 52, 48))
            val paper = Paint().apply { color = Color.rgb(236, 234, 228) }
            canvas.drawRect(100f, 100f, w - 100f, h - 100f, paper)
            val g = 100 + (w - 200) * .78f
            if (gutter)
                for (x in (g - 90).toInt() until (g + 90).toInt()) {
                    val d = kotlin.math.abs(x - g) / 90f
                    val shade = (70 * (1 - d) * (1 - d)).toInt()
                    paper.color = Color.rgb(236 - shade, 234 - shade, 228 - shade)
                    canvas.drawRect(x.toFloat(), 100f, x + 1f, h - 100f, paper)
                }
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 30, 30); textSize = 28f }
            for (row in 0 until (h - 300) / 44) canvas.drawText("PAGE LINE $row ABCDEFG HIJK", 160f, 180f + row * 44f, ink)
            return bitmap
        }
        fun check(bitmap: Bitmap): Pair<String?, String?> {
            val mat = org.opencv.core.Mat()
            try {
                org.opencv.android.Utils.bitmapToMat(bitmap, mat)
                val q = Quad(listOf(PointN(100f / (bitmap.width - 1), 100f / (bitmap.height - 1)), PointN((bitmap.width - 100f) / (bitmap.width - 1), 100f / (bitmap.height - 1)), PointN((bitmap.width - 100f) / (bitmap.width - 1), (bitmap.height - 100f) / (bitmap.height - 1)), PointN(100f / (bitmap.width - 1), (bitmap.height - 100f) / (bitmap.height - 1))))
                return SpreadGutter.mark(mat, q) to SpreadGutter.offer(mat, q)
            } finally {
                mat.release()
                bitmap.recycle()
            }
        }
        org.opencv.android.OpenCVLoader.initLocal()
        val (marked, offered) = check(photo(gutter = true))
        assertNull("the strict mark stays where it was", marked)
        val x = checkNotNull(offered) { "a half-visible neighbour is offered" }.split(',').map { it.toFloat() }
        assertTrue("gutter at $x", x.all { it in .70f..0.86f })
        assertNull("a plain sheet is not offered", check(photo(gutter = false)).second)
        assertNull("a portrait page is not searched", check(photo(gutter = true, w = 1100, h = 1600)).second)
    }

    private fun spreadPhoto(): Bitmap {
        val bitmap = Bitmap.createBitmap(2000, 1500, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(58, 52, 48))
        val paper = Paint().apply { color = Color.rgb(236, 234, 228) }
        canvas.drawRect(180f, 180f, 1820f, 1320f, paper)
        for (x in 900 until 1100) {
            val d = kotlin.math.abs(x - 1000) / 100f
            val shade = (70 * (1 - d) * (1 - d)).toInt()
            paper.color = Color.rgb(236 - shade, 234 - shade, 228 - shade)
            canvas.drawRect(x.toFloat(), 180f, x + 1f, 1320f, paper)
        }
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 30, 30); textSize = 30f }
        for (row in 0 until 22) {
            canvas.drawText("LEFT PAGE LINE $row ABCDEFG", 260f, 260f + row * 46f, ink)
            canvas.drawText("RIGHT PAGE LINE $row HIJKLMN", 1120f, 260f + row * 46f, ink)
        }
        return bitmap
    }

    private fun sheetPhoto(): Bitmap {
        val bitmap = Bitmap.createBitmap(1500, 2000, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(58, 52, 48))
        canvas.drawRect(220f, 220f, 1280f, 1780f, Paint().apply { color = Color.rgb(236, 234, 228) })
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 30, 30); textSize = 30f }
        for (row in 0 until 28) canvas.drawText("ONE SHEET LINE $row", 300f, 300f + row * 50f, ink)
        return bitmap
    }

    private suspend fun capture(document: String, photo: Bitmap, pick: String?): LocalTaskRow {
        val row = CaptureTasks.prepare(repo, document, null, pagePick = pick)
        CaptureTasks.raw(row).outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        CaptureTasks.accept(repo, row.id)
        withTimeout(240_000) { while (repo.dao.task(row.id)?.state in LocalTaskRow.active) delay(100) }
        return repo.dao.task(row.id)!!
    }

    private fun span(page: PageRow): ClosedFloatingPointRange<Float> {
        val q = Quad.decode(page.corners).points
        return q.minOf { it.x }..q.maxOf { it.x }
    }

    @Test
    fun aDocumentCaptureKeepsThePagePickedAndOnlyThat() = runBlocking {
        val documentsBefore = repo.dao.allDocuments().map { it.id }.toSet()
        val tasksBefore = repo.dao.allTasks().map { it.id }.toSet()
        val preferences = UserSettings.exportJson()
        val mode = UserSettings.string("captureMode", "document")
        try {
            UserSettings.set(SettingKeys.Detector, "PAGENET_V2")
            UserSettings.set(SettingKeys.Filter, "ORIGINAL")
            UserSettings.set("captureMode", "document")
            val photo = spreadPhoto()
            for ((pick, inside) in listOf("LEFT" to (.05f..0.56f), "RIGHT" to (.44f..0.95f))) {
                val document = repo.newScan()
                val task = capture(document.id, photo, pick)
                assertEquals(task.detail, LocalTaskState.SUCCEEDED, task.state)
                val page = repo.dao.pages(document.id).single()
                val span = span(page)
                assertTrue("$pick page spans $span (${page.detectionMethod})", span.start >= inside.start && span.endInclusive <= inside.endInclusive)
                assertTrue(page.detectionMethod.orEmpty(), page.detectionMethod.orEmpty().contains("+book-" + pick.lowercase()))
            }
            // 两页都要 (or no book in view): the whole spread, as before.
            val whole = repo.newScan()
            capture(whole.id, photo, null)
            val spread = repo.dao.pages(whole.id).single()
            assertFalse(spread.detectionMethod.orEmpty().contains("+book-"))
            assertTrue("whole spread spans ${span(spread)}", span(spread).let { it.start < .2f && it.endInclusive > .8f })
            // A single sheet with a pick (a stale chip) is never cut: it is not shaped like two pages.
            val sheet = repo.newScan()
            capture(sheet.id, sheetPhoto(), "LEFT")
            val one = repo.dao.pages(sheet.id).single()
            assertTrue("sheet spans ${span(one)}", span(one).let { it.start < .2f && it.endInclusive > .8f })
            photo.recycle()
        } finally {
            repo.dao.allDocuments().filter { it.id !in documentsBefore }.forEach { repo.deleteDocument(it) }
            repo.dao.allTasks().filter { it.id !in tasksBefore }.forEach {
                repo.database.openHelper.writableDatabase.execSQL("DELETE FROM local_tasks WHERE id=?", arrayOf(it.id))
            }
            UserSettings.importJson(preferences)
            UserSettings.set("captureMode", mode)
        }
    }
}
