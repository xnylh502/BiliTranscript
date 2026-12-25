package com.example.bilitranscript

import android.animation.ValueAnimator
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*

/**
 * 悬浮球服务（v3 修复）：
 *  - 使用 ContextCompat.registerReceiver 修复 Android 7~12 (API < 33) 的 NoSuchMethodError 闪退
 *  - 移除 60fps 呼吸/旋转动画中的 windowManager.updateViewLayout IPC 刷屏，省电且流畅
 *  - 修复 BallTouchListener 拖拽松手后误触点击打开面板的 Bug
 *  - 防止重叠发起多个提取任务，支持在历史中保留时间轴
 *  - 品牌名统一更新为「文案绫波」
 */
class FloatingBallService : Service() {

    companion object {
        const val ACTION_SHOW = "SHOW_BALL"
        const val ACTION_HIDE = "HIDE_BALL"
        const val ACTION_RESULT = "RESULT_READY"
        const val EXTRA_TRANSCRIPT = "transcript"
        private const val NOTIF_CHANNEL = "floating_ball"
        private const val NOTIF_ID = 1001
    }

    private lateinit var windowManager: WindowManager
    private var ballView: View? = null
    private var panelView: View? = null
    private var resultView: View? = null
    private var monitorView: View? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var activeExtractJob: Job? = null

    private var breathAnimator: ValueAnimator? = null
    private var rotateAnimator: ValueAnimator? = null

    private var transcriptResult: String = ""
    private var transcriptTitle: String = "悬浮窗提取"
    private lateinit var notificationBuilder: NotificationCompat.Builder
    private lateinit var notificationManager: NotificationManager

