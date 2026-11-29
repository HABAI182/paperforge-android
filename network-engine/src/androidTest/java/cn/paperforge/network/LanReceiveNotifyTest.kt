package cn.paperforge.network

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import cn.paperforge.network.lan.LanLedger
import cn.paperforge.network.lan.LanSession
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * PC→phone through the real transfer service: while a file arrives the ongoing notification shows its progress,
 * and when it is verified the phone says so ("已收到 …") and keeps one copy, in 下载/PaperForge on Android 10+.
 */
class LanReceiveNotifyTest {
    @Test
    fun aReceivedFileIsAnnouncedAndSavedOnce() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        if (android.os.Build.VERSION.SDK_INT >= 33)
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        val ledger = LanLedger.get(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val name = "通知样本-${UUID.randomUUID().toString().take(8)}.pdf"
        val bytes = ByteArray(3 * 1048576 + 12345) { (it * 31 + 7).toByte() }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        LanSession.start(context, 0, 5)
        var id = ""
        try {
            val deadline = System.currentTimeMillis() + 20_000
            while (LanSession.server.value == null && System.currentTimeMillis() < deadline) Thread.sleep(100)
            val server = checkNotNull(LanSession.server.value) { "transfer service did not start" }
            var cookie = ""
            fun request(path: String, method: String = "GET", body: ByteArray? = null): Pair<Int, String> {
                val conn = URL("https://127.0.0.1:${server.port}$path").openConnection() as HttpsURLConnection
                conn.sslSocketFactory = LanTestTrust.factory(server.fingerprint)
                conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                conn.setRequestProperty("X-PaperForge-Request-Id", UUID.randomUUID().toString().replace("-", ""))
                conn.setRequestProperty("X-PaperForge-Time", System.currentTimeMillis().toString())
                conn.setRequestProperty("X-PaperForge-Epoch", server.epoch)
                if (cookie.isNotBlank()) conn.setRequestProperty("Cookie", cookie)
                conn.requestMethod = method
                conn.connectTimeout = 10_000
                conn.readTimeout = 60_000
                if (body != null) {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.outputStream.use { it.write(body) }
                }
                val code = conn.responseCode
                conn.getHeaderField("Set-Cookie")?.let { cookie = it.substringBefore(';') }
                val text = (if (code < 400) conn.inputStream else conn.errorStream)?.use { String(it.readBytes()) }.orEmpty()
                conn.disconnect()
                return code to text
            }
            val pair =
                JSONObject().put("nonce", server.ticket.value.pin).put("name", "通知验收")
                    .put("certificateSha256", server.fingerprint).put("identityConfirmed", true)
            assertEquals(200, request("/api/pair", "POST", pair.toString().toByteArray()).first)
            val start =
                JSONObject(
                    request(
                        "/api/uploads",
                        "POST",
                        JSONObject().put("name", name).put("size", bytes.size).put("sha256", hash)
                            .put("mime", "application/pdf").toString().toByteArray(),
                    ).second
                )
            id = start.getString("id")
            var offset = start.getLong("offset").toInt()
            var sawProgress = false
            while (offset < bytes.size) {
                val end = minOf(bytes.size, offset + 1048576)
                val (code, text) = request("/api/uploads/$id?offset=$offset", "PUT", bytes.copyOfRange(offset, end))
                assertEquals(text, 200, code)
                offset = end
                if (offset < bytes.size) {
                    // Between pieces the ongoing notification shows the file and its progress.
                    val until = System.currentTimeMillis() + 3000
                    while (!sawProgress && System.currentTimeMillis() < until) {
                        sawProgress =
                            manager.activeNotifications.any {
                                it.id == 42 && it.notification.extras.getCharSequence("android.text")?.contains("正在接收 $name") == true
                            }
                        if (!sawProgress) Thread.sleep(100)
                    }
                }
            }
            assertTrue("no progress in the ongoing notification", sawProgress)
            val row = checkNotNull(ledger.item(id))
            assertEquals("READY", row.state)
            assertEquals(hash, ledger.openRead(id).use { LanLedger.hash(it) })
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                assertTrue(row.saved.startsWith("content://"))
                assertFalse("the private copy is gone", ledger.file(id).exists())
                assertTrue(row.detail, row.detail.contains("下载/PaperForge"))
            }
            val until = System.currentTimeMillis() + 5000
            var done: android.app.Notification? = null
            while (done == null && System.currentTimeMillis() < until) {
                done = manager.activeNotifications.firstOrNull { it.id == 43 }?.notification
                if (done == null) Thread.sleep(100)
            }
            assertNotNull("no 已收到 notification", done)
            assertTrue(done!!.extras.getCharSequence("android.title").toString().contains(name))
            // A heads-up notification, with a shortcut to the Downloads list, and the transfer screen's card queued.
            assertEquals("lan-received", done.channelId)
            assertEquals(
                NotificationManager.IMPORTANCE_HIGH,
                manager.getNotificationChannel("lan-received").importance,
            )
            if (android.os.Build.VERSION.SDK_INT >= 29)
                assertEquals("在下载中查看", done.actions?.singleOrNull()?.title?.toString())
            assertTrue(id in LanSession.arrived.value)
        } finally {
            if (id.isNotEmpty()) ledger.remove(id, deleteSaved = true)
            ledger.peers.value.filter { it.name == "通知验收" }.forEach { ledger.revoke(it.id) }
            manager.cancel(43)
            LanSession.arrived.value = emptyList()
            LanSession.stop(context)
        }
    }
}
