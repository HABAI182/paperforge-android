package cn.paperforge.network

import org.junit.Assert.*
import org.junit.Test

class UpdateCleanupTest {
    private fun sha(c: Char) = c.toString().repeat(64)

    private val app = "cn.paperforge.app"
    private val apk = 189_305_577L

    private fun download(c: Char, partial: Boolean = false) =
        if (partial) listOf(StoredFile(sha(c) + ".part", 40_000_000))
        else listOf(StoredFile(sha(c) + ".apk", apk), StoredFile(sha(c) + ".apk.json", 900))

    private fun names(plan: CleanupPlan) = plan.files.map { it.name }.toSet()

    @Test
    fun installedAndOlderVersionsGoNewerAndActiveDownloadsStay() {
        val records =
            listOf(
                StoredRecord(sha('a'), app, 20045, "READY"), // older than installed
                StoredRecord(sha('b'), app, 20046, "READY"), // the installed version
                StoredRecord(sha('c'), app, 20047, "READY"), // newer, waiting to be installed
                StoredRecord(sha('d'), app, 20048, "RUNNING"), // downloading
                StoredRecord(sha('e'), app, 20049, "PAUSED"), // resumable
                StoredRecord(sha('f'), app, 20044, "VERIFYING"), // old but still being verified
            )
        val files =
            download('a') + download('b') + download('c') + download('d', partial = true) +
                download('e', partial = true) + download('f', partial = true) +
                StoredFile("downloads.json", 4_000) + StoredFile("downloads.json.bak", 4_000) +
                StoredFile("notes.txt", 10)
        val plan = UpdateCleanup.plan(files, records, mapOf(app to 20046L), integrated = true)
        assertEquals(
            setOf(sha('a') + ".apk", sha('a') + ".apk.json", sha('b') + ".apk", sha('b') + ".apk.json"),
            names(plan),
        )
        assertEquals(setOf(sha('a'), sha('b')), plan.records)
        assertEquals(2, plan.packages)
        assertEquals(2 * (apk + 900), plan.bytes)
    }

    @Test
    fun unfinishedWorkProtectsADownloadWhateverItsRowSays() {
        val records = listOf(StoredRecord(sha('a'), app, 20040, "READY"))
        val plan =
            UpdateCleanup.plan(
                download('a') + download('a', partial = true),
                records,
                mapOf(app to 20046L),
                integrated = true,
                running = setOf(sha('a')),
            )
        assertTrue(plan.empty)
    }

    @Test
    fun orphansGoAndFailedPartialsOnlyOnRequest() {
        val records = listOf(StoredRecord(sha('c'), app, 20050, "FAILED"))
        val files = download('c', partial = true) + download('9') // no row for 9...9
        val auto = UpdateCleanup.plan(files, records, mapOf(app to 20046L), integrated = true, supersededOnly = true)
        assertEquals(setOf(sha('9') + ".apk", sha('9') + ".apk.json"), names(auto))
        assertTrue(auto.records.isEmpty())
        val manual = UpdateCleanup.plan(files, records, mapOf(app to 20046L), integrated = true)
        assertEquals(setOf(sha('9') + ".apk", sha('9') + ".apk.json", sha('c') + ".part"), names(manual))
        // The failed row stays: the screen still offers 重新下载 for it.
        assertTrue(manual.records.isEmpty())
        assertEquals(2, manual.packages)
    }

    @Test
    fun oldSeparateModulesGoOnlyInTheIntegratedApp() {
        val records = listOf(StoredRecord(sha('o'), "cn.paperforge.office", 20030, "READY"))
        val installedOnlyApp = mapOf(app to 20046L)
        assertEquals(setOf(sha('o')), UpdateCleanup.plan(download('o'), records, installedOnlyApp, integrated = true).records)
        // The stand-alone network tool may still install a separate module that is not installed yet.
        assertTrue(UpdateCleanup.plan(download('o'), records, installedOnlyApp, integrated = false).empty)
    }

    @Test
    fun theAppsOwnDownloadsStayWhenItsVersionIsUnknown() {
        val records = listOf(StoredRecord(sha('a'), app, 20040, "READY"))
        assertTrue(UpdateCleanup.plan(download('a'), records, emptyMap(), integrated = true).empty)
    }

    @Test
    fun sizesReadLikeTheScreen() {
        assertEquals("189.3 MB", UpdateCleanup.size(apk))
        assertEquals("1.1 GB", UpdateCleanup.size(6 * apk))
        assertEquals("900 B", UpdateCleanup.size(900))
        assertEquals("40 KB", UpdateCleanup.size(40_000))
    }
}
