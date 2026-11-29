package cn.paperforge.network.lan

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import cn.paperforge.network.R
import java.net.NetworkInterface
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

object LanSession {
    val server = MutableStateFlow<LanHttpServer?>(null)
    val message = MutableStateFlow("")
    val copying = MutableStateFlow(0)
    /** Files received from a browser that the transfer screen has not shown yet: it opens a card for them. */
    val arrived = MutableStateFlow<List<String>>(emptyList())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(context: Context, port: Int, minutes: Int) {
        ContextCompat.startForegroundService(
            context,
            Intent(context, LanService::class.java)
                .putExtra("port", port)
                .putExtra("minutes", minutes),
        )
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, LanService::class.java))
    }

    fun addresses(): List<String> =
        runCatching {
                NetworkInterface.getNetworkInterfaces()
                    .toList()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.toList() }
                    .filter {
                        it is java.net.Inet4Address &&
                            !it.isLoopbackAddress &&
                            !it.isLinkLocalAddress
                    }
                    .map { it.hostAddress!! }
                    .distinct()
            }
            .getOrDefault(emptyList())
}

/** Explicit, visible sharing session; no receiver starts it automatically or after boot. */
class LanService : Service() {
    private var idle: Job? = null
    private var watch: Job? = null
    private lateinit var open: PendingIntent
    private lateinit var stop: PendingIntent

    private fun note(text: String, percent: Int? = null): Notification =
        Notification.Builder(this, "lan")
            .setSmallIcon(R.drawable.ic_brand_monochrome)
            .setContentTitle("PaperForge · 局域网传输")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply { if (percent != null) setProgress(100, percent, false) }
            .addAction(Notification.Action.Builder(null, "关闭传输", stop).build())
            .build()

    /**
     * Keeps the ongoing notification on what is happening ("正在接收 名称 37%") and says once when files have
     * arrived ("已收到 3 个文件"), so a PC→phone transfer is visible without opening the transfer screen.
     */
    private fun watchTransfers() {
        val manager = getSystemService(NotificationManager::class.java)
        // High importance: "已收到" pops up over whatever app is open. (A channel's importance cannot be raised once
        // created, so it is a new channel; the old default-importance one goes.)
        manager.deleteNotificationChannel("lan-done")
        manager.createNotificationChannel(
            NotificationChannel("lan-received", "收到电脑发来的文件", NotificationManager.IMPORTANCE_HIGH)
        )
        val downloads =
            PendingIntent.getActivity(
                this,
                3,
                Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val ledger = LanLedger.get(this)
        val known = ledger.items.value.filter { it.direction == "IN" && it.state == "READY" }.map { it.id }.toMutableSet()
        val arrived = mutableListOf<String>()
        var lastText = ""
        var lastAt = 0L
        var batchAt = 0L
        // A browser sends 1 MiB pieces, and the row is PAUSED between them: a row seen receiving in the last
        // few seconds still counts as receiving, so the notification does not flicker.
        val seen = HashMap<String, Long>()
        val lock = Any()
        fun refresh(rows: List<LanItem>) = synchronized(lock) {
            val now = System.currentTimeMillis()
            rows.filter { it.direction == "IN" && it.state == "RECEIVING" }.forEach { seen[it.id] = now }
            val receiving =
                rows.filter {
                    it.direction == "IN" && it.total > 0 &&
                        (it.state == "RECEIVING" || (it.state == "PAUSED" && now - (seen[it.id] ?: 0) < 5000))
                }
            val text: String
            val percent: Int?
            if (receiving.isEmpty()) {
                text = "已开启；点此管理文件，关闭后保留队列与断点"
                percent = null
            } else {
                val bytes = receiving.sumOf { it.bytes }
                val total = receiving.sumOf { it.total }
                percent = (bytes * 100 / total.coerceAtLeast(1)).toInt().coerceIn(0, 100)
                text =
                    "正在接收 ${receiving.first().name}" +
                        (if (receiving.size > 1) " 等 ${receiving.size} 个" else "") + " · $percent%"
            }
            if (text != lastText && (now - lastAt > 500 || percent == null)) {
                manager.notify(42, note(text, percent))
                lastText = text
                lastAt = now
            }
            val fresh = rows.filter { it.direction == "IN" && it.state == "READY" && it.id !in known }
            if (fresh.isNotEmpty()) {
                known += fresh.map { it.id }
                // Files of one send (within a minute of each other) share one notification.
                if (now - batchAt > 60_000) arrived.clear()
                batchAt = now
                arrived += fresh.map { it.name }
                val saved = fresh.all { it.saved.isNotEmpty() }
                LanSession.arrived.value = (LanSession.arrived.value + fresh.map { it.id }).takeLast(50)
                manager.notify(
                    43,
                    Notification.Builder(this@LanService, "lan-received")
                        .setSmallIcon(R.drawable.ic_brand_monochrome)
                        .setContentTitle(
                            if (arrived.size == 1) "已收到 ${arrived.first()}" else "已收到 ${arrived.size} 个文件"
                        )
                        .setContentText(
                            (if (saved) "已存入 下载/${LanLedger.PUBLIC_FOLDER}" else "已核对，点此查看") +
                                (if (arrived.size > 1) " · " + arrived.takeLast(3).joinToString("、") else "")
                        )
                        .setContentIntent(open)
                        .setAutoCancel(true)
                        .apply {
                            if (saved) addAction(Notification.Action.Builder(null, "在下载中查看", downloads).build())
                        }
                        .build(),
                )
            }
        }
        watch =
            LanSession.scope.launch {
                launch {
                    while (isActive) {
                        delay(2000)
                        refresh(ledger.items.value)
                    }
                }
                ledger.items.collect { refresh(it) }
            }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("lan", "局域网传输", NotificationManager.IMPORTANCE_LOW)
        )
        open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, LanActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        stop =
            PendingIntent.getService(
                this,
                1,
                Intent(this, LanService::class.java).setAction("STOP"),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val shown = note("已开启；点此管理文件，关闭后保留队列与断点")
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(42, shown, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(42, shown)
        if (LanSession.server.value == null) {
            try {
                val server = LanHttpServer(this, intent?.getIntExtra("port", 8787) ?: 8787)
                LanSession.server.value = server
                LanSession.message.value = ""
                watchTransfers()
                val minutes = intent?.getIntExtra("minutes", 30) ?: 30
                idle =
                    LanSession.scope.launch {
                        while (isActive) {
                            delay(15000)
                            if (
                                minutes > 0 &&
                                    System.currentTimeMillis() - server.lastActivity >
                                        minutes * 60000L
                            ) {
                                LanSession.message.value = "长时间没有连接，传输已关闭；队列与断点保留"
                                stopSelf()
                                break
                            }
                        }
                    }
            } catch (e: Exception) {
                LanSession.message.value = e.message ?: "无法开启传输，请换一个端口"
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        LanSession.message.value = "系统已结束本次后台传输时段，断点保留；可再次手动开启"
        stopSelf()
    }

    override fun onDestroy() {
        idle?.cancel()
        watch?.cancel()
        LanSession.server.value?.close()
        LanSession.server.value = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
