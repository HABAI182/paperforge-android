package cn.paperforge.app

import android.content.SharedPreferences

/** Typed names and defaults shared by code, JSON normalization and profiles. */
sealed class SettingKey<T : Any>(val name: String, val default: T) {
    abstract fun read(prefs: SharedPreferences?): T

    abstract fun write(editor: SharedPreferences.Editor, value: T): SharedPreferences.Editor

    class Bool(name: String, value: Boolean) : SettingKey<Boolean>(name, value) {
        override fun read(prefs: SharedPreferences?) = prefs?.getBoolean(name, default) ?: default

        override fun write(editor: SharedPreferences.Editor, value: Boolean) =
            editor.putBoolean(name, value)
    }

    class Number(name: String, value: Float, val range: ClosedFloatingPointRange<Float>) :
        SettingKey<Float>(name, value) {
        override fun read(prefs: SharedPreferences?) = prefs?.getFloat(name, default) ?: default

        override fun write(editor: SharedPreferences.Editor, value: Float) =
            editor.putFloat(name, value)
    }

    class Text(name: String, value: String, val choices: Set<String> = emptySet()) :
        SettingKey<String>(name, value) {
        override fun read(prefs: SharedPreferences?) = prefs?.getString(name, default) ?: default

        override fun write(editor: SharedPreferences.Editor, value: String) =
            editor.putString(name, value)
    }
}

object SettingKeys {
    val Detector =
        // MobileNetV3 x1.5 (PAGENET_V2) is the default in this experimental build: on the held-out SmartDoc and
        // public photos it removed nearly all severe crop failures (89 -> 2, 15 -> 4) with the full crop pipeline;
        // see docs/development/DETECTION-NEXT-2026-11-13.md. PageNet stays selectable as HYBRID.
        // STANDARD (OpenCV edges only) and INDEPENDENT (DocQuad + edges) are no longer offered (v2.1.5): on real phone
        // frames their confidence stayed at 0.55–0.69, under the viewfinder's 0.72 green bar, so the outline never
        // turned green. Their code stays for tests and benchmarks (engineOverride); a stored choice moves to the
        // default on start (see [supportedDetector]) and a settings file or preset carrying them is not applied.
        SettingKey.Text("detector", "PAGENET_V2", setOf("HYBRID", "PAGENET_V2"))

