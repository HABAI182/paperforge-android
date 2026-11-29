package cn.paperforge.app

import android.Manifest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * The camera's 自动裁切 / 不裁切 chip is the 默认不裁切 setting itself: one tap switches it (and pauses auto-shutter,
 * shown as 自动·暂停), and the very next photo keeps the whole frame. Screenshots in <external files>/camera-chip.
 */
class CameraFullFrameChipTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val vm
        get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]

    private fun shot(name: String) {
        val b = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val out = File(checkNotNull(compose.activity.getExternalFilesDir(null)), "camera-chip").apply { mkdirs() }
        File(out, name).outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        b.recycle()
    }

    @Test
    fun chipSwitchesTheSettingAndTheNextPhotoKeepsTheWholeFrame() =
        runBlocking<Unit> {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                .uiAutomation
                .grantRuntimePermission(vm.repo.context.packageName, Manifest.permission.CAMERA)
            val keep = UserSettings[SettingKeys.KeepFullFrame]
            val auto = UserSettings[SettingKeys.AutoShutter]
            val review = UserSettings[SettingKeys.ReviewAfterCapture]
            val timer = UserSettings[SettingKeys.CaptureTimer]
            compose.runOnIdle {
                UserSettings.set(SettingKeys.KeepFullFrame.name, false)
                UserSettings.set(SettingKeys.AutoShutter, true)
                UserSettings.set(SettingKeys.ReviewAfterCapture, false)
                UserSettings.set(SettingKeys.CaptureTimer, 0f)
                vm.newScan()
            }
            var document: String? = null
            try {
                compose.waitUntil(15_000) { vm.selected.value != null && vm.screen.value == "capture" && !vm.busy.value }
                document = vm.selected.value?.id
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("camera-full-frame").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("camera-full-frame").assertIsNotSelected()
                compose.onNodeWithText("自动裁切").assertExists()
                compose.onNodeWithText("自动").assertExists()

                compose.onNodeWithTag("camera-full-frame").performClick()
                compose.waitForIdle()
                assertTrue("the chip is the 默认不裁切 setting", UserSettings[SettingKeys.KeepFullFrame])
                compose.onNodeWithTag("camera-full-frame").assertIsSelected()
                compose.onNodeWithText("不裁切").assertExists()
                compose.onNodeWithText("自动·暂停").assertExists()
                shot("chip-on.png")

                // Manual shutter: the photo taken right now keeps the whole frame.
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithContentDescription("拍照").fetchSemanticsNodes().any {
                        !it.config.contains(SemanticsProperties.Disabled)
                    }
                }
                compose.onNodeWithContentDescription("拍照").performClick()
                val id = checkNotNull(document)
                val until = System.currentTimeMillis() + 120_000
                var method: String? = null
                while (System.currentTimeMillis() < until && method != "full-frame-setting") {
                    method = vm.repo.dao.pages(id).firstOrNull()?.detectionMethod
                    Thread.sleep(300)
                }
                assertEquals("full-frame-setting", method)

                compose.onNodeWithTag("camera-full-frame").performClick()
                compose.waitForIdle()
                assertFalse(UserSettings[SettingKeys.KeepFullFrame])
                compose.onNodeWithText("自动裁切").assertExists()
                compose.onNodeWithText("自动").assertExists()
                shot("chip-off.png")
            } finally {
                compose.runOnIdle {
                    UserSettings.set(SettingKeys.KeepFullFrame.name, keep)
                    UserSettings.set(SettingKeys.AutoShutter, auto)
                    UserSettings.set(SettingKeys.ReviewAfterCapture, review)
                    UserSettings.set(SettingKeys.CaptureTimer, timer)
                }
                document?.let { id -> vm.repo.dao.document(id)?.let { vm.repo.deleteDocument(it) } }
            }
        }
}
