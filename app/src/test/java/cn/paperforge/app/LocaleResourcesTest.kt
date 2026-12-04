package cn.paperforge.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Keeps the three string folders in step.
 *
 * Android walks the phone's whole locale list before it uses `values/`. With [zh-CN, en-US] and no `values-zh`, it picked
 * `values-en`, so a Chinese phone showed English buttons. `values-zh` must stay an exact copy of the Chinese default, and
 * `values-en` must translate every key.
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