    private val resultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_RESULT) {
                transcriptResult = intent.getStringExtra(EXTRA_TRANSCRIPT) ?: ""
                showResultView()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        startForegroundNotification()
        ContextCompat.registerReceiver(
            this,
            resultReceiver,
            IntentFilter(ACTION_RESULT),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        activeExtractJob?.cancel()
        removeAllViews()
        breathAnimator?.cancel()
        rotateAnimator?.cancel()
        scope.cancel()
        try { unregisterReceiver(resultReceiver) } catch (_: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> showBall()
            ACTION_HIDE -> {
                activeExtractJob?.cancel()
                removeAllViews()
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIF_CHANNEL,
                "文案绫波悬浮球",
                NotificationManager.IMPORTANCE_LOW
            )
            notificationManager.createNotificationChannel(channel)
        }

        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        notificationBuilder = NotificationCompat.Builder(this, NOTIF_CHANNEL)
            .setContentTitle("文案绫波")
            .setContentText("悬浮球运行中，轻点展开提取面板")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setProgress(100, 0, false)

        startForeground(NOTIF_ID, notificationBuilder.build())
    }

    private fun updateNotification(title: String, text: String, progress: Int = -1) {
        notificationBuilder.setContentTitle(title)
        notificationBuilder.setContentText(text)
        if (progress >= 0) {
            notificationBuilder.setProgress(100, progress, false)
        } else {
            notificationBuilder.setProgress(0, 0, false)
        }
        notificationManager.notify(NOTIF_ID, notificationBuilder.build())
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun showBall() {
        if (ballView != null) return

        val size = dpToPx(54)
        val params = WindowManager.LayoutParams(
            size,
            size,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dpToPx(16)
            y = dpToPx(300)
        }

        val innerGlyph = TextView(this).apply {
            text = "✦"
            textSize = 22f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
        }

        ballView = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                colors = intArrayOf(
                    0xFFD97757.toInt(),
                    0xFFC6613F.toInt()
                )
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = size * 0.65f
                setStroke(dpToPx(1), 0x44FFFFFF)
            }
            elevation = dpToPx(8).toFloat()
            addView(
                innerGlyph,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            setOnTouchListener(BallTouchListener(params) { showPanel() })
        }

        windowManager.addView(ballView, params)
        startBreathAnimation(innerGlyph)
    }

    private fun startBreathAnimation(target: View) {
        breathAnimator?.cancel()
        breathAnimator = ValueAnimator.ofFloat(0.88f, 1.12f).apply {
            duration = 1400
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { animator ->
                val scale = animator.animatedValue as Float
                target.scaleX = scale
                target.scaleY = scale
            }
            start()
        }
    }

    private fun startProcessingAnimation() {
        breathAnimator?.cancel()
        rotateAnimator?.cancel()
        val child = (ballView as? FrameLayout)?.getChildAt(0) ?: ballView ?: return
        child.scaleX = 1f
        child.scaleY = 1f

        rotateAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 1100
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { animator ->
                child.rotation = animator.animatedValue as Float
            }
            start()
        }
    }

    private fun stopProcessingAnimation() {
        rotateAnimator?.cancel()
        val child = (ballView as? FrameLayout)?.getChildAt(0) ?: ballView ?: return
        child.rotation = 0f
        startBreathAnimation(child)
    }

    private fun showPanel() {
        removePanel()
        removeResultView()
        removeMonitorView()

        val width = (resources.displayMetrics.widthPixels * 0.86).toInt()
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resources.displayMetrics.widthPixels - width) / 2
            y = dpToPx(180)
        }

        val inflater = LayoutInflater.from(this)
        panelView = inflater.inflate(R.layout.floating_panel, null).apply {
            findViewById<View>(R.id.dragHandle)?.setOnTouchListener(PanelDragListener(params, this))
            findViewById<View>(R.id.btnClose).setOnClickListener { removePanel() }
            val etUrl = findViewById<EditText>(R.id.etUrl)
            findViewById<View>(R.id.btnSubmit).setOnClickListener {
                val url = etUrl.text.toString().trim()
                if (url.isNotEmpty()) {
                    removePanel()
                    startBackgroundExtract(url)
                } else {
                    Toast.makeText(this@FloatingBallService, "请输入视频链接", Toast.LENGTH_SHORT).show()
                }
            }
        }

        windowManager.addView(panelView, params)
    }

    private fun showMonitorView(phase: String, percent: Int) {
        if (monitorView == null) {
            val width = dpToPx(190)
            val params = WindowManager.LayoutParams(
                width,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dpToPx(16)
                y = dpToPx(370)
            }

            monitorView = LayoutInflater.from(this).inflate(R.layout.floating_monitor, null).apply {
                setOnTouchListener(PanelDragListener(params, this))
            }
            windowManager.addView(monitorView, params)
        }

        monitorView?.let { v ->
            v.findViewById<ProgressBar>(R.id.progressBar)?.progress = percent
            v.findViewById<TextView>(R.id.tvMonitorPhase)?.text = phase
            v.findViewById<TextView>(R.id.tvMonitorPercent)?.text = "$percent%"
            v.visibility = View.VISIBLE
        }
    }

    private fun hideMonitorView() {
        monitorView?.visibility = View.GONE
    }

    private fun removeMonitorView() {
        monitorView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            monitorView = null
        }
    }

    private fun startBackgroundExtract(url: String) {
        if (activeExtractJob?.isActive == true) {
            Toast.makeText(this, "当前已有提取任务正在进行", Toast.LENGTH_SHORT).show()
            return
        }
        startProcessingAnimation()
        updateNotification("文案绫波", "正在提取文案…", 0)
        showMonitorView("解析中", 0)

        var lastUiUpdateMs = 0L
        activeExtractJob = scope.launch(Dispatchers.IO) {
            try {
                val ctx = this@FloatingBallService
                val pipeline = AppGraph.pipeline(ctx)

                val outcome = pipeline.extract(url) { fraction, phase ->
                    val now = System.currentTimeMillis()
                    if (fraction < 1f && now - lastUiUpdateMs < 180L) return@extract
                    lastUiUpdateMs = now
                    val percent = (fraction * 100).toInt().coerceIn(0, 100)
                    scope.launch(Dispatchers.Main) {
                        updateNotification("文案绫波", "$phase $percent%", percent)
                        showMonitorView(phase, percent)
                    }
                }

                if (AppGraph.settings(ctx).settings.value.saveHistory) {
                    val repo = AppGraph.history(ctx)
                    repo.add(
                        HistoryRecord(
                            id = repo.newId(),
                            bvid = outcome.bvid,
                            title = outcome.title,
                            text = outcome.text,
                            wordCount = outcome.wordCount,
                            durationSec = outcome.durationSec,
                            source = outcome.source.label,
                            createdAt = System.currentTimeMillis(),
                            segments = outcome.segments
                        )
                    )
                }

                transcriptTitle = outcome.title.ifBlank { "悬浮窗提取" }
                transcriptResult = outcome.text

                withContext(Dispatchers.Main) {
                    stopProcessingAnimation()
                    updateNotification("文案绫波", "提取完成！点击查看复制", 100)
                    hideMonitorView()
                    showResultView()
                }
            } catch (_: CancellationException) {
                withContext(Dispatchers.Main) {
                    stopProcessingAnimation()
                    hideMonitorView()
                    updateNotification("文案绫波", "悬浮球运行中", -1)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    stopProcessingAnimation()
                    updateNotification("文案绫波", "提取失败: ${e.message}", -1)
                    hideMonitorView()
                    Toast.makeText(this@FloatingBallService, "提取失败: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showResultView() {
        removePanel()
        removeResultView()

        val width = (resources.displayMetrics.widthPixels * 0.86).toInt()
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resources.displayMetrics.widthPixels - width) / 2
            y = dpToPx(180)
        }

        resultView = LayoutInflater.from(this).inflate(R.layout.floating_result, null).apply {
            findViewById<View>(R.id.dragHandle)?.setOnTouchListener(PanelDragListener(params, this))
            findViewById<TextView>(R.id.tvResult).text = transcriptResult
            findViewById<View>(R.id.btnCopy).setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("文案", transcriptResult))
                Toast.makeText(this@FloatingBallService, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
            }
            findViewById<View>(R.id.btnDownload).setOnClickListener {
                TranscriptSaver.save(this@FloatingBallService, transcriptTitle, transcriptResult)
            }
            findViewById<View>(R.id.btnCloseResult).setOnClickListener {
                removeResultView()
                updateNotification("文案绫波", "悬浮球运行中")
            }
        }

        windowManager.addView(resultView, params)
    }

    private fun removePanel() {
        panelView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            panelView = null
        }
    }

    private fun removeResultView() {
        resultView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            resultView = null
        }
    }

    private fun removeAllViews() {
        removePanel()
        removeResultView()
        removeMonitorView()
        ballView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
            ballView = null
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    /** 悬浮球拖拽 + 点击监听（拖拽松手不再误触点击）。 */
    inner class BallTouchListener(
        private val params: WindowManager.LayoutParams,
        private val onClick: () -> Unit
    ) : View.OnTouchListener {
        private var initX = 0
        private var initY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var moved = false
        private val touchSlop = dpToPx(8)

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop) {
                        moved = true
                    }
                    if (moved) {
                        params.x = initX + dx
                        params.y = initY + dy
                        try { windowManager.updateViewLayout(v, params) } catch (_: Exception) {}
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        v.performClick()
                        onClick()
                    } else {
                        val screenWidth = resources.displayMetrics.widthPixels
                        val centerX = params.x + v.width / 2
                        val targetX = if (centerX < screenWidth / 2) dpToPx(12) else screenWidth - v.width - dpToPx(12)
                        animateBallToEdge(v, params, targetX)
                    }
                    return true
                }
            }
            return false
        }

        private fun animateBallToEdge(v: View, params: WindowManager.LayoutParams, targetX: Int) {
            ValueAnimator.ofInt(params.x, targetX).apply {
                duration = 200
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener {
                    params.x = it.animatedValue as Int
                    try { windowManager.updateViewLayout(v, params) } catch (_: Exception) {}
                }
                start()
            }
        }
    }

    inner class PanelDragListener(
        private val params: WindowManager.LayoutParams,
        private val targetView: View
    ) : View.OnTouchListener {
        private var initX = 0
        private var initY = 0
        private var touchX = 0f
        private var touchY = 0f

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    params.x = initX + dx
                    params.y = initY + dy
                    try { windowManager.updateViewLayout(targetView, params) } catch (_: Exception) {}
                }
            }
            return true
        }
    }
}
