package cn.paperforge.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import cn.paperforge.app.MainViewModel
import cn.paperforge.app.data.ExportDestinations
import cn.paperforge.app.data.SettingsProfiles
import cn.paperforge.app.model.ScanExportOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Composable
fun ScanExportDialog(
    vm: MainViewModel,
    title: String,
    pages: Int,
    onDismiss: () -> Unit,
    settingsOnly: Boolean = false,
    /**
     * How many pages already carry recognised text that export reuses as is (see [ocrReusable]); null while it is still
     * being counted. When it reaches [pages], the text layer is ticked: it adds no recognition time.
     */
    ocrReady: Int? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profiles = remember { SettingsProfiles(context) }
    val destinations = remember { ExportDestinations(context) }
    val optionsSaver = remember {
        Saver<ScanExportOptions, String>(
            save = { it.values().toString() },
            restore = { ScanExportOptions.decode(org.json.JSONObject(it)) },
        )
    }
    var options by
        rememberSaveable(stateSaver = optionsSaver) {
            mutableStateOf(
                ScanExportOptions.current().let {
                    if (settingsOnly) it
                    else it.copy(format = "PDF", naming = "{title}", searchable = false)
                }
            )
        }
    // Pre-tick once, when the count arrives, unless the person already chose; their choice is never overridden.
    var searchableTouched by rememberSaveable { mutableStateOf(false) }
    val allRecognised = !settingsOnly && pages > 0 && ocrReady == pages
    LaunchedEffect(allRecognised) {
        if (allRecognised && !searchableTouched && options.format == "PDF") options = options.copy(searchable = true)
    }
    var outputName by rememberSaveable(title) { mutableStateOf(title.removeSuffix(".pdf")) }
    val sizeEstimate = rememberExportSizeEstimate(vm, options, pages, enabled = !settingsOnly)
    // Custom DPI is no longer offered; old presets that had it were mapped to the nearest resolution.
    val dpiValid = true
    var presetName by rememberSaveable { mutableStateOf("") }
    var presetMenu by remember { mutableStateOf(false) }
    var selectedPreset by rememberSaveable { mutableStateOf("当前设置") }
    var presets by remember { mutableStateOf(profiles.saved().filter { it.values.has("paper") }) }
    var notice by remember { mutableStateOf("") }
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null)
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { destinations.remember(uri) } }
                        .onSuccess {
                            options = options.copy(destination = it.id)
                            notice = ""
                        }
                        .onFailure { notice = it.message ?: "无法授权此目录，请重新选择" }
                }
        }
    SpaciousToolDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (settingsOnly) "导出预设与目录" else "导出 ${pages} 页") },
        text = {
            Column(
                Modifier.heightIn(max = 490.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!settingsOnly) {
                    OutlinedTextField(
                        outputName,
                        { outputName = it },
                        label = { Text("文件名") },
                        trailingIcon = { Text(".pdf", Modifier.padding(end = 12.dp)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("默认沿用文档名称，可直接修改本次导出文件名", style = MaterialTheme.typography.bodySmall)
                    if (sizeEstimate != "" && options.format == "PDF")
                        Text(
                            when {
                                sizeEstimate == null -> "正在估算文件大小…"
                                options.searchable -> "预计大小：$sizeEstimate（文字层另加少量）"
                                else -> "预计大小：$sizeEstimate"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("export-size-estimate"),
                        )
                }
                Box {
                    OutlinedButton(
                        onClick = { presetMenu = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("预设 · $selectedPreset")
                    }
                    DropdownMenu(presetMenu, { presetMenu = false }) {
                        listOf(
                                "日常 PDF" to ScanExportOptions(),
                                "高清存档 PDF" to ScanExportOptions(resolution = "ORIGINAL", quality = 95),
                                "轻量分享 PDF" to
                                    ScanExportOptions(
                                        resolution = "SMALL",
                                        quality = 60,
                                        searchable = false,
                                    ),
                                "无损存档 PDF" to ScanExportOptions(resolution = "ORIGINAL", quality = 95, lossless = true),
                            )
                            .forEach { (name, value) ->
                                DropdownMenuItem(
                                    text = { Text(name) },
                                    onClick = {
                                        options = value.copy(destination = options.destination)
                                        selectedPreset = name
                                        presetMenu = false
                                    },
                                )
                            }
                        presets.forEach { preset ->
                            DropdownMenuItem(
                                text = { Text(preset.name) },
                                onClick = {
                                    options =
                                        ScanExportOptions.decode(preset.values).let {
                                            if (settingsOnly) it
                                            else it.copy(format = "PDF", naming = "{title}")
                                        }
                                    selectedPreset = preset.name
                                    presetMenu = false
                                },
                                trailingIcon = {
                                    TextButton(
                                        onClick = {
                                            profiles.remove(preset)
                                            presets =
                                                profiles.saved().filter { it.values.has("paper") }
                                        }
                                    ) {
                                        Text("删除")
                                    }
                                },
                            )
                        }
                    }
                }
                TextButton(
                    onClick = {
                        options = ScanExportOptions()
                        selectedPreset = "默认"
                        notice = ""
                        searchableTouched = true
                    },
                    modifier = Modifier.testTag("export-reset"),
                ) {
                    Text("恢复默认")
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    (if (settingsOnly) listOf("PDF", "JPG", "PNG") else listOf("PDF")).forEach {
                        value ->
                        FilterChip(
                            options.format == value,
                            { options = options.copy(format = value) },
                            label = { Text(if (value == "PDF") value else "$value 图片包") },
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        options.searchable && options.format == "PDF",
                        {
                            searchableTouched = true
                            options = options.copy(searchable = it)
                        },
                        enabled = options.format == "PDF",
                        modifier = Modifier.testTag("export-searchable"),
                    )
                    Text(if (options.format == "PDF") "让 PDF 里的文字可搜索、可复制（手机本机识别）" else "图片包不含可搜索文字层")
                }
                if (!settingsOnly && options.format == "PDF" && ocrReady != null && ocrReady > 0)
                    Text(
                        if (ocrReady == pages) "已识别 $ocrReady/$pages 页，导出时直接沿用识别结果"
                        else "已识别 $ocrReady/$pages 页；其余页面导出时再识别",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("export-ocr-ready"),
                    )
                Text("纸张", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    listOf(
                            "Auto" to "匹配原图",
                            "A4" to "A4",
                            "A5" to "A5",
                            "Letter" to "Letter",
                            "ID" to "证件双面合版",
                        )
                        .forEach { (value, name) ->
                            FilterChip(
                                options.paper == value,
                                { options = options.copy(paper = value) },
                                label = { Text(name) },
                            )
                        }
                }
                ExportImageControls(options) { options = it }
                if (settingsOnly) {
                    OutlinedTextField(
                        options.naming,
                        { options = options.copy(naming = it) },
                        label = { Text("文件名模板") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    Text(
                        "{title} 标题 · {date} 日期 · {time} 时间 · {pages} 扫描页数",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "预览：${options.fileName(title, pages)}.${if(options.format == "PDF") "pdf" else "zip"}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else
                    Text(
                        "${outputName.trim().removeSuffix(".pdf")}.pdf",
                        style = MaterialTheme.typography.bodySmall,
                    )
                val destination = destinations.get(options.destination)
                Text(
                    if (options.destination.isBlank()) "生成后选择保存位置"
                    else if (destination == null || !destinations.available(destination))
                        "保存目录需要重新授权"
                    else "保存目录：${destination.name}"
                )
                Row {
                    TextButton(onClick = { pick.launch(destination?.uri) }) { Text("选择保存目录") }
                    if (options.destination.isNotBlank())
                        TextButton(onClick = { options = options.copy(destination = "") }) {
                            Text("清除")
                        }
                }
                Text("成品先保存在应用内，再点保存到目录；目录内同名文件自动编号。", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    presetName,
                    { presetName = it },
                    label = { Text("新预设名称") },
                    singleLine = true,
                )
                TextButton(
                    enabled =
                        presetName.isNotBlank() && (options.resolution != "CUSTOM" || dpiValid),
                    onClick = {
                        options.remember()
                        val row = profiles.save(presetName, setOf("export"))
                        selectedPreset = row.name
                        presets = profiles.saved().filter { it.values.has("paper") }
                        presetName = ""
                        notice = "预设已保存"
                    },
                ) {
                    Text("将当前参数保存为预设")
                }
                if (notice.isNotBlank()) Text(notice, color = MaterialTheme.colorScheme.primary)
                Text(
                    "纸张决定页面大小；输出分辨率只决定页面图片的像素，不改变纸张。清晰度仍受源照片限制。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            Button(
                enabled =
                    (options.resolution != "CUSTOM" || dpiValid) &&
                        (settingsOnly || outputName.trim().removeSuffix(".pdf").isNotBlank()),
                onClick = {
                    options.remember()
                    onDismiss()
                    if (!settingsOnly)
                        vm.exportWithOptions(
                            outputName.trim().removeSuffix(".pdf"),
                            pages,
                            options.copy(naming = "{title}"),
                        )
                },
            ) {
                Text(
                    if (settingsOnly) "应用并记住"
                    else "生成 ${if(options.format == "PDF") "PDF" else options.format + " 图片包"}"
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}


/**
 * 图像与压缩: the three independent page-image settings of an export (see PdfImageSettings). Shared by the export
 * dialog and 设置 · PDF 导出, so both show the same choices with the same meaning.
 */
@Composable
internal fun ExportImageControls(options: ScanExportOptions, onChange: (ScanExportOptions) -> Unit) {
    val pdf = options.format == "PDF"
    val png = options.format == "PNG"
    val lossless = pdf && options.lossless
    Text("图像与压缩", style = MaterialTheme.typography.titleSmall)
    // 输出分辨率
    Text("输出分辨率", style = MaterialTheme.typography.labelLarge)
    Text(
        if (lossless) "无损保存使用页面的原始像素，此项不适用。"
        else "调整图片像素尺寸，影响细节与文件大小；不改变纸张尺寸。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // A custom density chosen before (or in a saved preset) is shown and kept; it is not offered otherwise.
        val choices =
            if (options.resolution == "CUSTOM") exportResolutions + Triple("CUSTOM", "自定", "${options.dpi} dpi")
            else exportResolutions
        choices.forEach { (value, name, detail) ->
            FilterChip(
                selected = !lossless && cn.paperforge.app.pdf.PdfImageSettings.normalize(options.resolution) == value,
                onClick = { onChange(options.copy(resolution = value)) },
                enabled = !lossless,
                label = {
                    Column {
                        Text(name)
                        Text(detail, style = MaterialTheme.typography.labelSmall)
                    }
                },
            )
        }
    }
    // 图像质量
    Text("图像质量 ${options.quality}", style = MaterialTheme.typography.labelLarge)
    Text(
        when {
            lossless -> "无损保存不做有损压缩，此项不适用。"
            png -> "PNG 图片包是无损编码，此项不适用。"
            else -> "数值越高越清晰、文件越大；不改变页面尺寸。"
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val qualityOn = !lossless && !png
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        listOf(95 to "最佳", 85 to "高", 70 to "标准", 50 to "小").forEach { (value, name) ->
            FilterChip(
                selected = qualityOn && options.quality == value,
                onClick = { onChange(options.copy(quality = value)) },
                enabled = qualityOn,
                label = { Text("$name · $value") },
            )
        }
    }
    Slider(
        options.quality.toFloat(),
        { onChange(options.copy(quality = it.toInt())) },
        valueRange = 30f..100f,
        enabled = qualityOn,
        modifier = Modifier.semantics { contentDescription = "图像质量" },
    )
    // 无损保存
    if (pdf) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("无损保存", style = MaterialTheme.typography.labelLarge)
                Text(
                    "避免额外有损压缩，文件通常更大。已压缩或增强过的页面无法找回丢失的信息；未改动的相机原图直接嵌入原文件，逐字节保留。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(options.lossless, { onChange(options.copy(lossless = it)) }, modifier = Modifier.semantics { contentDescription = "无损保存" })
        }
    }
}

/**
 * 预计大小 for the dialog: null while counting, "" when there is nothing to show (settings only, no pages, the sample
 * cannot be rendered), otherwise a label such as "约 3.4 MB". The sample page is rendered once, off the main thread, and
 * only re-encoded when quality, resolution or lossless change; slider drags are debounced. The bitmap is released when
 * the dialog closes.
 */
@Composable
private fun rememberExportSizeEstimate(
    vm: MainViewModel,
    options: ScanExportOptions,
    pages: Int,
    enabled: Boolean,
): String? {
    val rows by vm.pages.collectAsState()
    val sample = remember(rows) { cn.paperforge.app.pdf.ExportSizeEstimate.sample(rows) }
    val holder = remember(sample?.id, sample?.revision) { EstimateSample() }
    DisposableEffect(holder) { onDispose { holder.release() } }
    val estimate by
        produceState<String?>(null, enabled, sample, pages, options.quality, options.resolution, options.lossless) {
            val page = sample
            if (!enabled || page == null || pages <= 0) {
                value = ""
                return@produceState
            }
            value = null
            delay(350)
            value =
                withContext(Dispatchers.Default) {
                    runCatching {
                            holder.use { render ->
                                cn.paperforge.app.pdf.ExportSizeEstimate.pageBytes(
                                    page,
                                    options.quality,
                                    options.effectiveResolution,
                                    options.lossless,
                                ) {
                                    render(page)
                                }
                            }
                        }
                        .getOrNull()
                        ?.let { cn.paperforge.app.pdf.ExportSizeEstimate.label(cn.paperforge.app.pdf.ExportSizeEstimate.total(it, pages)) }
                        ?: ""
                }
        }
    return estimate
}

/** The rendered sample page, shared by successive estimates; one render at a time, recycled when the dialog closes. */
private class EstimateSample {
    private val lock = Mutex()
    private var bitmap: android.graphics.Bitmap? = null
    @Volatile private var released = false

    suspend fun <T> use(block: ((cn.paperforge.app.data.PageRow) -> android.graphics.Bitmap?) -> T): T =
        lock.withLock {
            try {
                block { page ->
                    if (bitmap == null && !released) bitmap = cn.paperforge.app.pdf.ExportSizeEstimate.render(page)
                    bitmap
                }
            } finally {
                if (released) drop()
            }
        }

    fun release() {
        released = true
        // A render in progress drops the bitmap itself when it finishes.
        if (lock.tryLock()) try { drop() } finally { lock.unlock() }
    }

    private fun drop() {
        bitmap?.recycle()
        bitmap = null
    }
}

/**
 * True when export can reuse this page's stored recognition as is: the layout decodes and still belongs to the page's
 * current revision and crop (the same test ExportWorker applies before it decides to run OCR again).
 */
internal fun ocrReusable(page: cn.paperforge.app.data.PageRow): Boolean =
    page.ocrLayout?.let { json ->
        runCatching { cn.paperforge.app.model.OcrLayout.decode(json).matches(page) }.getOrDefault(false)
    } ?: false

/** Value, name, and what it means in pixels. */
internal val exportResolutions =
    listOf(
        Triple("ORIGINAL", "原始", "页面原有像素"),
        Triple("HIGH", "高", "长边 ≤3508 px"),
        Triple("MEDIUM", "中", "长边 ≤2572 px"),
        Triple("SMALL", "小", "长边 ≤1754 px"),
    )
