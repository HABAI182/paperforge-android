package cn.paperforge.app

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** Local preferences are read by camera, import, export and Compose from one shared source. */
object UserSettings {
    private val defaults
        get() = SettingKeys.defaults

    lateinit var prefs: SharedPreferences
        private set

    val revision = MutableStateFlow(0)

    fun initialize(context: Context) {
        prefs = context.getSharedPreferences("preferences", 0)
        if (!prefs.getBoolean("captureMultiDefaultV2", false))
            prefs
                .edit()
                .putBoolean("reviewAfterCapture", false)
                .putBoolean("captureMultiDefaultV2", true)
                .apply()

        if (!prefs.getBoolean("workbookScanDefaultV1", false))
            prefs
                .edit()
                .putString("filter", "WORKBOOK")
                .putBoolean("workbookScanDefaultV1", true)
                .apply()
        if (!prefs.getBoolean("commonToolsV2", false)) {
            val edit = prefs.edit().putBoolean("commonToolsV2", true)
            if (prefs.getString("pinnedTools", null).isNullOrBlank())
                edit.putString("pinnedTools", SettingKeys.DefaultPinnedTools)
            edit.apply()
        }
        if (!prefs.getBoolean("scanExportOcrOptInV1", false))
            prefs
                .edit()
                .putBoolean("searchable", false)
                .putBoolean("scanExportOcrOptInV1", true)
                .apply()
        if (!prefs.getBoolean("quickScanDefaultsV1", false)) {
            val edit =
                prefs
                    .edit()
                    .putBoolean("scanAiFinish", false)
                    .putBoolean("quickScanDefaultsV1", true)
            if (prefs.getFloat("cameraJpeg", 97f) == 97f) edit.putFloat("cameraJpeg", 94f)
            if (prefs.getFloat("quality", 90f) == 90f) edit.putFloat("quality", 86f)
            edit.apply()
        }
        migrateWatermarkShortcut()
        // 强力去背景 (CLEAN) was 练习册 under another name: light pages took the same tone route, and only its PDF
        // pages were greyer. It is merged into 练习册; a stored choice of it, or of the camera's 去透页 mode, moves there.
        // Export redesign: resolution names are now ORIGINAL / HIGH / MEDIUM / SMALL (DRAFT = SMALL, STANDARD = MEDIUM; a
        // custom DPI stays as chosen), and lossless storage is its own switch. An explicit choice keeps its pixel
        // size; no stored choice means the new default, the page's own resolution. Quality 100 was the 无损存档 preset.
        if (!prefs.getBoolean("exportImageV1", false)) {
            val edit = prefs.edit().putBoolean("exportImageV1", true)
            prefs.getString("resolution", null)?.let {
                edit.putString("resolution", cn.paperforge.app.pdf.PdfImageSettings.normalize(it))
            }
            if (prefs.contains("quality") && prefs.getFloat("quality", 85f) >= 100f) edit.putBoolean("losslessImages", true)
            edit.apply()
        }
        if (!prefs.getBoolean("cleanMergedV1", false)) {
            val edit = prefs.edit().putBoolean("cleanMergedV1", true)
            if (prefs.getString("filter", "WORKBOOK") == "CLEAN") edit.putString("filter", "WORKBOOK")
            if (prefs.getString("captureMode", "document") == "clean") edit.putString("captureMode", "document")
            edit.apply()
        }
        if (!prefs.getBoolean("workbookAppearanceV2", false))
            prefs
                .edit()
                .putString("filter", "WORKBOOK")
                .putBoolean("workbookAppearanceV2", true)
                .apply()
        if (!prefs.getBoolean("boundedAiDefaultV1", false))
            prefs
                .edit()
                .putBoolean("scanAiFinish", true)
                .putBoolean("boundedAiDefaultV1", true)
                .apply()
        // .85 was the old default, not a choice: it left 15% of the raw photo in the paper.
        if (!prefs.getBoolean("fullStrengthDefaultV1", false)) {
            val edit = prefs.edit().putBoolean("fullStrengthDefaultV1", true)
            if (prefs.contains("enhanceStrength") && prefs.getFloat("enhanceStrength", 1f) == .85f)
                edit.putFloat("enhanceStrength", 1f)
            edit.apply()
        }
        // quickScanDefaultsV1 wrote 94 over the old default, so every install kept it and the camera's own detail
        // was lost at capture; 94 there was that migration, not a choice. The default is now 97.
        if (!prefs.getBoolean("cameraJpegDetailV1", false)) {
            val edit = prefs.edit().putBoolean("cameraJpegDetailV1", true)
            if (prefs.getFloat("cameraJpeg", 97f) == 94f) edit.remove("cameraJpeg")
            edit.apply()
        }
        if (!prefs.contains("autoShutter"))
            prefs
                .edit()
                .putBoolean(
                    "autoShutter",
                    context.getSharedPreferences("camera", 0).getBoolean("auto", false),
                )
                .apply()
        // Auto-shutter was the default until 2026-12; the stored true was that default, written by the migration
        // above, not a choice. Manual once on upgrade; the 自动 chip turns it back on.
        if (!prefs.getBoolean("manualShutterDefaultV1", false))
            prefs.edit().putBoolean("autoShutter", false).putBoolean("manualShutterDefaultV1", true).apply()
        // 只找边线 / 角点识别 are no longer offered: a stored choice of either (or any unknown value, which would
        // otherwise silently run the old PageNet) becomes 智能识别纸张. Checked on every start, so nothing stale stays.
        prefs.getString(SettingKeys.Detector.name, null)?.let { stored ->
            val engine = SettingKeys.supportedDetector(stored)
            if (engine != stored) prefs.edit().putString(SettingKeys.Detector.name, engine).apply()
        }
    }