    /** The engine a stored 纸张定位 value runs from now on: an offered choice is kept, anything else is the default. */
    fun supportedDetector(stored: String): String = if (stored in Detector.choices) stored else Detector.default
    val OutlineWeight = SettingKey.Number("outlineWeight", 3f, 1f..8f)
    val OutlineSwitchFrames = SettingKey.Number("outlineSwitchFrames", 2f, 1f..6f)
    val DewarpStrength = SettingKey.Number("dewarpStrength", 1f, 0f..1f)
    // Manual by default (owner, 2026-12-02): auto-shutter fired while the outline was still settling on an open
    // book. The camera's 自动 chip turns it on with one tap.
    val AutoShutter = SettingKey.Bool("autoShutter", false)
    val TurnRearm = SettingKey.Bool("turnRearm", true)
    val TurnThreshold = SettingKey.Number("turnThreshold", .06f, .025f..0.2f)
    val CaptureTimer = SettingKey.Number("captureTimer", 0f, 0f..10f)
    val ScanAspect = SettingKey.Number("scanAspect", 0f, 0f..2.5f)
    val ReviewAfterCapture = SettingKey.Bool("reviewAfterCapture", false)
    val ScanAiFinish = SettingKey.Bool("scanAiFinish", true)
    /** Turn a page photographed sideways or upside down upright, when its content says so with confidence. */
    val AutoOrient = SettingKey.Bool("autoOrient", true)
    val FlatPaper = SettingKey.Text("flatPaper", "ISO", setOf("ISO", "SOURCE"))
    val LockCrop = SettingKey.Bool("lockCrop", true)
    /**
     * 默认不裁切: photos and imports keep the whole frame. No paper detection or flattening runs (faster); the page is
     * still enhanced with its filter, and the crop editor can add a crop later.
     */
    val KeepFullFrame = SettingKey.Bool("keepFullFrame", false)
    val ShowOutline = SettingKey.Bool("showOutline", true)
    val StrictQuality = SettingKey.Bool("strictQuality", false)
    val CaptureArea = SettingKey.Number("captureArea", .08f, 0.05f..0.4f)
    val CaptureConfidence = SettingKey.Number("captureConfidence", .60f, 0.45f..0.95f)
    val StableMs = SettingKey.Number("stableMs", 600f, 300f..2000f)
    val CooldownMs = SettingKey.Number("cooldownMs", 1500f, 800f..5000f)
    val AnalysisMs = SettingKey.Number("analysisMs", 160f, 100f..500f)
    // 97 as stock cameras save; 94 lost fine detail the scan step then had to recover.
    val CameraJpeg = SettingKey.Number("cameraJpeg", 97f, 75f..100f)
    // Use the phone's own capture processing (CameraX Extensions, AUTO) when it offers it together with live analysis.
    val CameraExtension = SettingKey.Bool("cameraExtension", true)
    val Filter =
        SettingKey.Text(
            "filter",
            "WORKBOOK",
            setOf(
                "ORIGINAL",
                "AUTO",
                "TEXT",
                "WORKBOOK",
                "CLEAN",
                "GRAY",
                "BW",
                "COLOR",
                "WHITEBOARD",
            ),
        )
    val EnhanceStrength = SettingKey.Number("enhanceStrength", 1f, 0f..1f)
    val Brightness = SettingKey.Number("brightness", 0f, -0.5f..0.5f)
    val Contrast = SettingKey.Number("contrast", 1f, 0.5f..1.8f)
    val ShareProcess = SettingKey.Bool("shareProcess", true)
    val ShareRemoveWatermark = SettingKey.Bool("shareRemoveWatermark", false)
    val ShareCompress = SettingKey.Bool("shareCompress", false)
    val ShareForward = SettingKey.Text("shareForward", "wechat", setOf("wechat", "system"))
    val OcrLanguage = SettingKey.Text("ocrLanguage", "CHINESE", setOf("CHINESE", "LATIN"))
    val OcrBackend = SettingKey.Text("ocrBackend", "AUTO", setOf("AUTO", "MLKIT", "PADDLE"))
    val OcrPackId = SettingKey.Text("ocrPackId", "")
    val OcrMode = SettingKey.Text("ocrMode", "BALANCED", setOf("FAST", "BALANCED", "DETAILED"))
    val OcrVoting = SettingKey.Bool("ocrVoting", true)
    val OcrOrder =
        SettingKey.Text(
            "ocrOrder",
            "AUTO",
            setOf("AUTO", "ROWS", "COLUMNS_LTR", "COLUMNS_RTL", "VERTICAL_RTL", "VERTICAL_LTR"),
        )
    val OcrProofreadThreshold = SettingKey.Number("ocrProofreadThreshold", .6f, .3f..0.9f)
    val Searchable = SettingKey.Bool("searchable", false)
    val Paper = SettingKey.Text("paper", "Auto", setOf("Auto", "A4", "A5", "Letter", "ID"))
    /**
     * PDF page images (see PdfImageSettings): 输出分辨率, 图像质量 and 无损保存 are independent. Resolution names before
     * the export redesign (DRAFT, STANDARD, CUSTOM) are still accepted from old backups and rules; the exportImageV1
     * migration rewrites the stored choice.
     */
    val Resolution =
        SettingKey.Text(
            "resolution",
            "ORIGINAL",
            setOf("ORIGINAL", "HIGH", "MEDIUM", "SMALL", "DRAFT", "STANDARD", "CUSTOM"),
        )
    val CustomDpi = SettingKey.Number("customDpi", 300f, 72f..600f)
    val Quality = SettingKey.Number("quality", cn.paperforge.app.model.ScanExportOptions.DEFAULT_QUALITY.toFloat(), 30f..100f)
    val LosslessImages = SettingKey.Bool("losslessImages", false)
    val Theme =
        SettingKey.Text(
            "theme",
            "SYSTEM",
            setOf("SYSTEM", "LIGHT", "DARK", "AMOLED", "SEPIA", "MIDNIGHT"),
        )
    val Accent =
        SettingKey.Text(
            "accent",
            "GREEN",
            setOf("GREEN", "BLUE", "PURPLE", "ORANGE", "TEAL", "ROSE", "SLATE", "SEPIA"),
        )
    val DynamicColor = SettingKey.Bool("dynamicColor", false)
    val ReduceMotion = SettingKey.Bool("reduceMotion", false)
    val Haptics = SettingKey.Bool("haptics", true)
    val DocumentSidebar = SettingKey.Bool("documentSidebar", true)
    val FontScale = SettingKey.Number("fontScale", 1f, 0.85f..1.3f)
    val CompactRows = SettingKey.Bool("compactRows", false)
    val DocumentLayout = SettingKey.Text("documentLayout", "LIST", setOf("LIST", "COVERS"))
    val GridColumns = SettingKey.Text("gridColumns", "AUTO", setOf("AUTO", "2", "3", "4"))
    val HomeCollection =
        SettingKey.Text(
            "homeCollection",
            "RECENT",
            setOf("RECENT", "FAVORITES", "INBOX", "NO_OCR", "NEEDS_EXPORT"),
        )
    val EdgeTurn = SettingKey.Bool("edgeTurn", true)
    val ReaderSelectionOrder =
        SettingKey.Text("readerSelectionOrder", "0", setOf("0", "1", "2", "3", "4", "5"))
    val SpeechVoice = SettingKey.Text("speechVoice", "")
    val SpeechSpeed = SettingKey.Number("speechSpeed", 1f, .5f..2f)
    val RecentCount = SettingKey.Number("recentCount", 6f, 4f..20f)
    val HomeTools = SettingKey.Text("homeTools", "images,pdf,ocr,merge,watermark,tools")
    const val DefaultPinnedTools =
        "tool:watermark-clean,tool:searchable,tool:images-png,tool:docx-layout"
    val PinnedTools = SettingKey.Text("pinnedTools", DefaultPinnedTools)
    val ExportFormat = SettingKey.Text("exportFormat", "PDF", setOf("PDF", "JPG", "PNG"))
    val ExportNaming = SettingKey.Text("exportNaming", "{title}")
    val ExportDestination = SettingKey.Text("exportDestination", "")
    val WorkflowRecipes = SettingKey.Text("workflowRecipes", "[]")
    val AutoExportRules = SettingKey.Text("autoExportRules", "[]")
    val TaskMemoryMB = SettingKey.Number("taskMemoryMB", 192f, 32f..384f)
    val all: List<SettingKey<*>> =
        listOf(
            Detector,
            OutlineWeight,
            OutlineSwitchFrames,
            DewarpStrength,
            AutoShutter,
            TurnRearm,
            TurnThreshold,
            CaptureTimer,
            ScanAspect,
            ReviewAfterCapture,
            ScanAiFinish,
            AutoOrient,
            FlatPaper,
            LockCrop,
            KeepFullFrame,
            ShowOutline,
            StrictQuality,
            CaptureArea,
            CaptureConfidence,
            StableMs,
            CooldownMs,
            AnalysisMs,
            CameraJpeg,
            CameraExtension,
            Filter,
            EnhanceStrength,
            Brightness,
            Contrast,
            OcrLanguage,
            OcrBackend,
            OcrPackId,
            OcrMode,
            OcrVoting,
            OcrOrder,
            OcrProofreadThreshold,
            Searchable,
            Paper,
            Resolution,
            CustomDpi,
            Quality,
            LosslessImages,
            Theme,
            Accent,
            DynamicColor,
            ReduceMotion,
            Haptics,
            DocumentSidebar,
            FontScale,
            CompactRows,
            DocumentLayout,
            GridColumns,
            HomeCollection,
            EdgeTurn,
            ReaderSelectionOrder,
            SpeechVoice,
            SpeechSpeed,
            RecentCount,
            HomeTools,
            PinnedTools,
            ExportFormat,
            ExportNaming,
            ExportDestination,
            WorkflowRecipes,
            AutoExportRules,
            TaskMemoryMB,
        )
    val defaults: Map<String, Any> = all.associate { it.name to it.default }
}
