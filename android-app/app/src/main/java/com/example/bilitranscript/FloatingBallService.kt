package com.example.bilitranscript

import android.animation.ValueAnimator
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.bilitranscript.theme.AgentPalette
import com.example.bilitranscript.theme.DarkPalette
import com.example.bilitranscript.theme.LightPalette
import com.example.bilitranscript.theme.OledPalette
import com.example.bilitranscript.theme.PlatformColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * 悬浮球服务（v3.1 全面翻新）：
 *  - 与主应用统一的 Light / Dark / OLED 三态主题色板 + WaveSparkView 动态声波星标
 *  - 悬浮球支持安全区边界钳制、位置记忆、闲置微透明、旋转屏幕自适应
 *  - 输入面板：当前模型胶囊、剪贴板支持平台一键提取、粘贴/清空、点击外部收起、主界面/关闭快捷按钮
 *  - 进度浮窗：动态星标、实时阶段、已耗时计时器、圆角进度条、内联取消按钮
 *  - 结果面板：标题/平台/字数/时长/来源元信息、纯文本/时间轴双视图、动态高度上限（修复 ScrollView maxHeight 无效 Bug）、
 *    复制反馈、系统分享、内联 TXT/SRT/MD 多格式导出（避免悬浮窗内 PopupMenu 崩溃）
 *  - 通知栏动作：展开面板 / 取消任务 / 关闭悬浮球，并暴露 [isRunning] 供主界面实时显示运行状态
 */
class FloatingBallService : Service() {

    companion object {
        const val ACTION_SHOW = "SHOW_BALL"
        const val ACTION_HIDE = "HIDE_BALL"
        const val ACTION_OPEN_PANEL = "OPEN_PANEL"
        const val ACTION_CANCEL = "CANCEL_EXTRACT"
        const val ACTION_RESULT = "RESULT_READY"
        const val EXTRA_TRANSCRIPT = "transcript"

        private const val NOTIF_CHANNEL = "floating_ball"
        private const val NOTIF_ID = 1001
        private const val PREFS_NAME = "floating_ball_prefs"
        private const val KEY_BALL_X = "ball_x"
        private const val KEY_BALL_Y = "ball_y"
        private const val KEY_BALL_INIT = "ball_init"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }

    private data class FloatingColors(
        val bg: Int,
        val surface: Int,
        val subtle: Int,
        val selected: Int,
        val border: Int,
        val borderStrong: Int,
        val text: Int,
        val text2: Int,
        val text3: Int,
        val text4: Int,
        val brand: Int,
        val accent: Int,
        val onAccent: Int,
        val tintAccent: Int,
        val ok: Int,
        val tintOk: Int,
        val err: Int,
        val tintErr: Int,
        val track: Int,
        val ripple: Int
    )

    private lateinit var windowManager: WindowManager
    private lateinit var notificationManager: NotificationManager
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    private var ballView: View? = null
    private var ballParams: WindowManager.LayoutParams? = null
    private var ballSpark: WaveSparkView? = null
    private var panelView: View? = null
    private var resultView: View? = null
    private var monitorView: View? = null
    private var monitorParams: WindowManager.LayoutParams? = null

    private var activeExtractJob: Job? = null
    private var elapsedJob: Job? = null
    private var dimJob: Job? = null
    private var breathAnimator: ValueAnimator? = null
    private var extractStartedAtMs: Long = 0L

    private var lastOutcome: TranscriptOutcome? = null
    private var lastDraftUrl: String = ""
    private var lastErrorMessage: String? = null
    private var hasUnreadResult: Boolean = false
    private var showingTimelineInResult: Boolean = false

