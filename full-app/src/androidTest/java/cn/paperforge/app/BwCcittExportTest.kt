package cn.paperforge.app

import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import cn.paperforge.app.data.PageRow
import cn.paperforge.app.imaging.ScanConfig
import cn.paperforge.app.pdf.PdfEngine
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * 黑白 pages are stored as CCITT G4. The same page exported with G4 and with the old 1-bit Flate must render to the
 * same pixels in Android's own PDF renderer, and the G4 file must be smaller. Sizes go to <external files>/bw-g4.
 */
class BwCcittExportTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PaperForgeApp

    private fun photo(): File =
        File(app.cacheDir, "bw-g4-${System.nanoTime()}.jpg").also { file ->
            val bitmap = Bitmap.createBitmap(1700, 2300, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(236, 234, 226))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 30, 36); textSize = 46f }
            val words = "PaperForge 黑白 CCITT G4 页面 测试 文字 the quick brown fox 1234567890 线条"
            for (line in 0 until 38) canvas.drawText(words.substring(line % 12), 120f, 180f + line * 54f, paint)
            paint.strokeWidth = 3f
            canvas.drawLine(120f, 2200f, 1580f, 2190f, paint)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            bitmap.recycle()
        }

    private fun render(pdf: File): Bitmap =
        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                assertEquals(1, r.pageCount)
                r.openPage(0).use { page ->
                    Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.WHITE)
                        page.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    }
                }
            }
        }

    @Test
    fun g4PagesMatchFlatePixelsAndAreSmaller() = runBlocking {
        val source = photo()
        val page = PageRow(UUID.randomUUID().toString(), "bw-g4", 0, source.path, filter = "BW")
        val out = File(checkNotNull(app.getExternalFilesDir(null)), "bw-g4").apply { mkdirs() }
        val g4 = File(out, "g4.pdf")
        val flate = File(out, "flate.pdf")
        val snapshot = ScanConfig.replaceForBenchmark(JSONObject().put("bwCcittG4", 1))
        try {
            PdfEngine.scan(listOf(page), g4, context = app)
            ScanConfig.replaceForBenchmark(JSONObject().put("bwCcittG4", 0))
            PdfEngine.scan(listOf(page), flate, context = app)
        } finally {
            ScanConfig.restoreAfterBenchmark(snapshot)
            source.delete()
        }
        val a = render(g4)
        val b = render(flate)
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        val ra = IntArray(a.width)
        val rb = IntArray(b.width)
        var differ = 0
        for (y in 0 until a.height) {
            a.getPixels(ra, 0, a.width, 0, y, a.width, 1)
            b.getPixels(rb, 0, b.width, 0, y, b.width, 1)
            for (x in 0 until a.width) if (ra[x] != rb[x]) differ++
        }
        File(out, "report.json").writeText(
            JSONObject().put("g4Bytes", g4.length()).put("flateBytes", flate.length()).put("differentPixels", differ).toString(1)
        )
        assertEquals("rendered pixels differ", 0, differ)
        assertTrue("G4 ${g4.length()} B is not smaller than Flate ${flate.length()} B", g4.length() < flate.length())
    }
}
