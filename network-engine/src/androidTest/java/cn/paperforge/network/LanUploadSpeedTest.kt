package cn.paperforge.network

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import cn.paperforge.network.lan.LanHttpServer
import cn.paperforge.network.lan.LanLedger
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * PC→phone upload speed over the LAN server's real HTTPS path, as the page sends it: a file in pieces of 1 MiB
 * (the page before) and 8 MiB (now), each piece its own connection. `mib` argument: file size, default 48.
 * Report: <external files>/lanspeed/report.json (MB/s per piece size, end to end including the final hash check
 * and the move to 下载/PaperForge).
 */
class LanUploadSpeedTest {
    @Test
    fun uploadSpeedByPieceSize() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ledger = LanLedger.get(context)
        val mib = InstrumentationRegistry.getArguments().getString("mib")?.toInt() ?: 48
        val bytes = ByteArray(mib * 1048576).also { java.util.Random(7).nextBytes(it) }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val server = LanHttpServer(context, 0, "127.0.0.1")
        val report = JSONObject().put("mib", mib)
        val created = mutableListOf<String>()
        var cookie = ""
        fun request(path: String, method: String = "GET", body: ByteArray? = null, from: Int = 0, length: Int = body?.size ?: 0): Pair<Int, String> {
            val conn = URL("https://127.0.0.1:${server.port}$path").openConnection() as HttpsURLConnection
            conn.sslSocketFactory = LanTestTrust.factory(server.fingerprint)
            conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            conn.setRequestProperty("X-PaperForge-Request-Id", UUID.randomUUID().toString().replace("-", ""))
            conn.setRequestProperty("X-PaperForge-Time", System.currentTimeMillis().toString())
            conn.setRequestProperty("X-PaperForge-Epoch", server.epoch)
            if (cookie.isNotBlank()) conn.setRequestProperty("Cookie", cookie)
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 120_000
            if (body != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(length)
                conn.outputStream.use { it.write(body, from, length) }
            }
            val code = conn.responseCode
            conn.getHeaderField("Set-Cookie")?.let { cookie = it.substringBefore(';') }
            val text = (if (code < 400) conn.inputStream else conn.errorStream)?.use { String(it.readBytes()) }.orEmpty()
            conn.disconnect()
            return code to text
        }
        try {
            val pair =
                JSONObject().put("nonce", server.ticket.value.pin).put("name", "速度验收")
                    .put("certificateSha256", server.fingerprint).put("identityConfirmed", true)
            assertEquals(200, request("/api/pair", "POST", pair.toString().toByteArray()).first)
            val runs = JSONArray()
            for (piece in listOf(1, 8, 1, 8)) {
                val name = "速度样本-$piece-${UUID.randomUUID().toString().take(6)}.bin"
                val started = System.nanoTime()
                val start =
                    JSONObject(
                        request(
                            "/api/uploads",
                            "POST",
                            JSONObject().put("name", name).put("size", bytes.size).put("sha256", hash)
                                .put("mime", "application/octet-stream").toString().toByteArray(),
                        ).second
                    )
                val id = start.getString("id").also { created += it }
                var offset = 0
                while (offset < bytes.size) {
                    val length = minOf(piece * 1048576, bytes.size - offset)
                    val (code, text) = request("/api/uploads/$id?offset=$offset", "PUT", bytes, offset, length)
                    assertEquals(text, 200, code)
                    offset += length
                }
                val ms = (System.nanoTime() - started) / 1e6
                assertEquals("READY", ledger.item(id)!!.state)
                assertEquals(hash, ledger.openRead(id).use { LanLedger.hash(it) })
                runs.put(JSONObject().put("pieceMiB", piece).put("ms", ms).put("mbPerS", mib * 1.048576 / (ms / 1000)))
                ledger.remove(id, deleteSaved = true)
            }
            report.put("runs", runs)
        } finally {
            server.close()
            created.forEach { runCatching { ledger.remove(it, deleteSaved = true) } }
            ledger.peers.value.filter { it.name == "速度验收" }.forEach { ledger.revoke(it.id) }
            val out = File(checkNotNull(context.getExternalFilesDir(null)), "lanspeed").apply { mkdirs() }
            File(out, "report.json").writeText(report.toString(1))
        }
    }
}
