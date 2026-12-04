package cn.paperforge.app.pdf

import android.graphics.Bitmap
import cn.paperforge.app.data.PageRow
import cn.paperforge.app.imaging.ScanProcessor
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.util.Locale

/**
 * 预计大小 in the export dialog: one sample page encoded exactly as [PdfEngine.scan] would embed it (same untouched-photo
 * rule, same downscale, same [PdfImageEncoder.scan]), times the page count. It never writes a PDF and never runs OCR.
 * The caller renders the sample once ([render]) and re-encodes it as the settings change, off the main thread.
 */
object ExportSizeEstimate {
    /** The page that stands for the document: the middle one, the least likely to be a cover or a blank back. */
    fun sample(pages: List<PageRow>): PageRow? = pages.getOrNull(pages.size / 2)

    /** The sample at its own pixels, as export renders it; null when the device cannot hold it even reduced. */
    fun render(page: PageRow): Bitmap? =
        try {
            ScanProcessor.render(page, PdfImageSettings.NATIVE_EDGE)
        } catch (failure: Throwable) {
            if (!PdfImageSettings.outOfMemory(failure)) throw failure
            runCatching { ScanProcessor.render(page, PdfImageSettings.fallbackEdge()) }.getOrNull()
        }

    /**
     * Bytes the page image takes in the PDF. [rendered] is only used when the page cannot go out as the camera's own
     * photo, so a caller may pass a lazily rendered bitmap.
     */
    fun pageBytes(page: PageRow, quality: Int, resolution: String, lossless: Boolean, rendered: () -> Bitmap?): Long? {
        val maxEdge = if (lossless) null else PdfImageSettings.maxEdge(resolution)
        if (
            OriginalPhoto.untouched(page) &&
                (lossless ||
                    (maxEdge == null || maxEdge >= OriginalPhoto.nativeEdge(page)) &&
                        quality >= (OriginalPhoto.jpegQuality(page) ?: 100))
        )
            return File(page.original).length()
        val full = rendered() ?: return null
        val image = if (maxEdge != null && maxOf(full.width, full.height) > maxEdge) PdfImageEncoder.downscale(full, maxEdge) else full
        return try {
            PDDocument().use { doc ->
                val filter =
                    if (page.filter == "ORIGINAL" && cn.paperforge.app.data.PageResources.metadata(page).has("flatDocument"))
                        "WORKBOOK"
                    else page.filter
                PdfImageEncoder.scan(doc, image, filter, quality, PdfImageSettings.PAGE_DPI, lossless).cosObject.length
            }
        } finally {
            if (image !== full) image.recycle()
        }
    }

    /** The whole file: every page like the sample, plus the PDF's own structure (a few hundred bytes a page). */
    fun total(perPage: Long, pages: Int): Long = perPage * pages + 1_500L + 400L * pages

    /** "约 3.4 MB", "约 820 KB": two significant figures at most, never more precise than an estimate can be. */
    fun label(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return when {
            mb >= 10 -> "约 ${Math.round(mb)} MB"
            mb >= 1 -> "约 ${String.format(Locale.ROOT, "%.1f", mb)} MB"
            else -> "约 ${maxOf(1L, Math.round(bytes / 1024.0 / 10) * 10)} KB"
        }
    }
}
