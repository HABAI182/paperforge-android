package cn.paperforge.network

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.paperforge.network.lan.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Executes the shipped HTML/JS in the Android browser engine, including incremental SHA and PUT.
 */
@RunWith(AndroidJUnit4::class)
class LanBrowserTest {
    @Test
    fun shippedBrowserClientPairsAndSendsBinary() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ledger = LanLedger.get(context)
        val before = ledger.items.value.map { it.id }.toSet()
        val peersBefore = ledger.peers.value.map { it.id }.toSet()
        val proof = File(context.getExternalFilesDir(null), "issue4").apply { mkdirs() }
        val bytes = ByteArray(400003) { ((it * 17 + 31) % 256).toByte() }
        val expected = LanLedger.digest(bytes)
        val server = LanHttpServer(context, 0, "127.0.0.1")
        var view: WebView? = null
        ActivityScenario.launch(LanActivity::class.java).use { scenario ->
            fun js(code: String): String {
                val ready = CountDownLatch(1)
                var value = ""
                scenario.onActivity {
                    view!!.evaluateJavascript(code) {
                        value = it
                        ready.countDown()
                    }
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                return value
            }
            try {
                scenario.onActivity { activity ->
                    view =
                        WebView(activity).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            webViewClient = LanTestTrust.browser(server.fingerprint)
                        }
                    activity.setContentView(view)
                    view!!.loadUrl(
                        "https://127.0.0.1:${server.port}/#pair=${server.ticket.value.nonce}&cert=${server.fingerprint}"
                    )
                }
                val deadline = System.currentTimeMillis() + 15000
                while (
                    System.currentTimeMillis() < deadline &&
                        js(
                            "document.getElementById('certificate-fingerprint')?.textContent.length > 0"
                        ) != "true"
                ) Thread.sleep(100)
                js(
                    "(()=>{document.getElementById('identity-confirmed').checked=true;document.getElementById('pair-form').requestSubmit();return true;})()"
                )
                while (
                    System.currentTimeMillis() < deadline &&
                        js("document.getElementById('workspace')?.hidden === false") != "true"
                ) Thread.sleep(100)
                assertEquals("true", js("document.getElementById('workspace').hidden === false"))
                js(
                    "(()=>{const a=new Uint8Array(400003);for(let i=0;i<a.length;i++)a[i]=(i*17+31)%256;const dt=new DataTransfer();dt.items.add(new File([a],'浏览器样本.bin',{type:'application/octet-stream'}));const input=document.getElementById('files');input.files=dt.files;input.dispatchEvent(new Event('change'));document.querySelector('#upload-queue button').click();return true;})()"
                )
                while (
                    System.currentTimeMillis() < deadline &&
                        ledger.items.value.none { it.id !in before && it.state == "READY" }
                ) Thread.sleep(100)
                val row = ledger.items.value.first { it.id !in before && it.name == "浏览器样本.bin" }
                assertEquals("READY", row.state)
                assertEquals(expected, ledger.openRead(row.id).use { LanLedger.hash(it) })

                // One copy, in 下载/PaperForge on Android 10+: the private payload is gone, the public file is whole.
                ledger.item(row.id)!!.let { done ->
                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                        assertTrue(done.saved, done.saved.startsWith("content://"))
                        assertFalse(ledger.file(done.id).exists())
                        context.contentResolver
                            .query(android.net.Uri.parse(done.saved), arrayOf(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.provider.MediaStore.MediaColumns.SIZE), null, null, null)!!
                            .use { c ->
                                assertTrue(c.moveToFirst())
                                assertEquals("Download/PaperForge/", c.getString(0))
                                assertEquals(done.total, c.getLong(1))
                            }
                    }
                }
                // The phone marks the file ready before its answer (after the move to 下载) reaches the page.
                var queueText = ""
                val shown = System.currentTimeMillis() + 10_000
                while (System.currentTimeMillis() < shown) {
                    queueText = js("document.getElementById('upload-queue').textContent")
                    if (queueText.contains("手机已接收并核对")) break
                    Thread.sleep(100)
                }
                assertTrue(queueText, queueText.contains("手机已接收并核对"))
                // 从手机领取: a phone-sent file downloads inside the tab (fetch, then a Blob), never through the browser's
                // download manager, which desktop Chrome/Edge fail on the phone's self-signed certificate.
                val peerId = ledger.peers.value.first { it.id !in peersBefore }.id
                val sent = ByteArray(102_400) { (it % 251).toByte() }
                val sentFile =
                    ledger.file(java.util.UUID.randomUUID().toString()).apply {
                        parentFile!!.mkdirs()
                        writeBytes(sent)
                    }
                try {
                    kotlinx.coroutines.runBlocking {
                        ledger.add(
                            androidx.core.content.FileProvider.getUriForFile(
                                context,
                                NetworkFiles.authority(context),
                                sentFile,
                                "手机发出 样本.bin",
                            ),
                            peerId,
                        )
                    }
                    val listed = System.currentTimeMillis() + 20_000
                    while (
                        System.currentTimeMillis() < listed &&
                            js("!!document.querySelector('#downloads button.download')") != "true"
                    ) Thread.sleep(200)
                    assertEquals("\"从手机领取 1\"", js("document.getElementById('jump-receive').textContent"))
                    js("window.pfLastDownload=null;document.querySelector('#downloads button.download').click()")
                    var got = "null"
                    val fetched = System.currentTimeMillis() + 20_000
                    while (System.currentTimeMillis() < fetched && got == "null") {
                        got = js("window.pfLastDownload?window.pfLastDownload.bytes:null")
                        Thread.sleep(100)
                    }
                    assertEquals("102400", got)
                    assertTrue(js("document.getElementById('notice').textContent").contains("已下载"))
                } finally {
                    sentFile.delete()
                    sentFile.parentFile?.delete()
                }
                scenario.onActivity {
                    Bitmap.createBitmap(view!!.width, view!!.height, Bitmap.Config.ARGB_8888)
                        .also { bitmap ->
                            view!!.draw(Canvas(bitmap))
                            proof.resolve("browser.png").outputStream().use {
                                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                            }
                            bitmap.recycle()
                        }
                }
                proof
                    .resolve("browser.json")
                    .writeText(
                        JSONObject()
                            .put("engine", "Android WebView / shipped assets")
                            .put("bytes", bytes.size)
                            .put("sha256", expected)
                            .put("verified", true)
                            .put("body", js("document.body.innerText"))
                            .toString(2)
                    )
            } finally {
                scenario.onActivity { view?.destroy() }
                server.close()
                ledger.items.value.filter { it.id !in before }.forEach { ledger.remove(it.id, deleteSaved = true) }
                ledger.peers.value.filter { it.id !in peersBefore }.forEach { ledger.revoke(it.id) }
            }
        }
    }
}
