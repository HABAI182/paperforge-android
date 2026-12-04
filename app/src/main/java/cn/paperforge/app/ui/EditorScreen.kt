package cn.paperforge.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import cn.paperforge.app.MainViewModel
import cn.paperforge.app.SettingKeys
import cn.paperforge.app.UserSettings
import cn.paperforge.app.data.PageResources
import cn.paperforge.app.data.PageRow
import cn.paperforge.app.data.origins
import cn.paperforge.app.data.withWorkbookDetail
import cn.paperforge.app.data.workbookDetail
import cn.paperforge.app.imaging.ScanProcessor
import cn.paperforge.app.model.*
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Smallest size a page preview is worked out at before it is shrunk to a thumbnail. */
private const val THUMBNAIL_WORK = 640

@Composable
fun pageBitmap(page: PageRow, edge: Int = 1200, original: Boolean = false): Bitmap? {
    return pagePreview(page, edge, original).bitmap
}

data class PagePreview(
    val bitmap: Bitmap? = null,
    val error: String? = null,
    val loading: Boolean = true,
    /** The page and photo [bitmap] was made from. */
    val source: String? = null,
    /** [bitmap] belongs to [cn.paperforge.app.imaging.ThumbnailCache]: shown, never recycled here. */
    val cached: Boolean = false,
)

@Composable
fun pagePreview(page: PageRow, edge: Int = 1200, original: Boolean = false): PagePreview {
    val source = page.id + "\n" + page.original
    val preview by
        produceState(PagePreview(), page, edge, original) {
            // A new look of the same photo keeps the old picture until the new one is ready; a new photo (a
            // retake) never shows the previous one in its place.
            value =
                if (value.source == source) value.copy(error = null, loading = true)
                else PagePreview(loading = true)
            var generated: Bitmap? = null
            try {
                // Small thumbnails come from the shared cache: scrolling a card back into view no longer renders it again.
                if (edge <= cn.paperforge.app.imaging.ThumbnailCache.maximumEdge) {
                    val thumbnail =
                        withContext(Dispatchers.Default) {
                            cn.paperforge.app.imaging.ThumbnailCache.obtain(page, edge, original) {
                                renderPreview(page, edge, original)
                            }
                        }
                    value = PagePreview(bitmap = thumbnail, loading = false, source = source, cached = true)
                    return@produceState
                }
                withContext(Dispatchers.Default) { generated = renderPreview(page, edge, original) }
                value = PagePreview(bitmap = generated, loading = false, source = source)
                generated = null
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                value = PagePreview(error = failure.message ?: "预览无法打开", loading = false)
            } finally {
                generated?.recycle()
            }
        }
    val ownedPreview = preview.bitmap.takeUnless { preview.cached }
    DisposableEffect(ownedPreview) { onDispose { ownedPreview?.recycle() } }
    return preview
}

/** What [pagePreview] shows for [page] at [edge]: the plain photo, or the page's look worked out at enough pixels. */
private fun renderPreview(page: PageRow, edge: Int, original: Boolean): Bitmap =
    if (original) ScanProcessor.decode(File(PageResources.sourceAppearance(page).original), edge)
    else if (edge >= THUMBNAIL_WORK) ScanProcessor.render(page, edge)
    else
        // The page's look is worked out on enough pixels to hold its lines, then shrunk:
        // finished at thumbnail size, thin rules and strokes broke into specks.
        ScanProcessor.render(page, THUMBNAIL_WORK).let { full ->
            try {
                if (kotlin.math.max(full.width, full.height) <= edge) full.copy(Bitmap.Config.ARGB_8888, false)
                else ScanProcessor.shrunk(full, edge)
            } finally {
                full.recycle()
            }
        }

/**
 * Editor canvas preview backed by [EnhancedPreviewCache].
 *
 * The enhanced bitmap is a function of the page identity and the filter parameters only, so a zoom
 * change (which is a display transform) never invalidates it and never re-runs the filter. The
 * returned bitmap belongs to the cache and must not be recycled by the caller.
 */
@Composable
fun cachedPagePreview(page: PageRow): PagePreview {
    val preview by
        produceState(PagePreview(), page.id, page.revision, page.filter, page.enhanceStrength, page.rotation) {
            value = PagePreview(loading = true)
            try {
                val bitmap =
                    withContext(Dispatchers.Default) {
                        cn.paperforge.app.imaging.EnhancedPreviewCache.obtain(page)
                    }
                value = PagePreview(bitmap = bitmap, loading = false)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.e("PaperForgePreview", "enhanced preview failed", failure)
                value = PagePreview(error = failure.message ?: "预览无法打开", loading = false)
            }
        }
    return preview
}

