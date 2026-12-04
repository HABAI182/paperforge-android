package cn.paperforge.app.model

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The export dialog offered 85 while the workers fell back to 90; one constant now serves both. */
class ScanExportDefaultsTest {
    @Test
    fun optionsUseTheSharedDefault() {
        assertEquals(85, ScanExportOptions.DEFAULT_QUALITY)
        assertEquals(ScanExportOptions.DEFAULT_QUALITY, ScanExportOptions().quality)
    }

    @Test
    fun noWorkerKeepsItsOwnQualityFallback() {
        val pdf = File("src/main/java/cn/paperforge/app/pdf")
        listOf("ExportWorker.kt", "AutoExportWorker.kt").forEach { name ->
            val source = File(pdf, name).readText()
            assertTrue("$name still has a literal quality fallback", !Regex("""\("quality",\s*\d+\)""").containsMatchIn(source))
        }
    }
}
