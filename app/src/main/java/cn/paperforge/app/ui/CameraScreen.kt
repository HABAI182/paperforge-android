package cn.paperforge.app.ui

import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.paperforge.app.MainViewModel
import cn.paperforge.app.SettingKeys
import cn.paperforge.app.UserSettings
import cn.paperforge.app.imaging.CameraQualityAnalyzer
import cn.paperforge.app.imaging.LearnedDocumentDetector
import cn.paperforge.app.imaging.ScanConfig
import cn.paperforge.app.model.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opencv.core.*

@androidx.annotation.OptIn(androidx.camera.view.TransformExperimental::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScreen(vm: MainViewModel, onImport: () -> Unit) {
    val context = LocalContext.current
    val settingsRevision by UserSettings.revision.collectAsState()
    // 不裁切: the same setting as 设置 › 默认不裁切, switched here while scanning. No paper detection, so no auto-shutter.
    val keepFullFrame = remember(settingsRevision) { UserSettings[SettingKeys.KeepFullFrame] }
    val timerSeconds =
        remember(settingsRevision) { UserSettings[SettingKeys.CaptureTimer].roundToInt() }
    val lifecycle = LocalLifecycleOwner.current
    var permitted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val request =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            permitted = it
        }
    val pages by vm.pages.collectAsState()
    val busy by vm.busy.collectAsState()
    val localTasks by vm.localTasks.collectAsState()
    var hdPageId by remember { mutableStateOf<String?>(null) }
    pages
        .firstOrNull { it.id == hdPageId }
        ?.let { page ->
            ScanRetouchScreen(
                vm.repo,
                page,
                onBack = { hdPageId = null },
                initialMode = "SR",
                onSubmit = { request ->
                    hdPageId = null
                    vm.retouch(page, request)
                },
            )
            return
        }
    val prefs = remember { context.getSharedPreferences("camera", 0) }
    var auto by remember { mutableStateOf(UserSettings[SettingKeys.AutoShutter]) }
    var torch by remember { mutableStateOf(false) }
    var quad by remember { mutableStateOf<Quad?>(null) }
    var rawQuad by remember { mutableStateOf<Quad?>(null) }
    var rawAt by remember { mutableLongStateOf(0L) }
    var reference by remember { mutableStateOf<CaptureReference?>(null) }
    // 扫描文档 with an open book in view: the spread seen live and the user's 只要这一页 / 两页都要 (null: by aim).
    // The analyser reads the choice and the last gutter off the main thread, so they are mirrored in atomics.
    var liveSpread by remember { mutableStateOf<cn.paperforge.app.model.SpreadPick.Live?>(null) }
    var liveSpreadAt by remember { mutableLongStateOf(0L) }
    var spreadChoice by remember { mutableStateOf<String?>(null) }
    val spreadChoiceNow = remember { java.util.concurrent.atomic.AtomicReference<String?>(null) }
    val lastGutter = remember { java.util.concurrent.atomic.AtomicReference<cn.paperforge.app.model.SpreadPick.Seen?>(null) }
    var overlay by remember { mutableStateOf<List<PointN>?>(null) }
    var previewSize by remember { mutableStateOf(IntSize.Zero) }
    var stability by remember { mutableFloatStateOf(0f) }
    var edgeConfidence by remember { mutableFloatStateOf(0f) }
    // The outline turns green at 0.72 and back to white only under 0.64, so a confidence hovering at the cut
    // does not flash the colour.
    var edgeSure by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var capture by remember { mutableStateOf<ImageCapture?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var controls by remember { mutableStateOf(false) }
    var recentMenu by remember { mutableStateOf(false) }
    var previewPageId by remember { mutableStateOf<String?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var exposure by remember { mutableFloatStateOf(0f) }
    var light by remember { mutableFloatStateOf(128f) }
    val replacement by vm.replacement.collectAsState()
    val insertAfter by vm.insertAfter.collectAsState()
    // The page the last inserted shot became: the thumbnail shows it, not the document's last page.
    var insertedPageId by remember { mutableStateOf<String?>(null) }
    // The camera is bound once the screen's entrance has finished. Binding (three use cases, the photo pipeline at full
    // size) blocks the main thread for a few hundred milliseconds; started at once it fell inside the 460 ms expansion
    // from the Scan button, and the transition visibly stuttered. The dark preview for those frames reads as the camera
    // starting.
    // No outline from an old analysis. While a photo is being processed the analyser can fall behind, and a result
    // that arrives late is dropped; the last outline then stayed on screen over a book that had moved (Ace 5,
    // 2026-12-02: the same quad in two screenshots 1.9 s apart). After 900 ms without a fresh result it goes.
    LaunchedEffect(Unit) {
        while (true) {
            delay(250)
            if ((overlay != null || quad != null) && SystemClock.elapsedRealtime() - rawAt > LiveFrameGate.STALE_CLEAR_MS) {
                overlay = null
                quad = null
                reference = null
            }
        }
    }
    val expansion = LocalNavigationExpansion.current
    var entered by remember { mutableStateOf(expansion == null) }
    LaunchedEffect(expansion) {
        if (expansion != null) {
            withTimeoutOrNull(1200) { snapshotFlow { expansion.active }.first { !it } }
            withFrameNanos {}
        }
        entered = true
    }
    val preview = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    var displayRotation by remember {
        mutableIntStateOf(preview.display?.rotation ?: android.view.Surface.ROTATION_0)
    }
    DisposableEffect(preview) {
        val manager = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        val listener =
            object : android.hardware.display.DisplayManager.DisplayListener {
                override fun onDisplayAdded(id: Int) = update(id)

                override fun onDisplayChanged(id: Int) = update(id)

                override fun onDisplayRemoved(id: Int) = Unit

                private fun update(id: Int) {
                    preview.display
                        ?.takeIf { it.displayId == id }
                        ?.let { displayRotation = it.rotation }
                }
            }
        manager.registerDisplayListener(
            listener,
            android.os.Handler(android.os.Looper.getMainLooper()),
        )
        preview.post { displayRotation = preview.display?.rotation ?: displayRotation }
        onDispose { manager.unregisterDisplayListener(listener) }
    }
    val snapping = remember { AtomicBoolean(false) }
    var taking by remember { mutableStateOf(false) }
    var savedSerial by remember { mutableIntStateOf(0) }
    var savedMessage by remember { mutableStateOf("") }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val shutterScale by
        androidx.compose.animation.core.animateFloatAsState(
            if (taking) .90f else 1f,
            androidx.compose.animation.core.spring(dampingRatio = .9f, stiffness = 650f),
            label = "shutter-response",
        )
    val gate = remember {
        AutoCaptureGate(
            UserSettings[SettingKeys.StableMs].toLong(),
            UserSettings[SettingKeys.CooldownMs].toLong(),
            UserSettings[SettingKeys.CaptureArea],
        )
    }
    val outline = remember {
        OutlineTracker(
            UserSettings[SettingKeys.OutlineWeight],
            UserSettings[SettingKeys.OutlineSwitchFrames].roundToInt(),
        )
    }
    // A blurred or moving preview frame leaves the outline where it is (LiveFrameGate); the session's per-frame
    // exposure time and autofocus state feed it.
    val liveGate = remember { LiveFrameGate() }
    val frameResults = remember { LiveFrameResults() }
    val qualityTracker = remember { CaptureQualityTracker() }
    var qualityHint by remember { mutableStateOf("") }
    var focusReady by remember { mutableStateOf(false) }
    var focusGeneration by remember { mutableIntStateOf(0) }
    var lastFocusAttempt by remember { mutableLongStateOf(0) }
    var focusAnchor by remember { mutableStateOf<Quad?>(null) }
    val main = remember { ContextCompat.getMainExecutor(context) }
    val requestFocus: (Float, Float) -> Unit = { x, y ->
        camera?.let { cam ->
            val action =
                FocusMeteringAction.Builder(preview.meteringPointFactory.createPoint(x, y))
                    .setAutoCancelDuration(3, TimeUnit.SECONDS)
                    .build()
            lastFocusAttempt = SystemClock.elapsedRealtime()
            focusReady = false
            val generation = ++focusGeneration
            if (!cam.cameraInfo.isFocusMeteringSupported(action)) focusReady = true
            else {
                val future = cam.cameraControl.startFocusAndMetering(action)
                future.addListener(
                    {
                        if (generation == focusGeneration)
                            focusReady =
                                runCatching { future.get().isFocusSuccessful }.getOrDefault(false)
                    },
                    main,
                )
            }
        }
    }
    val captureScope = rememberCoroutineScope()
    val latestAuto by
        rememberUpdatedState(auto && !keepFullFrame && previewPageId == null && !recentMenu && !controls)
    val latestBusy by rememberUpdatedState(busy)
    var countdown by remember { mutableIntStateOf(0) }
    var timerJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val captureNow: () -> Unit = {
        val imageCapture = capture
        val doc = vm.selected.value
        if (imageCapture != null && doc != null && !busy && snapping.compareAndSet(false, true)) {
            taking = true
            cameraError = null
            val atShutter = reference?.copy(requestedAt = SystemClock.elapsedRealtime())
            val snapshot =
                if (SystemClock.elapsedRealtime() - rawAt < 700)
                    atShutter?.quad ?: rawQuad
                else null
            val targetAtShutter = vm.replacement.value
            val insertAtShutter = vm.insertAfter.value.takeIf { targetAtShutter == null }
            // 只要这一页 on an open book: this capture keeps that page (see CaptureTasks.prepare).
            val pagePick =
                liveSpread
                    ?.takeIf { targetAtShutter == null && SystemClock.elapsedRealtime() - liveSpreadAt < 1500 }
                    ?.let { cn.paperforge.app.model.SpreadPick.capture(it, spreadChoice) }
            gate.markCaptured(
                snapshot,
                SystemClock.elapsedRealtime(),
                atShutter?.paper,
                atShutter?.scene,
            )
            captureScope.launch {
                var prepared: cn.paperforge.app.data.LocalTaskRow? = null
                try {
                    val row =
                        vm.prepareCapture(
                            doc.id,
                            atShutter,
                            targetAtShutter,
                            pagePick = pagePick,
                            insertAfterId = insertAtShutter,
                        )
                    prepared = row
                    // The next shot of this run goes after this one.
                    if (insertAtShutter != null && vm.insertAfter.value == insertAtShutter) {
                        vm.insertAfter.value = row.pageId
                        insertedPageId = row.pageId
                    }
                    imageCapture.takePicture(
                        ImageCapture.OutputFileOptions.Builder(
                                cn.paperforge.app.imaging.CaptureTasks.raw(row)
                            )
                            .build(),
                        main,
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                snapping.set(false)
                                taking = false
                                savedMessage =
                                    if (targetAtShutter != null) "本页已重拍"
                                    else if (insertAtShutter != null) "已插入为第 ${row.position + 1} 页"
                                    else "已拍下第 ${row.position + 1} 页"
                                savedSerial++
                                if (UserSettings[SettingKeys.Haptics])
                                    haptics.performHapticFeedback(
                                        androidx.compose.ui.hapticfeedback.HapticFeedbackType
                                            .LongPress
                                    )
                                vm.captureReady(row)
                                // Advisory check on the actual saved photo (#21). The page is
                                // already queued, so nothing here can block or discard it.
                                val saved = cn.paperforge.app.imaging.CaptureTasks.raw(row)
                                captureScope.launch {
                                    val hints =
                                        withContext(Dispatchers.IO) {
                                            runCatching {
                                                    val bitmap =
                                                        cn.paperforge.app.imaging.ScanProcessor
                                                            .decode(saved, 1600)
                                                    try {
                                                        CameraQualityAnalyzer.postCapture(
                                                            bitmap,
                                                            snapshot,
                                                        )
                                                    } finally {
                                                        bitmap.recycle()
                                                    }
                                                }
                                                .getOrNull()
                                        } ?: emptyList()
                                    val text = postCaptureHintText(hints)
                                    if (text.isNotBlank())
                                        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                                }
                            }

                            override fun onError(exception: ImageCaptureException) {
                                snapping.set(false)
                                taking = false
                                vm.captureFailed(row, exception.message ?: "拍照失败，请重拍")
                                gate.reset(clearCaptured = true)
                                cameraError = exception.message
                            }
                        },
                    )
                } catch (e: Exception) {
                    prepared?.let { vm.captureFailed(it, e.message ?: "拍照未完成") }
                    snapping.set(false)
                    taking = false
                    gate.reset(clearCaptured = true)
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    cameraError = e.message
                }
            }
        }
    }
    val takePhoto: () -> Unit = {
        if (countdown > 0) {
            timerJob?.cancel()
            countdown = 0
        } else if (!busy && !snapping.get()) {
            val seconds = timerSeconds
            if (seconds == 0) captureNow()
            else
                timerJob =
                    captureScope.launch {
                        try {
                            for (remaining in seconds downTo 1) {
                                countdown = remaining
                                delay(1000)
                            }
                            countdown = 0
                            captureNow()
                        } finally {
                            countdown = 0
                        }
                    }
        }
    }
    val latestTakePhoto by rememberUpdatedState(captureNow)
    val lastPage = pages.firstOrNull { it.id == insertedPageId } ?: pages.lastOrNull()
    val editCapturedPage: (cn.paperforge.app.data.PageRow) -> Unit = { page ->
        previewPageId = null
        vm.replacement.value = null
        vm.editorPageTarget.value = page.documentId to page.id
        vm.screen.value = "editor"
    }
    val retakeCapturedPage: (cn.paperforge.app.data.PageRow) -> Unit = { page ->
        previewPageId = null
        vm.replacement.value = page.id
        gate.reset(clearCaptured = true)
    }
    val undoCapturedPage: (cn.paperforge.app.data.PageRow) -> Unit = { page ->
        previewPageId = null
        vm.replacement.value = null
        vm.discardCapturedPage(page)
    }
    LaunchedEffect(Unit) { if (!permitted) request.launch(Manifest.permission.CAMERA) }
    val landscape =
        androidx.compose.ui.platform.LocalConfiguration.current.let {
            it.screenWidthDp > it.screenHeightDp
        }
    val leftAction: @Composable () -> Unit = {
        Box {
            TextButton(
                onClick = { if (lastPage == null) onImport() else recentMenu = true },
                enabled = !busy && !taking,
            ) {
                if (lastPage == null) Text("相册", color = Color.White)
                else
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "撤回或重拍", tint = Color.White)
                        Text(
                            "撤回/重拍",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
            }
            DropdownMenu(expanded = recentMenu, onDismissRequest = { recentMenu = false }) {
                lastPage?.let { page ->
                    DropdownMenuItem(
                        text = { Text("撤回此页") },
                        onClick = {
                            recentMenu = false
                            undoCapturedPage(page)
                        },
                        leadingIcon = { Icon(Icons.Default.Undo, null) },
                    )
                    DropdownMenuItem(
                        text = { Text("重拍此页") },
                        onClick = {
                            recentMenu = false
                            retakeCapturedPage(page)
                        },
                        leadingIcon = { Icon(Icons.Default.CameraAlt, null) },
                    )
                }
                DropdownMenuItem(
                    text = { Text("相册导入") },
                    onClick = {
                        recentMenu = false
                        onImport()
                    },
                    leadingIcon = { Icon(Icons.Default.PhotoLibrary, null) },
                )
            }
        }
    }
    val shutterAction: @Composable () -> Unit = {
        FilledIconButton(
            onClick = takePhoto,
            enabled = capture != null && !busy && !taking,
            modifier =
                Modifier.size(if (landscape) 56.dp else 76.dp)
                    .semantics {
                        contentDescription = if (countdown > 0) "取消倒计时" else "拍照"
                        stateDescription = if (taking) "正在拍照" else "本次已拍下 $savedSerial 张"
                    }
                    .graphicsLayer {
                        scaleX = shutterScale
                        scaleY = shutterScale
                    },
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White),
        ) {
            if (taking)
                CircularProgressIndicator(
                    Modifier.size(30.dp),
                    color = Color(0xFF176B54),
                    strokeWidth = 3.dp,
                )
            else
                Icon(
                    Icons.Default.CameraAlt,
                    if (countdown > 0) "取消倒计时" else "拍照",
                    tint = Color(0xFF176B54),
                    modifier = Modifier.size(32.dp),
                )
        }
    }
    val rightAction: @Composable () -> Unit = {
        TextButton(
            onClick = {
                vm.replacement.value = null
                vm.insertAfter.value = null
                vm.screen.value = "editor"
            },
            enabled = pages.isNotEmpty() && !busy,
            modifier = Modifier.width(88.dp),
        ) {
            Text("完成 ${pages.size}", color = Color.White)
        }
    }

    CameraLayout(
        landscape = landscape,
        review = {
            lastPage?.let { page ->
                Box(Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 58.dp)) {
                    CaptureRecentPage(
                        page,
                        pages.size,
                        !busy && !taking,
                        { previewPageId = page.id },
                        { editCapturedPage(page) },
                        finishing =
                            localTasks.any {
                                (it.pageId == page.id || it.targetPageId == page.id) &&
                                    (it.state == cn.paperforge.app.data.LocalTaskState.QUEUED ||
                                        it.state == cn.paperforge.app.data.LocalTaskState.RUNNING)
                            },
                    )
                }
            }
        },
        header = {
            Row(
                Modifier.fillMaxWidth()
                    .background(Color.Black.copy(alpha = .55f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick =
                        returnAction {
                            vm.replacement.value = null
                            vm.insertAfter.value = null
                            vm.screen.value = if (pages.isEmpty()) "home" else "editor"
                        }
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White)
                }
                Text(
                    when {
                        replacement != null -> "重拍本页"
                        insertAfter != null -> "插入新页"
                        else -> "扫描"
                    },
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                CameraChip(
                    selected = auto,
                    onClick = {
                        auto = !auto
                        prefs.edit().putBoolean("auto", auto).apply()
                        UserSettings.set(SettingKeys.AutoShutter, auto)
                        gate.reset(clearCaptured = true)
                    },
                    label = if (auto && !keepFullFrame) "自动" else if (auto) "自动·暂停" else "手动",
                )
                CameraChip(
                    selected = keepFullFrame,
                    modifier =
                        Modifier.padding(start = 4.dp).testTag("camera-full-frame").semantics {
                            stateDescription = if (keepFullFrame) "不裁切，保留整张照片" else "自动裁切纸边"
                        },
                    onClick = {
                        val next = !keepFullFrame
                        UserSettings.set(SettingKeys.KeepFullFrame.name, next)
                        gate.reset(clearCaptured = true)
                        android.widget.Toast.makeText(
                                context,
                                if (next) "不裁切：保留整张照片，自动拍摄暂停" else "自动裁切：按纸边裁剪",
                                android.widget.Toast.LENGTH_SHORT,
                            )
                            .show()
                    },
                    label = if (keepFullFrame) "不裁切" else "自动裁切",
                )
                IconButton(onClick = { controls = !controls }) {
                    Icon(Icons.Default.Tune, "扫描设置", tint = Color.White)
                }
                IconButton(
                    enabled = camera?.cameraInfo?.hasFlashUnit() == true,
                    onClick = {
                        torch = !torch
                        camera?.cameraControl?.enableTorch(torch)
                    },
                ) {
                    Icon(
                        if (torch) Icons.Default.FlashOn else Icons.Default.FlashOff,
                        "闪光灯",
                        tint = Color.White,
                    )
                }
            }
        },
        viewfinder = { viewportModifier ->
            Box(
                viewportModifier
                    .onSizeChanged { previewSize = it }
                    .pointerInput(camera) { detectTapGestures { p -> requestFocus(p.x, p.y) } },
                contentAlignment = Alignment.Center,
            ) {
                if (permitted) {
                    AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
                    if (previewSize.width > 0 && previewSize.height > 0 && entered)
                        DisposableEffect(preview, lifecycle, previewSize, displayRotation) {
                            var disposed = false
                            var provider: ProcessCameraProvider? = null
                            val executor = Executors.newSingleThreadExecutor()
                            val future = ProcessCameraProvider.getInstance(context)
                            val mappingFactory =
                                ImageProxyTransformFactory().apply {
                                    isUsingCropRect = true
                                    isUsingRotationDegrees = true
                                }
                            future.addListener(
                                {
                                    if (!disposed)
                                        try {
                                            provider = future.get()
                                            val p =
                                                Preview.Builder()
                                                    .setTargetRotation(displayRotation)
                                                    .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                                                    .build()
                                                    .also {
                                                        it.surfaceProvider = preview.surfaceProvider
                                                    }
                                            val c =
                                                ImageCapture.Builder()
                                                    .setTargetRotation(displayRotation)
                                                    .setJpegQuality(
                                                        UserSettings[SettingKeys.CameraJpeg].toInt()
                                                    )
                                                    // The largest 4:3 photo the camera offers, said outright rather
                                                    // than left to the aspect-ratio default.
                                                    .setResolutionSelector(
                                                        ResolutionSelector.Builder()
                                                            .setAspectRatioStrategy(
                                                                AspectRatioStrategy
                                                                    .RATIO_4_3_FALLBACK_AUTO_STRATEGY
                                                            )
                                                            .setResolutionStrategy(
                                                                ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY
                                                            )
                                                            .build()
                                                    )
                                                    .setCaptureMode(
                                                        ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
                                                    )
                                                    .build()
                                            val selector =
                                                ResolutionSelector.Builder()
                                                    .setAspectRatioStrategy(
                                                        AspectRatioStrategy
                                                            .RATIO_4_3_FALLBACK_AUTO_STRATEGY
                                                    )
                                                    .setResolutionStrategy(
                                                        ResolutionStrategy(
                                                            android.util.Size(1280, 960),
                                                            ResolutionStrategy
                                                                .FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                                                        )
                                                    )
                                                    .build()
                                            val a =
                                                frameResults.attach(ImageAnalysis.Builder())
                                                    .setTargetRotation(displayRotation)
                                                    .setResolutionSelector(selector)
                                                    .setOutputImageFormat(
                                                        ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888
                                                    )
                                                    .setBackpressureStrategy(
                                                        ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
                                                    )
                                                    .build()
                                            var last = 0L
                                            a.setAnalyzer(executor) { image ->
                                                try {
                                                    val now = SystemClock.elapsedRealtime()
                                                    if (
                                                        now - last >
                                                            UserSettings[SettingKeys.AnalysisMs]
                                                                .toLong()
                                                    ) {
                                                        last = now
                                                        val plane = image.planes[0]
                                                        val buffer = plane.buffer.duplicate()
                                                        val base = buffer.position()
                                                        val crop = image.cropRect
                                                        val transform =
                                                            mappingFactory.getOutputTransform(image)
                                                        val bytes =
                                                            ByteArray(
                                                                crop.width() * crop.height() * 4
                                                            )
                                                        require(plane.pixelStride == 4) {
                                                            "Unexpected RGBA stride"
                                                        }
                                                        for (y in 0 until crop.height()) {
                                                            buffer.position(
                                                                base +
                                                                    (crop.top + y) *
                                                                        plane.rowStride +
                                                                    crop.left * 4
                                                            )
                                                            buffer.get(
                                                                bytes,
                                                                y * crop.width() * 4,
                                                                crop.width() * 4,
                                                            )
                                                        }
                                                        // A frame blurred by the camera's motion or focus
                                                        // doesn't move the outline: it stays where the last
                                                        // sharp frame put it, and goes after
                                                        // STALE_CLEAR_MS if the camera keeps moving. Nothing
                                                        // else about the frame is used (LiveFrameGate).
                                                        if (!UserSettings[SettingKeys.KeepFullFrame]) {
                                                            val sensor = image.imageInfo.timestamp
                                                            val reported = frameResults.at(sensor)
                                                            val verdict =
                                                                liveGate.check(
                                                                    bytes,
                                                                    crop.width(),
                                                                    crop.height(),
                                                                    sensor / 1_000_000,
                                                                    reported?.exposureMs,
                                                                    reported?.focusing == true,
                                                                    image.width.toLong() * 10000 +
                                                                        image.height * 10 +
                                                                        image.imageInfo.rotationDegrees,
                                                                )
                                                            if (!verdict.update) return@setAnalyzer
                                                        }
                                                        val mat =
                                                            Mat(
                                                                crop.height(),
                                                                crop.width(),
                                                                CvType.CV_8UC4,
                                                            )
                                                        val upright = Mat()
                                                        try {
                                                            mat.put(0, 0, bytes)
                                                            when (image.imageInfo.rotationDegrees) {
                                                                90 ->
                                                                    Core.rotate(
                                                                        mat,
                                                                        upright,
                                                                        Core.ROTATE_90_CLOCKWISE,
                                                                    )
                                                                180 ->
                                                                    Core.rotate(
                                                                        mat,
                                                                        upright,
                                                                        Core.ROTATE_180,
                                                                    )
                                                                270 ->
                                                                    Core.rotate(
                                                                        mat,
                                                                        upright,
                                                                        Core
                                                                            .ROTATE_90_COUNTERCLOCKWISE,
                                                                    )
                                                                else -> mat.copyTo(upright)
                                                            }
                                                            // The same check of the outline against
                                                            // the photo's own edges as the captured
                                                            // photo gets, so the outline shown is the
                                                            // page that will be cut out.
                                                            // 默认不裁切: no outline to find, so the
                                                            // preview spends nothing on detection.
                                                            val detection =
                                                                if (UserSettings[SettingKeys.KeepFullFrame])
                                                                    cn.paperforge.app.imaging.DetectionResult(null, 0f, "full-frame-setting")
                                                                else cn.paperforge.app.imaging.EdgeQuad
                                                                    .liveSteady(upright)
                                                            // An open book in 扫描文档 mode: the page chosen with 只要这一页 (or aimed at) is the outline. The strict
                                                            // gutter mark can miss a frame; for 0.8 s the last gutter stands in while the outline has not moved, so
                                                            // the outline does not flicker between one page and two.
                                                            val spreadSeen =
                                                                detection.quad
                                                                    ?.takeIf { UserSettings.string("captureMode", "document") == "document" }
                                                                    ?.let { q ->
                                                                        val noted = detection.notes[cn.paperforge.app.imaging.SpreadGutter.NOTE]
                                                                        val recent = lastGutter.get()?.takeIf { seen -> now - seen.at < 800 && q.points.zip(seen.quad.points).all { (a, b) -> hypot(a.x - b.x, a.y - b.y) <= .05f } }
                                                                        // No strict mark: a page with part of its neighbour may still be offered the chip (两页都要 preselected).
                                                                        val offered = if (noted == null && recent == null) cn.paperforge.app.imaging.SpreadGutter.offer(upright, q) else null
                                                                        when {
                                                                            noted != null -> cn.paperforge.app.model.SpreadPick.of(q, noted)?.also { lastGutter.set(cn.paperforge.app.model.SpreadPick.Seen(noted, true, q, now)) }
                                                                            recent != null -> cn.paperforge.app.model.SpreadPick.of(q, recent.gutter, sure = recent.sure)
                                                                            offered != null -> cn.paperforge.app.model.SpreadPick.of(q, offered, sure = false)?.also { lastGutter.set(cn.paperforge.app.model.SpreadPick.Seen(offered, false, q, now)) }
                                                                            else -> null
                                                                        }
                                                                    }
                                                            val detected = spreadSeen?.let { cn.paperforge.app.model.SpreadPick.shown(it, spreadChoiceNow.get()) } ?: detection.quad
                                                            val frameWidth = upright.cols()
                                                            val frameHeight = upright.rows()
                                                            val sensorNs = image.imageInfo.timestamp
                                                            val viewportKey =
                                                                "${image.width}x${image.height}:${crop.left},${crop.top},${crop.right},${crop.bottom}:${image.imageInfo.rotationDegrees}"
                                                            val viewportEpoch =
                                                                image.width.toLong() * 10000 +
                                                                    image.height * 10 +
                                                                    image.imageInfo.rotationDegrees
                                                            val tracked =
                                                                outline.track(
                                                                    detected,
                                                                    detection.confidence,
                                                                    now,
                                                                    viewportEpoch,
                                                                )
                                                            val acceptedFrame = tracked.accepted
                                                            // Match signatures from the SAME accepted frame,
                                                            // not the detector quad before display smoothing.
                                                            val quality =
                                                                CameraQualityAnalyzer.analyze(
                                                                    upright,
                                                                    acceptedFrame ?: detected,
                                                                )
                                                            val luminance =
                                                                (quality.sample
                                                                        ?.brightness
                                                                        ?.times(255)
                                                                        ?: (quality.signature
                                                                            .average() * 255))
                                                                    .toFloat()
                                                            main.execute {
                                                                if (
                                                                    !disposed &&
                                                                        SystemClock
                                                                            .elapsedRealtime() -
                                                                            now < 500
                                                                ) {
                                                                    val previous =
                                                                        reference?.takeIf {
                                                                            it.viewport ==
                                                                                viewportKey &&
                                                                                now -
                                                                                    it.analyzedAt <
                                                                                    800
                                                                        }
                                                                    val motion =
                                                                        if (
                                                                            previous != null &&
                                                                                detected != null
                                                                        )
                                                                            maxOf(
                                                                                CaptureReference
                                                                                    .signatureDistance(
                                                                                        previous
                                                                                            .scene,
                                                                                        quality
                                                                                            .sceneSignature,
                                                                                    ),
                                                                                (rawQuad ?: previous.quad).points
                                                                                    .zip(
                                                                                        detected
                                                                                            .points
                                                                                    )
                                                                                    .maxOf { (a, b)
                                                                                        ->
                                                                                        hypot(
                                                                                            a.x -
                                                                                                b.x,
                                                                                            a.y -
                                                                                                b.y,
                                                                                        )
                                                                                    },
                                                                            )
                                                                        else 0f
                                                                    quad = acceptedFrame
                                                                    reference =
                                                                        acceptedFrame?.let {
                                                                            CaptureReference(
                                                                                it,
                                                                                now,
                                                                                now,
                                                                                frameWidth,
                                                                                frameHeight,
                                                                                viewportKey,
                                                                                sensorNs,
                                                                                detection
                                                                                    .confidence,
                                                                                quality
                                                                                    .sceneSignature,
                                                                                quality.signature,
                                                                                motion,
                                                                                canonicalFrame = true,
                                                                            )
                                                                        }
                                                                    rawQuad = detected
                                                                    if (spreadSeen != null) {
                                                                        liveSpread = spreadSeen
                                                                        liveSpreadAt = now
                                                                    } else if (liveSpread != null && now - liveSpreadAt > 1500) {
                                                                        // The book has left the view: the next one is preselected by aim again.
                                                                        liveSpread = null
                                                                        spreadChoice = null
                                                                        spreadChoiceNow.set(null)
                                                                    }
                                                                    edgeConfidence =
                                                                        detection.confidence
                                                                    edgeSure =
                                                                        tracked.shown != null &&
                                                                            (if (edgeSure) edgeConfidence >= .64f
                                                                            else edgeConfidence >= .72f)
                                                                    rawAt = now
                                                                    overlay =
                                                                        preview.outputTransform
                                                                            ?.let { target ->
                                                                                // The held outline: it stays through a
                                                                                // missed frame instead of blinking.
                                                                                tracked.shown?.let { q ->
                                                                                    val points =
                                                                                        q.points
                                                                                            .flatMap {
                                                                                                listOf(
                                                                                                    it
                                                                                                        .x *
                                                                                                        (frameWidth -
                                                                                                            1),
                                                                                                    it
                                                                                                        .y *
                                                                                                        (frameHeight -
                                                                                                            1),
                                                                                                )
                                                                                            }
                                                                                            .toFloatArray()
                                                                                    CoordinateTransform(
                                                                                            transform,
                                                                                            target,
                                                                                        )
                                                                                        .mapPoints(
                                                                                            points
                                                                                        )
                                                                                    points
                                                                                        .toList()
                                                                                        .chunked(2)
                                                                                        .map {
                                                                                            PointN(
                                                                                                it[
                                                                                                    0],
                                                                                                it[
                                                                                                    1],
                                                                                            )
                                                                                        }
                                                                                }
                                                                            }
                                                                    // No canonical promise before CameraX can
                                                                    // map and actually display this outline.
                                                                    if (overlay == null) reference = null
                                                                    light = luminance
                                                                    if (detected != null) {
                                                                        val anchor = focusAnchor
                                                                        if (
                                                                            anchor == null ||
                                                                                anchor.points
                                                                                    .zip(
                                                                                        detected
                                                                                            .points
                                                                                    )
                                                                                    .any { (a, b) ->
                                                                                        kotlin.math
                                                                                            .hypot(
                                                                                                a
                                                                                                    .x -
                                                                                                    b
                                                                                                        .x,
                                                                                                a
                                                                                                    .y -
                                                                                                    b
                                                                                                        .y,
                                                                                            ) > .1f
                                                                                    }
                                                                        ) {
                                                                            focusAnchor = detected
                                                                            val center =
                                                                                previewCenter(
                                                                                    detected,
                                                                                    frameWidth,
                                                                                    frameHeight,
                                                                                    transform,
                                                                                    preview,
                                                                                )
                                                                            requestFocus(
                                                                                center?.first
                                                                                    ?: preview
                                                                                        .width / 2f,
                                                                                center?.second
                                                                                    ?: preview
                                                                                        .height / 2f,
                                                                            )
                                                                        }
                                                                    }
                                                                    val acceptable =
                                                                        (!UserSettings[
                                                                            SettingKeys
                                                                                .StrictQuality] ||
                                                                            qualityTracker.update(
                                                                                detected,
                                                                                quality.sample,
                                                                                quality.signature,
                                                                                now,
                                                                                focusReady ||
                                                                                    (lastFocusAttempt >
                                                                                        0 &&
                                                                                        now -
                                                                                            lastFocusAttempt >=
                                                                                            1200),
                                                                                ScanConfig.float(
                                                                                        "captureSharpnessFloor",
                                                                                        60f,
                                                                                    )
                                                                                    .toDouble(),
                                                                            )) &&
                                                                            detection.confidence >=
                                                                                UserSettings[
                                                                                    SettingKeys
                                                                                        .CaptureConfidence]
                                                                    qualityHint =
                                                                        if (detected == null) ""
                                                                        else
                                                                            frameHintText(
                                                                                CaptureHints.of(
                                                                                    quality.sample,
                                                                                    detected
                                                                                        .cutOffEdges(),
                                                                                    ScanConfig
                                                                                        .float(
                                                                                            "captureSharpnessFloor",
                                                                                            60f,
                                                                                        )
                                                                                        .toDouble(),
                                                                                )
                                                                            )
                                                                    val fire =
                                                                        if (
                                                                            latestAuto &&
                                                                                !latestBusy &&
                                                                                countdown == 0 &&
                                                                                !snapping.get()
                                                                        )
                                                                            gate.update(
                                                                                detected,
                                                                                now,
                                                                                acceptable,
                                                                                quality.signature,
                                                                                quality
                                                                                    .sceneSignature,
                                                                                UserSettings[
                                                                                    SettingKeys
                                                                                        .TurnRearm],
                                                                                UserSettings[
                                                                                    SettingKeys
                                                                                        .TurnThreshold],
                                                                                frameWidth,
                                                                                frameHeight,
                                                                            )
                                                                        else false
                                                                    stability = gate.progress
                                                                    if (fire) latestTakePhoto()
                                                                }
                                                            }
                                                        } finally {
                                                            mat.release()
                                                            upright.release()
                                                        }
                                                    }
                                                } catch (_: Exception) {
                                                    main.execute {
                                                        quad = null
                                                        overlay = null
                                                        rawQuad = null
                                                        reference = null
                                                    }
                                                } finally {
                                                    image.close()
                                                }
                                            }
                                            provider?.unbindAll()
                                            val group =
                                                UseCaseGroup.Builder()
                                                    .addUseCase(p)
                                                    .addUseCase(c)
                                                    .addUseCase(a)
                                                    .setViewPort(requireNotNull(preview.viewPort))
                                                    .build()
                                            camera =
                                                provider?.bindToLifecycle(
                                                    lifecycle,
                                                    captureSelector(context, provider),
                                                    group,
                                                )
                                            capture = c
                                            cameraError = null
                                        } catch (e: Exception) {
                                            cameraError = "相机不可用：${e.message}，可使用相册导入"
                                        }
                                },
                                main,
                            )
                            onDispose {
                                disposed = true
                                focusGeneration++
                                focusReady = false
                                focusAnchor = null
                                capture = null
                                gate.reset()
                                outline.reset()
                                liveGate.reset()
                                overlay = null
                                rawQuad = null
                                reference = null
                                qualityTracker.reset()
                                provider?.unbindAll()
                                executor.shutdown()
                                camera?.cameraControl?.enableTorch(false)
                            }
                        }
                    // The outline on screen glides to each new detection instead of stepping at the analysis rate
                    // (about six a second). Display only: a capture still takes the tracker's accepted outline of
                    // the current frame, never these in-between corners. Each corner closes the gap with a time
                    // constant of 90 ms, 45 ms when the target is more than 5 % of the screen away, so a held page
                    // stays still, a slow move is fluid and a fast one is not left behind. A new outline appears
                    // where it is, and a lost one goes at once.
                    var drawn by remember { mutableStateOf<List<PointN>?>(null) }
                    LaunchedEffect(Unit) {
                        var last = 0L
                        while (true) {
                            // At rest (the outline where the camera last saw the page, or none) wait for the next
                            // detection instead of asking for a frame every vsync: the endless frame loop kept the
                            // whole window redrawing beside the camera preview, which showed as steady jank.
                            if (drawn == overlay?.takeIf { it.size == 4 }) {
                                snapshotFlow { overlay?.takeIf { it.size == 4 } }.first { it != drawn }
                                last = 0L
                            }
                            androidx.compose.runtime.withFrameNanos { now ->
                                val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, .1f)
                                last = now
                                val target = overlay?.takeIf { it.size == 4 }
                                val current = drawn
                                if (target == null || current == null) {
                                    if (drawn != target) drawn = target
                                    return@withFrameNanos
                                }
                                val diagonal = maxOf(1f, hypot(previewSize.width.toFloat(), previewSize.height.toFloat()))
                                val far = current.zip(target).maxOf { (c, t) -> hypot(t.x - c.x, t.y - c.y) }
                                if (far < .25f) {
                                    if (far > 0f) drawn = target
                                    return@withFrameNanos
                                }
                                val tau = if (far / diagonal > .05f) .045f else .09f
                                val k = 1f - kotlin.math.exp(-dt / tau)
                                drawn = current.zip(target).map { (c, t) -> PointN(c.x + (t.x - c.x) * k, c.y + (t.y - c.y) * k) }
                            }
                        }
                    }
                    val outlineMotion = LocalPaperMotion.current
                    val sureMix =
                        androidx.compose.animation.core.animateFloatAsState(
                            if (edgeSure) 1f else 0f,
                            if (outlineMotion.reduced) androidx.compose.animation.core.snap()
                            else androidx.compose.animation.core.tween(150),
                            label = "outline-colour",
                        )
                    if (UserSettings[SettingKeys.ShowOutline])
                        Canvas(Modifier.fillMaxSize()) {
                            drawn?.takeIf { it.size == 4 }?.let { points ->
                                val path =
                                    Path().apply {
                                        points.forEachIndexed { i, p ->
                                            if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
                                        }
                                        close()
                                    }
                                drawPath(
                                    path,
                                    androidx.compose.ui.graphics.lerp(
                                        Color.White.copy(alpha = .65f),
                                        Color(0xFF86E5B8),
                                        sureMix.value,
                                    ),
                                    style = Stroke(3.dp.toPx()),
                                )
                                points.forEach {
                                    drawCircle(Color.White, 4.dp.toPx(), Offset(it.x, it.y))
                                }
                            }
                        }
                } else
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp),
                    ) {
                        Text("需要相机权限才能拍照。你也可以从相册导入。", color = Color.White)
                        Button(onClick = { request.launch(Manifest.permission.CAMERA) }) {
                            Text("允许使用相机")
                        }
                        TextButton(onClick = onImport) { Text("导入图片") }
                    }
                if (countdown > 0)
                    Text(
                        "$countdown",
                        color = Color.White,
                        style = MaterialTheme.typography.displayLarge,
                        modifier = Modifier.align(Alignment.Center),
                    )
            }
        },
        feedback = {
            val spreadShown = liveSpread?.takeIf { replacement == null && !keepFullFrame }
            val spreadLast = remember { arrayOfNulls<cn.paperforge.app.model.SpreadPick.Live>(1) }
            if (spreadShown != null) spreadLast[0] = spreadShown
            val chipFade = if (LocalPaperMotion.current.reduced) 0 else 150
            androidx.compose.animation.AnimatedVisibility(
                visible = spreadShown != null,
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(chipFade)),
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(chipFade)),
                label = "spread-chips",
            ) {
                (spreadShown ?: spreadLast[0])?.let { live ->
                    SpreadPickChips(live, spreadChoice) { choice ->
                        spreadChoice = choice
                        spreadChoiceNow.set(choice)
                    }
                }
            }
            CaptureSavedFeedback(savedSerial, savedMessage)
            val hint = cameraError ?: qualityHint.takeIf { it.isNotBlank() }
            if (hint != null)
                Text(
                    hint,
                    color = Color.White,
                    maxLines = 1,
                    style = MaterialTheme.typography.labelSmall,
                    modifier =
                        Modifier.background(Color.Black.copy(alpha = .5f))
                            .padding(horizontal = 12.dp, vertical = 3.dp),
                )
            if (auto && stability > 0f && quad != null)
                LinearProgressIndicator(
                    progress = { stability },
                    modifier = Modifier.fillMaxWidth(.35f).height(2.dp),
                )
            CaptureBatchToggle(enabled = !busy && !snapping.get())
        },
        actions = {
            if (landscape) CaptureActionBar(true, leftAction, shutterAction, rightAction)
            else
                Column(Modifier.fillMaxWidth()) {
                    ScanCaptureModes(enabled = !busy && !snapping.get())
                    CaptureActionBar(false, leftAction, shutterAction, rightAction)
                }
        },
    )
    val previewIndex = pages.indexOfFirst { it.id == previewPageId }
    if (previewIndex >= 0)
        CapturePagePreview(
            pages = pages,
            startNumber = 1,
            initialPage = previewIndex,
            onDismiss = { previewPageId = null },
            onModify = { editCapturedPage(it) },
            onRetake = { retakeCapturedPage(it) },
            onUndo = { undoCapturedPage(it) },
            onHd = { page ->
                previewPageId = null
                hdPageId = page.id
            },
        )
    if (controls)
        camera?.let { cam ->
            ModalBottomSheet(
                onDismissRequest = { controls = false },
                containerColor = Color(0xFF1C2924),
                contentColor = Color.White,
            ) {
                Column(Modifier.padding(horizontal = 24.dp)) {
                    Text(
                        "相机调节",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(bottom = 16.dp),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = {
                                controls = false
                                vm.openProfiles("capture")
                            }
                        ) {
                            Text("扫描档案")
                        }
                        TextButton(
                            onClick = {
                                val choices = listOf(0f, 3f, 5f, 10f)
                                val value = UserSettings[SettingKeys.CaptureTimer]
                                UserSettings.set(
                                    SettingKeys.CaptureTimer,
                                    choices[(choices.indexOf(value) + 1).mod(choices.size)],
                                )
                            }
                        ) {
                            Text(if (timerSeconds == 0) "立即拍摄" else "倒计时 $timerSeconds 秒")
                        }
                    }
                    val settingRevision by UserSettings.revision.collectAsState()
                    val aiFinish =
                        remember(settingRevision) { UserSettings[SettingKeys.ScanAiFinish] }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("练习册 AI 精修")
                            Text(
                                "轻量模型清理纸面，深度修复可在编辑后运行",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        Switch(aiFinish, { UserSettings.set(SettingKeys.ScanAiFinish, it) })
                    }
                    val zoomState = cam.cameraInfo.zoomState.value
                    if (zoomState != null && zoomState.maxZoomRatio > zoomState.minZoomRatio) {
                        Text("变焦 %.1f×".format(zoom), color = Color.White)
                        Slider(
                            zoom,
                            {
                                zoom = it
                                cam.cameraControl.setZoomRatio(it)
                            },
                            valueRange = zoomState.minZoomRatio..minOf(zoomState.maxZoomRatio, 4f),
                        )
                    }
                    val e = cam.cameraInfo.exposureState
                    if (e.isExposureCompensationSupported) {
                        Text("曝光 ${exposure.roundToInt()}", color = Color.White)
                        Slider(
                            exposure,
                            {
                                exposure = it
                                cam.cameraControl.setExposureCompensationIndex(it.roundToInt())
                            },
                            valueRange =
                                e.exposureCompensationRange.lower.toFloat()..e
                                        .exposureCompensationRange
                                        .upper
                                        .toFloat(),
                        )
                    }
                    TextButton(onClick = { controls = false }, modifier = Modifier.fillMaxWidth()) {
                        Text("完成调节", color = Color.White)
                    }
                }
            }
        }
}

