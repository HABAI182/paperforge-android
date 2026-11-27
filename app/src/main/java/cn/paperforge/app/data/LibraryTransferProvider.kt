package cn.paperforge.app.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import cn.paperforge.app.PaperForgeApp
import cn.paperforge.app.imaging.ScanConfig
import cn.paperforge.app.imaging.ScanProcessor
import cn.paperforge.app.model.safeFileName
import cn.paperforge.app.pdf.PdfEngine
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** Same-UID bridge for app imports and paired LAN browsing. Never exports filesystem paths. */
class LibraryTransferProvider : ContentProvider() {
    private val locks = ConcurrentHashMap<String, Any>()
    private val installation by lazy {
        requireNotNull(context)
            .packageManager
            .getPackageInfo(requireNotNull(context).packageName, 0)
            .lastUpdateTime
    }
    private val repo
        get() = (requireNotNull(context).applicationContext as PaperForgeApp).repository

    override fun onCreate() = true

    companion object {
        /** Shared with network-engine's LanDocumentLibrary, which has no dependency on this module. */
        const val PREPARE_PDF = "preparePdf"
    }

    private suspend fun pageCount(doc: DocumentRow, detailed: Boolean): Int =
        if (doc.kind == "scan") repo.dao.pages(doc.id).size
        else
            repo.dao.pdfIndex(doc.id)?.pageCount?.takeIf { it > 0 }
                ?: if (!detailed) 0
                else
                    ParcelFileDescriptor.open(
                            File(requireNotNull(doc.pdfPath)),
                            ParcelFileDescriptor.MODE_READ_ONLY,
                        )
                        .use { fd -> PdfRenderer(fd).use { it.pageCount } }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor =
        runBlocking(Dispatchers.IO) {
            if (uri.pathSegments == listOf("documents") || uri.lastPathSegment == "info") {
                val docs =
                    if (uri.lastPathSegment == "info") listOf(document(uri))
                    else
                        repo.dao
                            .allDocuments()
                            .filter {
                                it.trashedAt == null &&
                                    it.listed &&
                                    (it.kind == "scan" || it.pdfPath != null)
                            }
                            .sortedByDescending { it.modified }
                MatrixCursor(
                        arrayOf(
                            "id",
                            "title",
                            "kind",
                            "folder",
                            "tags",
                            "modified",
                            "pages",
                            "bytes",
                        )
                    )
                    .apply {
                        for (doc in docs) {
                            val count = pageCount(doc, uri.lastPathSegment == "info")
                            if (doc.kind != "scan" || count > 0) {
                                val bytes =
                                    if (doc.kind == "scan")
                                        repo.dao.pages(doc.id).sumOf { File(it.original).length() }
                                    else File(doc.pdfPath!!).length()
                                addRow(
                                    arrayOf<Any>(
                                        doc.id,
                                        doc.title,
                                        doc.kind,
                                        doc.folder,
                                        doc.tags,
                                        doc.modified,
                                        count,
                                        bytes,
                                    )
                                )
                            }
                        }
                    }
            } else {
                val doc = document(uri)
                val image = uri.pathSegments.getOrNull(2) == "image"
                val suffix =
                    if (image) "-${(uri.lastPathSegment?.toIntOrNull() ?: 0)+1}.png" else ".pdf"
                MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                    addRow(
                        arrayOf<Any?>(
                            safeFileName(doc.title) + suffix,
                            if (!image && doc.kind != "scan") File(doc.pdfPath!!).length() else null,
                        )
                    )
                }
            }
        }

    private suspend fun document(uri: Uri): DocumentRow {
        val id = uri.pathSegments.getOrNull(1) ?: throw FileNotFoundException()
        return repo.dao.document(id)?.takeIf {
            it.trashedAt == null && it.listed && (it.kind == "scan" || it.pdfPath != null)
        } ?: throw FileNotFoundException("文档已移除")
    }

    private fun pdfBitmap(file: File, index: Int, edge: Int): Bitmap =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                require(index in 0 until renderer.pageCount) { "页码超出范围" }
                renderer.openPage(index).use { page ->
                    val scale = edge.toFloat() / maxOf(page.width, page.height)
                    Bitmap.createBitmap(
                            (page.width * scale).toInt().coerceAtLeast(1),
                            (page.height * scale).toInt().coerceAtLeast(1),
                            Bitmap.Config.ARGB_8888,
                        )
                        .apply {
                            eraseColor(Color.WHITE)
                            page.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                }
            }
        }

    private val root
        get() = File(requireNotNull(context).cacheDir, "library-transfer").apply { mkdirs() }

    private fun key(doc: DocumentRow) =
        doc.id.filter { it.isLetterOrDigit() || it == '-' } + "-" + doc.modified + "-" + installation

    /** The finished PDF for a scan; the export settings are part of its name, so a change rebuilds it. */
    private fun scanPdf(doc: DocumentRow): File {
        val settings =
            listOf(
                    cn.paperforge.app.UserSettings[cn.paperforge.app.SettingKeys.Quality],
                    cn.paperforge.app.UserSettings[cn.paperforge.app.SettingKeys.Resolution],
                    cn.paperforge.app.UserSettings[cn.paperforge.app.SettingKeys.LosslessImages],
                )
                .joinToString("-")
                .filter { it.isLetterOrDigit() || it == '-' || it == '.' }
        return File(root, "${key(doc)}-$settings.pdf")
    }

    /** Builds (or waits for) a scan's PDF. [PdfEngine.scan] writes through a temporary file and renames it. */
    private fun buildScanPdf(doc: DocumentRow, progress: (Int) -> Unit = {}): File {
        val file = scanPdf(doc)
        synchronized(locks.getOrPut("${doc.id}-pdf") { Any() }) {
            if (!file.exists())
                runBlocking(Dispatchers.IO) {
                    PdfEngine.scan(
                        repo.dao.pages(doc.id),
                        file,
                        context = context,
                        searchable = false,
                        quality = cn.paperforge.app.UserSettings[cn.paperforge.app.SettingKeys.Quality].toInt(),
                        resolution = cn.paperforge.app.UserSettings[cn.paperforge.app.SettingKeys.Resolution],
                        lossless = cn.paperforge.app.UserSettings[cn.paperforge.app.SettingKeys.LosslessImages],
                        progress = { progress(it) },
                    )
                }
        }
        // Older builds of this document (an earlier edit or other export settings) are never served again.
        val prefix = doc.id.filter { it.isLetterOrDigit() || it == '-' } + "-"
        root.listFiles { f -> f.name.startsWith(prefix) && f.name.endsWith(".pdf") && f.name != file.name }
            ?.forEach { it.delete() }
        return file
    }

    private class Build(val pages: Int) {
        @Volatile var percent = 0
        @Volatile var error: String? = null
        @Volatile var done = false
    }

    private val builds = ConcurrentHashMap<String, Build>()
    private val builder by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor {
            Thread(it, "PaperForge-library-pdf").apply { isDaemon = true }
        }
    }

    /**
     * [PREPARE_PDF] (arg: document id) starts one background build of a scan's PDF, shared by every caller, and
     * reports `state` = preparing (with `percent` and `pages`), ready (with `bytes`) or failed (with `error`). The
     * LAN page polls it, so the download starts only once the file exists and its first byte comes at once.
     */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != PREPARE_PDF) return super.call(method, arg, extras)
        val id = arg ?: throw FileNotFoundException()
        val doc = runBlocking(Dispatchers.IO) { document(Uri.parse("content://library/documents/$id")) }
        val result = Bundle()
        if (doc.kind != "scan") {
            val file = File(doc.pdfPath!!)
            if (!file.isFile) throw FileNotFoundException()
            return result.apply {
                putString("state", "ready")
                putLong("bytes", file.length())
            }
        }
        val file = scanPdf(doc)
        val build =
            synchronized(builds) {
                builds[file.name]
                    ?: if (file.exists()) null
                    else
                        Build(runBlocking(Dispatchers.IO) { repo.dao.pages(doc.id).size }).also { build ->
                            builds[file.name] = build
                            builder.execute {
                                try {
                                    buildScanPdf(doc) { build.percent = it }
                                } catch (e: Throwable) {
                                    build.error = e.message ?: e.javaClass.simpleName
                                } finally {
                                    build.done = true
                                    if (build.error == null) builds.remove(file.name, build)
                                }
                            }
                        }
            }
        return result.apply {
            when {
                build == null || (build.done && build.error == null) -> {
                    putString("state", "ready")
                    putLong("bytes", file.length())
                }
                build.error != null -> {
                    putString("state", "failed")
                    putString("error", build.error)
                    // The next request starts a fresh build.
                    builds.remove(file.name, build)
                }
                else -> {
                    putString("state", "preparing")
                    putInt("percent", build.percent)
                    putInt("pages", build.pages)
                }
            }
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(mode == "r") { "文档库只读" }
        val doc = runBlocking(Dispatchers.IO) { document(uri) }
        val resource = uri.pathSegments.getOrNull(2) ?: "pdf"
        val file =
            if (resource == "pdf") {
                if (doc.kind == "scan") buildScanPdf(doc)
                else File(doc.pdfPath!!).also { if (!it.isFile) throw FileNotFoundException() }
            } else {
                require(resource in setOf("cover", "preview", "image")) { "未知文档资源" }
                val index =
                    if (resource == "cover") 0 else uri.pathSegments.getOrNull(3)?.toIntOrNull() ?: 0
                val edge =
                    when (resource) {
                        "cover" -> 360
                        "image" -> ScanConfig.edge("HIGH")
                        else -> 1400
                    }
                val image = resource == "image"
                val output = File(root, "${key(doc)}-$resource-$index.${if (image) "png" else "jpg"}")
                // One lock per rendered resource: a cover never waits behind the same document's PDF build.
                synchronized(locks.getOrPut(output.name) { Any() }) {
                    if (!output.exists()) {
                        val bitmap =
                            runBlocking(Dispatchers.IO) {
                                if (doc.kind == "scan")
                                    ScanProcessor.render(
                                        repo.dao.pages(doc.id).getOrNull(index)
                                            ?: throw FileNotFoundException("页码超出范围"),
                                        edge,
                                    )
                                else pdfBitmap(File(doc.pdfPath!!), index, edge)
                            }
                        val part = File(output.path + ".part")
                        try {
                            part.outputStream().use {
                                check(
                                    bitmap.compress(
                                        if (image) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                                        92,
                                        it,
                                    )
                                )
                            }
                            check(part.renameTo(output))
                        } finally {
                            bitmap.recycle()
                            part.delete()
                        }
                    }
                }
                output
            }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) =
        when (uri.pathSegments.getOrNull(2)) {
            "cover",
            "preview" -> "image/jpeg"
            "image" -> "image/png"
            else -> "application/pdf"
        }

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = throw UnsupportedOperationException()
}
