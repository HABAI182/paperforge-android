package cn.paperforge.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Keeps the three string folders in step: `values-zh` is an exact copy of the Chinese default, so Chinese never depends
 * on the default folder winning Android's locale matching, and `values-en` translates every key.
 *
 * Note: on the emulator, v2.1.4 (no `values-zh`) already resolved Chinese for [zh-CN,en-US], [zh-TW,en-US] and
 * [zh-Hans-CN,en-GB] (the APK lists zh-rCN/HK/TW from libraries), so this folder is a guard, not a reproduced fix for
 * the English About pills reported on a phone.
 */
class LocaleResourcesTest {
    private val res = File("src/main/res")

    private fun strings(folder: String): Map<String, String> {
        val file = File(res, "$folder/strings.xml")
        assertTrue("missing $file", file.isFile)
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { i ->
            val node = nodes.item(i)
            node.attributes.getNamedItem("name").nodeValue to node.textContent
        }
    }

    @Test
    fun chineseFolderMatchesTheDefault() {
        assertEquals(strings("values"), strings("values-zh"))
    }

    @Test
    fun englishTranslatesEveryKey() {
        assertEquals(strings("values").keys.sorted(), strings("values-en").keys.sorted())
    }
}
