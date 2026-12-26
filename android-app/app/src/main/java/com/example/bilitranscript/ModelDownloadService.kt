package com.example.bilitranscript

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * 专用后台高速模型下载前台服务（`FOREGROUND_SERVICE_DATA_SYNC`）：
 *  - 解决切换到后台 / 锁屏后系统限制后台网络、触发 OEM 墓碑冻结导致下载卡死或龟速的问题
 *  - 下载期间自动持有 `PARTIAL_WAKE_LOCK` + `WifiLock`（高性能/低延迟模式），全部结束立即释放不耗电
 *  - 通知栏实时展示下载进度条、MB/s 速度、剩余时间、镜像源，并支持通知栏一键暂停（保留断点）
 */
class ModelDownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var progressMonitorJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        val specId = intent.getStringExtra(EXTRA_SPEC_ID).orEmpty()
        val autoSelect = intent.getBooleanExtra(EXTRA_AUTO_SELECT, true)

        when (action) {
            ACTION_START -> {
                if (specId.isBlank()) {
                    stopIfIdle()
                    return START_NOT_STICKY
                }
                val models = AppGraph.models(applicationContext)
                val spec = models.specById(specId)
                if (spec == null) {
                    stopIfIdle()
                    return START_NOT_STICKY
                }
                promoteToForeground(buildNotification("准备下载 ${spec.name}", "正在测速最优镜像通道…", 0, true, spec.id))
                acquireLocks()
                startProgressMonitor()

                if (jobs[spec.id]?.isActive != true) {
                    jobs[spec.id] = scope.launch {
                        try {
                            val ok = models.download(spec)
                            if (ok) {
                                if (autoSelect) {
                                    val settingsRepo = AppGraph.settings(applicationContext)
                                    settingsRepo.update { it.copy(selectedModelId = spec.id, useCloudModel = false) }
                                }
                                postResultNotification(
                                    title = "${spec.name} 下载完成",
                                    body = "模型已校验并就绪，返回 App 即可直接使用"
                                )
                            } else {
                                postResultNotification(
                                    title = "${spec.name} 下载未完成",
                                    body = "已保留断点分段，可打开 App 一键续传或更换网络重试"
                                )
                            }
                        } catch (_: CancellationException) {
                            Log.i(TAG, "前台下载服务：已暂停 ${spec.id}")
                        } finally {
                            jobs.remove(spec.id)
                            stopIfIdle()
                        }
                    }
                }
            }
            ACTION_CANCEL -> {
                if (specId.isNotBlank()) {
                    AppGraph.models(applicationContext).cancelDownload(specId)
                    jobs.remove(specId)?.cancel()
                } else {
                    jobs.keys.toList().forEach { id ->
                        AppGraph.models(applicationContext).cancelDownload(id)
                        jobs.remove(id)?.cancel()
                    }
                }
                stopIfIdle()
            }
        }
        return START_NOT_STICKY
    }

    private fun startProgressMonitor() {
        if (progressMonitorJob?.isActive == true) return
        progressMonitorJob = scope.launch {
            val models = AppGraph.models(applicationContext)
            val nm = getSystemService(NotificationManager::class.java)
            while (isActive) {
                delay(500)
                val active = models.statuses.value.filter { it.downloading }
                if (active.isEmpty()) continue
                val primary = active.first()
                val pct = (primary.progress * 100).toInt().coerceIn(0, 100)
                val stats = primary.stats
                val detail = if (stats != null) {
                    val spd = if (stats.bytesPerSec > 0) formatSpeed(stats.bytesPerSec) else "连接中…"
                    val eta = if (stats.etaSec > 0) "剩 ${formatEta(stats.etaSec)}" else ""
                    val extra = if (active.size > 1) "等 ${active.size} 个任务" else ""
                    listOf("$pct%", spd, eta, stats.mirror, extra).filter { it.isNotBlank() }.joinToString(" · ")
                } else {
                    "后台 8 路全速下载中 $pct%…"
                }
                val title = if (pct >= 99) "正在解压 ${primary.spec.name}…" else "高速下载 ${primary.spec.name}"
                nm?.notify(
                    NOTIF_ID,
                    buildNotification(
                        title = title,
                        content = detail,
                        progress = pct,
                        indeterminate = pct <= 0 || pct >= 99,
                        cancelSpecId = primary.spec.id
                    )
                )
            }
        }
    }

    private fun stopIfIdle() {
        if (jobs.values.any { it.isActive }) return
        progressMonitorJob?.cancel()
        progressMonitorJob = null
        releaseLocks()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        progressMonitorJob?.cancel()
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "启动前台下载通知失败（将继续后台协程）: ${e.message}")
        }
    }

    private fun acquireLocks() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BiliTranscript:ModelDownloadLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                // 最长 2 小时安全兜底，避免极端异常常驻耗电
                wakeLock?.acquire(2L * 60 * 60 * 1000)
            }
        } catch (e: Exception) {
            Log.w(TAG, "申请 WakeLock 失败: ${e.message}")
        }

        try {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "BiliTranscript:ModelDownloadWifi")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "申请 WifiLock 失败: ${e.message}")
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "模型后台高速下载",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持离线语音模型在后台及息屏状态下高速稳定下载"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(
        title: String,
        content: String,
        progress: Int,
        indeterminate: Boolean,
        cancelSpecId: String
    ): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = PendingIntent.getService(
            this,
            cancelSpecId.hashCode(),
            Intent(this, ModelDownloadService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_SPEC_ID, cancelSpecId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, indeterminate)
            .setContentIntent(openApp)
            .addAction(android.R.drawable.ic_media_pause, "暂停（保断点）", cancelIntent)
            .build()
    }

    private fun postResultNotification(title: String, body: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val openApp = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()
        nm.notify(RESULT_NOTIF_ID, n)
    }

    private fun formatSpeed(bps: Long): String = when {
        bps >= 1024 * 1024 -> "%.1f MB/s".format(bps / 1024.0 / 1024.0)
        bps >= 1024 -> "%.0f KB/s".format(bps / 1024.0)
        else -> "$bps B/s"
    }

    private fun formatEta(sec: Long): String = when {
        sec < 60 -> "${sec}秒"
        sec < 3600 -> "${sec / 60}分${sec % 60}秒"
        else -> "${sec / 3600}小时${(sec % 3600) / 60}分"
    }

    companion object {
        private const val TAG = "ModelDownloadService"
        private const val CHANNEL_ID = "model_download_channel"
        private const val NOTIF_ID = 2042
        private const val RESULT_NOTIF_ID = 2043

        const val ACTION_START = "com.example.bilitranscript.action.START_MODEL_DOWNLOAD"
        const val ACTION_CANCEL = "com.example.bilitranscript.action.CANCEL_MODEL_DOWNLOAD"
        const val EXTRA_SPEC_ID = "spec_id"
        const val EXTRA_AUTO_SELECT = "auto_select"

        /** 通过前台保活服务启动模型下载（切换后台/锁屏也能高速续传不断流）。 */
        fun enqueue(context: Context, specId: String, autoSelect: Boolean = true) {
            val intent = Intent(context, ModelDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SPEC_ID, specId)
                putExtra(EXTRA_AUTO_SELECT, autoSelect)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        /** 取消指定模型下载（保留已下载的 .part 分段）。 */
        fun cancel(context: Context, specId: String) {
            val intent = Intent(context, ModelDownloadService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_SPEC_ID, specId)
            }
            runCatching { context.startService(intent) }
        }
    }
}
