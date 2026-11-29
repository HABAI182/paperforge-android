package cn.paperforge.network

import android.content.Context
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import cn.paperforge.network.lan.LanHttpServer
import cn.paperforge.network.lan.LanLedger
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URL
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * What a browser's download manager sees on the wire: a plain GET with the session cookie and navigation headers, no
 * page headers. The response must be complete HTTP/1.1 (status, exact Content-Length, attachment name) and the
 * phone must end the TLS session cleanly (close_notify), or Chromium reports the download as a network failure.
 */
class LanDownloadFramingTest {
    private class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray, val cleanClose: Boolean)

    private fun line(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return String(out.toByteArray(), Charsets.ISO_8859_1)
    }

    private fun raw(server: LanHttpServer, path: String, cookie: String): Response {
        val socket = LanTestTrust.factory(server.fingerprint).createSocket("127.0.0.1", server.port) as SSLSocket
        socket.soTimeout = 15_000
        socket.use {
            it.startHandshake()
            it.outputStream.write(
                ("GET $path HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\nConnection: keep-alive\r\n" +
                        "Upgrade-Insecure-Requests: 1\r\nAccept: text/html,application/xhtml+xml,*/*;q=0.8\r\n" +
                        "Sec-Fetch-Site: same-origin\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\n" +
                        "Accept-Encoding: gzip, deflate, br\r\nCookie: $cookie\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
            )
            it.outputStream.flush()
            val input = it.inputStream
            val status = line(input).split(' ')[1].toInt()
            val headers = linkedMapOf<String, String>()
            while (true) {
                val header = line(input)
                if (header.isEmpty()) break
                headers[header.substringBefore(':').trim().lowercase()] = header.substringAfter(':').trim()
            }
            val length = checkNotNull(headers["content-length"]) { "no Content-Length: $headers" }.toInt()
            val body = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(body, read, length - read)
                assertTrue("connection ended after $read of $length bytes", n > 0)
                read += n
            }
            // Nothing after the body, then a clean end of the TLS session (close_notify reads as -1, not an error).
            val clean =
                try {
                    input.read() == -1
                } catch (e: java.io.IOException) {
                    false
                }
            return Response(status, headers, body, clean)
        }
    }

    @Test
    fun everyDownloadRouteIsCompleteHttpWithACleanTlsClose() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ledger = LanLedger.get(context)
        val server = LanHttpServer(context, 0, "127.0.0.1")
        var cookie = ""
        val created = mutableListOf<String>()
        val source = ledger.file(UUID.randomUUID().toString()).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(102_400) { (it % 251).toByte() }) }
        fun api(path: String, body: JSONObject): Int {
            val conn = URL("https://127.0.0.1:${server.port}$path").openConnection() as HttpsURLConnection
            conn.sslSocketFactory = LanTestTrust.factory(server.fingerprint)
            conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            conn.setRequestProperty("X-PaperForge-Request-Id", UUID.randomUUID().toString().replace("-", ""))
            conn.setRequestProperty("X-PaperForge-Time", System.currentTimeMillis().toString())
            conn.setRequestProperty("X-PaperForge-Epoch", server.epoch)
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            conn.getHeaderField("Set-Cookie")?.let { cookie = it.substringBefore(';') }
            conn.disconnect()
            return code
        }
        try {
            assertEquals(
                200,
                api(
                    "/api/pair",
                    JSONObject().put("nonce", server.ticket.value.pin).put("name", "下载验收")
                        .put("certificateSha256", server.fingerprint).put("identityConfirmed", true),
                ),
            )
            val peer = ledger.peers.value.last()
            val row = kotlinx.coroutines.runBlocking {
                ledger.add(FileProvider.getUriForFile(context, NetworkFiles.authority(context), source, "手机发出 样本.bin"), peer.id)
            }
            created += row.id
            val deadline = System.currentTimeMillis() + 20_000
            while (ledger.item(row.id)?.state == "ADDING" && System.currentTimeMillis() < deadline) Thread.sleep(100)
            for (attempt in 1..3) {
                val r = raw(server, "/download/${row.id}", cookie)
                assertEquals(r.headers.toString(), 200, r.status)
                assertEquals(102_400, r.body.size)
                assertArrayEquals(source.readBytes(), r.body)
                assertEquals("close", r.headers["connection"])
                assertTrue(r.headers.toString(), r.headers["content-disposition"].orEmpty().startsWith("attachment; filename*=UTF-8''"))
                assertTrue("TLS session not closed cleanly (attempt $attempt)", r.cleanClose)
            }
            // Without the session cookie the phone answers, it does not drop the connection.
            val denied = raw(server, "/download/${row.id}", "pf_session=wrong")
            assertEquals(401, denied.status)
            assertTrue(denied.cleanClose)
        } finally {
            server.close()
            created.forEach { ledger.remove(it) }
            ledger.peers.value.filter { it.name == "下载验收" }.forEach { ledger.revoke(it.id) }
            source.delete()
            source.parentFile?.delete()
        }
    }
}
