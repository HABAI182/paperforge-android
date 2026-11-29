package cn.paperforge.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import cn.paperforge.network.lan.LanActivity
import cn.paperforge.network.lan.LanItem
import cn.paperforge.network.lan.LanLedger
import cn.paperforge.network.lan.LanSession
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * A file just received from a browser is announced on the transfer screen at once: a card naming it and where it is
 * (下载/PaperForge), with 打开, 导入 PaperForge and 在下载中查看. Screenshot in <external files>/lan-arrived.
 */
class LanArrivedCardTest {
    @get:Rule val compose = createAndroidComposeRule<LanActivity>()

    @Test
    fun aReceivedFileGetsACardWithItsPlaceAndActions() {
        val context = compose.activity.applicationContext
        val ledger = LanLedger.get(context)
        val id = UUID.randomUUID().toString()
        val name = "到达卡片-${id.take(6)}.pdf"
        try {
            ledger.file(id).apply {
                parentFile!!.mkdirs()
                writeBytes("%PDF-1.4\n% PaperForge arrival card\n".toByteArray())
            }
            ledger.update(LanItem(id, name, "IN", ledger.file(id).length(), "0".repeat(64), "application/pdf", "READY", ledger.file(id).length()))
            val moved = ledger.publish(id)
            compose.runOnIdle { LanSession.arrived.value = listOf(id) }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("已收到 $name").fetchSemanticsNodes().isNotEmpty() }
            if (moved) compose.onNodeWithText("已存入 下载/PaperForge/", substring = true).assertExists()
            compose.onNodeWithText("打开").assertExists()
            compose.onNodeWithText("导入 PaperForge").assertExists()
            if (moved) compose.onNodeWithText("在下载中查看").assertExists()
            val shot =
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            if (shot != null) {
                val out = File(checkNotNull(context.getExternalFilesDir(null)), "lan-arrived").apply { mkdirs() }
                File(out, "card.png").outputStream().use { shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                shot.recycle()
            }
            compose.onNodeWithText("知道了").performClick()
            compose.waitForIdle()
            assertTrue(LanSession.arrived.value.isEmpty())
            compose.onNodeWithText("已收到 $name").assertDoesNotExist()
        } finally {
            LanSession.arrived.value = emptyList()
            ledger.remove(id, deleteSaved = true)
        }
    }
}
