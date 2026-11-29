package cn.paperforge.network.lan

import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import cn.paperforge.network.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update

class LanActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) acceptShare(intent)
        networkContent { LanScreen { finish() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptShare(intent)
    }

    @Suppress("DEPRECATION")
    private fun acceptShare(intent: Intent) {
        val uris =
            when (intent.action) {
                Intent.ACTION_SEND ->
                    listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                Intent.ACTION_SEND_MULTIPLE ->
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                else -> emptyList()
            }
        addCopies(this, uris, "")
    }
}

private fun addCopies(context: Context, uris: List<Uri>, peer: String) {
    if (uris.isEmpty()) return
    val app = context.applicationContext
    LanSession.scope.launch {
        LanSession.copying.update { it + uris.size }
        for (uri in uris) {
            try {
                LanLedger.get(app).add(uri, peer)
            } catch (e: Exception) {
                LanSession.message.value = e.message ?: "文件未能加入队列，请重新选择"
            } finally {
                LanSession.copying.update { it - 1 }
            }
        }
    }
}

private fun size(bytes: Long): String =
    if (bytes >= 1048576) "%.1f MB".format(bytes / 1048576.0) else "${bytes / 1024} KB"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun LanScreen(back: () -> Unit) {
    val context = LocalContext.current
    val ledger = remember { LanLedger.get(context) }
    val scope = rememberCoroutineScope()
    val rows by ledger.items.collectAsState()
    val peers by ledger.peers.collectAsState()
    val server by LanSession.server.collectAsState()
    val notice by LanSession.message.collectAsState()
    val copying by LanSession.copying.collectAsState()
    val ticket by
        (server?.ticket
                ?: remember { kotlinx.coroutines.flow.MutableStateFlow(PairingTicket("", 0)) })
            .collectAsState()
    val prefs = remember { context.getSharedPreferences("lan-ui", 0) }
    var port by rememberSaveable { mutableStateOf(prefs.getInt("port", 8787).toString()) }
    var idle by rememberSaveable { mutableIntStateOf(prefs.getInt("idle", 30)) }
    var direction by rememberSaveable { mutableStateOf("OUT") }
    var target by rememberSaveable { mutableStateOf("") }
    var configuration by rememberSaveable { mutableStateOf(false) }
    var libraryPicker by remember { mutableStateOf(false) }
    val library = remember { LanDocumentLibrary(context) }
    if (libraryPicker)
        LanLibraryPicker({ libraryPicker = false }) { ids ->
            libraryPicker = false
            addCopies(context, ids.map { library.uri(it) }, target)
        }
    var devices by rememberSaveable { mutableStateOf(false) }
    var pairingExpanded by rememberSaveable { mutableStateOf(false) }
    var addresses by remember { mutableStateOf(LanSession.addresses()) }
    var address by rememberSaveable { mutableStateOf("") }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var previewItem by remember { mutableStateOf<LanItem?>(null) }
    previewItem?.let { item ->
        LanPreviewDialog(
            {
                org.json
                    .JSONObject()
                    .put("title", item.name)
                    .put("mime", item.mime)
                    .put("bytes", item.total)
                    .put("modified", item.created)
                    .put("pages", LanFilePreview.pages({ ledger.openRead(item.id) }, item.mime))
            },
            { page -> LanFilePreview.render({ ledger.openRead(item.id) }, item.mime, page) },
            { previewItem = null },
        )
    }
    var saving by remember { mutableStateOf<LanItem?>(null) }
    val save =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) { uri ->
            val row = saving
            saving = null
            if (uri != null && row != null)
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            context.contentResolver.openOutputStream(uri)?.use { out ->
                                ledger.openRead(row.id).use { fd ->
                                    java.io.FileInputStream(fd.fileDescriptor).use { it.copyTo(out, 262144) }
                                }
                            } ?: error("无法写入所选位置")
                            // Saved where the user chose: the transfer copy goes, so the file exists once.
                            if (row.saved.isEmpty()) ledger.remove(row.id)
                        }
                        LanSession.message.value =
                            if (row.saved.isEmpty()) "已保存 ${row.name}，手机内的传输副本已删除"
                            else "已另存 ${row.name}"
                    } catch (e: Exception) {
                        LanSession.message.value = e.message ?: "保存未完成"
                    }
                }
        }
    val choose =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            uris.forEach {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        it,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
            addCopies(context, uris, target)
        }
    LaunchedEffect(server) {
        while (true) {
            now = System.currentTimeMillis()
            addresses = LanSession.addresses()
            delay(1000)
        }
    }
    val host = address.takeIf { it in addresses } ?: addresses.firstOrNull()
    val base = host?.let { "https://$it:${server?.port ?: port}/" }
    val link =
        if (server != null && base != null && ticket.expires > now)
            "$base#pair=${ticket.nonce}&cert=${server?.fingerprint.orEmpty()}"
        else null
    val qr by
        produceState<Bitmap?>(null, link) {
            value =
                if (link == null) null
                else
                    withContext(Dispatchers.Default) {
                        val bits = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 640, 640)
                        Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888).apply {
                            setPixels(
                                IntArray(640 * 640) { i ->
                                    if (bits[i % 640, i / 640]) android.graphics.Color.BLACK
                                    else android.graphics.Color.WHITE
                                },
                                0,
                                640,
                                0,
                                0,
                                640,
                                640,
                            )
                        }
                    }
        }
    fun uri(row: LanItem): Uri =
        if (row.saved.isNotEmpty()) Uri.parse(row.saved)
        else
            FileProvider.getUriForFile(
                context,
                NetworkFiles.authority(context),
                ledger.file(row.id),
                row.name,
            )
    fun open(row: LanItem) {
        try {
            context.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri(row), row.mime.ifBlank { "*/*" })
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    "打开 ${row.name}",
                )
            )
        } catch (e: Exception) {
            LanSession.message.value = e.message ?: "没有可以打开此文件的应用"
        }
    }
    var deleting by remember { mutableStateOf<LanItem?>(null) }
    deleting?.let { row ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除 ${row.name}？") },
            text = {
                Text(
                    if (row.saved.isNotEmpty()) "将从 下载/${LanLedger.PUBLIC_FOLDER} 删除这个文件，无法恢复。"
                    else "将删除手机上收到的这份文件，无法恢复。"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = null
                        scope.launch(Dispatchers.IO) {
                            server?.pause(row.id)
                            ledger.remove(row.id, deleteSaved = true)
                            LanSession.message.value = "已删除 ${row.name}"
                        }
                    }
                ) {
                    Text("删除")
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
    // Android 13+: progress and "已收到" notifications need the permission; transfer works without it.
    val notifications =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun share(row: LanItem, main: Boolean) {
        try {
            if (main)
                require(
                    context.packageManager.checkSignatures(
                        context.packageName,
                        "cn.paperforge.app",
                    ) == PackageManager.SIGNATURE_MATCH
                ) {
                    "请先安装同一来源的 PaperForge"
                }
            val file = uri(row)
            val intent =
                Intent(Intent.ACTION_SEND)
                    .setType(row.mime)
                    .putExtra(Intent.EXTRA_STREAM, file)
                    .putExtra(Intent.EXTRA_TITLE, row.name)
                    .apply { clipData = ClipData.newRawUri(row.name, file) }
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (main) intent.setPackage("cn.paperforge.app")
            context.startActivity(
                if (main) intent else Intent.createChooser(intent, "分享 ${row.name}")
            )
        } catch (e: Exception) {
            LanSession.message.value = e.message ?: "无法打开文件"
        }
    }
    // Files just received from a browser: a card says so at once, with where they are and what to do with them.
    val arrivedIds by LanSession.arrived.collectAsState()
    val arrived = arrivedIds.mapNotNull { id -> rows.firstOrNull { it.id == id && it.state == "READY" } }
    if (arrived.isNotEmpty()) {
        val last = arrived.last()
        fun done() {
            LanSession.arrived.value = emptyList()
        }
        val savedName =
            remember(last.saved) {
                if (last.saved.isEmpty()) last.name
                else
                    runCatching {
                            context.contentResolver
                                .query(Uri.parse(last.saved), arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                        }
                        .getOrNull() ?: last.name
            }
        AlertDialog(
            onDismissRequest = ::done,
            modifier = Modifier.semantics { contentDescription = "收到文件" },
            title = { Text(if (arrived.size == 1) "已收到 ${last.name}" else "已收到 ${arrived.size} 个文件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (last.saved.isNotEmpty())
                            "已存入 下载/${LanLedger.PUBLIC_FOLDER}" + (if (arrived.size == 1) "/$savedName" else "") +
                                "，文件管理器的“下载”里也能找到。"
                        else "已核对并保存在本页，可“移到…”保存到其他位置。"
                    )
                    if (arrived.size > 1)
                        Text(
                            arrived.joinToString("、") { it.name },
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 3,
                        )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = { done(); open(last) }) { Text(if (arrived.size == 1) "打开" else "打开最后一个") }
                        if (last.mime == "application/pdf" || last.mime.startsWith("image/"))
                            OutlinedButton(onClick = { done(); share(last, true) }) { Text("导入 PaperForge") }
                        if (last.saved.isNotEmpty())
                            OutlinedButton(
                                onClick = {
                                    done()
                                    try {
                                        context.startActivity(
                                            Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    } catch (e: Exception) {
                                        LanSession.message.value = "请在文件管理器的 下载/${LanLedger.PUBLIC_FOLDER} 中查看"
                                    }
                                }
                            ) {
                                Text("在下载中查看")
                            }
                    }
                }
            },
            confirmButton = { TextButton(onClick = ::done) { Text("知道了") } },
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("局域网传输") },
                navigationIcon = { TextButton(onClick = back) { Text("返回") } },
            )
        }
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text("文件就在手边", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "手机、平板和电脑浏览器互传。使用同一个 Wi-Fi 或手机热点。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            item {
                Card {
                    Column(
                        Modifier.fillMaxWidth().padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (server == null) "传输已关闭" else "传输已开启",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Switch(
                                modifier = Modifier.semantics { contentDescription = "开启局域网传输" },
                                checked = server != null,
                                onCheckedChange = { enabled ->
                                    if (!enabled) LanSession.stop(context)
                                    else {
                                        val value = port.toIntOrNull()
                                        if (value == null || value !in 1024..65535)
                                            LanSession.message.value = "端口请输入 1024–65535"
                                        else {
                                            prefs
                                                .edit()
                                                .putInt("port", value)
                                                .putInt("idle", idle)
                                                .apply()
                                            if (
                                                android.os.Build.VERSION.SDK_INT >= 33 &&
                                                    context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                                                        PackageManager.PERMISSION_GRANTED
                                            )
                                                notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                            try {
                                                LanSession.start(context, value, idle)
                                            } catch (e: Exception) {
                                                LanSession.message.value = e.message ?: "无法开启传输"
                                            }
                                        }
                                    }
                                },
                            )
                        }
                        if (server == null) Text("关闭时可以准备发送队列。重新开启后，配对过的浏览器仍可连接。")
                        else if (host == null) Text("尚无局域网地址。连接 Wi-Fi 或开启热点后，这里会显示二维码；队列保留。")
                        else {
                            if (peers.isEmpty() || pairingExpanded) {
                                Text(
                                    "HTTPS 加密 · 首次连接请核对证书指纹",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    "浏览器会提示本地证书。先查看证书详情，将 SHA-256 与手机逐组核对，一致后才继续并输入配对码。",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                androidx.compose.foundation.text.selection.SelectionContainer {
                                    Text(
                                        server?.fingerprint.orEmpty().chunked(8).joinToString(" "),
                                        fontFamily = FontFamily.Monospace,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (qr != null)
                                    Image(
                                        qr!!.asImageBitmap(),
                                        "扫描二维码配对",
                                        Modifier.size(224.dp).align(Alignment.CenterHorizontally),
                                    )
                                if (link == null) Text("配对码已过期，刷新后可连接新设备。")
                                else {
                                    Text(
                                        ticket.pin.chunked(4).joinToString(" "),
                                        style = MaterialTheme.typography.headlineMedium,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.align(Alignment.CenterHorizontally),
                                    )
                                    Text(
                                        "新设备配对码 · ${((ticket.expires-now)/1000).coerceAtLeast(0)} 秒后失效",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                            Text(base.orEmpty(), fontFamily = FontFamily.Monospace)
                            Text(
                                "传输受 HTTPS 保护 · 配对有效期 30 天",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(
                                    onClick = {
                                        (context.getSystemService(Context.CLIPBOARD_SERVICE)
                                                as ClipboardManager)
                                            .setPrimaryClip(
                                                ClipData.newPlainText("PaperForge 连接", link ?: base)
                                            )
                                        Toast.makeText(context, "已复制连接地址", Toast.LENGTH_SHORT)
                                            .show()
                                    }
                                ) {
                                    Text("复制连接")
                                }
                                TextButton(onClick = { server?.rotateTicket() }) { Text("刷新配对码") }
                                if (peers.isNotEmpty())
                                    TextButton(
                                        onClick = {
                                            pairingExpanded = !pairingExpanded
                                            if (pairingExpanded && ticket.expires < now)
                                                server?.rotateTicket()
                                        }
                                    ) {
                                        Text(if (pairingExpanded) "收起配对" else "连接新设备")
                                    }
                            }
                            if (addresses.size > 1)
                                FlowRow {
                                    addresses.forEach { ip ->
                                        FilterChip(
                                            selected = host == ip,
                                            onClick = { address = ip },
                                            label = { Text(ip) },
                                        )
                                    }
                                }
                        }
                        TextButton(onClick = { configuration = !configuration }) {
                            Text(if (configuration) "收起设置" else "连接设置")
                        }
                        if (configuration) {
                            OutlinedTextField(
                                value = port,
                                onValueChange = { port = it.filter(Char::isDigit).take(5) },
                                enabled = server == null,
                                label = { Text("端口") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                            Text("无连接自动关闭", style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(15, 30, 60, 0).forEach { n ->
                                    FilterChip(
                                        selected = idle == n,
                                        onClick = { idle = n },
                                        enabled = server == null,
                                        label = { Text(if (n == 0) "手动关闭" else "$n 分钟") },
                                    )
                                }
                            }
                            Text(
                                "局域网 HTTPS 传输；文档只向配对设备开放。系统结束后台时段后可重新开启，断点保留。",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
            if (notice.isNotEmpty())
                item { Text(notice, color = MaterialTheme.colorScheme.primary) }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = direction == "OUT",
                        onClick = { direction = "OUT" },
                        label = { Text("待发送 · ${rows.count { it.direction=="OUT" }}") },
                    )
                    FilterChip(
                        selected = direction == "IN",
                        onClick = { direction = "IN" },
                        label = { Text("已接收 · ${rows.count { it.direction=="IN" }}") },
                    )
                    TextButton(onClick = { devices = !devices }) { Text("配对设备 · ${peers.size}") }
                }
                if (devices)
                    Card {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            if (peers.isEmpty()) Text("暂无配对设备。对方扫码后会出现在这里。")
                            peers.forEach { peer ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(peer.name, Modifier.weight(1f))
                                    TextButton(
                                        onClick = {
                                            scope.launch(Dispatchers.IO) {
                                                server?.revoke(peer.id) ?: ledger.revoke(peer.id)
                                            }
                                        }
                                    ) {
                                        Text("取消配对")
                                    }
                                }
                            }
                        }
                    }
                if (direction == "OUT") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = target == "",
                            onClick = { target = "" },
                            label = { Text("所有已配对设备") },
                        )
                        peers.forEach { peer ->
                            FilterChip(
                                selected = target == peer.id,
                                onClick = { target = peer.id },
                                label = { Text(peer.name) },
                            )
                        }
                    }
                    if (library.available)
                        Button(onClick = { libraryPicker = true }) { Text("从 PaperForge 文档库选择") }
                    OutlinedButton(onClick = { choose.launch(arrayOf("*/*")) }) {
                        Text(if (copying > 0) "正在准备 $copying 个文件 · 继续添加" else "从手机文件添加")
                    }
                }
            }
            if (rows.none { it.direction == direction })
                item {
                    Text(
                        if (direction == "OUT") "暂无待发送文件。可从文档库添加，或让已配对设备直接浏览应用内文档。"
                        else "浏览器发送完成后，文件会出现在这里。"
                    )
                }
            items(
                rows.filter { it.direction == direction }.sortedByDescending { it.created },
                key = { it.id },
            ) { row ->
                Card {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                row.name,
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            if (
                                row.state in setOf("WAITING", "SENT", "READY", "HELD", "PAUSED") &&
                                    ledger.length(row.id) == row.total
                            )
                                TextButton(onClick = { previewItem = row }) { Text("预览与详情") }
                        }
                        Text(
                            "${size(row.bytes)} / ${size(row.total)} · " +
                                when (row.state) {
                                    "ADDING" -> "准备副本"
                                    "WAITING" -> "等待连接"
                                    "RECEIVING" -> "正在接收"
                                    "SENDING" -> "正在发送"
                                    "HELD" -> "已暂停"
                                    "PAUSED" -> "断点已保留"
                                    "READY" ->
                                        if (row.saved.isNotEmpty()) "已存入 下载/${LanLedger.PUBLIC_FOLDER}" else "接收完成"
                                    "SENT" -> "已传输"
                                    else -> "未完成"
                                }
                        )
                        if (row.state in setOf("RECEIVING", "SENDING", "ADDING"))
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        else if (row.total > 0)
                            LinearProgressIndicator(
                                progress = { (row.bytes.toFloat() / row.total).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        if (row.detail.isNotBlank())
                            Text(row.detail, style = MaterialTheme.typography.bodySmall)
                        if (row.direction == "OUT" && row.peer.isNotEmpty())
                            Text(
                                "接收设备：${peers.firstOrNull { it.id==row.peer }?.name ?: "已取消配对"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (row.direction == "IN" && row.state == "READY") {
                                TextButton(onClick = { open(row) }) { Text("打开") }
                                if (row.mime == "application/pdf" || row.mime.startsWith("image/"))
                                    TextButton(onClick = { share(row, true) }) {
                                        Text("导入 PaperForge")
                                    }
                                TextButton(onClick = { share(row, false) }) { Text("分享") }
                                TextButton(
                                    onClick = {
                                        saving = row
                                        save.launch(row.name)
                                    }
                                ) {
                                    Text(if (row.saved.isEmpty()) "移到…" else "另存为")
                                }
                            }
                            if (row.state == "HELD")
                                TextButton(
                                    onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            ledger.progress(
                                                row.id,
                                                row.bytes,
                                                "PAUSED",
                                                "可继续传输，请在浏览器点继续",
                                            )
                                        }
                                    }
                                ) {
                                    Text("继续")
                                }
                            else if (
                                row.state in setOf("WAITING", "PAUSED", "RECEIVING", "SENDING")
                            )
                                TextButton(
                                    onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            server?.pause(row.id)
                                                ?: ledger.progress(row.id, row.bytes, "HELD", "已暂停")
                                        }
                                    }
                                ) {
                                    Text("暂停")
                                }
                            if (row.direction == "IN" && row.state != "ADDING")
                                TextButton(onClick = { deleting = row }) { Text("删除") }
                            else if (row.state != "ADDING")
                                TextButton(
                                    onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            server?.pause(row.id)
                                            ledger.remove(row.id)
                                        }
                                    }
                                ) {
                                    Text("移除副本")
                                }
                        }
                    }
                }
            }
            item {
                Text(
                    "开启后，已配对设备可浏览和下载应用内文档。收到的文件只保存一份：Android 10 起在 下载/${LanLedger.PUBLIC_FOLDER}，" +
                        "可直接删除；更早的系统保存在应用内，可“移到…”所选位置。移除待发送副本不会删除原件。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