@Composable
fun EditorScreen(vm: MainViewModel, onImport: () -> Unit) {
    val libraryPages = rememberPaperDocumentsPicker { if (it.isNotEmpty()) vm.importImages(it) }
    val pages by vm.pages.collectAsState()
    val doc by vm.selected.collectAsState()
    val busy by vm.busy.collectAsState()
    val tasks by vm.localTasks.collectAsState()
    val pager = rememberPagerState(pageCount = { pages.size })
    val active = pages.getOrNull(pager.currentPage)
    var intelligence by remember { mutableStateOf(false) }
    if (intelligence && doc != null)
        IntelligenceDialog(doc!!, pages.size, pager.currentPage, pages = pages) {
            intelligence = false
        }
    val target by vm.editorTarget.collectAsState()
    val pageTarget by vm.editorPageTarget.collectAsState()
    LaunchedEffect(pageTarget, pages, doc?.id) {
        val anchor = pageTarget
        if (
            anchor != null &&
                anchor.first == doc?.id &&
                pages.isNotEmpty() &&
                pages.all { it.documentId == anchor.first }
        ) {
            val index = pages.indexOfFirst { it.id == anchor.second }
            if (index >= 0) {
                pager.scrollToPage(index)
                vm.editorPageTarget.value = null
            }
        }
    }
    val focus by vm.libraryFocus.collectAsState()
    val query by vm.query.collectAsState()
    LaunchedEffect(target, pages, doc?.id) {
        val value = target
        if (
            value != null &&
                value.first == doc?.id &&
                pages.isNotEmpty() &&
                pages.all { it.documentId == doc?.id }
        ) {
            pager.scrollToPage(value.second.coerceIn(0, pages.lastIndex))
            vm.editorTarget.value = null
        }
    }
    val highlights =
        remember(focus, pages, query) {
            val page = pages.firstOrNull { it.id == focus?.pageId }
            val terms = CjkSearch.normalize(query).split(Regex("\\s+")).filter { it.isNotBlank() }
            if (page?.ocrLayout == null || terms.isEmpty()) emptyMap()
            else
                mapOf(
                    page.id to
                        OcrLayout.decode(page.ocrLayout)
                            .lines
                            .filter { line ->
                                terms.any { CjkSearch.normalize(line.text).contains(it) }
                            }
                            .map { it.corners }
                )
        }
    var crop by rememberSaveable(doc?.id) { mutableStateOf(false) }
    var name by remember(doc?.id, doc?.title) { mutableStateOf(doc?.title ?: "") }
    var export by rememberSaveable(doc?.id) { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var adjust by rememberSaveable(doc?.id) { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var addPage by remember { mutableStateOf(false) }
    var receipts by remember { mutableStateOf(false) }
    // #31: the grouped menu lives here but the rename / fullscreen dialogs belong to the layout.
    var renameTick by remember { mutableIntStateOf(0) }
    var fullscreenTick by remember { mutableIntStateOf(0) }
    var bookSplit by remember { mutableStateOf(false) }
    var dewarp by remember { mutableStateOf(false) }
    var trace by remember { mutableStateOf(false) }
    var origins by remember { mutableStateOf(false) }
    var retouchMode by remember { mutableStateOf<String?>(null) }
    var retouch by remember(doc?.id) { mutableStateOf<PageRow?>(null) }
    var annotate by remember(doc?.id) { mutableStateOf<PageRow?>(null) }
    val repairPage = retouch
    if (repairPage != null) {
        ScanRetouchScreen(
            vm.repo,
            repairPage,
            onBack = { retouch = null },
            initialMode = retouchMode,
            onSubmit = { request ->
                retouch = null
                vm.retouch(repairPage, request)
            },
        )
        return
    }
    val annotatingPage = annotate
    if (annotatingPage != null) {
        ScanAnnotationScreen(
            annotatingPage,
            onBack = { annotate = null },
            onSave = { annotations ->
                annotate = null
                vm.saveAnnotations(annotatingPage, annotations)
            },
        )
        return
    }
    ScanEditorLayout(
        pages,
        pager,
        name,
        busy,
        onAction = { action ->
            when (action) {
                "back" -> vm.closeDocument()
                "tasks" -> vm.screen.value = "tasks"
                "capture" -> {
                    vm.insertAfter.value = null
                    vm.screen.value = "capture"
                }
                "addPageSheet" -> addPage = true
                "import" -> onImport()
                "pages" -> vm.screen.value = "pages"
                "export" -> export = true
                "undo" -> vm.undo()
                "redo" -> vm.redo()
                "crop" -> crop = true
                "retake" ->
                    active?.let {
                        vm.replacement.value = it.id
                        vm.screen.value = "capture"
                    }
                "delete" -> confirmDelete = true
                "adjust" -> adjust = true
                "retouch" -> {
                    retouchMode = null
                    retouch = active
                }
                "flatten" ->
                    active?.let {
                        vm.retouch(
                            it,
                            cn.paperforge.app.imaging.RetouchRequest("FLAT_SCAN"),
                            inPlace = true,
                        )
                    }
                "ai-clean" -> {
                    retouchMode = "AI_CLEAN"
                    retouch = active
                }
                "more" -> more = true
                "applyAll" -> active?.let(vm::applyAll)
                "autoSplit" -> active?.let { vm.autoSplitSpread(it) }
                "splitLeft" -> active?.let { vm.autoSplitSpread(it, "left") }
                "splitRight" -> active?.let { vm.autoSplitSpread(it, "right") }
                "keepSpread" -> active?.let(vm::keepSpread)
                "bookSplit" -> bookSplit = true
                "ocr" -> active?.let(vm::openOcr)
            }
        },
        onRename = { value ->
            name = value
            doc?.let { vm.rename(it, value) }
        },
        onFilter = { page, filter -> vm.save(page.copy(filter = filter)) },
        suggestName = { doc?.let { vm.namingSuggestion(it, recognizeMissing = true) } },
        highlights = highlights,
        taskCount = tasks.count { it.state in cn.paperforge.app.data.LocalTaskRow.active },
        taskStatus =
            tasks
                .firstOrNull {
                    it.documentId == doc?.id &&
                        (it.pageId == active?.id ||
                            it.targetPageId == active?.id ||
                            active == null ||
                            it.type != "CAPTURE") &&
                        it.state != cn.paperforge.app.data.LocalTaskState.SUCCEEDED
                }
                ?.let { "${taskStateName(it.state)} ${it.progress}%  ${it.detail}" },
        spreadHint = !busy && cn.paperforge.app.imaging.SpreadGutter.noted(active?.processingMetadata),
        bookPending = !busy && cn.paperforge.app.imaging.SpreadGutter.bookPending(active?.processingMetadata) != null,
        renameRequest = renameTick,
        fullscreenRequest = fullscreenTick,
    )
    if (crop && active != null)
        ScanGeometryDialog(active, { crop = false }) {
            vm.saveGeometry(active, it)
            crop = false
        }
    if (bookSplit && active != null) {
        // A 书本 capture whose gutter was not certain: start from its suggestion and the page the user chose.
        val pending = cn.paperforge.app.imaging.SpreadGutter.bookPending(active.processingMetadata)
        BookSplitDialog(
            active,
            onDismiss = { bookSplit = false },
            initialTop = pending?.second ?: .5f,
            initialBottom = pending?.third ?: pending?.second ?: .5f,
            initialKeep = when (pending?.first) { "LEFT" -> "left"; "RIGHT" -> "right"; else -> "both" },
            message =
                if (pending != null) "没有找到确定的书脊，照片还没有分割。拖动书脊两端对准两页之间，确认后再分割。"
                else "拖动书脊两端或用下面的滑块，分开左右页；不必从正中硬切。",
            onApply = { top, bottom, keep ->
                vm.splitBook(active, top, bottom, keep)
                bookSplit = false
            },
        )
    }
    if (trace && active != null) DewarpTraceDialog(active) { trace = false }
    if (origins && active != null) PageOriginsDialog(vm, active) { origins = false }
    if (dewarp && active != null) {
        val page = active
        var strength by
            rememberSaveable(active.id) {
                mutableFloatStateOf(UserSettings[SettingKeys.DewarpStrength])
            }
        var previewStrength by remember { mutableFloatStateOf(strength) }
        var previewError by remember { mutableStateOf<String?>(null) }
        var dewarpNote by remember { mutableStateOf("") }
        val preview by
            produceState<Bitmap?>(null, page, previewStrength) {
                value = null
                previewError = null
                value =
                    withContext(Dispatchers.Default) {
                        runCatching {
                                val image =
                                    ScanProcessor.render(
                                        page.copy(
                                            filter = "ORIGINAL",
                                            brightness = 0f,
                                            contrast = 1f,
                                        ),
                                        1000,
                                    )
                                try {
                                    val result =
                                        cn.paperforge.app.imaging.PageDewarp.process(
                                            image,
                                            previewStrength,
                                        )
                                    dewarpNote = result.note
                                    result.bitmap
                                } finally {
                                    image.recycle()
                                }
                            }
                            .onFailure { previewError = it.message ?: "曲面预览未完成" }
                            .getOrNull()
                    }
            }
        val previewBitmap = preview
        DisposableEffect(previewBitmap) { onDispose { previewBitmap?.recycle() } }
        AlertDialog(
            onDismissRequest = { dewarp = false },
            title = { Text("曲面校正") },
            text = {
                Column {
                    Box(
                        Modifier.fillMaxWidth().height(240.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (preview != null)
                            Image(
                                preview!!.asImageBitmap(),
                                "曲面校正预览",
                                Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit,
                            )
                        else if (previewError != null) Text(previewError!!)
                        else CircularProgressIndicator()
                    }
                    Text("强度 %.0f%%".format(strength * 100))
                    Slider(
                        strength,
                        { strength = it },
                        valueRange = 0f..1f,
                        onValueChangeFinished = { previewStrength = strength },
                    )
                    Text(
                        dewarpNote.ifBlank { "正在估计文字行曲率" } + "；预览满意后应用，可撤销。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = preview != null && !busy,
                    onClick = {
                        dewarp = false
                        vm.dewarpPage(page, strength)
                    },
                ) {
                    Text("应用")
                }
            },
            dismissButton = { TextButton(onClick = { dewarp = false }) { Text("取消") } },
        )
    }
    if (confirmDelete && active != null)
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除这一页？") },
            text = { Text("移除本页，可通过撤销恢复。原图保留在编辑历史中。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deletePage(active)
                        confirmDelete = false
                    }
                ) {
                    Text("删除")
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("保留") } },
        )
    if (adjust && active != null) {
        var brightness by rememberSaveable(active.id) { mutableFloatStateOf(active.brightness) }
        var contrast by rememberSaveable(active.id) { mutableFloatStateOf(active.contrast) }
        var strength by rememberSaveable(active.id) { mutableFloatStateOf(active.enhanceStrength) }
        var faintInk by rememberSaveable(active.id) { mutableFloatStateOf(active.workbookDetail()) }
        val adjusted =
            (if (active.filter in setOf("WORKBOOK", "CLEAN")) active.withWorkbookDetail(faintInk)
                else active)
                .copy(brightness = brightness, contrast = contrast, enhanceStrength = strength)
        // Debounce expensive rendering while dragging, without persisting preview edits.
        var previewPage by remember(active.id) { mutableStateOf(adjusted) }
        LaunchedEffect(adjusted) {
            kotlinx.coroutines.delay(100)
            previewPage = adjusted
        }
        val preview = pagePreview(previewPage, edge = 1000)
        SpaciousToolDialog(
            onDismissRequest = { adjust = false },
            title = { Text("增强与明暗") },
            text = {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val controlsHeight = maxHeight * .48f
                    val previewContent: @Composable (Modifier) -> Unit = { modifier ->
                        Box(modifier, contentAlignment = Alignment.Center) {
                            preview.bitmap?.let {
                                Image(
                                    it.asImageBitmap(),
                                    "增强效果实时预览",
                                    Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Fit,
                                )
                            }
                            if (preview.error != null) Text(preview.error)
                            else if (preview.bitmap == null) CircularProgressIndicator()
                        }
                    }
                    val controls: @Composable (Modifier) -> Unit = { modifier ->
                        Column(modifier.verticalScroll(rememberScrollState())) {
                            TextButton(
                                onClick = {
                                    brightness = 0f
                                    contrast = 1f
                                    strength = .85f
                                    faintInk = .85f
                                }
                            ) {
                                Text("恢复增强默认参数")
                            }
                            Text(
                                (if (active.filter in setOf("WORKBOOK", "CLEAN")) "去透页强度 %.0f%%"
                                    else "增强强度 %.0f%%")
                                    .format(strength * 100)
                            )
                            Slider(
                                strength,
                                { strength = it },
                                valueRange = 0f..1f,
                                enabled = active.filter != "ORIGINAL",
                            )
                            if (active.filter in setOf("WORKBOOK", "CLEAN")) {
                                Text("淡字保留 %.0f%%".format(faintInk * 100))
                                Slider(faintInk, { faintInk = it }, valueRange = 0f..1f)
                                Text("向右保留细字，向左更强去透印。", style = MaterialTheme.typography.bodySmall)
                            }
                            Text("亮度 %+.0f".format(brightness * 100))
                            Slider(brightness, { brightness = it }, valueRange = -0.5f..0.5f)
                            Text("对比度 %.2f".format(contrast))
                            Slider(contrast, { contrast = it }, valueRange = 0.5f..1.8f)
                        }
                    }
                    if (maxWidth > 500.dp && maxWidth > maxHeight) {
                        Row(
                            Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            previewContent(Modifier.weight(1f).fillMaxHeight())
                            controls(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        Column(
                            Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            previewContent(Modifier.fillMaxWidth().weight(1f))
                            controls(Modifier.fillMaxWidth().heightIn(max = controlsHeight))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.save(adjusted)
                        adjust = false
                    }
                ) {
                    Text("应用")
                }
            },
            dismissButton = { TextButton(onClick = { adjust = false }) { Text("取消") } },
        )
    }
    if (export) {
        // Counted off the main thread: decoding every stored layout is too slow for a long document on open.
        val ocrReady by
            produceState<Int?>(null, pages) {
                value = withContext(Dispatchers.Default) { pages.count(::ocrReusable) }
            }
        ScanExportDialog(vm, name, pages.size, { export = false }, ocrReady = ocrReady)
    }
    if (more && active != null)
        EditorMoreSheet(
            active = active,
            busy = busy,
            onDismiss = { more = false },
            onOcr = { vm.openOcr(active) },
            onProofread = { vm.openProofreading(active) },
            onRecognize = { vm.recognize(active) },
            onRecognizeAll = { vm.recognizeAll() },
            onPageGrid = { vm.screen.value = "pages" },
            onAddPage = { addPage = true },
            onAutoSplit = { vm.autoSplitSpread(active) },
            onBookSplit = { bookSplit = true },
            onStitch = { vm.stitchScanPages() },
            onOrigins = { origins = true },
            onRotate = { degrees ->
                vm.save(active.copy(rotation = (active.rotation + degrees) % 360))
            },
            onAutoDetect = { vm.detectPage(active) },
            onDewarp = { dewarp = true },
            onDewarpTrace = { trace = true },
            onAnnotate = { annotate = active },
            onRetouch = {
                retouchMode = null
                retouch = active
            },
            onWatermark = { vm.openWatermarks(doc) },
            onIntelligence = { intelligence = true },
            onDelete = { confirmDelete = true },
            onExport = { export = true },
            onReceipt = { receipts = true },
            onExportImages = { format -> vm.images(format) },
            onDiagnostics = { vm.exportScanCase(active) },
            onRename = { renameTick++ },
            onFullscreen = { fullscreenTick++ },
        )
    if (addPage)
        EditorAddPageSheet(
            hasActive = active != null,
            busy = busy,
            onDismiss = { addPage = false },
            onCapture = {
                vm.insertAfter.value = null
                vm.screen.value = "capture"
            },
            onImport = onImport,
            onLibrary = { libraryPages.launch(arrayOf("image/*")) },
            onRetake = {
                active?.let { vm.replacement.value = it.id }
                vm.screen.value = "capture"
            },
            onDuplicate = { active?.let { vm.duplicate(it) } },
            onInsertAfter = {
                active?.let {
                    vm.replacement.value = null
                    vm.insertAfter.value = it.id
                    vm.screen.value = "capture"
                }
            },
        )
    val document = doc
    if (receipts && document != null) ReceiptDocumentDialog(vm, document) { receipts = false }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ToolAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    showLabel: Boolean = true,
    longPressLabel: String? = null,
    onLongPress: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    var capability by remember { mutableStateOf(false) }
    if (capability) ToolCapabilityDialog(scanToolDescription(label)) { capability = false }
    val longPressAction: () -> Unit = onLongPress ?: { capability = true }
    Column(
        modifier
            .widthIn(min = 48.dp)
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
                onLongClick = longPressAction,
            )
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (enabled) {
                    onClick(label) {
                        onClick()
                        true
                    }
                    longPressAction?.let { action ->
                        onLongClick(longPressLabel ?: "能力与格式说明") {
                            action()
                            true
                        }
                    }
                } else disabled()
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(
                icon,
                null,
                tint =
                    if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = .38f),
            )
        }
        if (showLabel) Text(label, style = MaterialTheme.typography.labelSmall)
    }
}
