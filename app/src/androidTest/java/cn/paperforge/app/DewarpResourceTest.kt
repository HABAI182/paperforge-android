package cn.paperforge.app

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import cn.paperforge.app.data.*
import cn.paperforge.app.imaging.*
import cn.paperforge.app.model.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.*
import kotlinx.coroutines.runBlocking
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class DewarpResourceTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** The crop tool edits a finished page on its camera photo, along the crop the page was last finished from. */
    @Test
    fun cropToolOpensTheNewestPhotoCrop() {
        val dir = File(context.cacheDir, "crop-source-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            fun file(name: String) = File(dir, name).apply { writeBytes(byteArrayOf(1)) }
            val photo = file("photo.jpg")
            val first = "0.1,0.1;0.9,0.1;0.9,0.9;0.1,0.9"
            val second = "0.0,0.05;1.0,0.05;1.0,0.95;0.0,0.95"
            fun finish(page: PageRow, output: File) =
                page.copy(
                    original = output.path,
                    corners = Quad.Full.encode(),
                    processingMetadata =
                        JSONObject(PageResources.withDewarp(page, file("in-${output.name}"), file("grid-${output.name}"), output, 1f, "test"))
                            .put("flatDocument", JSONObject())
                            .toString(),
                )
            val captured = PageRow("p", "d", 0, photo.path, corners = first, filter = "WORKBOOK")
            val once = finish(captured, file("flat1.png"))
            assertEquals(Quad.decode(first), Quad.decode(PageResources.sourceAppearance(once).corners))
            // Cropped again in the crop tool: the photo with a new outline, finished from it.
            val recropped = PageResources.sourceAppearance(once).copy(corners = second, filter = "WORKBOOK")
            val twice = finish(recropped, file("flat2.png"))
            PageResources.sourceAppearance(twice).let {
                assertEquals(photo.path, it.original)
                assertEquals(Quad.decode(second), Quad.decode(it.corners))
            }
            // Finished again from the finished page itself: that step's input is no camera photo.
            val thrice = finish(twice, file("flat3.png"))
            PageResources.sourceAppearance(thrice).let {
                assertEquals(photo.path, it.original)
                assertEquals(Quad.decode(second), Quad.decode(it.corners))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * Turns, straightening and crops made on the finished page later (auto-orient at capture, the 90° turns, OCR
     * orientation, book split) used to make the crop tool show the black-and-white output instead of the photo.
     */
    @Test
    fun cropToolKeepsThePhotoAfterTheFinishedPageIsTurnedOrSplit() {
        val dir = File(context.cacheDir, "crop-source-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            fun file(name: String) = File(dir, name).apply { writeBytes(byteArrayOf(1)) }
            val photo = file("photo.jpg")
            val crop = "0.1,0.1;0.9,0.1;0.9,0.9;0.1,0.9"
            // Strength 0: the flattening grid leaves every point where it is.
            val grid = File(dir, "flat.pfgrid.gz").also { DewarpGrid(400, 300, 0f, 2, FloatArray(8)).write(it) }
            val output = file("flat.png")
            fun finished(rotation: Int = 0) =
                PageRow("p", "d", 0, photo.path, corners = crop, rotation = rotation, filter = "WORKBOOK").let {
                    it.copy(
                        original = output.path,
                        corners = Quad.Full.encode(),
                        rotation = 0,
                        processingMetadata =
                            JSONObject(PageResources.withDewarp(it, file("in.png"), grid, output, 1f, "test"))
                                .put("flatDocument", JSONObject())
                                .toString(),
                    )
                }
            // Auto-orient at capture or the editor's turn: the photo, turned the same way.
            PageResources.sourceAppearance(finished().copy(rotation = 90)).let {
                assertEquals(photo.path, it.original)
                assertEquals(Quad.decode(crop), Quad.decode(it.corners))
                assertEquals(90, it.rotation)
                assertFalse(it.processingMetadata.contains("flatDocument"))
            }
            assertEquals(90, PageResources.sourceAppearance(finished(270).copy(rotation = 180)).rotation)
            // OCR's straightening adds to the photo's.
            assertEquals(1.5f, PageResources.sourceAppearance(finished().copy(deskewDegrees = 1.5f)).deskewDegrees)
            // A book-split half: its outline follows the grid back onto the photo crop.
            PageResources.sourceAppearance(finished().copy(corners = "0.0,0.0;0.5,0.0;0.5,1.0;0.0,1.0")).let {
                assertEquals(photo.path, it.original)
                Quad.decode("0.1,0.1;0.5,0.1;0.5,0.9;0.1,0.9").points.zip(Quad.decode(it.corners).points).forEach {
                    (expected, actual) ->
                    assertEquals(expected.x, actual.x, 1e-4f)
                    assertEquals(expected.y, actual.y, 1e-4f)
                }
            }
            // A quarter turn clockwise carries the photo crop's top to the right: the right half of a page turned
            // before it was finished is the top half of the photo crop.
            PageResources.sourceAppearance(finished(90).copy(corners = "0.5,0.0;1.0,0.0;1.0,1.0;0.5,1.0")).let {
                assertEquals(90, it.rotation)
                Quad.decode(it.corners).points.forEach { p -> assertTrue(p.y <= .5f + 1e-4f) }
            }
            // Without a readable grid a split half cannot be placed on the photo: the page is edited as it is.
            val half = finished().copy(corners = "0.0,0.0;0.5,0.0;0.5,1.0;0.0,1.0")
            grid.delete()
            assertSame(half, PageResources.sourceAppearance(half))
            // The photo is gone: nothing to recover.
            photo.delete()
            val turned = finished().copy(rotation = 90)
            assertSame(turned, PageResources.sourceAppearance(turned))
        } finally {
            dir.deleteRecursively()
        }
    }

    private val repo
        get() = (context.applicationContext as PaperForgeApp).repository

    @Test
    fun savedGridFollowsTheRenderedPixelsAndSurvivesHistoryAndBackup() = runBlocking {
        val old = repo.dao.allDocuments().map { it.id }.toSet()
        val doc = repo.newScan()
        val backup = File(repo.exports, "grid-${System.nanoTime()}.zip")
        val input =
            File(context.cacheDir, "reader-text/trace-${UUID.randomUUID()}.png").apply {
                parentFile?.mkdirs()
            }
        val image = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
        for (y in 0 until 300) for (x in 0 until 400) image.setPixel(
            x,
            y,
            Color.rgb(x * 255 / 399, y * 255 / 299, 80),
        )
        try {
            val original = repo.captureFile(doc.id)
            original.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val page =
                PageRow(UUID.randomUUID().toString(), doc.id, 0, original.path, filter = "ORIGINAL")
            repo.dao.putPage(page)
            val result = PageDewarp.process(image, .65f)
            val out = File(repo.folder(doc.id), "result.png")
            val field = File(repo.folder(doc.id), "mapping.pfgrid.gz")
            try {
                input.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                out.outputStream().use {
                    result.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                result.grid.write(field)
                for ((x, y) in listOf(80 to 90, 200 to 150, 320 to 240)) {
                    val p = result.grid.inputPoint(PointN(x / 399f, y / 299f))
                    val pixel = result.bitmap.getPixel(x, y)
                    assertEquals(p.x * 255, Color.red(pixel).toFloat(), 3f)
                    assertEquals(p.y * 255, Color.green(pixel).toFloat(), 3f)
                }
            } finally {
                result.bitmap.recycle()
            }
            val changed =
                page.copy(
                    original = out.path,
                    processingMetadata =
                        PageResources.withDewarp(
                            page,
                            input,
                            field,
                            out,
                            .65f,
                            PageDewarp.fingerprint(),
                        ),
                )
            repo.savePage(changed)
            val trace = checkNotNull(DewarpTrace.load(changed))
            val p = PointN(.3f, .6f)
            assertEquals(trace.grid.inputPoint(p), trace.inputPoint(changed, p, 400, 300))
            val rotated = changed.copy(rotation = 90)
            val q = trace.inputPoint(rotated, PointN(1 - p.y, p.x), 300, 400)
            assertEquals(trace.grid.inputPoint(p).x, q.x, .0001f)
            assertEquals(trace.grid.inputPoint(p).y, q.y, .0001f)
            repo.undo(doc.id)
            assertEquals(original.path, repo.dao.pages(doc.id).single().original)
            assertTrue(field.path in repo.originalResources(doc.id))
            repo.undo(doc.id, true)
            val disposable =
                File(context.cacheDir, "reader-text/throwaway-${System.nanoTime()}.json").apply {
                    writeText("cache")
                }
            val storage = LibraryStorage(repo)
            assertTrue(input.canonicalPath in storage.report().protectedPaths)
            storage.clearCaches(setOf("reader-text", "document-covers"))
            assertTrue(input.exists())
            assertFalse(disposable.exists())
            assertTrue(original.exists() && field.exists() && out.exists())
            BackupStore.backup(repo, backup)
            BackupStore.restore(repo, Uri.fromFile(backup))
            val restored =
                repo.dao.allDocuments().single {
                    it.id !in old && it.id != doc.id && it.title == doc.title
                }
            val restoredPage = repo.dao.pages(restored.id).single()
            assertTrue(PageResources.paths(restoredPage).all { File(it).exists() })
            assertFalse(
                PageResources.paths(restoredPage).any { it in PageResources.paths(changed) }
            )
            assertEquals(
                trace.grid.inputPoint(p),
                checkNotNull(DewarpTrace.load(restoredPage)).grid.inputPoint(p),
            )
            repo.undo(restored.id)
            assertTrue(File(repo.dao.pages(restored.id).single().original).exists())
        } finally {
            image.recycle()
            input.delete()
            backup.delete()
            repo.dao.allDocuments().filter { it.id !in old }.forEach { repo.deleteDocument(it) }
        }
    }

    @Test
    fun failureAfterDatabaseWritesRollsBackDocumentsReaderSettingsAndFiles() = runBlocking {
        val old = repo.dao.allDocuments().map { it.id }.toSet()
        val doc = repo.newScan()
        val backup = File(repo.exports, "restore-failure-${System.nanoTime()}.zip")
        val broken = File(repo.exports, "restore-broken-${System.nanoTime()}.zip")
        try {
            val file = repo.captureFile(doc.id)
            val image = Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888)
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
            repo.dao.putPage(PageRow(UUID.randomUUID().toString(), doc.id, 0, file.path))
            ReaderPreferences(context).save(doc.id, ReaderPosition(zoom = 2f))
            BackupStore.backup(repo, backup)
            ZipFile(backup).use { zip ->
                val metadata =
                    JSONObject(
                        zip.getInputStream(zip.getEntry("paperforge.json"))
                            .bufferedReader()
                            .readText()
                    )
                metadata.put(
                    "studyNotes",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("documentId", doc.id)
                                .put("title", "bad")
                                .put("page", 0)
                        ),
                )
                val bytes = metadata.toString().toByteArray(Charsets.UTF_8)
                val integrity =
                    JSONObject(
                        zip.getInputStream(zip.getEntry("integrity.json"))
                            .bufferedReader()
                            .readText()
                    )
                integrity.put(
                    "paperforge.json",
                    JSONObject()
                        .put("bytes", bytes.size)
                        .put(
                            "sha256",
                            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                                "%02x".format(it.toInt() and 255)
                            },
                        ),
                )
                ZipOutputStream(broken.outputStream()).use { out ->
                    zip.entries().asSequence().forEach { entry ->
                        out.putNextEntry(ZipEntry(entry.name))
                        when (entry.name) {
                            "paperforge.json" -> out.write(bytes)
                            "integrity.json" ->
                                out.write(integrity.toString().toByteArray(Charsets.UTF_8))
                            else -> zip.getInputStream(entry).use { it.copyTo(out) }
                        }
                        out.closeEntry()
                    }
                }
            }
            val beforeIds = repo.dao.allDocuments().map { it.id }.toSet()
            val beforeFiles =
                File(context.filesDir, "documents")
                    .walkTopDown()
                    .filter { it.isFile }
                    .map { it.path }
                    .toSet()
            val beforePrefs =
                listOf("preferences", "reader", "reader-view", "signature").associateWith {
                    context.getSharedPreferences(it, 0).all.toMap()
                }
            val result = runCatching { BackupStore.restore(repo, Uri.fromFile(broken)) }
            assertTrue(result.isFailure)
            assertEquals(beforeIds, repo.dao.allDocuments().map { it.id }.toSet())
            assertEquals(
                beforeFiles,
                File(context.filesDir, "documents")
                    .walkTopDown()
                    .filter { it.isFile }
                    .map { it.path }
                    .toSet(),
            )
            beforePrefs.forEach { (key, values) ->
                assertEquals(values, context.getSharedPreferences(key, 0).all)
            }
        } finally {
            backup.delete()
            broken.delete()
            repo.dao.allDocuments().filter { it.id !in old }.forEach { repo.deleteDocument(it) }
        }
    }
}
