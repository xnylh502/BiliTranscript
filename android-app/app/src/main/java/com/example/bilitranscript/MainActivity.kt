package com.example.bilitranscript

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.bilitranscript.theme.BiliTranscriptTheme
import com.example.bilitranscript.theme.P
import com.example.bilitranscript.theme.isDarkThemeActive
import kotlinx.coroutines.launch

/**
 * 单 Activity + Agent 全屏侧边抽屉导航：
 *  - 支持从 B站 / 抖音 / 小红书 / 快手分享链接直达提取
 *  - 支持从系统分享本地音频/视频文件离线转文字
 *  - 动态跟随浅色 / 深色 / OLED 纯黑状态栏与导航栏配色
 */
class MainActivity : ComponentActivity() {

    private var pendingTitle = ""
    private var pendingContent = ""
    private var pendingExt = "txt"
    private var pendingMime = "text/plain"

    private val sharedUrl = mutableStateOf<String?>(null)
    private val sharedMediaUri = mutableStateOf<Uri?>(null)

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) doDownload()
        else Toast.makeText(this, "需要存储权限才能保存文件", Toast.LENGTH_LONG).show()
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)) {
            startFloatingBallService()
        } else {
            Toast.makeText(this, "需要悬浮窗权限才能使用悬浮球", Toast.LENGTH_LONG).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // 无论是否授权通知，均继续启动悬浮球（仅影响通知栏进度显示）
        startFloatingBallWithOverlayCheck()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.init(this)
        enableEdgeToEdge()
        consumeIntent(intent)

        setContent {
            val vm: MainViewModel = viewModel()
            val settings by vm.settings.collectAsStateWithLifecycle()
            val dark = isDarkThemeActive(settings.resolvedThemeMode)

            LaunchedEffect(dark) {
                val barStyle = if (dark) SystemBarStyle.dark(AColor.TRANSPARENT)
                else SystemBarStyle.light(AColor.TRANSPARENT, AColor.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
            }

            BiliTranscriptTheme(themeMode = settings.resolvedThemeMode) {
                AppRoot(
                    vm = vm,
                    sharedUrl = sharedUrl,
                    sharedMediaUri = sharedMediaUri,
                    onConsumedSharedUrl = { sharedUrl.value = null },
                    onConsumedSharedMedia = { sharedMediaUri.value = null },
                    onRequestDownload = { title, content, ext, mime ->
                        pendingTitle = title
                        pendingContent = content
                        pendingExt = ext
                        pendingMime = mime
                        checkStorageAndDownload()
                    },
                    onLaunchFloatingBall = ::launchFloatingBall
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeIntent(intent)
    }

    private fun consumeIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val mime = intent.type.orEmpty()
                if (mime.startsWith("audio/") || mime.startsWith("video/")) {
                    IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let {
                        sharedMediaUri.value = it
                    }
                } else {
                    intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }?.let {
                        sharedUrl.value = it
                    }
                }
            }
            Intent.ACTION_VIEW -> {
                intent.dataString?.takeIf { it.isNotBlank() }?.let {
                    sharedUrl.value = it
                }
            }
        }
    }

    private fun checkStorageAndDownload() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED
            ) doDownload()
            else storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            doDownload()
        }
    }

    private fun doDownload() {
        TranscriptSaver.save(this, pendingTitle, pendingContent, pendingExt, pendingMime)
    }

    private fun launchFloatingBall() {
        if (FloatingBallService.isRunning.value) {
            val intent = Intent(this, FloatingBallService::class.java).setAction(FloatingBallService.ACTION_HIDE)
            startService(intent)
            Toast.makeText(this, "悬浮球已关闭", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startFloatingBallWithOverlayCheck()
        }
    }

    private fun startFloatingBallWithOverlayCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            overlayPermissionLauncher.launch(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        } else {
            startFloatingBallService()
        }
    }

    private fun startFloatingBallService() {
        val intent = Intent(this, FloatingBallService::class.java).setAction(FloatingBallService.ACTION_SHOW)
        ContextCompat.startForegroundService(this, intent)
        Toast.makeText(this, "悬浮球已启动", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun AppRoot(
    vm: MainViewModel,
    sharedUrl: State<String?>,
    sharedMediaUri: State<Uri?>,
    onConsumedSharedUrl: () -> Unit,
    onConsumedSharedMedia: () -> Unit,
    onRequestDownload: (String, String, String, String) -> Unit,
    onLaunchFloatingBall: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val composerFocus = remember { FocusRequester() }
    var page by rememberSaveable { mutableStateOf("home") }

    val toastUi by vm.toastUi.collectAsStateWithLifecycle()

    fun navigate(target: String) {
        page = target
        scope.launch { drawerState.close() }
    }

    LaunchedEffect(sharedUrl.value) {
        val url = sharedUrl.value
        if (!url.isNullOrBlank()) {
            page = "home"
            drawerState.close()
            vm.prefill(url, autoStart = true)
            onConsumedSharedUrl()
        }
    }

    LaunchedEffect(sharedMediaUri.value) {
        val uri = sharedMediaUri.value
        if (uri != null) {
            page = "home"
            drawerState.close()
            vm.extractLocalFile(uri)
            onConsumedSharedMedia()
        }
    }

    // 启动时检测剪贴板多平台链接（B站 / 抖音 / 小红书 / 快手）
    LaunchedEffect(Unit) {
        val clip = clipboardSupportedLink(context)
        if (clip != null && vm.videoUrl.value.isBlank() && vm.resultUi.value == null) {
            vm.prefill(clip, autoStart = false)
        }
    }

    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }
    BackHandler(enabled = page != "home" && !drawerState.isOpen) {
        page = "home"
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = page == "home" || drawerState.isOpen,
        scrimColor = Color.Transparent,
        drawerContent = {
            AgentDrawer(
                vm = vm,
                currentPage = page,
                onNavigate = ::navigate,
                onNewSession = {
                    vm.newSession()
                    navigate("home")
                    runCatching { composerFocus.requestFocus() }
                },
                onLaunchFloatingBall = {
                    scope.launch { drawerState.close() }
                    onLaunchFloatingBall()
                }
            )
        }
    ) {
        AppBackground {
            AnimatedContent(
                targetState = page,
                transitionSpec = {
                    if (targetState == "home") {
                        (fadeIn(tween(200)) + slideInHorizontally(tween(220)) { -it / 10 }) togetherWith
                            (fadeOut(tween(160)) + slideOutHorizontally(tween(200)) { it / 10 })
                    } else {
                        (fadeIn(tween(200)) + slideInHorizontally(tween(220)) { it / 10 }) togetherWith
                            (fadeOut(tween(160)) + slideOutHorizontally(tween(200)) { -it / 10 })
                    }
                },
                label = "pageTransition"
            ) { current ->
                when (current) {
                    "models" -> ModelStoreScreen(viewModel = vm, onBack = { page = "home" })
                    "history" -> HistoryScreen(
                        viewModel = vm,
                        onBack = { page = "home" },
                        onOpen = { rec ->
                            vm.openHistory(rec)
                            page = "home"
                        },
                        onReExtract = { rec ->
                            if (vm.reExtractFromHistory(rec)) page = "home"
                        }
                    )
                    "settings" -> SettingsScreen(
                        viewModel = vm,
                        onBack = { page = "home" },
                        onOpenModels = { page = "models" },
                        onLaunchFloatingBall = onLaunchFloatingBall
                    )
                    else -> HomeScreen(
                        viewModel = vm,
                        focusRequester = composerFocus,
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onOpenModels = { page = "models" },
                        onOpenHistory = { page = "history" },
                        onLaunchFloatingBall = onLaunchFloatingBall,
                        onRequestDownload = onRequestDownload
                    )
                }
            }

            ToastHost(
                message = toastUi.message,
                seq = toastUi.seq,
                bottomPadding = if (page == "home") 108.dp else 28.dp
            )
        }
    }
}

/** 全屏 Agent 侧边抽屉。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AgentDrawer(
    vm: MainViewModel,
    currentPage: String,
    onNavigate: (String) -> Unit,
    onNewSession: () -> Unit,
    onLaunchFloatingBall: () -> Unit
) {
    val history by vm.history.collectAsStateWithLifecycle()
    val statuses by vm.modelStatuses.collectAsStateWithLifecycle()
    val progress by vm.progressUi.collectAsStateWithLifecycle()
    val ballRunning by FloatingBallService.isRunning.collectAsStateWithLifecycle()

    val installedCount = remember(statuses) { statuses.count { it.installed } }

    Surface(color = P.sidebar, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp)
        ) {
            // 顶部品牌行
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(68.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WaveSpark(size = 24.dp, busy = progress.isLoading, color = P.brand)
                Spacer(Modifier.width(10.dp))
                Text(
                    "文案绫波",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = P.text,
                    modifier = Modifier.weight(1f)
                )
                PrimaryButton("新建", icon = Icons.Rounded.Add, onClick = onNewSession)
            }

            LazyColumn(Modifier.weight(1f)) {
                item(key = "nav-main") {
                    DrawerNavItem(
                        icon = Icons.Rounded.AutoAwesome,
                        label = "模型引擎库",
                        selected = currentPage == "models",
                        trailing = "$installedCount/${statuses.size}"
                    ) { onNavigate("models") }

                    DrawerNavItem(
                        icon = Icons.Rounded.History,
                        label = "历史文案",
                        selected = currentPage == "history",
                        trailing = if (history.isNotEmpty()) "${history.size}" else ""
                    ) { onNavigate("history") }

                    DrawerNavItem(
                        icon = Icons.Rounded.BubbleChart,
                        label = "桌面悬浮球",
                        selected = false,
                        trailing = if (ballRunning) "运行中" else ""
                    ) { onLaunchFloatingBall() }

                    DrawerNavItem(
                        icon = Icons.Rounded.Settings,
                        label = "设置",
                        selected = currentPage == "settings"
                    ) { onNavigate("settings") }

                    Box(
                        Modifier
                            .padding(vertical = 12.dp, horizontal = 6.dp)
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(P.border)
                    )
                }

                if (history.isNotEmpty()) {
                    item(key = "recent-header") {
                        Text(
                            "最近提取",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = P.text3,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }

                    items(history.take(15), key = { it.id }) { rec ->
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .combinedClickable(
                                        onClick = {
                                            vm.openHistory(rec)
                                            onNavigate("home")
                                        },
                                        onLongClick = { menu = true }
                                    )
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (rec.favorite) {
                                    LIcon(Icons.Rounded.Star, P.brand, 14.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    text = rec.title.ifBlank { "未命名文案" },
                                    fontSize = 14.sp,
                                    color = P.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${rec.wordCount}字",
                                    fontSize = 11.sp,
                                    color = P.text4,
                                    modifier = Modifier.padding(start = 8.dp)
                                )
                            }

                            DropdownMenu(
                                expanded = menu,
                                onDismissRequest = { menu = false },
                                containerColor = P.surface,
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                DropdownMenuItem(
                                    text = { Text("复制文案", color = P.text, fontSize = 14.sp) },
                                    leadingIcon = { LIcon(Icons.Rounded.ContentCopy, P.text2, 18.dp) },
                                    onClick = { menu = false; vm.copyText(rec.text) }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (rec.favorite) "取消收藏" else "收藏", color = P.text, fontSize = 14.sp) },
                                    leadingIcon = { LIcon(if (rec.favorite) Icons.Rounded.StarOutline else Icons.Rounded.Star, P.brand, 18.dp) },
                                    onClick = { menu = false; vm.toggleFavorite(rec.id) }
                                )
                                if (!rec.bvid.startsWith("local_") && !rec.bvid.startsWith("summary_")) {
                                    DropdownMenuItem(
                                        text = { Text("用当前模型重提", color = P.accent, fontSize = 14.sp) },
                                        leadingIcon = { LIcon(Icons.Rounded.Refresh, P.accent, 18.dp) },
                                        onClick = {
                                            menu = false
                                            if (vm.reExtractFromHistory(rec)) onNavigate("home")
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("删除", color = P.err, fontSize = 14.sp) },
                                    leadingIcon = { LIcon(Icons.Rounded.DeleteOutline, P.err, 18.dp) },
                                    onClick = { menu = false; vm.deleteHistory(rec.id) }
                                )
                            }
                        }
                    }
                }
            }

            // 底部版本与引擎信息
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (progress.engineReady) P.ok else P.warn)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${progress.engineName.substringBefore("（")} · v${BuildConfig.VERSION_NAME}",
                    fontSize = 12.sp,
                    color = P.text3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun DrawerNavItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    trailing: String = "",
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) P.selected else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LIcon(icon, if (selected) P.accent else P.text, 21.dp)
        Spacer(Modifier.width(14.dp))
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = P.text,
            modifier = Modifier.weight(1f)
        )
        if (trailing.isNotEmpty()) {
            Text(trailing, fontSize = 12.sp, color = P.text3)
        }
    }
}

private fun clipboardSupportedLink(context: Context): String? = try {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    val text = clip.getItemAt(0).coerceToText(context)?.toString() ?: return null
    if (BiliDownloader.looksLikeSupportedLink(text)) text else null
} catch (_: Exception) {
    null
}
