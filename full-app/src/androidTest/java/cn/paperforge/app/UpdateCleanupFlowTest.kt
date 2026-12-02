package cn.paperforge.app

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.paperforge.network.*
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * 检查更新 lists old update APKs and cleans them: an installed-or-older version goes on its own when the screen
 * opens, a failed partial download and stray files go with 清理历史安装包, and a newer version waiting to be
 * installed stays, with its row. The update folder and downloads.json are restored afterwards.
 */
class UpdateCleanupFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun sha() =
        MessageDigest.getInstance("SHA-256").digest(UUID.randomUUID().toString().toByteArray()).joinToString("") {
            "%02x".format(it)
        }

    private fun candidate(code: Long, sha: String, bytes: Long) =
        UpdateCandidate(
            context.packageName,
            "PaperForge",
            "test-$code",
            code,
            "PaperForge-test-$code.apk",
            bytes,
            sha,
            "https://example.invalid/$sha.apk",
            "https://example.invalid/release",
            "stable",
            listOf("arm64-v8a", "x86_64"),
        )

    @Test
    fun oldApksAreCountedAndCleanedWhileNewerAndActiveOnesStay() {
        val folder = UpdateFiles.directory(context)
        // Whatever the device already had is moved aside for the test and put back afterwards.
        val aside = File(context.filesDir, "updates-test-aside-${UUID.randomUUID()}").apply { mkdirs() }
        folder.listFiles().orEmpty().forEach { check(it.renameTo(File(aside, it.name))) }
        val installed = checkNotNull(GitHubUpdates.installed(context)[context.packageName]).versionCode
        val old = candidate(installed - 1, sha(), 2_000_000)
        val newer = candidate(installed + 5, sha(), 3_000_000)
        val failed = candidate(installed + 6, sha(), 4_000_000)
        val orphan = sha()
        fun write(name: String, bytes: Int) = File(folder, name).apply { writeBytes(ByteArray(bytes)) }
        val created =
            listOf(
                write("${old.sha256}.apk", 2_000_000),
                write("${old.sha256}.apk.json", 500),
                write("${newer.sha256}.apk", 3_000_000),
                write("${newer.sha256}.apk.json", 500),
                write("${failed.sha256}.part", 1_000_000),
                write("$orphan.apk.json", 500),
            )
        try {
            UpdateFiles.update(context, old, "READY", old.bytes, "已核对")
            UpdateFiles.update(context, newer, "READY", newer.bytes, "已核对")
            UpdateFiles.update(context, failed, "FAILED", 1_000_000, "网络中断")
            ActivityScenario.launch<UpdatesActivity>(
                    Intent(context, UpdatesActivity::class.java)
                )
                .use {
                    // Opening the screen removes the installed-or-older version and the stray report by itself.
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("update-cleanup-auto").fetchSemanticsNodes().isNotEmpty()
                    }
                    assertFalse(File(folder, "${old.sha256}.apk").exists())
                    assertFalse(File(folder, "${old.sha256}.apk.json").exists())
                    assertFalse(File(folder, "$orphan.apk.json").exists())
                    assertTrue(UpdateFiles.records(context).none { sha(it) == old.sha256 })
                    // What is left to clean: the failed partial download.
                    compose.waitUntil(15_000) {
                        compose
                            .onAllNodesWithText("1 个旧安装包", substring = true)
                            .fetchSemanticsNodes()
                            .isNotEmpty()
                    }
                    compose.onNodeWithTag("update-cleanup").performScrollTo().assertIsEnabled().performClick()
                    compose.onNodeWithTag("update-cleanup-confirm").performClick()
                    compose.waitUntil(15_000) {
                        compose
                            .onAllNodesWithText("已清理 1 个历史安装包", substring = true)
                            .fetchSemanticsNodes()
                            .isNotEmpty()
                    }
                    assertFalse(File(folder, "${failed.sha256}.part").exists())
                    // The newer version waiting to be installed, and the failed row (重新下载), stay.
                    assertTrue(File(folder, "${newer.sha256}.apk").exists())
                    assertTrue(File(folder, "${newer.sha256}.apk.json").exists())
                    val rows = UpdateFiles.records(context).map(::sha)
                    assertTrue(newer.sha256 in rows && failed.sha256 in rows)
                    compose.waitUntil(15_000) {
                        compose
                            .onAllNodesWithText("没有可清理的旧安装包", substring = true)
                            .fetchSemanticsNodes()
                            .isNotEmpty()
                    }
                    compose.onNodeWithTag("update-cleanup").assertIsNotEnabled()
                }
            // Only update downloads were touched: the record file is still there.
            assertTrue(File(folder, "downloads.json").exists())
        } finally {
            folder.listFiles().orEmpty().forEach { it.delete() }
            aside.listFiles().orEmpty().forEach { it.renameTo(File(folder, it.name)) }
            aside.delete()
        }
    }

    private fun sha(row: org.json.JSONObject) = row.getJSONObject("candidate").getString("sha256")
}
