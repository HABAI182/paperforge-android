package cn.paperforge.app.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class ExportSizeEstimateTest {
    @Test
    fun labelsStayRoughAndReadable() {
        assertEquals("约 1 KB", ExportSizeEstimate.label(300))
        assertEquals("约 820 KB", ExportSizeEstimate.label(820 * 1024L))
        assertEquals("约 3.4 MB", ExportSizeEstimate.label((3.4 * 1024 * 1024).toLong()))
        assertEquals("约 26 MB", ExportSizeEstimate.label(27_000_000))
    }

    @Test
    fun totalScalesTheSampleByThePageCount() {
        assertEquals(10 * 500_000L + 1_500L + 400L * 10, ExportSizeEstimate.total(500_000L, 10))
    }

    @Test
    fun sampleIsTheMiddlePage() {
        assertEquals(null, ExportSizeEstimate.sample(emptyList()))
    }
}