@androidx.annotation.OptIn(androidx.camera.view.TransformExperimental::class)
private fun previewCenter(
    quad: Quad,
    width: Int,
    height: Int,
    source: androidx.camera.view.transform.OutputTransform,
    preview: PreviewView,
): Pair<Float, Float>? {
    val target = preview.outputTransform ?: return null
    val point =
        floatArrayOf(
            quad.points.map { it.x }.average().toFloat() * (width - 1),
            quad.points.map { it.y }.average().toFloat() * (height - 1),
        )
    CoordinateTransform(source, target).mapPoints(point)
    return point[0] to point[1]
}

@Composable
private fun CameraLayout(
    landscape: Boolean,
    header: @Composable () -> Unit,
    viewfinder: @Composable (Modifier) -> Unit,
    review: @Composable BoxScope.() -> Unit,
    feedback: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
        Row(Modifier.weight(1f).fillMaxWidth()) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                viewfinder(Modifier.fillMaxSize())
                Box(Modifier.align(Alignment.TopCenter)) { header() }
                review()
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    feedback()
                }
            }
            if (landscape) actions()
        }
        if (!landscape) actions()
    }
}

/** Viewfinder phrasing: actionable before the shutter. */
private fun frameHintText(hints: List<CaptureHint>): String =
    when {
        CaptureHint.BLUR in hints -> "点击文字对焦"
        CaptureHint.MOTION in hints -> "局部模糊，保持稳定"
        CaptureHint.GLARE in hints -> "调整角度可减少反光"
        CaptureHint.MISSING_EDGE in hints -> "纸张边缘未入镜，请退后一点"
        CaptureHint.DARK in hints -> "光线偏暗，建议补光"
        CaptureHint.BRIGHT in hints -> "页面过亮，避开强光"
        else -> ""
    }

