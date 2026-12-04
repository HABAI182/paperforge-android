package cn.paperforge.app

import android.app.LocaleManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.paperforge.app.data.PageRow
import cn.paperforge.network.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The polished screens at the system font sizes people use (100 %, 115 %, 130 %), with the phone's language list
 * Chinese-first / English-second (the case that showed English buttons) and English-only:
 * - Android resolves the Chinese strings for [zh-CN, en-US] and [zh-TW, en-US], English for [en-US, zh-CN];
 * - About: both pills show their whole label in at most two lines and stay inside the dialog;
 * - export dialog, 设置 · 扫描与拍摄 and 检查更新 (with a failed download row): no button is cut off.
 *
 * Screenshots go to files/corpus-out/fontscale/<shotPrefix>-*.png. With the instrumentation argument shotsOnly=true
 * the layout checks are skipped, so the same test takes the "before" pictures on an older build.
 */
class FontScaleLocaleUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context
        get() = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val prefix = args.getString("shotPrefix") ?: "new"
    private val verify = args.getString("shotsOnly") != "true"
    private val scales = listOf(1.0f, 1.15f, 1.3f)
    private val out by lazy { File(context.filesDir, "corpus-out/fontscale").apply { mkdirs() } }
    private var savedScale = "1.0"
    private var savedLocales: LocaleList = LocaleList.getEmptyLocaleList()

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().toString(Charsets.UTF_8)
        }

    private val locales
        get() = context.getSystemService(LocaleManager::class.java)

    @Before
    fun remember() {
        savedScale = shell("settings get system font_scale").trim().takeIf { it.toFloatOrNull() != null } ?: "1.0"
        savedLocales = locales.applicationLocales
    }

    @After
    fun restore() {
        shell("settings put system font_scale $savedScale")
        locales.applicationLocales = savedLocales
    }

    private fun fontScale(scale: Float) {
        shell("settings put system font_scale $scale")
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until && kotlin.math.abs(context.resources.configuration.fontScale - scale) > .01f)
            Thread.sleep(100)
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        Thread.sleep(500)
        val image = instrumentation.uiAutomation.takeScreenshot() ?: return
        try {
            File(out, "$prefix-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            image.recycle()
        }
    }

    private fun waitTag(tag: String) =
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun waitText(text: String) =
        compose.waitUntil(20_000) { compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun bounds(matcher: SemanticsNodeInteraction): Rect = matcher.fetchSemanticsNode().boundsInRoot

    private fun scaleName(scale: Float) = "${Math.round(scale * 100)}"

    /** Whole and shown size agree: a control that is half on screen or cut by its container is a defect. */
    private fun assertNotCut(label: String, node: SemanticsNodeInteraction) {
        val semantics = node.fetchSemanticsNode()
        val whole = semantics.size
        val shown = semantics.boundsInRoot
        assertTrue("$label cut: ${shown.height}/${whole.height}", shown.height <= 0f || shown.height >= whole.height - 1)
        assertTrue("$label cut: ${shown.width}/${whole.width}", shown.width <= 0f || shown.width >= whole.width - 1)
    }

    @Test
    fun chineseFirstLocaleListResolvesChineseStrings() {
        fun licenses(tags: String): String {
            val configuration = android.content.res.Configuration(context.resources.configuration)
            configuration.setLocales(LocaleList.forLanguageTags(tags))
            val resources = context.createConfigurationContext(configuration).resources
            return resources.getString(resources.getIdentifier("about_licenses", "string", context.packageName))
        }
        assertEquals("开源许可", licenses("zh-CN,en-US"))
        assertEquals("开源许可", licenses("zh-TW,en-US"))
        assertEquals("开源许可", licenses("zh-Hans-CN,en-GB"))
        assertEquals("Open Source Licenses", licenses("en-US,zh-CN"))
        assertEquals("开源许可", licenses("fr-FR"))
    }

    @Test
    fun aboutPillsFitAtEveryScaleAndLanguage() {
        for (tags in listOf("zh-CN,en-US", "en-US")) {
            locales.applicationLocales = LocaleList.forLanguageTags(tags)
            for (scale in scales) {
                fontScale(scale)
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity {
                        val vm = ViewModelProvider(it)[MainViewModel::class.java]
                        vm.screen.value = "home"
                        vm.homeTab.value = 3
                    }
                    waitText("版本信息与开源声明")
                    compose.onNodeWithText("版本信息与开源声明", useUnmergedTree = true).performScrollTo().performClick()
                    waitTag("about-open-acknowledgments")
                    compose.onNodeWithTag("about-open-acknowledgments", useUnmergedTree = true).performScrollTo()
                    shot("about-${tags.substringBefore(',')}-${scaleName(scale)}")
                    if (verify) {
                        if (tags.startsWith("zh")) {
                            compose.onNodeWithText("开源许可", useUnmergedTree = true).assertExists()
                            compose.onNodeWithText("致谢", useUnmergedTree = true).assertExists()
                        }
                        val root = compose.onAllNodes(isRoot()).fetchSemanticsNodes().maxBy { it.size.width }.boundsInRoot
                        val density = context.resources.displayMetrics.density
                        for (tag in listOf("about-open-licenses", "about-open-acknowledgments")) {
                            val pill = compose.onNodeWithTag(tag, useUnmergedTree = true)
                            val box = bounds(pill)
                            // Two lines of a label button at 130 % stay well under 100 dp; the old six-line pill was ~190 dp.
                            assertTrue("$tags $scale $tag ${box.height / density} dp tall", box.height / density < 100f)
                            assertTrue("$tags $scale $tag leaves the dialog", box.right <= root.right + 1f)
                            assertNotCut(tag, pill)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun exportDialogAtEveryScale() =
        runBlocking<Unit> {
            val repo = (context.applicationContext as PaperForgeApp).repository
            val doc = repo.newScan().copy(title = "字号检查", listed = true)
            repo.dao.putDocument(doc)
            val pages =
                (0 until 3).map { index ->
                    val file = repo.captureFile(doc.id)
                    Bitmap.createBitmap(1240, 1754, Bitmap.Config.ARGB_8888).also { b ->
                        b.eraseColor(Color.WHITE)
                        val paint = Paint().apply { color = Color.BLACK; textSize = 48f }
                        repeat(20) { line -> Canvas(b).drawText("第 ${index + 1} 页 · 第 ${line + 1} 行文字", 80f, 140f + line * 76f, paint) }
                        file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                        b.recycle()
                    }
                    PageRow(UUID.randomUUID().toString(), doc.id, index, file.path, filter = "AUTO").also { repo.dao.putPage(it) }
                }
            try {
                for (scale in scales) {
                    fontScale(scale)
                    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                        scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].open(doc) }
                        compose.waitUntil(20_000) {
                            compose.onAllNodesWithContentDescription("导出 PDF").fetchSemanticsNodes().isNotEmpty()
                        }
                        compose.onNodeWithContentDescription("导出 PDF").performClick()
                        waitText("文件名")
                        if (verify) compose.waitUntil(30_000) {
                            compose.onAllNodesWithText("预计大小", substring = true).fetchSemanticsNodes().isNotEmpty()
                        }
                        shot("export-${scaleName(scale)}")
                        if (verify) {
                            for (label in listOf("生成 PDF", "取消")) assertNotCut(label, compose.onNodeWithText(label, useUnmergedTree = true))
                            compose.onNodeWithTag("export-reset", useUnmergedTree = true).performScrollTo()
                            compose.onNodeWithText("证件双面合版", useUnmergedTree = true).performScrollTo()
                            shot("export-${scaleName(scale)}-chips")
                            assertNotCut("证件双面合版", compose.onNodeWithText("证件双面合版", useUnmergedTree = true))
                        }
                    }
                }
            } finally {
                pages.forEach { File(it.original).delete() }
                repo.deleteDocument(doc)
            }
        }

    @Test
    fun cameraSettingsAtEveryScale() {
        for (scale in scales) {
            fontScale(scale)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    val vm = ViewModelProvider(it)[MainViewModel::class.java]
                    vm.settingsSection.value = "scan"
                    vm.screen.value = "settings"
                }
                waitText("显示纸边框")
                shot("settings-scan-${scaleName(scale)}")
                compose.onNodeWithText("显示纸边框", useUnmergedTree = true).performScrollTo()
                shot("settings-scan-${scaleName(scale)}-lower")
                if (verify) {
                    compose.onNodeWithText("智能识别纸张（推荐）", useUnmergedTree = true).assertExists()
                    compose.onNodeWithText("稳住后再等多久拍", substring = true, useUnmergedTree = true).assertExists()
                }
            }
        }
    }

    @Test
    fun updatesRowsAtEveryScale() {
        val folder = UpdateFiles.directory(context)
        val aside = File(context.filesDir, "updates-fontscale-aside-${UUID.randomUUID()}").apply { mkdirs() }
        folder.listFiles().orEmpty().forEach { check(it.renameTo(File(aside, it.name))) }
        val installed = checkNotNull(GitHubUpdates.installed(context)[context.packageName]).versionCode
        val sha = UUID.randomUUID().toString().replace("-", "").repeat(2)
        val failed =
            UpdateCandidate(
                context.packageName,
                "PaperForge",
                "9.9.9",
                installed + 9,
                "PaperForge-9.9.9.apk",
                4_000_000,
                sha,
                "https://example.invalid/$sha.apk",
                "https://example.invalid/release",
                "stable",
                listOf("arm64-v8a", "x86_64"),
            )
        try {
            UpdateFiles.update(context, failed, "FAILED", 1_000_000, "网络中断")
            for (scale in scales) {
                fontScale(scale)
                ActivityScenario.launch<UpdatesActivity>(Intent(context, UpdatesActivity::class.java)).use {
                    waitText("重新下载")
                    compose.onNodeWithText("发布说明", useUnmergedTree = true).performScrollTo()
                    shot("updates-${scaleName(scale)}")
                    if (verify)
                        for (label in listOf("重新下载", "发布说明"))
                            assertNotCut(label, compose.onNodeWithText(label, useUnmergedTree = true))
                }
            }
        } finally {
            folder.listFiles().orEmpty().forEach { it.deleteRecursively() }
            aside.listFiles().orEmpty().forEach { it.renameTo(File(folder, it.name)) }
            aside.deleteRecursively()
        }
    }
}
