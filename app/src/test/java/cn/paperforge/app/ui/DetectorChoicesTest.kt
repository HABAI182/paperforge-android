package cn.paperforge.app.ui

import cn.paperforge.app.SettingKey
import cn.paperforge.app.SettingKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectorChoicesTest {
    private val key = SettingKeys.all.first { it.name == "detector" } as SettingKey.Text

    @Test
    fun everyStoredValueKeepsAnOptionAndTheDefaultComesFirst() {
        val values = DetectorChoices.labels.map { it.first }
        // Values are what users have stored; renaming the labels must not drop or change any of them.
        assertEquals(setOf("PAGENET_V2", "HYBRID", "STANDARD", "INDEPENDENT"), values.toSet())
        assertEquals(key.choices, values.toSet())
        assertEquals(values.size, values.toSet().size)
        assertEquals(key.default, values.first())
        assertTrue(DetectorChoices.labels.first().second.contains("推荐"))
        assertEquals(values.toSet(), DetectorChoices.notes.keys)
    }

    @Test
    fun labelsArePlainAndNotesNameTheRealModels() {
        val labels = DetectorChoices.labels.toMap()
        // Chips say what each choice does, without model jargon.
        assertEquals("智能识别纸张（推荐）", labels.getValue("PAGENET_V2"))
        assertEquals("旧版智能识别", labels.getValue("HYBRID"))
        assertEquals("只找边线（不用模型）", labels.getValue("STANDARD"))
        assertEquals("角点识别（试用）", labels.getValue("INDEPENDENT"))
        labels.values.forEach { assertTrue(it, it.none { c -> c in 'A'..'Z' || c in 'a'..'z' }) }
        // The note under the chips still names the model really run; the edge detector is classical, no model named.
        assertTrue(DetectorChoices.notes.getValue("PAGENET_V2").contains("MobileNetV3 ×1.5"))
        assertTrue(DetectorChoices.notes.getValue("HYBRID").contains("PageNet"))
        assertTrue(DetectorChoices.notes.getValue("STANDARD").contains("OpenCV"))
        assertTrue(DetectorChoices.notes.getValue("INDEPENDENT").contains("DocQuadNet"))
    }

    @Test
    fun waitsReadInSeconds() {
        assertEquals("0.6 秒", seconds(600f))
        assertEquals("1.5 秒", seconds(1500f))
    }
}
