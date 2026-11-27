package cn.paperforge.network.lan

import android.content.Context
import cn.paperforge.network.R
import java.io.*
import java.net.*
import java.util.concurrent.*
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.*

data class PairingTicket(val nonce: String, val expires: Long, val pin: String = "")

/**
 * HTTPS-only streaming transport. Browser trust is bound to the phone's certificate fingerprint.
 */
class LanHttpServer(private val context: Context, port: Int, bindAddress: String = "0.0.0.0") :
    Closeable {
    private val ledger = LanLedger.get(context)
    private val identity = LanTlsIdentity.load(context)
    val fingerprint: String
        get() = identity.fingerprint

    val epoch: String = LanLedger.randomToken()

    private val replay = LanReplayWindow()
    private val socket =
        (identity.context.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
            reuseAddress = true
            enabledProtocols =
                supportedProtocols.filter { it in setOf("TLSv1.2", "TLSv1.3") }.toTypedArray()
            enabledCipherSuites =
                enabledCipherSuites
                    .filter {
                        it.startsWith("TLS_AES_") ||
                            it.startsWith("TLS_CHACHA20_") ||
                            (it.contains("_ECDHE_") &&
                                (it.contains("_GCM_") || it.contains("_CHACHA20_")))
                    }
                    .toTypedArray()
            bind(InetSocketAddress(bindAddress, port), 8)
        }
    val port: Int
        get() = socket.localPort

    val ticket = MutableStateFlow(newTicket())
    @Volatile
    var lastActivity = System.currentTimeMillis()
        private set

    private val pool =
        ThreadPoolExecutor(
            4,
            4,
            30,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(24),
            { runnable -> Thread(runnable, "PaperForge-LAN").apply { isDaemon = true } },
        )
    private val connections = ConcurrentHashMap<Socket, String>()
    private val itemLocks = ConcurrentHashMap<String, Any>()

    /** "下载所选" as one file: built from finished PDFs only, kept for its peer for an hour. */
    private class LibraryZip(val peer: String, val file: File, val name: String, val made: Long)

    private val zips = ConcurrentHashMap<String, LibraryZip>()
    private var closed = false
    private var failedPairs = 0
    private var pairWindow = System.currentTimeMillis()

    private class HttpFailure(val status: Int, message: String) : IOException(message)

    private class ResponseStream(output: OutputStream) : FilterOutputStream(output) {
        var started = false

        override fun write(value: Int) {
            started = true
            out.write(value)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            started = true
            out.write(bytes, offset, length)
        }
    }

    init {
        Thread {
                while (!socket.isClosed) {
                    val client =
                        try {
                            socket.accept()
                        } catch (_: IOException) {
                            break
                        }
                    client.soTimeout = 30000
                    connections[client] = ""
                    try {
                        pool.execute {
                            try {
                                client.use { serve(it) }
                            } catch (_: IOException) {
                                /* Peer closed during TLS negotiation. */
                            } finally {
                                connections.remove(client)
                            }
                        }
                    } catch (_: RejectedExecutionException) {
                        connections.remove(client)
                        client.close()
                    }
                }
            }
            .apply {
                name = "PaperForge-LAN-listener"
                isDaemon = true
                start()
            }
    }

    @Synchronized
    fun rotateTicket() {
        ticket.value = newTicket()
        failedPairs = 0
        pairWindow = System.currentTimeMillis()
    }

    private fun newTicket() =
        PairingTicket(
            LanLedger.randomToken(),
            System.currentTimeMillis() + 300000,
            java.security.SecureRandom().nextInt(100000000).toString().padStart(8, '0'),
        )

    private fun line(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (out.size() < 8192) {
            val b = input.read()
            if (b < 0) throw EOFException()
            if (b == 10) return out.toString("ISO-8859-1").trimEnd('\r')
            out.write(b)
        }
        throw HttpFailure(431, "请求头过长")
    }

    private data class Request(
        val method: String,
        val uri: URI,
        val headers: Map<String, String>,
        val input: InputStream,
    ) {
        val length
            get() = headers["content-length"]?.toLongOrNull() ?: 0

        fun json(): JSONObject {
            if (length !in 0..65536) throw HttpFailure(413, "操作参数过长")
            val bytes = ByteArray(length.toInt())
            var count = 0
            while (count < bytes.size) {
                val n = input.read(bytes, count, bytes.size - count)
                if (n < 0) throw EOFException()
                count += n
            }
            return if (bytes.isEmpty()) JSONObject() else JSONObject(String(bytes, Charsets.UTF_8))
        }
    }

    private fun headers(
        output: OutputStream,
        status: Int,
        bytes: Long,
        type: String = "application/json; charset=utf-8",
        extra: Map<String, String> = emptyMap(),
    ) {
        val reason =
            when (status) {
                200 -> "OK"
                206 -> "Partial Content"
                400 -> "Bad Request"
                401 -> "Unauthorized"
                404 -> "Not Found"
                409 -> "Conflict"
                416 -> "Range Not Satisfiable"
                else -> "Request Failed"
            }
        val text = buildString {
            append(
                "HTTP/1.1 $status $reason\r\nConnection: close\r\nContent-Length: $bytes\r\nContent-Type: $type\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"
            )
            extra.forEach { (key, value) -> append("$key: $value\r\n") }
            append("\r\n")
        }
        output.write(text.toByteArray(Charsets.ISO_8859_1))
    }

    private fun json(
        output: OutputStream,
        value: JSONObject,
        status: Int = 200,
        extra: Map<String, String> = emptyMap(),
    ) {
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        headers(output, status, bytes.size.toLong(), extra = extra)
        output.write(bytes)
    }

    private fun authenticate(request: Request): LanPeer {
        val value =
            request.headers["authorization"]?.removePrefix("Bearer ")
                ?: request.headers["cookie"]
                    ?.split(';')
                    ?.map { it.trim() }
                    ?.firstOrNull { it.startsWith("pf_session=") }
                    ?.substringAfter('=')
                ?: ""
        return ledger.authenticate(value) ?: throw HttpFailure(401, "请使用手机显示的二维码或配对码连接")
    }

    private fun serve(client: Socket) {
        try {
            (client as SSLSocket).startHandshake()
        } catch (_: IOException) {
            return
        }
        val output = ResponseStream(client.getOutputStream())
        try {
            val input = client.getInputStream().buffered()
            val first = line(input).split(' ')
            if (first.size != 3) throw HttpFailure(400, "请求格式不正确")
            val fields = linkedMapOf<String, String>()
            while (true) {
                val next = line(input)
                if (next.isEmpty()) break
                if (fields.size >= 64) throw HttpFailure(431, "请求头过多")
                fields[next.substringBefore(':').lowercase()] = next.substringAfter(':').trim()
            }
            val request = Request(first[0], URI(first[1]), fields, input)
            val path = request.uri.path
            fields["origin"]?.let { origin ->
                if (origin != "https://${fields["host"]}") throw HttpFailure(403, "连接来源不一致")
            }
            if (path == "/api/hello" && request.method == "GET") {
                json(
                    output,
                    JSONObject()
                        .put("protocol", 2)
                        .put("epoch", epoch)
                        .put("certificateSha256", fingerprint)
                        .put("time", System.currentTimeMillis()),
                )
                return
            }
            if (
                request.method == "GET" &&
                    path in setOf("/", "/app.js", "/style.css", "/sha256.min.js", "/logo.png")
            ) {
                val bytes =
                    if (path == "/logo.png")
                        context.resources.openRawResource(R.drawable.brand_logo_source).use {
                            it.readBytes()
                        }
                    else
                        context.assets
                            .open("lan/" + if (path == "/") "index.html" else path.substring(1))
                            .use { it.readBytes() }
                val type =
                    when {
                        path.endsWith(".js") -> "application/javascript; charset=utf-8"
                        path.endsWith(".css") -> "text/css; charset=utf-8"
                        path.endsWith(".png") -> "image/png"
                        else -> "text/html; charset=utf-8"
                    }
                headers(
                    output,
                    200,
                    bytes.size.toLong(),
                    type,
                    mapOf(
                        "Content-Security-Policy" to
                            "default-src 'self'; style-src 'self'; script-src 'self'; frame-ancestors 'none'"
                    ),
                )
                output.write(bytes)
                return
            }
            if (path == "/api/pair" && request.method == "POST") {
                val data = request.json()
                if (
                    data.optString("certificateSha256") != fingerprint ||
                        !data.optBoolean("identityConfirmed")
                )
                    throw HttpFailure(401, "请先核对手机与浏览器证书指纹")
                synchronized(this) {
                    val current = ticket.value
                    if (System.currentTimeMillis() - pairWindow > 60000) {
                        failedPairs = 0
                        pairWindow = System.currentTimeMillis()
                    }
                    if (failedPairs >= 10) throw HttpFailure(429, "请稍后重试，或刷新手机上的二维码")
                    val code = data.optString("nonce").filterNot { it.isWhitespace() }
                    if (
                        (code != current.nonce && code != current.pin) ||
                            current.expires < System.currentTimeMillis() ||
                            current.nonce.isEmpty()
                    ) {
                        failedPairs++
                        throw HttpFailure(401, "配对码已失效或不正确，请查看手机")
                    }
                    val (peer, token) = ledger.pair(data.optString("name", "浏览器"))
                    rotateTicket()
                    lastActivity = System.currentTimeMillis()
                    json(
                        output,
                        JSONObject().put("paired", true).put("name", peer.name),
                        extra =
                            mapOf(
                                "Set-Cookie" to
                                    "pf_session=$token; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=2592000"
                            ),
                    )
                }
                return
            }
            val peer = authenticate(request)
            if (path.startsWith("/api/") && fields["x-paperforge-epoch"] != epoch)
                throw HttpFailure(409, "连接会话已刷新，请重新载入页面")
            if (
                path.startsWith("/api/") &&
                    !replay.accept(
                        peer.id,
                        fields["x-paperforge-request-id"].orEmpty(),
                        fields["x-paperforge-time"]?.toLongOrNull() ?: 0,
                    )
            )
                throw HttpFailure(409, "请求已使用或已过期，请刷新后重试")
            connections[client] = peer.id
            lastActivity = System.currentTimeMillis()
            val library = LanDocumentLibrary(context)
            if (path == "/api/library" && request.method == "GET") {
                json(
                    output,
                    JSONObject()
                        .put("available", library.available)
                        .put("documents", library.list()),
                )
                return
            }
            if (
                path.startsWith("/api/library/") &&
                    path.endsWith("/prepare") &&
                    request.method == "POST"
            ) {
                // Answers at once; the provider builds on its own thread, so covers and state never queue behind it.
                json(output, library.prepare(path.removePrefix("/api/library/").removeSuffix("/prepare")))
                return
            }
            if (path == "/api/library-zip" && request.method == "POST") {
                json(output, libraryZip(peer.id, request.json().getJSONArray("ids"), library))
                return
            }
            if (path.startsWith("/api/library/") && request.method == "GET") {
                json(output, library.info(path.substringAfterLast('/')))
                return
            }
            if (path.startsWith("/library-zip/") && request.method == "GET") {
                val zip =
                    zips[path.substringAfterLast('/')]?.takeIf { it.peer == peer.id && it.file.isFile }
                        ?: throw HttpFailure(404, "压缩包已过期，请重新下载所选")
                FileInputStream(zip.file).use { source ->
                    sendFile(output, fields, source, zip.file.length(), "application/zip", zip.name)
                }
                return
            }
            if (path.startsWith("/library/") && request.method == "GET") {
                val parts = path.trim('/').split('/')
                if (parts.size !in 3..4 || parts[2] !in setOf("pdf", "cover", "preview"))
                    throw HttpFailure(404, "文档不存在")
                val id = parts[1]
                val name = library.name(id)
                val cover = parts[2] != "pdf"
                val resource =
                    if (parts[2] == "preview")
                        library.previewUri(id, parts.getOrNull(3)?.toIntOrNull() ?: 0)
                    else library.uri(id, cover)
                context.contentResolver.openFileDescriptor(resource, "r")?.use { fd ->
                    FileInputStream(fd.fileDescriptor).use { source ->
                        sendFile(
                            output,
                            fields,
                            source,
                            fd.statSize,
                            if (cover) "image/jpeg" else "application/pdf",
                            if (cover) null else name,
                        )
                    }
                } ?: throw HttpFailure(404, "无法打开文档")
                return
            }
            if (
                (path.startsWith("/api/transfers/") || path.startsWith("/preview/")) &&
                    request.method == "GET"
            ) {
                val parts = path.trim('/').split('/')
                val id = if (parts[0] == "api") parts.getOrNull(2) else parts.getOrNull(1)
                val row = id?.let { ledger.item(it) } ?: throw HttpFailure(404, "文件不存在")
                if (
                    (row.direction == "OUT" && row.peer.isNotEmpty() && row.peer != peer.id) ||
                        (row.direction == "IN" && row.peer != peer.id)
                )
                    throw HttpFailure(404, "文件不存在")
                val open = { ledger.openRead(row.id) }
                if (
                    ledger.length(row.id) != row.total ||
                        row.state in setOf("ADDING", "RECEIVING", "FAILED", "CANCELLED")
                )
                    throw HttpFailure(409, "文件尚未准备完成")
                if (parts[0] == "api") {
                    json(
                        output,
                        row.json()
                            .put("title", row.name)
                            .put("bytes", row.total)
                            .put("modified", row.created)
                            .put("pages", LanFilePreview.pages(open, row.mime)),
                    )
                } else {
                    val page = parts.getOrNull(2)?.toIntOrNull() ?: 0
                    val image =
                        LanFilePreview.render(open, row.mime, page)
                            ?: throw HttpFailure(415, "此格式请下载后查看")
                    try {
                        val bytes = ByteArrayOutputStream()
                        image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, bytes)
                        headers(output, 200, bytes.size().toLong(), "image/jpeg")
                        bytes.writeTo(output)
                        output.flush()
                    } finally {
                        image.recycle()
                    }
                }
                return
            }
            if (path == "/api/state" && request.method == "GET") {
                val rows = ledger.items.value
                json(
                    output,
                    JSONObject()
                        .put("peer", peer.name)
                        .put(
                            "outgoing",
                            JSONArray(
                                rows
                                    .filter {
                                        it.direction == "OUT" &&
                                            (it.peer.isEmpty() || it.peer == peer.id) &&
                                            it.state !in setOf("ADDING", "FAILED", "CANCELLED")
                                    }
                                    .map { it.json() }
                            ),
                        )
                        .put(
                            "incoming",
                            JSONArray(
                                rows
                                    .filter {
                                        it.direction == "IN" &&
                                            it.peer == peer.id &&
                                            it.state != "CANCELLED"
                                    }
                                    .map { it.copy(bytes = ledger.length(it.id)).json() }
                            ),
                        ),
                )
                return
            }
            if (path == "/api/uploads" && request.method == "POST") {
                val data = request.json()
                val row =
                    ledger.incoming(
                        data.getString("name"),
                        data.getLong("size"),
                        data.getString("sha256").lowercase(),
                        data.optString("mime"),
                        peer.id,
                    )
                if (row.total == 0L && row.state != "READY") {
                    if (LanLedger.hash(ledger.file(row.id)) != row.sha256)
                        throw HttpFailure(409, "文件校验值不一致")
                    ledger.progress(row.id, 0, "READY", receivedNote(row.id))
                }
                json(output, (ledger.item(row.id) ?: row).json().put("offset", ledger.length(row.id)))
                return
            }
            if (path.startsWith("/api/uploads/") && request.method == "PUT") {
                val id = path.substringAfterLast('/')
                val row = ledger.item(id) ?: throw HttpFailure(404, "传输不存在")
                if (row.direction != "IN" || row.peer != peer.id) throw HttpFailure(404, "传输不存在")
                synchronized(itemLocks.getOrPut(id) { Any() }) {
                    if (ledger.item(id)?.state in setOf("HELD", "CANCELLED"))
                        throw HttpFailure(409, "已在手机暂停，请在手机上继续")
                    val file = ledger.file(id)
                    val offset =
                        request.uri.query
                            ?.substringAfter("offset=", "")
                            ?.substringBefore('&')
                            ?.toLongOrNull() ?: -1
                    if (offset != file.length()) {
                        json(
                            output,
                            JSONObject().put("error", "断点已变化").put("expectedOffset", file.length()),
                            409,
                        )
                        return
                    }
                    if (
                        request.length !in 1..8L * 1024 * 1024 ||
                            request.length > row.total - offset
                    )
                        throw HttpFailure(400, "分块长度不正确")
                    if (
                        android.os.StatFs(ledger.root.path).availableBytes <
                            request.length + 1048576
                    )
                        throw HttpFailure(507, "手机存储空间不足，断点已保留")
                    ledger.progress(id, offset, "RECEIVING", "正在接收")
                    try {
                        FileOutputStream(file, true).use { destination ->
                            var remaining = request.length
                            val buffer = ByteArray(65536)
                            // A pause on the phone or a revoked browser stops the piece within 1 MiB.
                            var unchecked = Long.MAX_VALUE
                            while (remaining > 0) {
                                if (unchecked >= 1048576) {
                                    if (
                                        ledger.item(id)?.state in setOf("HELD", "CANCELLED") ||
                                            ledger.peers.value.none { it.id == peer.id }
                                    )
                                        throw IOException("传输已暂停")
                                    unchecked = 0
                                }
                                val n =
                                    input.read(
                                        buffer,
                                        0,
                                        minOf(buffer.size.toLong(), remaining).toInt(),
                                    )
                                if (n < 0) throw EOFException()
                                destination.write(buffer, 0, n)
                                remaining -= n
                                unchecked += n
                                lastActivity = System.currentTimeMillis()
                            }
                            destination.fd.sync()
                        }
                        if (
                            ledger.item(id) == null ||
                                ledger.item(id)?.state in setOf("HELD", "CANCELLED")
                        )
                            throw IOException("传输已暂停")
                        val received = file.length()
                        val complete = received == row.total
                        if (complete && LanLedger.hash(file) != row.sha256) {
                            ledger.progress(id, received, "FAILED", "校验未通过，请重新发送")
                            throw HttpFailure(409, "文件校验未通过")
                        }
                        if (complete) ledger.progress(id, received, "RECEIVING", "正在存入 下载/${LanLedger.PUBLIC_FOLDER}")
                        ledger.progress(
                            id,
                            received,
                            if (complete) "READY" else "PAUSED",
                            if (complete) receivedNote(id) else "断点已保存",
                        )
                        json(output, checkNotNull(ledger.item(id)).json().put("offset", received))
                    } catch (e: IOException) {
                        val current = ledger.item(id)
                        if (
                            current != null &&
                                current.state !in setOf("READY", "FAILED", "CANCELLED", "HELD")
                        )
                            ledger.progress(id, file.length(), "PAUSED", "连接中断，可继续发送")
                        throw e
                    }
                }
                return
            }
            if (path.startsWith("/download/") && request.method == "GET") {
                val id = path.substringAfterLast('/')
                val row = ledger.item(id) ?: throw HttpFailure(404, "文件不存在")
                if (
                    row.direction != "OUT" ||
                        row.state in setOf("ADDING", "FAILED", "CANCELLED", "HELD") ||
                        row.peer.isNotEmpty() && row.peer != peer.id
                )
                    throw HttpFailure(404, "文件不存在或已在手机暂停")
                val file = ledger.file(id)
                if (!file.isFile) throw HttpFailure(404, "文件已移除")
                var start = 0L
                var end = file.length() - 1
                val range = request.headers["range"]
                if (range != null) {
                    val match =
                        Regex("bytes=(\\d*)-(\\d*)").matchEntire(range)
                            ?: throw HttpFailure(416, "不支持的范围")
                    if (match.groupValues[1].isEmpty())
                        start = maxOf(0, file.length() - match.groupValues[2].toLong())
                    else {
                        start = match.groupValues[1].toLong()
                        if (match.groupValues[2].isNotEmpty())
                            end = minOf(end, match.groupValues[2].toLong())
                    }
                    if (start > end || start >= file.length()) throw HttpFailure(416, "范围已超出文件")
                }
                val extra =
                    mutableMapOf(
                        "Accept-Ranges" to "bytes",
                        "X-Content-SHA256" to row.sha256,
                        "Content-Disposition" to
                            "attachment; filename*=UTF-8''${URLEncoder.encode(row.name, "UTF-8").replace("+", "%20")}",
                    )
                if (range != null) extra["Content-Range"] = "bytes $start-$end/${file.length()}"
                headers(
                    output,
                    if (range == null) 200 else 206,
                    (end - start + 1).coerceAtLeast(0),
                    "application/octet-stream",
                    extra,
                )
                ledger.progress(id, start, "SENDING", "正在传输给 ${peer.name}")
                var sent = start
                try {
                    RandomAccessFile(file, "r").use { source ->
                        source.seek(start)
                        val buffer = ByteArray(65536)
                        while (sent <= end) {
                            if (ledger.item(id)?.state in setOf("HELD", "CANCELLED"))
                                throw IOException("传输已暂停")
                            val n =
                                source.read(
                                    buffer,
                                    0,
                                    minOf(buffer.size.toLong(), end - sent + 1).toInt(),
                                )
                            if (n < 0) throw EOFException()
                            output.write(buffer, 0, n)
                            sent += n
                            lastActivity = System.currentTimeMillis()
                        }
                    }
                    output.flush()
                    if (
                        ledger.item(id) == null ||
                            ledger.item(id)?.state in setOf("HELD", "CANCELLED")
                    )
                        throw IOException("传输已暂停")
                    ledger.progress(
                        id,
                        sent,
                        if (sent == file.length()) "SENT" else "PAUSED",
                        if (sent == file.length()) "已传输，可再次领取" else "已传输所选范围",
                    )
                } catch (e: IOException) {
                    if (ledger.item(id)?.state !in setOf(null, "HELD", "CANCELLED"))
                        ledger.progress(id, sent, "PAUSED", "连接中断，可按范围继续领取")
                    throw e
                }
                return
            }
            throw HttpFailure(404, "操作不存在")
        } catch (e: Exception) {
            if (!output.started)
                runCatching {
                    json(
                        output,
                        JSONObject().put("error", e.message ?: "传输未完成"),
                        (e as? HttpFailure)?.status ?: 400,
                    )
                }
        }
    }

    /** Streams [source] (with Range support) as a download named [name], or inline when [name] is null. */
    private fun sendFile(
        output: OutputStream,
        fields: Map<String, String>,
        source: FileInputStream,
        total: Long,
        type: String,
        name: String?,
    ) {
        val range = fields["range"]
        val match =
            range?.let { Regex("bytes=(\\d+)-(\\d*)").matchEntire(it) ?: throw HttpFailure(416, "范围不正确") }
        val start = match?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val end = match?.groupValues?.get(2)?.toLongOrNull()?.coerceAtMost(total - 1) ?: (total - 1)
        if (total <= 0 || start < 0 || start > end || start >= total) throw HttpFailure(416, "范围不正确")
        val extra = mutableMapOf("Accept-Ranges" to "bytes")
        if (name != null)
            extra["Content-Disposition"] =
                "attachment; filename*=UTF-8''" + URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        if (range != null) extra["Content-Range"] = "bytes $start-$end/$total"
        headers(output, if (range == null) 200 else 206, end - start + 1, type, extra)
        source.channel.position(start)
        val buffer = ByteArray(65536)
        var remaining = end - start + 1
        while (remaining > 0) {
            val n = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (n < 0) throw EOFException()
            output.write(buffer, 0, n)
            remaining -= n
            lastActivity = System.currentTimeMillis()
        }
        output.flush()
    }

    /**
     * Packs finished PDFs into one stored (uncompressed: the pages are JPEGs already) ZIP, so a browser gets a
     * single download instead of blocking a burst of them. Every id must be prepared first.
     */
    private fun libraryZip(peer: String, ids: JSONArray, library: LanDocumentLibrary): JSONObject {
        if (ids.length() !in 1..200) throw HttpFailure(400, "请选择 1 到 200 份文档")
        val now = System.currentTimeMillis()
        zips.entries.removeIf { (_, zip) ->
            (zip.peer == peer || now - zip.made > 3_600_000).also { if (it) zip.file.delete() }
        }
        val folder = File(context.cacheDir, "lan-zip").apply { mkdirs() }
        folder.listFiles()?.filter { file -> zips.values.none { it.file == file } }?.forEach { it.delete() }
        val token = LanLedger.randomToken()
        val file = File(folder, "$token.zip")
        val used = mutableSetOf<String>()
        try {
            java.util.zip.ZipOutputStream(BufferedOutputStream(FileOutputStream(file), 262144)).use { zip ->
                zip.setLevel(java.util.zip.Deflater.NO_COMPRESSION)
                for (i in 0 until ids.length()) {
                    val id = ids.getString(i)
                    if (library.prepare(id).getString("state") != "ready")
                        throw HttpFailure(409, "文档仍在生成，请稍后重试")
                    val base = library.name(id).replace('/', '_')
                    var entry = base
                    var copy = 2
                    while (!used.add(entry.lowercase())) entry = "${base.substringBeforeLast('.')} (${copy++}).pdf"
                    zip.putNextEntry(java.util.zip.ZipEntry(entry))
                    context.contentResolver.openInputStream(library.uri(id))?.use { it.copyTo(zip, 262144) }
                        ?: throw HttpFailure(404, "无法打开文档")
                    zip.closeEntry()
                    lastActivity = System.currentTimeMillis()
                }
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        val name = "PaperForge-${ids.length()}份文档.zip"
        zips[token] = LibraryZip(peer, file, name, now)
        return JSONObject().put("token", token).put("name", name).put("bytes", file.length())
    }

    /** Moves a verified upload to 下载/PaperForge where it can; says where the file now is. */
    private fun receivedNote(id: String): String =
        if (ledger.publish(id)) "已接收并核对，存入 下载/${LanLedger.PUBLIC_FOLDER}" else "已接收并核对"

    fun pause(id: String) {
        ledger.item(id)?.let {
            ledger.progress(
                id,
                if (it.direction == "IN") ledger.length(id) else it.bytes,
                "HELD",
                "已在手机暂停，副本与断点保留",
            )
        }
    }

    fun revoke(peer: String) {
        ledger.revoke(peer)
        connections.filterValues { it == peer }.keys.forEach { runCatching { it.close() } }
    }

    override fun close() {
        if (closed) return
        closed = true
        ticket.value = PairingTicket("", 0)
        socket.close()
        connections.keys.forEach { runCatching { it.close() } }
        pool.shutdownNow()
        zips.values.forEach { it.file.delete() }
        zips.clear()
        ledger.recoverActive()
    }
}
