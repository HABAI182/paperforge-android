package cn.paperforge.app.ui

import cn.paperforge.app.SettingKey
import cn.paperforge.app.SettingKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectorChoicesTest {
    private val key = SettingKeys.all.first { it.name == "detector" } as SettingKey.Text

    @Test
    fun onlyTheTwoPageNetEnginesAreOfferedAndTheDefaultComesFirst() {
        val values = DetectorChoices.labels.map { it.first }
        // 只找边线 (STANDARD) and 角点识别 (INDEPENDENT) never reached the green outline on real phone frames.
        assertEquals(listOf("PAGENET_V2", "HYBRID"), values)
        assertEquals(key.choices, values.toSet())
        assertEquals(key.default, values.first())
        assertTrue(DetectorChoices.labels.first().second.contains("推荐"))
        assertEquals(values.toSet(), DetectorChoices.notes.keys)
    }

    @Test
    fun aStoredChoiceThatIsNoLongerOfferedMovesToTheDefault() {
        assertEquals("PAGENET_V2", SettingKeys.supportedDetector("STANDARD"))
        assertEquals("PAGENET_V2", SettingKeys.supportedDetector("INDEPENDENT"))
        // An unknown value would otherwise run the old PageNet without saying so.
        assertEquals("PAGENET_V2", SettingKeys.supportedDetector("SOMETHING_ELSE"))
        assertEquals("PAGENET_V2", SettingKeys.supportedDetector("PAGENET_V2"))
        assertEquals("HYBRID", SettingKeys.supportedDetector("HYBRID"))
    }

    @Test
    fun labelsArePlainAndNotesNameTheRealModels() {
        val labels = DetectorChoices.labels.toMap()
        // Chips say what each choice does, without model jargon.
        assertEquals("智能识别纸张（推荐）", labels.getValue("PAGENET_V2"))
        assertEquals("旧版智能识别", labels.getValue("HYBRID"))
        labels.values.forEach { assertTrue(it, it.none { c -> c in 'A'..'Z' || c in 'a'..'z' }) }
        // The note under the chips still names the model really run, including DocQuadNet as PageNet's fallback.
        assertTrue(DetectorChoices.notes.getValue("PAGENET_V2").contains("MobileNetV3 ×1.5"))
        assertTrue(DetectorChoices.notes.getValue("PAGENET_V2").contains("DocQuadNet"))
        assertTrue(DetectorChoices.notes.getValue("HYBRID").contains("PageNet"))
    }

    @Test
    fun waitsReadInSeconds() {
        assertEquals("0.6 秒", seconds(600f))
        assertEquals("1.5 秒", seconds(1500f))
    }
}
