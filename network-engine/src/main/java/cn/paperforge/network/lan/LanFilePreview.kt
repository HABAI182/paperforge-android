package cn.paperforge.network.lan

import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File

/** Read-only raster previews of complete transport copies; no external viewer is launched. */
internal object LanFilePreview {
    fun pages(file: File, mime: String): Int =
        pages({ ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }, mime)

    fun render(file: File, mime: String, index: Int, edge: Int = 1400): Bitmap? =
        render({ ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }, mime, index, edge)

    /** [open] gives a fresh, seekable descriptor each call (a private payload or a saved MediaStore file). */
    fun pages(open: () -> ParcelFileDescriptor, mime: String): Int =
        when {
            mime == "application/pdf" ->
                open().use { fd ->
                    PdfRenderer(fd).use { it.pageCount }
                }
            mime.startsWith("image/") -> 1
            else -> 0
        }

    fun render(open: () -> ParcelFileDescriptor, mime: String, index: Int, edge: Int = 1400): Bitmap? {
        if (mime == "application/pdf")
            return open().use { fd ->
                PdfRenderer(fd).use { pdf ->
                    require(index in 0 until pdf.pageCount) { "页码超出范围" }
                    pdf.openPage(index).use { page ->
                        val scale = edge.toFloat() / maxOf(page.width, page.height)
                        Bitmap.createBitmap(
                                (page.width * scale).toInt().coerceAtLeast(1),
                                (page.height * scale).toInt().coerceAtLeast(1),
                                Bitmap.Config.ARGB_8888,
                            )
                            .apply {
                                eraseColor(Color.WHITE)
                                page.render(
                                    this,
                                    null,
                                    null,
                                    PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY,
                                )
                            }
                    }
                }
            }
        if (!mime.startsWith("image/")) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, options) }
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > edge * 2) options
            .inSampleSize *= 2
        options.inJustDecodeBounds = false
        return open().use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, options) }
            ?: error("无法读取图片")
    }
}
