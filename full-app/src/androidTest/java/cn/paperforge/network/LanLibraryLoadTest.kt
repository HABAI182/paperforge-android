package cn.paperforge.network

import androidx.test.core.app.ApplicationProvider
import cn.paperforge.app.PaperForgeApp
import cn.paperforge.app.data.PageRow
import cn.paperforge.network.lan.LanHttpServer
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The PC's library page as a browser loads it, against the phone's LAN server: every document's cover requested
 * six at a time (a browser's per-host connection limit), `/api/state` polled every 3 s as app.js does, and then
 * "下载 PDF" on a long scan. The library is seeded from the photos in <external files>/lanload/in (`pages`
 * argument: pages of the long scan, default 12; `others`: one-page scans beside it, default 10), all with the
 * WORKBOOK look, so covers and the PDF are made the way a real library makes them.
 *
 * Records time to first byte and total time of the download, every request's status, and requests that failed
 * at the connection (the browser's "network error"); report in <external files>/lanload/out/report.json.
 */
class LanLibraryLoadTest {
    /** Leaves a library for a real browser session against the running LAN service (`-e seed 1`; skipped otherwise). */
    @Test
    fun seedLibraryForBrowser() = runBlocking {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("seed") == "1")
        val app = ApplicationProvider.getApplicationContext<PaperForgeApp>()
        val repo = app.repository
        val photos = File(checkNotNull(app.getExternalFilesDir(null)), "lanload/in").listFiles().orEmpty().filter { it.extension.lowercase() == "jpg" }.sorted()
        assertTrue(photos.isNotEmpty())
        val pages = args.getString("pages")?.toInt() ?: 12
        for ((title, count, offset) in listOf(Triple("长扫描 $pages 页", pages, 0)) + (0 until (args.getString("others")?.toInt() ?: 10)).map { Triple("单页 $it", 1, it + 1) }) {
            val scan = repo.newScan().copy(title = title)
            repo.dao.putDocument(scan)
            for (i in 0 until count) {
                val file = repo.captureFile(scan.id)
                photos[(offset + i) % photos.size].copyTo(file)
                repo.dao.putPage(PageRow(UUID.randomUUID().toString(), scan.id, i, file.path, filter = "WORKBOOK"))
            }
        }
    }

    @Test
    fun libraryPageThenDownloadOfALongScan() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<PaperForgeApp>()
        val repo = app.repository
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        val pageCount = args.getString("pages")?.toInt() ?: 12
        val others = args.getString("others")?.toInt() ?: 10
        val base = checkNotNull(app.getExternalFilesDir(null))
        val photos = File(base, "lanload/in").listFiles().orEmpty().filter { it.extension.lowercase() == "jpg" }.sorted()
        assertTrue("no photos in lanload/in", photos.isNotEmpty())
        fun scanOf(title: String, count: Int, offset: Int): String {
            val scan = runBlocking { repo.newScan() }.copy(title = title)
            runBlocking { repo.dao.putDocument(scan) }
            for (i in 0 until count) {
                val file = repo.captureFile(scan.id)
                photos[(offset + i) % photos.size].copyTo(file)
                runBlocking { repo.dao.putPage(PageRow(UUID.randomUUID().toString(), scan.id, i, file.path, filter = "WORKBOOK")) }
            }
            return scan.id
        }
        val long = scanOf("长扫描-${UUID.randomUUID()}", pageCount, 0)
        val rest = (0 until others).map { scanOf("单页-${it / 2}", 1, it + 1) }
        val server = LanHttpServer(app, 0, "127.0.0.1")
        var cookie = ""
        val failures = AtomicInteger()
        val statuses = java.util.concurrent.ConcurrentHashMap<String, MutableList<Int>>()
        fun request(path: String, body: JSONObject? = null, firstByte: LongArray? = null, timeout: Int = 300_000): Pair<Int, ByteArray> {
            val started = System.nanoTime()
            val conn = URL("https://127.0.0.1:${server.port}$path").openConnection() as HttpsURLConnection
            conn.sslSocketFactory = LanTestTrust.factory(server.fingerprint)
            conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            conn.setRequestProperty("X-PaperForge-Request-Id", UUID.randomUUID().toString().replace("-", ""))
            conn.setRequestProperty("X-PaperForge-Time", System.currentTimeMillis().toString())
            conn.setRequestProperty("X-PaperForge-Epoch", server.epoch)
            if (cookie.isNotBlank()) conn.setRequestProperty("Cookie", cookie)
            conn.connectTimeout = 10_000
            conn.readTimeout = timeout
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = conn.responseCode
            firstByte?.set(0, (System.nanoTime() - started) / 1_000_000)
            conn.getHeaderField("Set-Cookie")?.let { cookie = it.substringBefore(';') }
            val bytes = (if (code < 400) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            conn.disconnect()
            return code to bytes
        }
        fun record(kind: String, path: String, body: JSONObject? = null) =
            try {
                request(path, body).first.also { statuses.getOrPut(kind) { java.util.Collections.synchronizedList(mutableListOf()) } += it }
            } catch (e: java.io.IOException) {
                failures.incrementAndGet()
                statuses.getOrPut("$kind-failed") { java.util.Collections.synchronizedList(mutableListOf()) } += -1
                -1
            }
        val report = JSONObject().put("pages", pageCount).put("others", others)
        try {
            assertEquals(
                200,
                request(
                    "/api/pair",
                    JSONObject().put("nonce", server.ticket.value.pin).put("name", "load-${UUID.randomUUID()}")
                        .put("certificateSha256", server.fingerprint).put("identityConfirmed", true),
                ).first,
            )
            val listed = JSONObject(String(request("/api/library").second)).getJSONArray("documents")
            val ids = (0 until listed.length()).map { listed.getJSONObject(it).getString("id") }
            assertTrue(long in ids && rest.all { it in ids })
            val polling = AtomicBoolean(true)
            val poller = Thread {
                while (polling.get()) {
                    record("state", "/api/state")
                    try { Thread.sleep(3000) } catch (_: InterruptedException) { return@Thread }
                }
            }.apply { start() }
            // The grid: covers six at a time, as a browser fetches them; "下载 PDF" is clicked once they start.
            val browser = Executors.newFixedThreadPool(6)
            val coversStarted = System.nanoTime()
            val covers = ids.map { id -> browser.submit { record("cover", "/library/$id/cover") } }
            Thread.sleep(500)
            // "下载 PDF" as app.js does it: prepare, poll every 700 ms, then fetch the finished file.
            val prepareStarted = System.nanoTime()
            var polls = 0
            var state: JSONObject
            do {
                state = JSONObject(String(request("/api/library/$long/prepare", JSONObject()).second))
                polls++
                if (state.getString("state") == "preparing") {
                    assertTrue(state.getInt("pages") == pageCount && state.getInt("percent") in 0..100)
                    Thread.sleep(700)
                }
            } while (state.getString("state") == "preparing")
            assertEquals(state.toString(), "ready", state.getString("state"))
            report.put("prepareMs", (System.nanoTime() - prepareStarted) / 1_000_000).put("preparePolls", polls)
            val ttfb = LongArray(1)
            val downloadStarted = System.nanoTime()
            val download =
                try {
                    request("/library/$long/pdf", firstByte = ttfb)
                } catch (e: java.io.IOException) {
                    failures.incrementAndGet()
                    report.put("downloadError", e.toString())
                    -1 to ByteArray(0)
                }
            val downloadMs = (System.nanoTime() - downloadStarted) / 1_000_000
            covers.forEach { it.get(10, TimeUnit.MINUTES) }
            val coversMs = (System.nanoTime() - coversStarted) / 1_000_000
            browser.shutdown()
            polling.set(false)
            poller.interrupt()
            poller.join()
            val pdfPages = if (download.first == 200) PDDocument.load(download.second).use { it.numberOfPages } else -1
            report
                .put("downloadStatus", download.first)
                .put("downloadFirstByteMs", ttfb[0])
                .put("downloadTotalMs", downloadMs)
                .put("downloadBytes", download.second.size)
                .put("downloadPdfPages", pdfPages)
                .put("coversAllMs", coversMs)
                .put("connectionFailures", failures.get())
                .put("statuses", JSONObject(statuses.mapValues { (_, v) -> JSONArray(v.groupingBy { it }.eachCount().map { "${it.key}x${it.value}" }) }))
            assertEquals(200, download.first)
            assertEquals(pageCount, pdfPages)
            assertEquals(0, failures.get())
            assertTrue("first byte took ${ttfb[0]} ms after the PDF was ready", ttfb[0] < 3000)
            // "下载所选": three documents, two with the same title, as one ZIP.
            val picked = listOf(long) + rest.take(2)
            for (id in picked) {
                while (JSONObject(String(request("/api/library/$id/prepare", JSONObject()).second)).getString("state") == "preparing")
                    Thread.sleep(300)
            }
            val zip = JSONObject(String(request("/api/library-zip", JSONObject().put("ids", JSONArray(picked))).second))
            val zipped = request("/library-zip/${zip.getString("token")}")
            assertEquals(200, zipped.first)
            assertEquals(zip.getLong("bytes"), zipped.second.size.toLong())
            val entries = mutableListOf<Pair<String, Int>>()
            java.util.zip.ZipInputStream(zipped.second.inputStream()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    entries += entry.name to PDDocument.load(input.readBytes()).use { it.numberOfPages }
                }
            }
            report.put("zipEntries", JSONArray(entries.map { "${it.first}:${it.second}" }))
            assertEquals(listOf(pageCount, 1, 1), entries.map { it.second })
            assertEquals(3, entries.map { it.first.lowercase() }.toSet().size)
            assertEquals(404, request("/library-zip/not-a-token").first)
        } finally {
            server.close()
            val out = File(base, "lanload/out").apply { mkdirs() }
            File(out, "report.json").writeText(report.toString(1))
            generateSequence(out) { it.parentFile }.takeWhile { it != base }.forEach { it.setReadable(true, false); it.setExecutable(true, false) }
            out.listFiles().orEmpty().forEach { it.setReadable(true, false) }
            (listOf(long) + rest).forEach { id -> runCatching { runBlocking { repo.dao.document(id)?.let { repo.deleteDocument(it) } } } }
        }
    }
}