/** Post-capture phrasing: the photo is already saved, so only a retake suggestion remains. */
private fun postCaptureHintText(hints: List<CaptureHint>): String =
    when {
        CaptureHint.BLUR in hints -> "照片模糊，建议重拍"
        CaptureHint.MOTION in hints -> "照片局部模糊，建议重拍"
        CaptureHint.GLARE in hints -> "照片有反光，建议调整角度重拍"
        CaptureHint.MISSING_EDGE in hints -> "纸张可能有缺边，建议退后重拍"
        CaptureHint.DARK in hints -> "照片偏暗，建议补光重拍"
        CaptureHint.BRIGHT in hints -> "照片过亮，建议避开强光重拍"
        else -> ""
    }

/**
 * The back camera, with the phone maker's own capture processing (CameraX Extensions, AUTO: HDR or night as the scene
 * needs) when the phone offers it together with live image analysis, which the outline needs. Phones without it, or
 * with the setting off, get the plain camera as before.
 */
internal fun captureSelector(context: android.content.Context, provider: ProcessCameraProvider?): CameraSelector {
    val base = CameraSelector.DEFAULT_BACK_CAMERA
    if (provider == null || !cn.paperforge.app.UserSettings[cn.paperforge.app.SettingKeys.CameraExtension]) return base
    return runCatching {
            val extensions =
                androidx.camera.extensions.ExtensionsManager.getInstanceAsync(context, provider)
                    .get(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
            val mode = androidx.camera.extensions.ExtensionMode.AUTO
            if (extensions.isExtensionAvailable(base, mode) && extensions.isImageAnalysisSupported(base, mode))
                extensions.getExtensionEnabledCameraSelector(base, mode)
            else base
        }
        .getOrDefault(base)
}

