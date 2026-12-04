package cn.paperforge.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cn.paperforge.app.MainViewModel
import cn.paperforge.app.SettingKeys
import cn.paperforge.app.UserSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel) {
    val revision by UserSettings.revision.collectAsState()
    val snapshot = remember(revision) { UserSettings.prefs.all }
    var query by remember { mutableStateOf("") }
    var reset by remember { mutableStateOf(false) }
    var resetSection by remember { mutableStateOf(false) }
    var exportPresets by remember { mutableStateOf(false) }
    val importSettings =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(vm::importPreferences)
        }
    val section by vm.settingsSection.collectAsState()
    val sectionTitle = settingsSections.find { it.id == section }?.title ?: "设置"
    fun visible(label: String, group: String) =
        if (query.isNotBlank()) label.contains(query, true) else section == group
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (query.isBlank()) sectionTitle else "查找全部设置") },
                navigationIcon = {
                    IconButton(
                        onClick =
                            returnAction {
                                vm.homeTab.value = 3
                                vm.screen.value = "home"
                            }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier.padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            OutlinedTextField(
                query,
                { query = it },
                placeholder = { Text("查找全部设置") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("修改自动保存", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                if (section != "privacy" && section != "fonts")
                    TextButton(onClick = { resetSection = true }) { Text("恢复本页默认") }
            }
            if (visible("桌面 系统 快捷 扫描 识字 阅读 小组件", "advanced")) SystemEntrypointsSettings()
            if (visible("图像 内存 任务 后台 预算 大图", "advanced")) {
                Text("图像内存预算", style = MaterialTheme.typography.titleMedium)
                val configured = UserSettings[SettingKeys.TaskMemoryMB]
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(64f, 128f, 192f, 256f, 384f).forEach { value ->
                        FilterChip(
                            selected = configured == value,
                            onClick = { UserSettings.set(SettingKeys.TaskMemoryMB, value) },
                            label = { Text("${value.toInt()} MB") },
                        )
                    }
                }
                Text(
                    "实际按设备内存调整。低预算可能降低超大页面的导出清晰度，原件保留；新任务和手动重试使用当前预算。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (visible("OCR 识字 识别 模型 语言包 Paddle", "ocr"))
                OutlinedButton(onClick = vm::openOcrModels, modifier = Modifier.fillMaxWidth()) {
                    Text("离线 OCR 与模型包")
                }
            if (visible("OCR 识字 识别 校对 置信度 高亮 阈值 审核", "ocr")) {
                PreferenceBlock("文字校对") {
                    SettingSlider("把可信度低于此值的文字标出待核对", "ocrProofreadThreshold", .6f, .3f..0.9f, "%", 100f)
                    Text(
                        "校对页把低于该值的行/词标为待核对，可「上一个/下一个」跳转。模型没有给出置信度的片段不会高亮。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (visible("档案 配置 预设 扫描 默认", "scan"))
                OutlinedButton(
                    onClick = { vm.openProfiles("settings") },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("配置档案与扫描模式")
                }
            if (visible("导出 预设 目录 命名 DPI 质量", "export"))
                OutlinedButton(
                    onClick = { exportPresets = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("导出预设与保存目录")
                }
            if (visible("任务 后台 进度 失败 重试", "advanced"))
                OutlinedButton(
                    onClick = { vm.screen.value = "tasks" },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("任务中心")
                }
            if (visible("存储 空间 缓存 原件 历史 清理", "advanced"))
                OutlinedButton(
                    onClick = {
                        vm.storageReturn.value = "settings"
                        vm.screen.value = "storage"
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("存储空间与缓存")
                }
            if (visible("扫描 取景 相机 自动 裁边 裁切 不裁切 全图 纸张 定位 AI 模型 MobileNet PageNet DocQuad 照片 纸框 显示 模糊 亮度 稳定 等待 分析 间隔 JPEG 画质 取景框 平稳 换页 翻页 灵敏 清晰度 稳住 原图 智能识别 角点", "scan")) {
                PreferenceBlock("扫描与拍摄") {
                    SettingChoices(
                        "纸张定位",
                        "detector",
                        "PAGENET_V2",
                        DetectorChoices.labels,
                        notes = DetectorChoices.notes,
                    )
                    SettingSlider("取景框跟随平稳度", "outlineWeight", 3f, 1f..8f, "", hint = "越大越稳，跟手稍慢。")
                    SettingSlider(
                        "换页确认次数",
                        "outlineSwitchFrames",
                        2f,
                        1f..6f,
                        "次",
                        hint = "画面换成另一页时，连续看到几次才切换；越大越不易误跳。",
                    )
                    SettingToggle("默认自动拍摄", "autoShutter", false, hint = "打开相机就是自动模式：纸张对准、拿稳后自动拍下。")
                    SettingToggle(
                        "翻页后自动拍下一页",
                        "turnRearm",
                        true,
                        hint = "两页长得很像时，看到翻页动作也会再拍一次。",
                    )
                    SettingSlider("翻页检测灵敏度", "turnThreshold", .06f, .025f..0.2f, "%", 100f, hint = "越低越容易判断为翻了页。")
                    SettingSlider("手动快门倒计时", "captureTimer", 0f, 0f..10f, "秒", hint = "按快门后等几秒再拍，0 为立即拍；可避免按键时手抖。")
                    SettingToggle("拍一页即进入编辑", "reviewAfterCapture", false, hint = "每拍一页先去编辑查看；关闭时可连续拍多页。")
                    SettingToggle(
                        "扫描后自动轻量 AI 精修",
                        "scanAiFinish",
                        true,
                        hint = "拍完用手机本机的小模型清理纸面；更强的修复可在编辑页运行。",
                    )
                    SettingToggle("自动摆正方向（横拍、倒拍的页面转正，可再手动旋转）", "autoOrient", true)
                    SettingChoices(
                        "横线笔记纸面比例",
                        "flatPaper",
                        "ISO",
                        listOf("ISO" to "标准竖向纸面", "SOURCE" to "保持裁剪比例"),
                        notes =
                            mapOf(
                                "ISO" to "按标准纸张的竖向比例输出，页面大小统一。",
                                "SOURCE" to "按裁剪框本身的比例输出。",
                            ),
                    )
                    SettingToggle(
                        "拍照时直接用取景中的纸框",
                        "lockCrop",
                        true,
                        hint = "关闭后，拍下的照片会重新找一次纸边。",
                    )
                    SettingToggle("默认不裁切（拍照与导入保留全图，不找纸边，自动拍摄暂停）", "keepFullFrame", false)
                    SettingToggle("显示纸边框", "showOutline", true, hint = "取景时在找到的纸张四周画出边框。")
                    SettingToggle("自动拍摄检查模糊与亮度", "strictQuality", false, hint = "太糊、太暗或太亮时先不拍，等画面合格。")
                    SettingSlider(
                        "自动拍摄所需最小纸张大小",
                        "captureArea",
                        0.08f,
                        0.05f..0.4f,
                        "%",
                        100f,
                        hint = "纸张占画面不到这个比例时不自动拍；离得太远时会等你靠近。",
                    )
                    SettingSlider(
                        "自动拍摄所需纸边清晰度",
                        "captureConfidence",
                        .60f,
                        0.45f..0.95f,
                        "%",
                        100f,
                        hint = "调高更少误拍，调低更快拍下。",
                    )
                    SettingSlider(
                        "稳住后再等多久拍",
                        "stableMs",
                        600f,
                        300f..2000f,
                        "",
                        hint = "手机拿稳后，再等这么久才自动拍。",
                        display = ::seconds,
                    )
                    SettingSlider(
                        "两次自动拍摄最短间隔",
                        "cooldownMs",
                        1500f,
                        800f..5000f,
                        "",
                        hint = "拍完一页后至少隔这么久才拍下一页。",
                        display = ::seconds,
                    )
                    SettingSlider("取景检测间隔", "analysisMs", 160f, 100f..500f, "毫秒", hint = "越短越跟手，也更耗电。")
                    SettingSlider(
                        "原图保存画质",
                        "cameraJpeg",
                        97f,
                        75f..100f,
                        "",
                        hint = "相机原图的保存质量；越高越清晰，占用空间越大。",
                    )
                    SettingToggle("使用手机自带拍照增强（HDR/夜景，手机支持时）", "cameraExtension", true)
                }
            }
            if (visible("增强 图片 滤镜 扫描", "scan")) {
                PreferenceBlock("默认增强") {
                    SettingChoices(
                        "导入与拍摄滤镜",
                        "filter",
                        "WORKBOOK",
                        listOf(
                            "ORIGINAL" to "原图",
                            "WORKBOOK" to "练习册",
                            "GRAY" to "灰度",
                        ),
                    )
                    SettingSlider("去阴影强度", "enhanceStrength", 1f, 0f..1f, "", 100f)
                    SettingSlider("默认亮度", "brightness", 0f, -0.5f..0.5f, "", 100f)
                    SettingSlider("默认对比度", "contrast", 1f, 0.5f..1.8f, "", 100f)
                    SettingSlider("默认曲面校正强度", "dewarpStrength", 1f, 0f..1f, "%", 100f)
                }
            }
            if (visible("分享 去水印 压缩 微信 转发 PDF", "export")) {
                PreferenceBlock("处理后分享") {
                    Text(
                        "分享到本应用的 PDF 直接打开。需要时可在 PDF 工具中处理你有权修改的文档。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    SettingToggle("自动压缩 PDF", "shareCompress", false)
                    SettingChoices(
                        "转发目标",
                        "shareForward",
                        "wechat",
                        listOf("wechat" to "微信", "system" to "系统分享面板"),
                    )
                }
            }
            if (visible("导出 PDF OCR 文字 识别 DPI 竖排 多栏 排序 脚本 vertical order", "ocr")) {
                PreferenceBlock("文字识别") {
                    OcrOptionsControl()
                    if (UserSettings[SettingKeys.OcrBackend] == "PADDLE")
                        Text(
                            "识别语言按当前模型包决定，可在“离线 OCR 与模型包”中切换。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    else {
                        SettingToggle("结合多次识别结果校对", "ocrVoting", true)
                        SettingChoices(
                            "OCR 语言",
                            "ocrLanguage",
                            "CHINESE",
                            listOf("CHINESE" to "中文 + 英文", "LATIN" to "英文 / 拉丁字母"),
                        )
                    }
                }
            }
            if (visible("字体 字库 下载 导入 TTF OTF 中文字体 编辑 PDF font fonts download import", "fonts")) {
                val context = LocalContext.current
                var fontsOpen by remember { mutableStateOf(false) }
                var fontsRevision by remember { mutableStateOf(0) }
                val userFonts = remember(fontsRevision) { runCatching { cn.paperforge.app.pdf.FontStore.installed(context).size }.getOrDefault(0) }
                PreferenceBlock("PDF 编辑字体") {
                    Text(
                        "编辑 PDF 文字时，原文件的字体可能没有嵌入或不能改写。可在这里下载开源字体（思源黑体、思源宋体、与 Arial/Times 等宽的 Arimo/Tinos 等），或从手机导入 .ttf 字体。下载经多个来源自动切换，并逐个校验文件。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(if (userFonts == 0) "尚未添加字体" else "已添加 $userFonts 个字体文件", style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(
                        onClick = { fontsOpen = true },
                        modifier = Modifier.fillMaxWidth().testTag("settings-font-manager"),
                    ) {
                        Icon(Icons.Default.FontDownload, null)
                        Spacer(Modifier.width(8.dp))
                        Text("打开字体管理")
                    }
                }
                if (fontsOpen) FontManagerPage(onDismiss = { fontsOpen = false; fontsRevision++ }, onChanged = { fontsRevision++ })
            }
            if (visible("导出 PDF 纸张 分辨率 画质 质量 图像 压缩 无损 DPI OCR 文字层 默认", "export")) {
                PreferenceBlock("PDF导出") {
                    SettingToggle("导出 PDF 时默认让文字可搜索", "searchable", false)
                    SettingChoices(
                        "默认纸张",
                        "paper",
                        "Auto",
                        listOf("Auto" to "原比例", "A4" to "A4", "A5" to "A5", "Letter" to "Letter"),
                    )
                    // 图像与压缩: the same three controls as the export dialog, saved as the defaults.
                    var image by remember(revision) { mutableStateOf(cn.paperforge.app.model.ScanExportOptions.current().copy(format = "PDF")) }
                    ExportImageControls(image) { next ->
                        image = next
                        UserSettings.set(SettingKeys.Resolution, next.resolution)
                        UserSettings.set(SettingKeys.Quality, next.quality.toFloat())
                        UserSettings.set(SettingKeys.LosslessImages, next.lossless)
                    }
                }
            }
            if (
                visible(
                    "外观 主题 颜色 字体 布局 密度 列表 封面 网格 列数 动效 动画 触感 振动 宽屏 侧栏 平板 theme font motion haptic sidebar",
                    "appearance",
                )
            ) {
                PreferenceBlock("外观与布局") {
                    ThemePicker()
                    SettingToggle(
                        "使用系统壁纸动态配色",
                        "dynamicColor",
                        false,
                        enabled = UserSettings[SettingKeys.Theme] !in setOf("SEPIA", "MIDNIGHT"),
                    )
                    SettingToggle("减少动效", "reduceMotion", false)
                    SettingToggle("文档选择触感", "haptics", true)
                    SettingToggle("宽屏文档侧栏", "documentSidebar", true)
                    SettingSlider("应用字体比例", "fontScale", 1f, 0.85f..1.3f, "%", 100f)
                    Text(
                        "系统大字号优先；达到 200% 后，应用比例不再叠加放大。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    SettingToggle("紧凑文档卡片", "compactRows", false)
                    SettingChoices(
                        "文档布局",
                        "documentLayout",
                        "LIST",
                        listOf("LIST" to "列表", "COVERS" to "封面"),
                    )
                    SettingChoices(
                        "封面网格列数",
                        "gridColumns",
                        "AUTO",
                        listOf("AUTO" to "自动", "2" to "2列", "3" to "3列", "4" to "4列"),
                    )
                    Text("窄屏和大字号时自动减少列数，便于阅读和点选。", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (visible("首页 筛选 收藏 收件箱 未识字 未导出", "appearance")) {
                SettingChoices(
                    "文档默认集合",
                    "homeCollection",
                    "RECENT",
                    listOf(
                        "RECENT" to "全部",
                        "FAVORITES" to "收藏",
                        "INBOX" to "未整理",
                        "NO_OCR" to "未识字",
                        "NEEDS_EXPORT" to "待导出",
                    ),
                )
            }
            if (visible("首页 快捷 工具 入口 排序", "appearance")) {
                Text("工作台快捷入口", style = MaterialTheme.typography.titleLarge)
                Text("最多显示前四项；已固定的常用工具优先。用上下按钮调整顺序。", style = MaterialTheme.typography.bodySmall)
                val names =
                    linkedMapOf(
                        "images" to "相册导入",
                        "pdf" to "打开 PDF",
                        "ocr" to "图片识字",
                        "merge" to "合并 PDF",
                        "compress" to "压缩 PDF",
                    )
                val order =
                    ((snapshot["homeTools"] as? String) ?: names.keys.joinToString(","))
                        .split(',')
                        .filter { it in names }
                        .distinct()
                (order + names.keys.filter { it !in order }).forEach { key ->
                    val index = order.indexOf(key)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            index >= 0,
                            { checked ->
                                UserSettings.set(
                                    SettingKeys.HomeTools,
                                    (if (checked) order + key else order - key).joinToString(","),
                                )
                            },
                            modifier = Modifier.semantics { contentDescription = "显示${names[key]}" },
                        )
                        Text(names.getValue(key), Modifier.weight(1f))
                        IconButton(
                            enabled = index > 0,
                            onClick = {
                                val next = order.toMutableList()
                                next[index] = next[index - 1]
                                next[index - 1] = key
                                UserSettings.set(SettingKeys.HomeTools, next.joinToString(","))
                            },
                        ) {
                            Icon(Icons.Default.KeyboardArrowUp, "上移 ${names[key]}")
                        }
                        IconButton(
                            enabled = index >= 0 && index < order.lastIndex,
                            onClick = {
                                val next = order.toMutableList()
                                next[index] = next[index + 1]
                                next[index + 1] = key
                                UserSettings.set(SettingKeys.HomeTools, next.joinToString(","))
                            },
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, "下移 ${names[key]}")
                        }
                    }
                }
            }
            if (visible("隐私 安全 应用锁 截图", "privacy")) {
                Text("隐私", style = MaterialTheme.typography.titleLarge)
                SecuritySettings()
            }
            if (visible("导出设置 导入设置 设置备份 JSON 恢复 默认 重置", "advanced")) {
                HorizontalDivider()
                Text("设置备份与重置", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = vm::exportPreferences,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("导出设置")
                    }
                    OutlinedButton(
                        onClick = {
                            importSettings.launch(
                                arrayOf("application/json", "application/octet-stream")
                            )
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("导入并应用")
                    }
                }
                OutlinedButton(onClick = { reset = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("恢复个性化默认设置")
                }
            }
        }
    }
    if (resetSection)
        AlertDialog(
            onDismissRequest = { resetSection = false },
            title = { Text("恢复${sectionTitle}默认设置？") },
            text = { Text("只重置当前分组参数，文档和其它分组设置保留") },
            confirmButton = {
                Button({
                    val keys =
                        when (section) {
                            "advanced" -> setOf("taskMemoryMB")
                            "export" ->
                                cn.paperforge.app.data.SettingsProfiles.keys(setOf("export")) +
                                    setOf(
                                        "shareProcess",
                                        "shareRemoveWatermark",
                                        "shareCompress",
                                        "shareForward",
                                    )
                            "appearance" ->
                                cn.paperforge.app.data.SettingsProfiles.keys(
                                    setOf("appearance", "home")
                                )
                            else -> cn.paperforge.app.data.SettingsProfiles.keys(setOf(section))
                        }
                    UserSettings.reset(keys)
                    resetSection = false
                }) {
                    Text("恢复默认")
                }
            },
            dismissButton = { TextButton({ resetSection = false }) { Text("取消") } },
        )
    if (exportPresets)
        ScanExportDialog(vm, "导出示例", 1, { exportPresets = false }, settingsOnly = true)
    if (reset)
        AlertDialog(
            onDismissRequest = { reset = false },
            title = { Text("恢复默认设置？") },
            text = { Text("重置扫描、导出、外观和快捷入口。文档、原图和隐私开关保留。") },
            confirmButton = {
                Button(
                    onClick = {
                        UserSettings.reset()
                        reset = false
                    }
                ) {
                    Text("恢复默认")
                }
            },
            dismissButton = { TextButton(onClick = { reset = false }) { Text("取消") } },
        )
}

@Composable
private fun SettingToggle(
    title: String,
    key: String,
    default: Boolean,
    enabled: Boolean = true,
    hint: String? = null,
) {
    val revision by UserSettings.revision.collectAsState()
    val value =
        remember(revision) {
            UserSettings.bool(
                key,
                (SettingKeys.all.find { it.name == key } as? cn.paperforge.app.SettingKey.Bool)
                    ?.default ?: default,
            )
        }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(
                value,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { UserSettings.set(key, it) },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            hint?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (value != (SettingKeys.all.find { it.name == key }?.default ?: default))
            IconButton({ UserSettings.resetKey(key) }, enabled = enabled) {
                Icon(Icons.Default.RestartAlt, "重置$title")
            }
        Switch(value, null, enabled = enabled)
    }
}

@Composable
private fun SettingChoices(
    title: String,
    key: String,
    default: String,
    options: List<Pair<String, String>>,
    notes: Map<String, String> = emptyMap(),
) {
    val revision by UserSettings.revision.collectAsState()
    val current =
        remember(revision) {
            UserSettings.string(
                    key,
                    (SettingKeys.all.find { it.name == key } as? cn.paperforge.app.SettingKey.Text)
                        ?.default ?: default,
                )
        }
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            val factory = SettingKeys.all.find { it.name == key }?.default ?: default
            if (current != factory)
                IconButton({ UserSettings.resetKey(key) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.RestartAlt, "重置$title")
                }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (value, label) ->
                FilterChip(
                    current == value,
                    { UserSettings.set(key, value) },
                    label = { Text(label) },
                )
            }
        }
        notes[current]?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingSlider(
    title: String,
    key: String,
    default: Float,
    range: ClosedFloatingPointRange<Float>,
    unit: String,
    multiplier: Float = 1f,
    hint: String? = null,
    display: ((Float) -> String)? = null,
) {
    val revision by UserSettings.revision.collectAsState()
    var pending by
        remember(key, revision) {
            mutableFloatStateOf(
                UserSettings.number(
                    key,
                    (SettingKeys.all.find { it.name == key }
                            as? cn.paperforge.app.SettingKey.Number)
                        ?.default ?: default,
                )
            )
        }
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "$title · ${display?.invoke(pending) ?: "${(pending * multiplier).toInt()} $unit"}",
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge,
            )
            if (pending != (SettingKeys.all.find { it.name == key }?.default ?: default))
                IconButton({ UserSettings.resetKey(key) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.RestartAlt, "重置$title")
                }
        }
        Slider(
            pending.coerceIn(range),
            { pending = it },
            onValueChangeFinished = { UserSettings.set(key, pending) },
            valueRange = range,
            modifier = Modifier.semantics { contentDescription = title },
        )
        hint?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 600 → "0.6 秒", 1500 → "1.5 秒": waits are read in seconds, not milliseconds. */
internal fun seconds(ms: Float): String = "${String.format(java.util.Locale.ROOT, "%.1f", ms / 1000f)} 秒"

/**
 * 纸张定位: plain names on the chips; the note under them names the model or method each one really runs. The stored
 * values are unchanged, so a choice made under the old names is kept.
 */
internal object DetectorChoices {
    val labels =
        listOf(
            "PAGENET_V2" to "智能识别纸张（推荐）",
            "HYBRID" to "旧版智能识别",
            "STANDARD" to "只找边线（不用模型）",
            "INDEPENDENT" to "角点识别（试用）",
        )
    val notes =
        mapOf(
            "PAGENET_V2" to
                "默认。MobileNetV3 ×1.5 分割网络找出纸张，再按纸边和版面修正；网络没找到纸时改用 DocQuadNet 和边缘检测。",
            "HYBRID" to "上一代默认：PaperForge 自研的小型 PageNet 分割网络，后续修正步骤相同。",
            "STANDARD" to "不用神经网络，只用 OpenCV 边缘与轮廓找四边形；背景杂乱时容易选错。",
            "INDEPENDENT" to "DocQuadNet-256 角点网络（来自 MakeACopy）与边缘检测互相核对，两者不一致时取更可信的一方。",
        )
}