    private fun migrateWatermarkShortcut() {
        if (prefs.getBoolean("watermarkShortcutV3", false)) return
        val pins =
            prefs
                .getString("pinnedTools", SettingKeys.DefaultPinnedTools)
                .orEmpty()
                .split(',')
                .filter { it.isNotBlank() }
                .map {
                    if (it == "tool:compress" || it == "action:document-watermarks")
                        "tool:watermark-clean"
                    else it
                }
                .distinct()
        prefs
            .edit()
            .putString("pinnedTools", pins.joinToString(","))
            .putBoolean("watermarkShortcutV3", true)
            .apply()
    }

    operator fun <T : Any> get(key: SettingKey<T>): T =
        key.read(if (::prefs.isInitialized) prefs else null)

    fun <T : Any> set(key: SettingKey<T>, value: T) {
        key.write(prefs.edit(), value).apply()
        changed()
    }

    fun string(key: String, default: String) =
        if (::prefs.isInitialized) prefs.getString(key, default) ?: default else default

    fun bool(key: String, default: Boolean) =
        if (::prefs.isInitialized) prefs.getBoolean(key, default) else default

    fun number(key: String, default: Float) =
        if (::prefs.isInitialized) prefs.getFloat(key, default) else default

    fun set(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
        changed()
    }

    fun set(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
        changed()
    }

    fun set(key: String, value: Float) {
        prefs.edit().putFloat(key, value).apply()
        changed()
    }

    fun pinnedTools() =
        string("pinnedTools", SettingKeys.DefaultPinnedTools)
            .split(',')
            .filter { it.isNotBlank() }
            .toSet()

    fun toggleTool(id: String) {
        val pins = pinnedTools().toMutableSet()
        if (!pins.remove(id)) pins.add(id)
        set("pinnedTools", pins.joinToString(","))
    }

    fun reset() {
        reset(SettingKeys.all.map { it.name }.toSet())
    }

    fun reset(keys: Set<String>) {
        val editor = prefs.edit()
        keys.forEach { editor.remove(it) }
        editor.apply()
        changed()
    }

    fun resetKey(key: String) = reset(setOf(key))

    fun exportJson() =
        JSONObject()
            .put("format", 1)
            .put("preferences", JSONObject(defaults + prefs.all.filterKeys { it in defaults }))
            .toString(2)

    fun importJson(text: String): Int {
        val root = JSONObject(text)
        require(root.optInt("format") == 1) { "不是支持的PaperForge设置文件" }
        val values = normalizedValues(root.getJSONObject("preferences"))
        val edit = prefs.edit()
        values.keys().forEach { key ->
            when (val value = values.get(key)) {
                is Boolean -> edit.putBoolean(key, value)
                is Number -> edit.putFloat(key, value.toFloat())
                is String -> edit.putString(key, value)
            }
        }
        edit.apply()
        changed()
        return values.length()
    }

    fun normalizedValues(values: JSONObject): JSONObject {
        val ranges =
            SettingKeys.all.filterIsInstance<SettingKey.Number>().associate { it.name to it.range }
        val options =
            SettingKeys.all
                .filterIsInstance<SettingKey.Text>()
                .filter { it.choices.isNotEmpty() }
                .associate { it.name to it.choices }
        val booleans = SettingKeys.all.filterIsInstance<SettingKey.Bool>().map { it.name }.toSet()
        val result = JSONObject()
        values.keys().forEach { key ->
            val value = values.get(key)
            when {
                key in ranges && value is Number && value.toFloat().isFinite() ->
                    result.put(key, value.toFloat().coerceIn(ranges.getValue(key)))
                key in options && value is String && value in options.getValue(key) ->
                    result.put(key, value)
                key in booleans && value is Boolean -> result.put(key, value)
                key == "ocrPackId" &&
                    value is String &&
                    (value.isEmpty() || value.matches(Regex("[a-z0-9-]{1,64}"))) ->
                    result.put(key, value)
                key == "exportNaming" && value is String -> result.put(key, value)
                key == "speechVoice" && value is String -> result.put(key, value.take(200))
                key in setOf("workflowRecipes", "autoExportRules") && value is String ->
                    runCatching { org.json.JSONArray(value) }
                        .getOrNull()
                        ?.let { result.put(key, it.toString()) }
                key == "exportDestination" &&
                    value is String &&
                    (value.isEmpty() || value.matches(Regex("[a-f0-9]{24}"))) ->
                    result.put(key, value)
                key == "pinnedTools" && value is String ->
                    result.put(
                        key,
                        value
                            .split(',')
                            .filter { it.matches(Regex("[a-z0-9:-]+")) }
                            .distinct()
                            .joinToString(","),
                    )
                key == "homeTools" && value is String ->
                    result.put(
                        key,
                        value
                            .split(',')
                            .filter {
                                it in
                                    setOf(
                                        "images",
                                        "pdf",
                                        "ocr",
                                        "merge",
                                        "compress",
                                        "watermark",
                                        "tools",
                                    )
                            }
                            .distinct()
                            .joinToString(","),
                    )
                else -> return@forEach
            }
        }
        return result
    }

    fun values(keys: Set<String>, factory: Boolean = false) =
        JSONObject().apply {
            val snapshot =
                if (factory) defaults else defaults + prefs.all.filterKeys { it in defaults }
            keys.forEach { key -> snapshot[key]?.let { put(key, it) } }
        }

    private fun changed() {
        revision.value += 1
    }
}
