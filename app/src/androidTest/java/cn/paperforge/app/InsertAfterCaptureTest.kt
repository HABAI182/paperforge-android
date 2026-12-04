package cn.paperforge.app

import androidx.test.platform.app.InstrumentationRegistry
import cn.paperforge.app.data.*
import cn.paperforge.app.imaging.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 在本页后插入拍摄: a run of shots lands right after the chosen page, in shooting order, even when the photos are
 * accepted out of order and the previous shot is still on its way; a normal capture still goes to the end.
 */
class InsertAfterCaptureTest {
    @Test
    fun insertedShotsFollowTheAnchorInOrder() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val repo = (instrument.targetContext.applicationContext as PaperForgeApp).repository
        val documentsBefore = repo.dao.allDocuments().map { it.id }.toSet()
        val tasksBefore = repo.dao.allTasks().map { it.id }.toSet()
        val document = repo.newScan()
        suspend fun photo(after: String? = null): LocalTaskRow {
            val row = CaptureTasks.prepare(repo, document.id, null, insertAfter = after)
            instrument.context.assets.open("scan-core/dark-desk-0.jpg").use { input ->
                CaptureTasks.raw(row).outputStream().use { input.copyTo(it) }
            }
            return row
        }
        // Hold the finish workers: this test is about where pages go, not how they look.
        CaptureTasks.decodeSlot.lock()
        try {
            val a = photo()
            val b = photo()
            CaptureTasks.accept(repo, a.id)
            CaptureTasks.accept(repo, b.id)
            val c = photo(after = a.pageId)
            assertEquals(1, c.position)
            // The next shot of the run anchors on c, which is not a page yet.
            val d = photo(after = c.pageId)
            assertEquals(2, d.position)
            val e = photo()
            CaptureTasks.accept(repo, d.id)
            CaptureTasks.accept(repo, e.id)
            CaptureTasks.accept(repo, c.id)
            assertEquals(
                listOf(a.pageId, c.pageId, d.pageId, b.pageId, e.pageId),
                repo.dao.pages(document.id).map { it.id },
            )
            assertEquals(
                repo.dao.pages(document.id).map { it.position }.distinct().size,
                repo.dao.pages(document.id).size,
            )
            // A missing anchor falls back to the end.
            val f = photo(after = "gone")
            assertEquals(repo.dao.pages(document.id).maxOf { it.position } + 1, f.position)
        } finally {
            CaptureTasks.decodeSlot.unlock()
            repo.dao.allDocuments().filter { it.id !in documentsBefore }.forEach { repo.deleteDocument(it) }
            repo.dao.allTasks().filter { it.id !in tasksBefore }.forEach {
                repo.database.openHelper.writableDatabase.execSQL("DELETE FROM local_tasks WHERE id=?", arrayOf(it.id))
            }
        }
    }
}
