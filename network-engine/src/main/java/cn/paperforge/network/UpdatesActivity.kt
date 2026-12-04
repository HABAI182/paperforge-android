package cn.paperforge.network

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.work.*
import kotlinx.coroutines.*

class UpdatesActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AutomaticUpdates.sync(this)
        networkContent {
            UpdatesScreen(
                intent.getBooleanExtra(
                    "paperforgeCheckOnOpen",
                    intent.getBooleanExtra("paperforgeOneClickUpdate", false),
                )
            ) {
                finish()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun UpdatesScreen(checkOnOpen: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val integrated = remember(context) { NetworkFiles.integrated(context) }
    val prefs = remember { NetworkPreferences(context) }
    val scope = rememberCoroutineScope()
    val manager = remember { WorkManager.getInstance(context) }
    val work by
        remember { manager.getWorkInfosByTagFlow("paperforge-update") }
            .collectAsState(initial = emptyList())
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs.store) {
        val listener =
            android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == "automaticUpdateAt") revision++
            }
        prefs.store.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.store.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val records = remember(work, revision) { UpdateFiles.records(context) }
    // Old update APKs (about 190 MB each) are listed with a one-tap cleanup. Versions already installed or older
    // can never be installed again, so they go on their own each time this screen opens.
    var cleanupPlan by remember { mutableStateOf<CleanupPlan?>(null) }
    var autoCleaned by remember { mutableStateOf<CleanupPlan?>(null) }
    var confirmCleanup by remember { mutableStateOf(false) }
    var cleaning by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val pruned =
            withContext(Dispatchers.IO) {
                runCatching { UpdateFiles.cleanup(context, supersededOnly = true) }.getOrNull()
            }
        if (pruned != null && !pruned.empty) {
            autoCleaned = pruned
            revision++
        }
    }
    LaunchedEffect(records) {
        cleanupPlan =
            withContext(Dispatchers.IO) { runCatching { UpdateFiles.cleanupPlan(context) }.getOrNull() }
    }
    var enabled by remember { mutableStateOf(prefs.enabled) }
    var automatic by remember { mutableStateOf(prefs.automaticUpdates) }
    var autoDownload by remember { mutableStateOf(prefs.automaticDownload) }
    val notificationPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    var repository by remember { mutableStateOf(prefs.repository) }
    var channel by remember { mutableStateOf(prefs.channel) }
    var credentialError by remember { mutableStateOf<String?>(null) }
    var token by remember {
        mutableStateOf(
            runCatching { prefs.token() }
                .getOrElse {
                    credentialError = "访问凭据无法解密，请重新填写"
                    ""
                }
        )
    }
    var message by remember { mutableStateOf<String?>(null) }
    var configuration by remember { mutableStateOf(credentialError != null) }
    var checking by remember { mutableStateOf(false) }
    var checkSerial by remember { mutableIntStateOf(0) }
    var checkJob by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<UpdateCheck?>(null) }
    var startedOnOpen by rememberSaveable { mutableStateOf(false) }
    var pendingPermission by rememberSaveable { mutableStateOf("") }
    var installing by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val lifecycle = (context as ComponentActivity).lifecycle
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val installed = remember(revision) { GitHubUpdates.installed(context) }
    val labels = mapOf("stable" to "正式版", "prerelease" to "含预发布", "development" to "含开发版")

    fun startDownload(candidate: UpdateCandidate, restart: Boolean = false) {
        try {
            UpdateFiles.enqueue(context, candidate, restart)
            revision++
            message = "已加入下载队列，可暂停后继续"
        } catch (e: Exception) {
            message = e.message ?: "无法开始下载"
        }
    }

    fun install(candidate: UpdateCandidate) {
        if (installing) return
        installing = true
        scope.launch {
            try {
                val file = UpdateFiles.ready(context, candidate)
                withContext(Dispatchers.IO) { UpdateApkVerifier.verify(context, file, candidate) }
                if (!context.packageManager.canRequestPackageInstalls()) {
                    pendingPermission = candidate.json().toString()
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}"),
                        )
                    )
                    message = "允许安装应用后返回，将继续打开系统安装器。"
                } else {
                    pendingPermission = ""
                    val uri =
                        FileProvider.getUriForFile(context, NetworkFiles.authority(context), file)
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    )
                    message = "安装包已核对，请在系统安装器中确认。"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingPermission = ""
                message = e.message ?: "无法打开系统安装器"
            } finally {
                installing = false
            }
        }
    }

    fun check() {
        if (checking || installing) return
        if (!enabled) {
            message = "更新已关闭，请先开启下方的手动更新开关。"
            return
        }
        checking = true
        message = "正在连接更新服务器…"
        result = null
        val serial = ++checkSerial
        checkJob =
            scope.launch {
                try {
                    val checked =
                        withContext(Dispatchers.IO) {
                            prefs.repository = repository
                            prefs.channel = channel
                            prefs.token(token)
                            GitHubUpdates(prefs.token(), integrated = integrated)
                                .check(repository, channel, GitHubUpdates.installed(context))
                        }
                    result = checked
                    val candidate =
                        checked.candidates
                            .filter { it.packageName == "cn.paperforge.app" }
                            .maxByOrNull { it.versionCode }
                    message =
                        when {
                            candidate != null -> "发现新版本 ${candidate.versionName}，可在下方下载更新。"
                            checked.candidates.isNotEmpty() ->
                                "发现 ${checked.candidates.size} 个适用更新，可在下方选择。"
                            checked.warnings.isNotEmpty() -> "已连接服务器，但兼容信息未能完整核对，请查看说明。"
                            checked.releases == 0 -> "已连接服务器，当前渠道尚无发布版本。"
                            else -> "当前已是最新版本"
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val detail = e.message.orEmpty()
                    if (listOf("401", "403", "404").any { it in detail }) {
                        configuration = true
                        message = "无法访问仓库，请核对仓库地址、访问权限或稍后重试。私有仓库需配置只读令牌；公开仓库可不填。"
                    } else
                        message =
                            when (e) {
                                is java.net.UnknownHostException,
                                is java.net.ConnectException -> "未连接到更新服务器，请检查网络后重试。"
                                is java.net.SocketTimeoutException -> "连接更新服务器超时，请稍后重试。"
                                else -> e.message ?: "检查失败，请稍后重试"
                            }
                } finally {
                    if (serial == checkSerial) checking = false
                }
            }
    }

    LaunchedEffect(checkOnOpen, enabled) {
        if (checkOnOpen && !startedOnOpen) {
            startedOnOpen = true
            check()
        }
    }
    LaunchedEffect(resumed, pendingPermission, enabled, installing) {
        if (
            enabled &&
                resumed &&
                pendingPermission.isNotBlank() &&
                context.packageManager.canRequestPackageInstalls() &&
                !installing
        ) {
            val candidate = UpdateCandidate.decode(org.json.JSONObject(pendingPermission))
            pendingPermission = ""
            install(candidate)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("检查更新") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                if (integrated) "检查版本后显示结果，由你选择是否下载。安装包核对后交给系统安装。"
                else "按需检查与下载；文件校验通过后交给系统安装。PaperForge主应用保持离线。",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onClick = { check() },
                enabled = enabled && !checking && !installing,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (checking) "正在检查" else if (installing) "正在核对安装包" else "检查更新")
            }
            if (checking) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(
                    onClick = {
                        checkSerial++
                        checkJob?.cancel()
                        checking = false
                        message = "检查已取消"
                    }
                ) {
                    Text("取消检查")
                }
            }
            message?.let { feedback ->
                Card(
                    colors =
                        CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            if (checking) "正在检查" else "检查结果",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(feedback, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            result?.warnings?.forEach {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Card {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (integrated) "允许联网更新" else "启用可选更新",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            if (enabled) "支持手动检查和下方自动更新，安装交给系统确认" else "已关闭联网检查与下载",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        enabled,
                        { value ->
                            enabled = value
                            prefs.enabled = value
                            if (!value) {
                                checkSerial++
                                checkJob?.cancel()
                                checking = false
                                pendingPermission = ""
                                manager.cancelAllWorkByTag("paperforge-update")
                                message = "已关闭，下载断点保留"
                            }
                            AutomaticUpdates.sync(context)
                            revision++
                        },
                    )
                }
            }
            Card {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("自动更新", style = MaterialTheme.typography.titleMedium)
                            Text("每天检查；安装仍由系统确认", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            automatic,
                            { value ->
                                automatic = value
                                prefs.automaticUpdates = value
                                AutomaticUpdates.sync(context)
                                if (value && android.os.Build.VERSION.SDK_INT >= 33)
                                    notificationPermission.launch(
                                        android.Manifest.permission.POST_NOTIFICATIONS
                                    )
                            },
                            enabled = enabled,
                        )
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("Wi-Fi 下自动下载", Modifier.weight(1f))
                        Switch(
                            autoDownload,
                            { value ->
                                autoDownload = value
                                prefs.automaticDownload = value
                                AutomaticUpdates.sync(context)
                            },
                            enabled = enabled && automatic,
                        )
                    }
                    Text(
                        prefs.store
                            .getString(
                                "automaticUpdateStatus",
                                if (automatic) "等待下次自动检查（时间由系统安排）" else "自动更新已关闭",
                            )
                            .orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton({
                        prefs.automaticUpdates = false
                        prefs.automaticDownload = true
                        automatic = false
                        autoDownload = true
                        AutomaticUpdates.sync(context)
                    }) {
                        Text("恢复自动更新默认")
                    }
                }
            }
            Text("已安装", style = MaterialTheme.typography.titleMedium)
            installed.forEach { (id, value) ->
                Text(
                    "${GitHubUpdates.packages[id]}  ${value.versionName}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            TextButton(onClick = { configuration = !configuration }) {
                Text(if (configuration) "收起仓库与访问凭据" else "仓库与访问凭据")
            }
            if (configuration) {
                OutlinedTextField(
                    repository,
                    { repository = it },
                    label = { Text("GitHub 仓库") },
                    placeholder = { Text("用户名/仓库名") },
                    singleLine = true,
                    enabled = !checking,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (configuration)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    labels.forEach { (id, name) ->
                        FilterChip(
                            channel == id,
                            {
                                channel = id
                                prefs.channel = id
                                AutomaticUpdates.sync(context)
                                result = null
                            },
                            label = { Text(name) },
                            enabled = !checking,
                        )
                    }
                }
                if (channel != "stable")
                    Text(
                        "可能不稳定，仅供尝鲜",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
            if (configuration) {
                OutlinedTextField(
                    token,
                    {
                        token = it
                        credentialError = null
                    },
                    label = { Text("私有仓库只读令牌（可选）") },
                    supportingText = {
                        Text(
                            credentialError
                                ?: "仅私有仓库需要：GitHub 只读访问令牌，加密保存在本机。"
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    enabled = !checking,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(
                        onClick = {
                            try {
                                prefs.repository = repository
                                prefs.token(token)
                                AutomaticUpdates.sync(context)
                                message = if (token.isBlank()) "访问凭据已清除" else "访问凭据已保存"
                            } catch (e: Exception) {
                                message = "访问凭据未能保存"
                            }
                        },
                        enabled = !checking,
                    ) {
                        Text("保存配置")
                    }
                    TextButton(
                        onClick = {
                            context.startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("https://github.com/$repository/releases"),
                                )
                            )
                        }
                    ) {
                        Text("项目发布页")
                    }
                }
            }
            result?.candidates?.forEach { candidate ->
                ElevatedCard {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "${candidate.title} ${candidate.versionName}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "${labels[candidate.channel] ?: candidate.channel} · ${candidate.abis.joinToString().ifEmpty { "通用" }} · ${candidate.bytes / 1024 / 1024} MB",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(candidate.fileName, style = MaterialTheme.typography.bodySmall)
                        Button(onClick = { startDownload(candidate) }, enabled = enabled) {
                            Text("下载并核对")
                        }
                    }
                }
            }
            if (records.isNotEmpty()) Text("下载", style = MaterialTheme.typography.titleLarge)
            records.forEach { record ->
                val candidate = UpdateCandidate.decode(record.getJSONObject("candidate"))
                val state = record.getString("state")
                Card {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "${candidate.title} ${candidate.versionName}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            record.optString("detail"),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (state != "READY")
                            LinearProgressIndicator(
                                progress = {
                                    (record.optLong("bytes").toFloat() /
                                            candidate.bytes.coerceAtLeast(1))
                                        .coerceIn(0f, 1f)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        Text(
                            "${record.optLong("bytes") / 1024} / ${candidate.bytes / 1024} KB",
                            style = MaterialTheme.typography.labelMedium,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            when (state) {
                                "READY" ->
                                    Button(
                                        onClick = { install(candidate) },
                                        enabled = !installing,
                                    ) {
                                        Text("安装")
                                    }
                                "RUNNING",
                                "WAITING",
                                "VERIFYING" ->
                                    OutlinedButton(
                                        onClick = {
                                            pendingPermission = ""
                                            UpdateFiles.pause(context, candidate)
                                            revision++
                                        }
                                    ) {
                                        Text("暂停并保留")
                                    }
                                "FAILED" ->
                                    Button(
                                        onClick = { startDownload(candidate, restart = true) },
                                        enabled = enabled,
                                    ) {
                                        Text("重新下载")
                                    }
                                else ->
                                    Button(
                                        onClick = { startDownload(candidate) },
                                        enabled = enabled,
                                    ) {
                                        Text("继续下载")
                                    }
                            }
                            TextButton(
                                onClick = {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(candidate.releaseUrl))
                                    )
                                }
                            ) {
                                Text("发布说明")
                            }
                        }
                    }
                }
            }
            Text("历史安装包", style = MaterialTheme.typography.titleLarge)
            Card {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val plan = cleanupPlan
                    Text(
                        when {
                            plan == null -> "正在统计…"
                            plan.empty -> "没有可清理的旧安装包。"
                            plan.packages > 0 -> "${plan.packages} 个旧安装包，共 ${UpdateCleanup.size(plan.bytes)}"
                            else -> "残留文件，共 ${UpdateCleanup.size(plan.bytes)}"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("update-cleanup-summary"),
                    )
                    Text(
                        "已安装或更旧版本的安装包和下载失败的残留文件。正在下载、可继续下载和尚未安装的新版本会保留，文档不受影响。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    autoCleaned?.let {
                        Text(
                            "打开时已自动删除 ${it.packages} 个已安装或更旧版本的安装包，释放 ${UpdateCleanup.size(it.bytes)}。",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("update-cleanup-auto"),
                        )
                    }
                    OutlinedButton(
                        onClick = { confirmCleanup = true },
                        enabled = plan != null && !plan.empty && !cleaning && !installing,
                        modifier = Modifier.testTag("update-cleanup"),
                    ) {
                        Text(if (cleaning) "正在清理" else "清理历史安装包")
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    cleanupPlan?.takeIf { confirmCleanup && !it.empty }?.let { plan ->
        AlertDialog(
            onDismissRequest = { confirmCleanup = false },
            title = { Text("清理历史安装包") },
            text = {
                Text(
                    "将删除${if (plan.packages > 0) " ${plan.packages} 个" else ""}已不需要的安装包文件，" +
                        "释放 ${UpdateCleanup.size(plan.bytes)}。正在下载、可继续下载和尚未安装的新版本会保留。"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmCleanup = false
                        cleaning = true
                        scope.launch {
                            val done =
                                withContext(Dispatchers.IO) { runCatching { UpdateFiles.cleanup(context) } }
                            cleaning = false
                            revision++
                            message =
                                done.fold(
                                    {
                                        if (it.empty) "没有可清理的旧安装包"
                                        else
                                            "已清理${if (it.packages > 0) " ${it.packages} 个" else ""}历史安装包，" +
                                                "释放 ${UpdateCleanup.size(it.bytes)}"
                                    },
                                    { "清理未完成：${it.message ?: it.javaClass.simpleName}" },
                                )
                        }
                    },
                    modifier = Modifier.testTag("update-cleanup-confirm"),
                ) {
                    Text("清理")
                }
            },
            dismissButton = { TextButton(onClick = { confirmCleanup = false }) { Text("取消") } },
        )
    }
}