    private val resultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_RESULT) {
                val text = intent.getStringExtra(EXTRA_TRANSCRIPT).orEmpty()
                if (text.isNotBlank()) {
                    lastOutcome = TranscriptOutcome(
                        title = "文案提取结果",
                        bvid = "",
                        durationSec = 0,
                        text = text,
                        segments = emptyList(),
                        source = TranscriptSource.SENSEVOICE,
                        usedVocalSeparation = false,
                        platform = ""
                    )
                    hasUnreadResult = true
                    showResultView()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        _isRunning.value = true
        ensureNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("文案绫波", "悬浮球运行中，轻点展开提取面板", -1, extracting = false))
        ContextCompat.registerReceiver(
            this,
            resultReceiver,
            IntentFilter(ACTION_RESULT),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onDestroy() {
        _isRunning.value = false
        activeExtractJob?.cancel()
        elapsedJob?.cancel()
        dimJob?.cancel()
        breathAnimator?.cancel()
        removeAllViews()
        scope.cancel()
        try { unregisterReceiver(resultReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                stopServiceCleanly()
                return START_NOT_STICKY
            }
            ACTION_CANCEL -> {
                cancelActiveExtraction()
            }
            ACTION_OPEN_PANEL -> {
                showBall()
                when {
                    activeExtractJob?.isActive == true -> showMonitorView("提取中", 0)
                    hasUnreadResult && lastOutcome != null -> showResultView()
                    else -> showPanel()
                }
            }
            else -> showBall()
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val b = ballView
        val bp = ballParams
        if (b != null && bp != null) {
            clampParamsToScreen(bp, b.width.takeIf { it > 0 } ?: dpToPx(52), b.height.takeIf { it > 0 } ?: dpToPx(52))
            snapXToEdge(bp, b.width.takeIf { it > 0 } ?: dpToPx(52))
            safeUpdateLayout(b, bp)
            saveBallPosition(bp.x, bp.y)
        }
        if (panelView != null) showPanel()
        if (resultView != null && lastOutcome != null) showResultView()
        val m = monitorView
        val mp = monitorParams
        if (m != null && mp != null) {
            clampParamsToScreen(mp, m.width.takeIf { it > 0 } ?: dpToPx(244), m.height.takeIf { it > 0 } ?: dpToPx(78))
            safeUpdateLayout(m, mp)
        }
    }

    private fun stopServiceCleanly() {
        _isRunning.value = false
        activeExtractJob?.cancel()
        elapsedJob?.cancel()
        dimJob?.cancel()
        removeAllViews()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // =========================================================================
    // 主题与 Drawable 工具（实时读取 Light / Dark / OLED 色板）
    // =========================================================================

    private fun currentColors(): FloatingColors {
        val mode = AppGraph.settings(this).settings.value.resolvedThemeMode
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val palette: AgentPalette = when (mode) {
            ThemeMode.LIGHT -> LightPalette
            ThemeMode.DARK -> DarkPalette
            ThemeMode.OLED -> OledPalette
            ThemeMode.SYSTEM -> if (night) DarkPalette else LightPalette
        }
        val surface = if (palette.dark) {
            Color.argb(242, Color.red(palette.surface.toArgb()), Color.green(palette.surface.toArgb()), Color.blue(palette.surface.toArgb()))
        } else {
            Color.argb(246, Color.red(palette.surface.toArgb()), Color.green(palette.surface.toArgb()), Color.blue(palette.surface.toArgb()))
        }
        return FloatingColors(
            bg = palette.bg.toArgb(),
            surface = surface,
            subtle = palette.subtle.toArgb(),
            selected = palette.selected.toArgb(),
            border = palette.border.toArgb(),
            borderStrong = palette.borderStrong.toArgb(),
            text = palette.text.toArgb(),
            text2 = palette.text2.toArgb(),
            text3 = palette.text3.toArgb(),
            text4 = palette.text4.toArgb(),
            brand = palette.brand.toArgb(),
            accent = palette.accent.toArgb(),
            onAccent = palette.onAccent.toArgb(),
            tintAccent = palette.tintAccent.toArgb(),
            ok = palette.ok.toArgb(),
            tintOk = palette.tintOk.toArgb(),
            err = palette.err.toArgb(),
            tintErr = palette.tintErr.toArgb(),
            track = palette.track.toArgb(),
            ripple = palette.hover.toArgb()
        )
    }

    private fun roundedBg(fill: Int, radiusDp: Float, strokeColor: Int = 0, strokeWidthDp: Float = 0f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPxF(radiusDp)
            setColor(fill)
            if (strokeColor != 0 && strokeWidthDp > 0f) {
                setStroke(dpToPxF(strokeWidthDp).toInt().coerceAtLeast(1), strokeColor)
            }
        }

    private fun ripplePill(fill: Int, rippleColor: Int, radiusDp: Float, strokeColor: Int = 0, strokeWidthDp: Float = 0f): RippleDrawable {
        val content = roundedBg(fill, radiusDp, strokeColor, strokeWidthDp)
        val mask = roundedBg(Color.WHITE, radiusDp)
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    private fun progressDrawable(trackColor: Int, fillColor: Int): LayerDrawable {
        val bg = roundedBg(trackColor, 3f)
        val fg = ClipDrawable(roundedBg(fillColor, 3f), Gravity.START, ClipDrawable.HORIZONTAL)
        return LayerDrawable(arrayOf(bg, fg)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }
    }

    private fun currentEngineShortLabel(): String {
        val s = AppGraph.settings(this).settings.value
        if (s.useCloudModel) return "Cloud"
        val spec = AppGraph.models(this).resolveUsable(s.selectedModelId)
        val name = spec.name.substringBefore("（").substringBefore("(").trim()
        return if (spec.engine == AsrEngine.COHERE && s.cohereCleanMode) "$name · Clean" else name
    }

    // =========================================================================
    // 通知栏
    // =========================================================================

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIF_CHANNEL,
                "文案绫波悬浮球",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "控制桌面悬浮球与后台提取进度"
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val i = Intent(this, FloatingBallService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(
        title: String,
        text: String,
        progress: Int,
        extracting: Boolean
    ): android.app.Notification {
        val openAppPi = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, NOTIF_CHANNEL)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setColor(0xFFD97757.toInt())
            .setContentIntent(servicePendingIntent(ACTION_OPEN_PANEL, 11))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(
                android.R.drawable.ic_menu_view,
                if (hasUnreadResult && !extracting) "查看结果" else "展开面板",
                servicePendingIntent(ACTION_OPEN_PANEL, 12)
            )

        if (extracting) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "取消",
                servicePendingIntent(ACTION_CANCEL, 13)
            )
        } else {
            builder.addAction(
                android.R.drawable.ic_menu_revert,
                "主界面",
                openAppPi
            )
        }
        builder.addAction(
            android.R.drawable.ic_delete,
            "关闭",
            servicePendingIntent(ACTION_HIDE, 14)
        )

        if (progress >= 0) {
            builder.setProgress(100, progress.coerceIn(0, 100), false)
        } else {
            builder.setProgress(0, 0, false)
        }
        return builder.build()
    }

    private fun updateNotification(title: String, text: String, progress: Int = -1, extracting: Boolean = false) {
        try {
            notificationManager.notify(NOTIF_ID, buildNotification(title, text, progress, extracting))
        } catch (_: SecurityException) {
            // Android 13+ 未授通知权限时忽略
        }
    }

    // =========================================================================
    // 悬浮球本体
    // =========================================================================

    private fun showBall() {
        if (ballView != null) {
            wakeBallAlpha()
            return
        }

        val size = dpToPx(52)
        val screenW = resources.displayMetrics.widthPixels
        val defaultX = screenW - size - dpToPx(12)
        val defaultY = (resources.displayMetrics.heightPixels * 0.42f).toInt()
        val initX = if (prefs.getBoolean(KEY_BALL_INIT, false)) prefs.getInt(KEY_BALL_X, defaultX) else defaultX
        val initY = if (prefs.getBoolean(KEY_BALL_INIT, false)) prefs.getInt(KEY_BALL_Y, defaultY) else defaultY

        val params = WindowManager.LayoutParams(
            size,
            size,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initX
            y = initY
        }
        clampParamsToScreen(params, size, size)
        snapXToEdge(params, size)

        val spark = WaveSparkView(this).apply {
            setSparkColor(Color.WHITE)
        }
        ballSpark = spark

        val root = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                colors = intArrayOf(0xFFD97757.toInt(), 0xFFC6613F.toInt())
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = size * 0.7f
                setStroke(dpToPx(1), 0x55FFFFFF)
            }
            elevation = dpToPx(8).toFloat()
            val iconSize = dpToPx(28)
            addView(
                spark,
                FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER)
            )
            setOnTouchListener(BallTouchListener(params) { onBallTapped() })
        }

        ballView = root
        ballParams = params
        if (safeAddView(root, params)) {
            startIdleBreath(spark)
            scheduleBallDim()
        } else {
            ballView = null
            ballParams = null
            ballSpark = null
            Toast.makeText(this, "悬浮窗权限未授予，无法显示悬浮球", Toast.LENGTH_SHORT).show()
            stopServiceCleanly()
        }
    }

    private fun onBallTapped() {
        wakeBallAlpha()
        when {
            panelView != null -> removePanel()
            resultView != null -> removeResultView()
            hasUnreadResult && lastOutcome != null -> showResultView()
            else -> showPanel()
        }
    }

    private fun wakeBallAlpha() {
        dimJob?.cancel()
        ballView?.animate()?.alpha(1f)?.setDuration(140)?.start()
    }

    private fun scheduleBallDim() {
        dimJob?.cancel()
        if (activeExtractJob?.isActive == true || panelView != null || resultView != null) return
        dimJob = scope.launch {
            delay(3200L)
            ballView?.animate()?.alpha(0.76f)?.setDuration(320)?.start()
        }
    }

    private fun startIdleBreath(target: View) {
        breathAnimator?.cancel()
        breathAnimator = ValueAnimator.ofFloat(0.92f, 1.07f).apply {
            duration = 1700L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val s = anim.animatedValue as Float
                target.scaleX = s
                target.scaleY = s
            }
            start()
        }
    }

    private fun setBallBusy(busy: Boolean) {
        val spark = ballSpark ?: return
        if (busy) {
            breathAnimator?.cancel()
            spark.scaleX = 1f
            spark.scaleY = 1f
            spark.setBusy(true)
            wakeBallAlpha()
        } else {
            spark.setBusy(false)
            startIdleBreath(spark)
            scheduleBallDim()
        }
    }

    private fun saveBallPosition(x: Int, y: Int) {
        prefs.edit()
            .putBoolean(KEY_BALL_INIT, true)
            .putInt(KEY_BALL_X, x)
            .putInt(KEY_BALL_Y, y)
            .apply()
    }

    // =========================================================================
    // 输入面板
    // =========================================================================

    private fun showPanel() {
        removePanel()
        removeResultView()
        wakeBallAlpha()

        val c = currentColors()
        val width = (resources.displayMetrics.widthPixels * 0.88f).toInt().coerceAtMost(dpToPx(380))
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resources.displayMetrics.widthPixels - width) / 2
            y = (resources.displayMetrics.heightPixels * 0.22f).toInt().coerceAtLeast(safeTopInset() + dpToPx(24))
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        val view = LayoutInflater.from(this).inflate(R.layout.floating_panel, null)
        applyPanelTheme(view, c)

        view.findViewById<View>(R.id.dragHandle)?.setOnTouchListener(PanelDragListener(params, view))
        view.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                removePanel()
                true
            } else {
                false
            }
        }

        val etUrl = view.findViewById<EditText>(R.id.etUrl)
        val tvError = view.findViewById<TextView>(R.id.tvPanelError)
        val clipBanner = view.findViewById<View>(R.id.clipBanner)
        val tvClipTitle = view.findViewById<TextView>(R.id.tvClipTitle)
        val tvClipUrl = view.findViewById<TextView>(R.id.tvClipUrl)

        if (lastDraftUrl.isNotBlank()) {
            etUrl.setText(lastDraftUrl)
            etUrl.setSelection(lastDraftUrl.length)
        }
        if (!lastErrorMessage.isNullOrBlank()) {
            tvError.text = lastErrorMessage
            tvError.visibility = View.VISIBLE
        }

        view.findViewById<TextView>(R.id.tvEngineBadge)?.text = currentEngineShortLabel()
        view.findViewById<View>(R.id.btnOpenApp)?.setOnClickListener {
            removePanel()
            openMainActivity()
        }
        view.findViewById<View>(R.id.btnHideBall)?.setOnClickListener {
            stopServiceCleanly()
        }
        view.findViewById<View>(R.id.btnClose)?.setOnClickListener {
            removePanel()
        }
        view.findViewById<View>(R.id.btnPaste)?.setOnClickListener {
            val clip = readClipboardText()
            if (!clip.isNullOrBlank()) {
                etUrl.setText(clip)
                etUrl.setSelection(clip.length)
                lastDraftUrl = clip
                tvError.visibility = View.GONE
            } else {
                Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show()
            }
        }
        view.findViewById<View>(R.id.btnClearUrl)?.setOnClickListener {
            etUrl.setText("")
            lastDraftUrl = ""
            lastErrorMessage = null
            tvError.visibility = View.GONE
        }
        view.findViewById<View>(R.id.btnSubmit)?.setOnClickListener {
            val url = etUrl.text.toString().trim()
            if (url.isNotEmpty()) {
                lastDraftUrl = url
                lastErrorMessage = null
                removePanel()
                startBackgroundExtract(url)
            } else {
                Toast.makeText(this, "请先粘贴视频链接", Toast.LENGTH_SHORT).show()
            }
        }

        panelView = view
        if (safeAddView(view, params)) {
            // 窗口获得焦点后读取剪贴板，兼容 Android 10+ 剪贴板访问策略
            view.post {
                val clip = readClipboardText()
                if (!clip.isNullOrBlank() && BiliDownloader.looksLikeSupportedLink(clip)) {
                    val platform = BiliDownloader.detectPlatform(clip).ifBlank { "视频" }
                    tvClipTitle.text = "检测到剪贴板 $platform 链接"
                    tvClipUrl.text = clip.trim()
                    clipBanner.visibility = View.VISIBLE
                    clipBanner.setOnClickListener {
                        lastDraftUrl = clip.trim()
                        lastErrorMessage = null
                        removePanel()
                        startBackgroundExtract(clip.trim())
                    }
                    view.findViewById<View>(R.id.btnClipExtract)?.setOnClickListener {
                        lastDraftUrl = clip.trim()
                        lastErrorMessage = null
                        removePanel()
                        startBackgroundExtract(clip.trim())
                    }
                }
            }
        } else {
            panelView = null
        }
    }

    private fun applyPanelTheme(view: View, c: FloatingColors) {
        view.background = roundedBg(c.surface, 22f, c.borderStrong, 1f)
        view.elevation = dpToPx(14).toFloat()
        view.findViewById<View>(R.id.dragIndicator)?.background = roundedBg(c.borderStrong, 2f)
        view.findViewById<WaveSparkView>(R.id.panelSpark)?.apply {
            setSparkColor(c.brand)
            setBusy(false)
        }
        view.findViewById<TextView>(R.id.tvPanelTitle)?.setTextColor(c.text)
        view.findViewById<TextView>(R.id.tvEngineBadge)?.apply {
            setTextColor(c.accent)
            background = roundedBg(c.tintAccent, 8f)
        }
        view.findViewById<TextView>(R.id.btnOpenApp)?.apply {
            setTextColor(c.text2)
            background = ripplePill(c.subtle, c.ripple, 99f, c.border, 1f)
        }
        view.findViewById<TextView>(R.id.btnHideBall)?.apply {
            setTextColor(c.err)
            background = ripplePill(c.tintErr, c.ripple, 99f)
        }
        view.findViewById<TextView>(R.id.btnClose)?.apply {
            setTextColor(c.text3)
            background = ripplePill(Color.TRANSPARENT, c.ripple, 99f)
        }
        view.findViewById<View>(R.id.clipBanner)?.background =
            ripplePill(c.tintAccent, c.ripple, 14f, Color.argb(90, Color.red(c.accent), Color.green(c.accent), Color.blue(c.accent)), 1f)
        view.findViewById<TextView>(R.id.tvClipTitle)?.setTextColor(c.accent)
        view.findViewById<TextView>(R.id.tvClipUrl)?.setTextColor(c.text2)
        view.findViewById<TextView>(R.id.btnClipExtract)?.apply {
            setTextColor(c.onAccent)
            background = roundedBg(c.accent, 99f)
        }
        view.findViewById<EditText>(R.id.etUrl)?.apply {
            setTextColor(c.text)
            setHintTextColor(c.text4)
            background = roundedBg(c.subtle, 14f, c.borderStrong, 1f)
        }
        view.findViewById<TextView>(R.id.btnPaste)?.apply {
            setTextColor(c.accent)
            background = ripplePill(c.tintAccent, c.ripple, 99f)
        }
        view.findViewById<TextView>(R.id.btnClearUrl)?.apply {
            setTextColor(c.text2)
            background = ripplePill(c.subtle, c.ripple, 99f, c.border, 1f)
        }
        view.findViewById<TextView>(R.id.tvSupportedPlatforms)?.setTextColor(c.text4)
        view.findViewById<TextView>(R.id.tvPanelError)?.apply {
            setTextColor(c.err)
            background = roundedBg(c.tintErr, 12f)
        }
        view.findViewById<TextView>(R.id.btnSubmit)?.apply {
            setTextColor(c.onAccent)
            background = ripplePill(c.accent, 0x33FFFFFF, 99f)
        }
    }

    // =========================================================================
    // 实时进度浮窗
    // =========================================================================

    private fun showMonitorView(phase: String, percent: Int) {
        val c = currentColors()
        if (monitorView == null) {
            val width = dpToPx(248).coerceAtMost((resources.displayMetrics.widthPixels * 0.84f).toInt())
            val params = WindowManager.LayoutParams(
                width,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                val baseY = (ballParams?.y ?: dpToPx(300)) + dpToPx(60)
                x = (resources.displayMetrics.widthPixels - width) / 2
                y = baseY
            }
            clampParamsToScreen(params, width, dpToPx(86))

            val view = LayoutInflater.from(this).inflate(R.layout.floating_monitor, null).apply {
                setOnTouchListener(PanelDragListener(params, this))
                findViewById<View>(R.id.btnCancelMonitor)?.setOnClickListener {
                    cancelActiveExtraction()
                }
            }
            applyMonitorTheme(view, c)
            monitorView = view
            monitorParams = params
            if (!safeAddView(view, params)) {
                monitorView = null
                monitorParams = null
                return
            }
        }

        monitorView?.let { v ->
            v.findViewById<ProgressBar>(R.id.progressBar)?.progress = percent.coerceIn(0, 100)
            v.findViewById<TextView>(R.id.tvMonitorPhase)?.text = phase
            v.findViewById<TextView>(R.id.tvMonitorPercent)?.text = "${percent.coerceIn(0, 100)}%"
            v.findViewById<WaveSparkView>(R.id.monitorSpark)?.setBusy(true)
            v.visibility = View.VISIBLE
        }
    }

    private fun applyMonitorTheme(view: View, c: FloatingColors) {
        view.background = roundedBg(c.surface, 18f, c.borderStrong, 1f)
        view.elevation = dpToPx(12).toFloat()
        view.findViewById<View>(R.id.dragIndicator)?.background = roundedBg(c.borderStrong, 2f)
        view.findViewById<WaveSparkView>(R.id.monitorSpark)?.setSparkColor(c.brand)
        view.findViewById<TextView>(R.id.tvMonitorPhase)?.setTextColor(c.text)
        view.findViewById<TextView>(R.id.tvMonitorElapsed)?.setTextColor(c.text3)
        view.findViewById<TextView>(R.id.tvMonitorPercent)?.setTextColor(c.accent)
        view.findViewById<TextView>(R.id.btnCancelMonitor)?.apply {
            setTextColor(c.err)
            background = ripplePill(c.tintErr, c.ripple, 99f)
        }
        view.findViewById<ProgressBar>(R.id.progressBar)?.progressDrawable = progressDrawable(c.track, c.accent)
    }

    private fun startElapsedTicker() {
        elapsedJob?.cancel()
        elapsedJob = scope.launch {
            while (isActive) {
                val sec = ((System.currentTimeMillis() - extractStartedAtMs) / 1000L).coerceAtLeast(0L)
                monitorView?.findViewById<TextView>(R.id.tvMonitorElapsed)?.text =
                    "已耗时 %02d:%02d".format(sec / 60, sec % 60)
                delay(500L)
            }
        }
    }

    private fun stopElapsedTicker() {
        elapsedJob?.cancel()
        elapsedJob = null
    }

    private fun removeMonitorView() {
        stopElapsedTicker()
        monitorView?.let {
            it.findViewById<WaveSparkView>(R.id.monitorSpark)?.setBusy(false)
            safeRemoveView(it)
            monitorView = null
            monitorParams = null
        }
    }

    // =========================================================================
    // 后台提取与取消
    // =========================================================================

    private fun cancelActiveExtraction() {
        if (activeExtractJob?.isActive == true) {
            activeExtractJob?.cancel()
            activeExtractJob = null
            removeMonitorView()
            setBallBusy(false)
            updateNotification("文案绫波", "已取消提取 · 轻点悬浮球重试", -1, extracting = false)
            Toast.makeText(this, "已取消提取", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startBackgroundExtract(url: String) {
        if (activeExtractJob?.isActive == true) {
            Toast.makeText(this, "当前已有提取任务正在进行", Toast.LENGTH_SHORT).show()
            return
        }
        hasUnreadResult = false
        lastErrorMessage = null
        extractStartedAtMs = System.currentTimeMillis()
        setBallBusy(true)
        updateNotification("文案绫波", "正在解析链接…", 0, extracting = true)
        showMonitorView("解析链接", 0)
        startElapsedTicker()

        var lastUiUpdateMs = 0L
        activeExtractJob = scope.launch(Dispatchers.IO) {
            try {
                val ctx = this@FloatingBallService
                val pipeline = AppGraph.pipeline(ctx)
                val settings = AppGraph.settings(ctx).settings.value

                val outcome = pipeline.extract(url) { fraction, phase ->
                    val now = System.currentTimeMillis()
                    if (fraction < 1f && now - lastUiUpdateMs < 180L) return@extract
                    lastUiUpdateMs = now
                    val percent = (fraction * 100).toInt().coerceIn(0, 100)
                    scope.launch(Dispatchers.Main) {
                        if (activeExtractJob?.isActive == true) {
                            updateNotification("文案绫波", "$phase $percent%", percent, extracting = true)
                            showMonitorView(phase, percent)
                        }
                    }
                }

                if (settings.saveHistory) {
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

                lastOutcome = outcome
                lastDraftUrl = ""
                hasUnreadResult = true

                withContext(Dispatchers.Main) {
                    activeExtractJob = null
                    removeMonitorView()
                    setBallBusy(false)
                    if (settings.autoCopy && outcome.text.isNotBlank()) {
                        copyToClipboard(outcome.text)
                        Toast.makeText(ctx, "提取完成，已自动复制", Toast.LENGTH_SHORT).show()
                    }
                    updateNotification("文案绫波", "提取完成（${outcome.wordCount} 字）· 点击查看", -1, extracting = false)
                    showResultView()
                }
            } catch (_: CancellationException) {
                withContext(Dispatchers.Main) {
                    activeExtractJob = null
                    removeMonitorView()
                    setBallBusy(false)
                    updateNotification("文案绫波", "悬浮球运行中", -1, extracting = false)
                }
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                withContext(Dispatchers.Main) {
                    activeExtractJob = null
                    lastErrorMessage = "提取失败：$msg"
                    removeMonitorView()
                    setBallBusy(false)
                    updateNotification("文案绫波", "提取失败：$msg", -1, extracting = false)
                    showPanel()
                }
            }
        }
    }

    // =========================================================================
    // 结果工作台面板
    // =========================================================================

    private fun showResultView() {
        val outcome = lastOutcome ?: return
        removePanel()
        removeResultView()
        hasUnreadResult = false
        wakeBallAlpha()

        val c = currentColors()
        val width = (resources.displayMetrics.widthPixels * 0.90f).toInt().coerceAtMost(dpToPx(400))
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resources.displayMetrics.widthPixels - width) / 2
            y = (resources.displayMetrics.heightPixels * 0.16f).toInt().coerceAtLeast(safeTopInset() + dpToPx(20))
        }

        val view = LayoutInflater.from(this).inflate(R.layout.floating_result, null)
        val hasTimeline = outcome.segments.isNotEmpty()
        showingTimelineInResult = false

        applyResultTheme(view, c, outcome, showingTimeline = false)

        view.findViewById<View>(R.id.dragHandle)?.setOnTouchListener(PanelDragListener(params, view))
        view.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                removeResultView()
                true
            } else {
                false
            }
        }

        val title = outcome.title.ifBlank { "悬浮窗提取" }
        val tvTitle = view.findViewById<TextView>(R.id.tvResultTitle)
        val tvMeta = view.findViewById<TextView>(R.id.tvResultMeta)
        val tvPlatform = view.findViewById<TextView>(R.id.tvPlatformBadge)
        val tvResult = view.findViewById<TextView>(R.id.tvResult)
        val scroll = view.findViewById<ScrollView>(R.id.resultScroll)
        val viewModeRow = view.findViewById<View>(R.id.viewModeRow)
        val tabPlain = view.findViewById<TextView>(R.id.tabPlainText)
        val tabTimeline = view.findViewById<TextView>(R.id.tabTimeline)
        val exportBar = view.findViewById<View>(R.id.exportBar)
        val btnCopy = view.findViewById<TextView>(R.id.btnCopy)
        val btnDownload = view.findViewById<TextView>(R.id.btnDownload)
        val btnExportSrt = view.findViewById<TextView>(R.id.btnExportSrt)

        // 修复 Android ScrollView 忽略 android:maxHeight 的问题：按屏幕高度动态设置上限
        val maxScrollPx = (resources.displayMetrics.heightPixels * 0.36f).toInt().coerceIn(dpToPx(150), dpToPx(320))
        scroll.layoutParams = scroll.layoutParams.apply { height = maxScrollPx }

        tvTitle.text = title
        val metaParts = buildList {
            add("${outcome.wordCount} 字")
            if (outcome.durationSec > 0) add(formatDuration(outcome.durationSec))
            add(outcome.source.label)
            if (outcome.elapsedMs > 0) add("%.1fs".format(outcome.elapsedMs / 1000.0))
        }
        tvMeta.text = metaParts.joinToString(" · ")

        if (outcome.platform.isNotBlank()) {
            val platColor = PlatformColors[outcome.platform]?.toArgb() ?: c.accent
            tvPlatform.text = outcome.platform
            tvPlatform.setTextColor(platColor)
            tvPlatform.background = roundedBg(
                Color.argb(32, Color.red(platColor), Color.green(platColor), Color.blue(platColor)),
                8f
            )
            tvPlatform.visibility = View.VISIBLE
        }

        fun displayedText(): String =
            if (showingTimelineInResult && hasTimeline) SrtExporter.toTimestampedText(outcome.segments)
            else outcome.text

        fun refreshTabStyles() {
            tvResult.text = displayedText()
            scroll.scrollTo(0, 0)
            tabPlain.setTextColor(if (!showingTimelineInResult) c.text else c.text3)
            tabPlain.background = if (!showingTimelineInResult) roundedBg(c.surface, 8f, c.border, 1f) else null
            tabTimeline.setTextColor(if (showingTimelineInResult) c.text else c.text3)
            tabTimeline.background = if (showingTimelineInResult) roundedBg(c.surface, 8f, c.border, 1f) else null
        }

        if (hasTimeline) {
            viewModeRow.visibility = View.VISIBLE
            tabPlain.setOnClickListener {
                if (showingTimelineInResult) {
                    showingTimelineInResult = false
                    refreshTabStyles()
                }
            }
            tabTimeline.setOnClickListener {
                if (!showingTimelineInResult) {
                    showingTimelineInResult = true
                    refreshTabStyles()
                }
            }
        }
        refreshTabStyles()

        view.findViewById<View>(R.id.btnNewExtract)?.setOnClickListener {
            showPanel()
        }
        view.findViewById<View>(R.id.btnResultOpenApp)?.setOnClickListener {
            removeResultView()
            openMainActivity()
        }
        view.findViewById<View>(R.id.btnCloseResult)?.setOnClickListener {
            removeResultView()
            updateNotification("文案绫波", "悬浮球运行中", -1, extracting = false)
        }
        btnCopy.setOnClickListener {
            copyToClipboard(displayedText())
            btnCopy.text = "已复制 ✓"
            btnCopy.postDelayed({
                if (resultView === view) btnCopy.text = "复制"
            }, 1600L)
        }
        view.findViewById<View>(R.id.btnShare)?.setOnClickListener {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "【$title】\n\n${displayedText()}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(Intent.createChooser(shareIntent, "分享文案").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        btnExportSrt.visibility = if (hasTimeline) View.VISIBLE else View.GONE
        btnDownload.setOnClickListener {
            val show = exportBar.visibility != View.VISIBLE
            exportBar.visibility = if (show) View.VISIBLE else View.GONE
            btnDownload.text = if (show) "收起导出" else "导出"
        }
        view.findViewById<View>(R.id.btnExportTxt)?.setOnClickListener {
            TranscriptSaver.save(this, title, outcome.text, "txt", "text/plain")
            exportBar.visibility = View.GONE
            btnDownload.text = "导出"
        }
        btnExportSrt.setOnClickListener {
            TranscriptSaver.save(this, title, SrtExporter.toSrt(outcome.segments), "srt", "application/x-subrip")
            exportBar.visibility = View.GONE
            btnDownload.text = "导出"
        }
        view.findViewById<View>(R.id.btnExportMd)?.setOnClickListener {
            val md = SrtExporter.toMarkdown(title, outcome.source.label, outcome.text, outcome.segments)
            TranscriptSaver.save(this, title, md, "md", "text/markdown")
            exportBar.visibility = View.GONE
            btnDownload.text = "导出"
        }

        resultView = view
        if (!safeAddView(view, params)) {
            resultView = null
        }
    }

    private fun applyResultTheme(view: View, c: FloatingColors, outcome: TranscriptOutcome, showingTimeline: Boolean) {
        view.background = roundedBg(c.surface, 22f, c.borderStrong, 1f)
        view.elevation = dpToPx(14).toFloat()
        view.findViewById<View>(R.id.dragIndicator)?.background = roundedBg(c.borderStrong, 2f)
        view.findViewById<TextView>(R.id.tvResultBadge)?.apply {
            setTextColor(c.ok)
            background = roundedBg(c.tintOk, 8f)
        }
        view.findViewById<TextView>(R.id.btnNewExtract)?.apply {
            setTextColor(c.accent)
            background = ripplePill(c.tintAccent, c.ripple, 99f)
        }
        view.findViewById<TextView>(R.id.btnResultOpenApp)?.apply {
            setTextColor(c.text2)
            background = ripplePill(c.subtle, c.ripple, 99f, c.border, 1f)
        }
        view.findViewById<TextView>(R.id.btnCloseResult)?.apply {
            setTextColor(c.text3)
            background = ripplePill(Color.TRANSPARENT, c.ripple, 99f)
        }
        view.findViewById<TextView>(R.id.tvResultTitle)?.setTextColor(c.text)
        view.findViewById<TextView>(R.id.tvResultMeta)?.setTextColor(c.text3)
        view.findViewById<View>(R.id.viewModeRow)?.background = roundedBg(c.subtle, 10f)
        view.findViewById<ScrollView>(R.id.resultScroll)?.background = roundedBg(c.subtle, 14f, c.border, 1f)
        view.findViewById<TextView>(R.id.tvResult)?.setTextColor(c.text)
        listOf(R.id.btnExportTxt, R.id.btnExportSrt, R.id.btnExportMd).forEach { id ->
            view.findViewById<TextView>(id)?.apply {
                setTextColor(c.text2)
                background = ripplePill(c.subtle, c.ripple, 10f, c.borderStrong, 1f)
            }
        }
        view.findViewById<TextView>(R.id.btnCopy)?.apply {
            setTextColor(c.onAccent)
            background = ripplePill(c.accent, 0x33FFFFFF, 99f)
        }
        view.findViewById<TextView>(R.id.btnShare)?.apply {
            setTextColor(c.text)
            background = ripplePill(c.subtle, c.ripple, 99f, c.borderStrong, 1f)
        }
        view.findViewById<TextView>(R.id.btnDownload)?.apply {
            setTextColor(c.text)
            background = ripplePill(c.subtle, c.ripple, 99f, c.borderStrong, 1f)
        }
    }

    // =========================================================================
    // 窗口安全管理与坐标钳制
    // =========================================================================

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun safeTopInset(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return runCatching {
                windowManager.currentWindowMetrics.windowInsets
                    .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
                    .top
            }.getOrDefault(dpToPx(28))
        }
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else dpToPx(24)
    }

    private fun safeBottomInset(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return runCatching {
                windowManager.currentWindowMetrics.windowInsets
                    .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
                    .bottom
            }.getOrDefault(dpToPx(24))
        }
        val resId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else dpToPx(20)
    }

    private fun clampParamsToScreen(params: WindowManager.LayoutParams, viewW: Int, viewH: Int) {
        val dm = resources.displayMetrics
        val minX = dpToPx(8)
        val maxX = (dm.widthPixels - viewW - dpToPx(8)).coerceAtLeast(minX)
        val minY = safeTopInset() + dpToPx(8)
        val maxY = (dm.heightPixels - safeBottomInset() - viewH - dpToPx(8)).coerceAtLeast(minY)
        params.x = params.x.coerceIn(minX, maxX)
        params.y = params.y.coerceIn(minY, maxY)
    }

    private fun snapXToEdge(params: WindowManager.LayoutParams, viewW: Int) {
        val screenW = resources.displayMetrics.widthPixels
        val margin = dpToPx(12)
        val centerX = params.x + viewW / 2
        params.x = if (centerX < screenW / 2) margin else (screenW - viewW - margin).coerceAtLeast(margin)
    }

    private fun safeAddView(view: View, params: WindowManager.LayoutParams): Boolean = try {
        windowManager.addView(view, params)
        true
    } catch (_: Exception) {
        false
    }

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        try { windowManager.updateViewLayout(view, params) } catch (_: Exception) {}
    }

    private fun safeRemoveView(view: View) {
        try { windowManager.removeView(view) } catch (_: Exception) {}
    }

    private fun removePanel() {
        panelView?.let {
            safeRemoveView(it)
            panelView = null
        }
        scheduleBallDim()
    }

    private fun removeResultView() {
        resultView?.let {
            safeRemoveView(it)
            resultView = null
        }
        scheduleBallDim()
    }

    private fun removeAllViews() {
        removePanel()
        removeResultView()
        removeMonitorView()
        ballView?.let {
            safeRemoveView(it)
            ballView = null
            ballParams = null
            ballSpark = null
        }
    }

    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(intent)
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("文案", text))
    }

    private fun readClipboardText(): String? = try {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        clip.getItemAt(0).coerceToText(this)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    private fun formatDuration(totalSec: Int): String {
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()
    private fun dpToPxF(dp: Float): Float = dp * resources.displayMetrics.density

    // =========================================================================
    // 触摸拖拽（支持边界钳制与位置记忆）
    // =========================================================================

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
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    wakeBallAlpha()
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
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                    }
                    if (moved) {
                        params.x = initX + dx
                        params.y = initY + dy
                        clampParamsToScreen(params, v.width.takeIf { it > 0 } ?: dpToPx(52), v.height.takeIf { it > 0 } ?: dpToPx(52))
                        safeUpdateLayout(v, params)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!moved && event.actionMasked == MotionEvent.ACTION_UP) {
                        v.performClick()
                        onClick()
                    } else if (moved) {
                        val vw = v.width.takeIf { it > 0 } ?: dpToPx(52)
                        val vh = v.height.takeIf { it > 0 } ?: dpToPx(52)
                        clampParamsToScreen(params, vw, vh)
                        val targetX = if (params.x + vw / 2 < resources.displayMetrics.widthPixels / 2) {
                            dpToPx(12)
                        } else {
                            (resources.displayMetrics.widthPixels - vw - dpToPx(12)).coerceAtLeast(dpToPx(12))
                        }
                        animateBallToEdge(v, params, targetX)
                        saveBallPosition(targetX, params.y)
                        scheduleBallDim()
                    }
                    return true
                }
            }
            return false
        }

        private fun animateBallToEdge(v: View, params: WindowManager.LayoutParams, targetX: Int) {
            ValueAnimator.ofInt(params.x, targetX).apply {
                duration = 190L
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener {
                    params.x = it.animatedValue as Int
                    safeUpdateLayout(v, params)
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
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    clampParamsToScreen(
                        params,
                        targetView.width.takeIf { it > 0 } ?: dpToPx(240),
                        targetView.height.takeIf { it > 0 } ?: dpToPx(80)
                    )
                    safeUpdateLayout(targetView, params)
                }
            }
            return true
        }
    }
}
