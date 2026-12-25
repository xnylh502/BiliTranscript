package com.example.bilitranscript

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bilitranscript.theme.P
import kotlinx.coroutines.delay

/**
 * Agent 风格首页：
 *  - 极简顶栏：抽屉菜单 + 实时引擎状态胶囊（点击快切模型/选项）+ 新建/历史入口
 *  - 静默更新提示条（有新 Release 时出现，不弹窗打扰）
 *  - 主画布平滑切换：温暖问候欢迎态 ↔ Agent 分步执行时间线 ↔ 纯文本/时间轴双视图工作台
 *  - 底部悬浮圆角 Composer：一键粘贴提取 / 本地音视频转写 / 模型选项胶囊 / 实时停止按钮
 */
@Composable
fun HomeScreen(
    viewModel: MainViewModel,
    focusRequester: FocusRequester,
    onOpenDrawer: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenHistory: () -> Unit,
    onLaunchFloatingBall: () -> Unit,
    onRequestDownload: (title: String, content: String, ext: String, mime: String) -> Unit
) {
    val progress by viewModel.progressUi.collectAsStateWithLifecycle()
    val result by viewModel.resultUi.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val statuses by viewModel.modelStatuses.collectAsStateWithLifecycle()
    val updateUi by viewModel.updateUi.collectAsStateWithLifecycle()

    var showOptionsSheet by remember { mutableStateOf(false) }

    val pickLocalMedia = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.extractLocalFile(uri)
    }

    val openLocalPicker = {
        pickLocalMedia.launch(arrayOf("audio/*", "video/*"))
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // ---- 1. 极简顶栏 ----
        HomeTopBar(
            progress = progress,
            hasResult = result != null,
            onOpenDrawer = onOpenDrawer,
            onTapEngine = { showOptionsSheet = true },
            onNewOrHistory = {
                if (result != null) viewModel.newSession() else onOpenHistory()
            }
        )

        // ---- 2. 非打扰应用更新提示条 ----
        AnimatedVisibility(
            visible = updateUi.showBanner,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            updateUi.release?.let { rel ->
                Row(
                    modifier = Modifier
                        .padding(horizontal = 14.dp, vertical = 2.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(P.tintAccent)
                        .clickable { viewModel.openUpdateDialog() }
                        .padding(start = 13.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WaveSpark(size = 16.dp, color = P.accent)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "发现新版本 v${rel.version} · 点击查看并更新",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = P.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    RoundIcon(
                        icon = Icons.Rounded.Close,
                        onClick = { viewModel.dismissUpdateBanner() },
                        size = 34.dp,
                        iconSize = 16.dp,
                        tint = P.accent
                    )
                }
            }
        }

        // ---- 3. 中央工作区（平滑过渡：欢迎态 / 执行态 / 结果工作台）----
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val modeKey = when {
                progress.isLoading -> "loading"
                result != null -> "result"
                else -> "welcome"
            }

            AnimatedContent(
                targetState = modeKey,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
                label = "homeWorkspace"
            ) { state ->
                when (state) {
                    "loading" -> AgentExecutionPane(
                        progress = progress,
                        onCancel = viewModel::cancelExtraction
                    )
                    "result" -> result?.let { r ->
                        TranscriptWorkspacePane(
                            result = r,
                            onCopyAll = viewModel::copyToClipboard,
                            onCopySegment = { seg ->
                                viewModel.copyText(seg.text, "已复制该句")
                            },
                            onCopyTimestamped = {
                                viewModel.copyText(SrtExporter.toTimestampedText(r.segments), "已复制带时间轴文案")
                            },
                            onShare = viewModel::shareTranscript,
                            onExportTxt = {
                                onRequestDownload(r.title.ifBlank { "文案" }, r.transcript, "txt", "text/plain")
                            },
                            onExportSrt = {
                                onRequestDownload(r.title.ifBlank { "字幕" }, SrtExporter.toSrt(r.segments), "srt", "application/x-subrip")
                            },
                            onExportMd = {
                                onRequestDownload(
                                    r.title.ifBlank { "文案" },
                                    SrtExporter.toMarkdown(r.title, r.sourceLabel, r.transcript, r.segments),
                                    "md",
                                    "text/markdown"
                                )
                            },
                            onClear = viewModel::newSession
                        )
                    }
                    else -> WelcomeCanvas(
                        viewModel = viewModel,
                        error = progress.error,
                        cohereInstalled = statuses.firstOrNull { it.spec.id == ModelManager.COHERE_2_NANO.id }?.installed == true,
                        onPickLocal = openLocalPicker,
                        onOpenModels = onOpenModels
                    )
                }
            }
        }

        // ---- 4. 底部悬浮 Agent Composer ----
        AgentComposer(
            viewModel = viewModel,
            focusRequester = focusRequester,
            settings = settings,
            progress = progress,
            onOpenOptions = { showOptionsSheet = true },
            onOpenModels = onOpenModels,
            onPickLocal = openLocalPicker,
            onLaunchFloatingBall = onLaunchFloatingBall
        )
    }

    // ---- 快捷引擎与提取选项底部面板 ----
    if (showOptionsSheet) {
        QuickOptionsSheet(
            viewModel = viewModel,
            settings = settings,
            statuses = statuses,
            onDismiss = { showOptionsSheet = false },
            onOpenModelStore = {
                showOptionsSheet = false
                onOpenModels()
            }
        )
    }

    // ---- 应用内更新弹窗 ----
    if (updateUi.showDialog && updateUi.release != null) {
        AppUpdateDialog(
            updateUi = updateUi,
            onDismiss = viewModel::closeUpdateDialog,
            onDownload = viewModel::downloadAndInstallUpdate,
            onCancel = viewModel::cancelUpdateDownload
        )
    }
}

@Composable
private fun HomeTopBar(
    progress: ProgressUi,
    hasResult: Boolean,
    onOpenDrawer: () -> Unit,
    onTapEngine: () -> Unit,
    onNewOrHistory: () -> Unit
) {
    val shortEngine = remember(progress.engineName) {
        progress.engineName.substringBefore("（").substringBefore("(").trim().ifBlank { "SenseVoice" }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RoundIcon(Icons.Rounded.Menu, onOpenDrawer, size = 44.dp, iconSize = 24.dp, tint = P.text)

        Spacer(Modifier.weight(1f))

        // 中央引擎状态胶囊：轻点即可快切模型与提取参数
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(P.surface)
                .border(1.dp, P.border, CircleShape)
                .clickable(onClick = onTapEngine)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (progress.engineReady) P.ok else P.warn)
            )
            Text(
                text = if (progress.engineReady) shortEngine else "加载模型…",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = P.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (progress.engineReady && progress.providerLabel.isNotBlank()) {
                Text(
                    text = progress.providerLabel.substringAfter("·").trim(),
                    fontSize = 10.sp,
                    color = P.text3,
                    fontWeight = FontWeight.Medium
                )
            }
            LIcon(Icons.Rounded.KeyboardArrowDown, P.text3, 15.dp)
        }

        Spacer(Modifier.weight(1f))

        RoundIcon(
            icon = if (hasResult) Icons.Rounded.Add else Icons.Rounded.History,
            onClick = onNewOrHistory,
            size = 44.dp,
            iconSize = 22.dp,
            tint = P.text
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WelcomeCanvas(
    viewModel: MainViewModel,
    error: String?,
    cohereInstalled: Boolean,
    onPickLocal: () -> Unit,
    onOpenModels: () -> Unit
) {
    val ctx = LocalContext.current
    val greeting = remember { Greetings.pick() }
    val clipLink = remember { readClipboardText(ctx).takeIf { BiliDownloader.looksLikeSupportedLink(it) } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        WaveSpark(size = 52.dp, busy = false, color = P.brand)
        Spacer(Modifier.height(18.dp))
        Text(
            text = greeting,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            color = P.text,
            textAlign = TextAlign.Center,
            lineHeight = 30.sp
        )
        Text(
            text = "端侧离线 AI 听写 · 隐私零上传",
            fontSize = 13.sp,
            color = P.text3,
            modifier = Modifier.padding(top = 6.dp)
        )

        Spacer(Modifier.height(22.dp))

        // 支持平台点阵标签
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("B站", "抖音", "小红书", "快手", "本地文件").forEach { p ->
                PlatformTag(p)
            }
        }

        Spacer(Modifier.height(24.dp))

        // 快捷动作胶囊组
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (clipLink != null) {
                val plat = BiliDownloader.detectPlatform(clipLink)
                CardBox(
                    containerColor = P.tintAccent,
                    borderColor = P.accent.copy(alpha = 0.35f),
                    radius = 16.dp,
                    padding = 13.dp,
                    onClick = { viewModel.extractTranscript(clipLink) }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LIcon(Icons.Rounded.ContentPaste, P.accent, 19.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("检测到剪贴板 $plat 链接", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = P.accent)
                            Text(clipLink.trim(), fontSize = 11.sp, color = P.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TagPill("立即提取", P.accent, P.onAccent)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CardBox(
                    modifier = Modifier.weight(1f),
                    radius = 16.dp,
                    padding = 13.dp,
                    onClick = onPickLocal
                ) {
                    LIcon(Icons.Rounded.AudioFile, P.info, 20.dp)
                    Spacer(Modifier.height(8.dp))
                    Text("本地音视频转文字", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                    Text("MP3 / M4A / MP4 离线识别", fontSize = 11.sp, color = P.text3, modifier = Modifier.padding(top = 2.dp))
                }

                CardBox(
                    modifier = Modifier.weight(1f),
                    radius = 16.dp,
                    padding = 13.dp,
                    onClick = onOpenModels
                ) {
                    LIcon(Icons.Rounded.AutoAwesome, P.brand, 20.dp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (cohereInstalled) "模型引擎库" else "Cohere 2 Nano",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = P.text
                    )
                    Text(
                        if (cohereInstalled) "切换离线模型与后端" else "450M 旗舰新模型 · 去安装",
                        fontSize = 11.sp,
                        color = if (cohereInstalled) P.text3 else P.accent,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        }

        // 错误展示卡片
        AnimatedVisibility(visible = error != null) {
            CardBox(
                modifier = Modifier.padding(top = 14.dp),
                containerColor = P.tintErr,
                borderColor = P.err.copy(alpha = 0.35f),
                radius = 14.dp,
                padding = 13.dp
            ) {
                Text(
                    text = error ?: "",
                    fontSize = 13.sp,
                    color = P.err,
                    lineHeight = 19.sp
                )
            }
        }
    }
}

/** 分步执行进度卡片（含实时耗时计时器与即时取消）。 */
@Composable
private fun AgentExecutionPane(
    progress: ProgressUi,
    onCancel: () -> Unit
) {
    var elapsedSec by remember(progress.startedAtMs) { mutableLongStateOf(0L) }
    LaunchedEffect(progress.startedAtMs, progress.isLoading) {
        if (!progress.isLoading || progress.startedAtMs <= 0L) return@LaunchedEffect
        while (true) {
            elapsedSec = ((System.currentTimeMillis() - progress.startedAtMs) / 1000L).coerceAtLeast(0L)
            delay(500)
        }
    }

    val activeStep = when {
        progress.progress < 0.20f -> 0
        progress.progress < 0.50f -> 1
        progress.progress < 0.66f -> 2
        else -> 3
    }
    val steps = listOf(
        "解析链接与视频元数据",
        "获取官方字幕或下载音频流",
        "16kHz PCM 解码与 VAD / 降噪",
        "端侧 AI 模型离线听写 (${progress.engineName.substringBefore("（")})"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.Center
    ) {
        CardBox(radius = 22.dp, padding = 20.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                WaveSpark(size = 30.dp, busy = true, color = P.brand)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = progress.phase.ifBlank { "处理中…" },
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = P.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "端侧推理中 · 已耗时 %02d:%02d".format(elapsedSec / 60, elapsedSec % 60),
                        fontSize = 12.sp,
                        color = P.text3,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Text(
                    text = "${(progress.progress * 100).toInt()}%",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = P.accent
                )
            }

            Spacer(Modifier.height(16.dp))
            ProgressLine(progress = progress.progress, color = P.accent, indeterminate = true, height = 6.dp)
            Spacer(Modifier.height(18.dp))

            // Agent 工具步骤清单
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                steps.forEachIndexed { idx, label ->
                    val done = idx < activeStep
                    val current = idx == activeStep
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        when {
                            done -> LIcon(Icons.Rounded.CheckCircle, P.ok, 17.dp)
                            current -> WaveSpark(size = 17.dp, busy = true, color = P.accent)
                            else -> LIcon(Icons.Rounded.RadioButtonUnchecked, P.text4, 17.dp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                            color = when {
                                done -> P.text2
                                current -> P.text
                                else -> P.text4
                            }
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlineButton(
                    text = "取消提取",
                    icon = Icons.Rounded.Stop,
                    color = P.err,
                    borderColor = P.err.copy(alpha = 0.35f),
                    onClick = onCancel
                )
            }
        }
    }
}

/** 富文案结果工作台（纯文本 / 时间轴双视图 + 关键词搜索高亮 + TXT/SRT/MD 导出）。 */
@Composable
private fun TranscriptWorkspacePane(
    result: ResultUi,
    onCopyAll: () -> Unit,
    onCopySegment: (TranscriptSegment) -> Unit,
    onCopyTimestamped: () -> Unit,
    onShare: () -> Unit,
    onExportTxt: () -> Unit,
    onExportSrt: () -> Unit,
    onExportMd: () -> Unit,
    onClear: () -> Unit
) {
    var timelineMode by remember(result.bvid) { mutableStateOf(false) }
    var searchOpen by remember(result.bvid) { mutableStateOf(false) }
    var query by remember(result.bvid) { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CardBox(radius = 20.dp, padding = 16.dp) {
            // 标题 + 关闭
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = result.title.ifBlank { "提取文案" },
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = P.text,
                        lineHeight = 23.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        modifier = Modifier.padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (result.platform.isNotBlank()) PlatformTag(result.platform)
                        result.sourceLabel?.let { TagPill(it, P.tintAccent, P.accent) }
                    }
                    val meta = buildList {
                        add("${result.wordCount} 字")
                        add("约 ${result.estReadMinutes} 分钟阅读")
                        if (result.elapsedMs > 0) add("耗时 %.1fs".format(result.elapsedMs / 1000.0))
                    }.joinToString(" · ")
                    Text(meta, fontSize = 12.sp, color = P.text3, modifier = Modifier.padding(top = 6.dp))
                }
                RoundIcon(Icons.Rounded.Close, onClear, size = 34.dp, iconSize = 18.dp, tint = P.text3)
            }

            Spacer(Modifier.height(12.dp))

            // 视图切换（纯文本 / 时间轴）+ 文内搜索
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (result.hasTimeline) {
                    SegmentedChoice(
                        options = listOf(false to "纯文本", true to "时间轴 (${result.segments.size})"),
                        selected = timelineMode
                    ) { timelineMode = it }
                } else {
                    TagPill("全文视图", P.subtle, P.text2)
                }
                Spacer(Modifier.weight(1f))
                RoundIcon(
                    icon = Icons.Rounded.Search,
                    onClick = {
                        searchOpen = !searchOpen
                        if (!searchOpen) query = ""
                    },
                    style = if (searchOpen) "soft" else "ghost",
                    size = 36.dp,
                    iconSize = 19.dp,
                    tint = if (searchOpen) P.accent else P.text2
                )
            }

            AnimatedVisibility(visible = searchOpen) {
                Column(Modifier.padding(top = 10.dp)) {
                    AgentTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = "在文案中搜索关键词…",
                        singleLine = true
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // 正文展示区（支持高亮与点击单句复制）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(P.bg)
                    .border(1.dp, P.border, RoundedCornerShape(14.dp))
            ) {
                if (timelineMode && result.hasTimeline) {
                    val filteredSegs = remember(result.segments, query) {
                        if (query.isBlank()) result.segments
                        else result.segments.filter { it.text.contains(query, ignoreCase = true) }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (filteredSegs.isEmpty()) {
                            Text("没有匹配「$query」的语句", fontSize = 13.sp, color = P.text3, modifier = Modifier.padding(12.dp))
                        } else {
                            filteredSegs.forEach { seg ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onCopySegment(seg) }
                                        .padding(horizontal = 8.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        text = SrtExporter.shortTimestamp(seg.startMs),
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Medium,
                                        color = P.accent,
                                        modifier = Modifier.padding(top = 3.dp, end = 10.dp)
                                    )
                                    Text(
                                        text = highlightText(seg.text, query, P.tintAccent, P.accent),
                                        fontSize = 14.sp,
                                        lineHeight = 22.sp,
                                        color = P.text,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    SelectionContainer {
                        Text(
                            text = highlightText(result.transcript, query, P.tintAccent, P.accent),
                            fontSize = 15.sp,
                            lineHeight = 25.sp,
                            color = P.text,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 380.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // 主操作区
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PrimaryButton(
                    text = "复制全文",
                    icon = Icons.Rounded.ContentCopy,
                    modifier = Modifier.weight(1f),
                    onClick = onCopyAll
                )
                OutlineButton(
                    text = "分享",
                    icon = Icons.Rounded.Share,
                    onClick = onShare
                )
            }

            Spacer(Modifier.height(8.dp))

            // 导出格式快捷条（横向滚动防窄屏溢出）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (result.hasTimeline) {
                    OutlineButton("复制时间轴", icon = Icons.Rounded.Subtitles, onClick = onCopyTimestamped)
                    OutlineButton("导出 SRT", icon = Icons.Rounded.Download, color = P.accent, onClick = onExportSrt)
                }
                OutlineButton("导出 TXT", icon = Icons.Rounded.Description, onClick = onExportTxt)
                OutlineButton("导出 MD", icon = Icons.Rounded.Description, onClick = onExportMd)
            }
        }
    }
}

private fun highlightText(
    source: String,
    query: String,
    bgColor: androidx.compose.ui.graphics.Color,
    fgColor: androidx.compose.ui.graphics.Color
) = buildAnnotatedString {
    append(source)
    if (query.isBlank()) return@buildAnnotatedString
    val lowerSrc = source.lowercase()
    val lowerQ = query.lowercase()
    var start = 0
    while (true) {
        val idx = lowerSrc.indexOf(lowerQ, start)
        if (idx < 0) break
        addStyle(
            SpanStyle(background = bgColor, color = fgColor, fontWeight = FontWeight.SemiBold),
            idx,
            idx + lowerQ.length
        )
        start = idx + lowerQ.length
    }
}

/** 底部悬浮 Agent Composer（移动端圆角输入胶囊）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentComposer(
    viewModel: MainViewModel,
    focusRequester: FocusRequester,
    settings: AppSettings,
    progress: ProgressUi,
    onOpenOptions: () -> Unit,
    onOpenModels: () -> Unit,
    onPickLocal: () -> Unit,
    onLaunchFloatingBall: () -> Unit
) {
    val ctx = LocalContext.current
    val focusManager = LocalFocusManager.current
    val text by viewModel.videoUrl.collectAsStateWithLifecycle()
    var plusMenu by remember { mutableStateOf(false) }

    val keyboardVisible = WindowInsets.isImeVisible
    LaunchedEffect(keyboardVisible) {
        if (!keyboardVisible) focusManager.clearFocus()
    }

    fun pasteAndExtract() {
        val clip = readClipboardText(ctx).trim()
        if (clip.isBlank()) {
            viewModel.toast("剪贴板为空，请先复制视频链接")
        } else {
            viewModel.extractTranscript(clip)
        }
    }

    val modelShort = remember(progress.engineName) {
        progress.engineName.substringBefore("（").substringBefore("(").trim().ifBlank { "SenseVoice" }
    }
    val optionSummary = buildList {
        add(modelShort)
        if (settings.selectedModelId == ModelManager.COHERE_2_NANO.id && !settings.useCloudModel) {
            add(if (settings.cohereCleanMode) "精简" else "逐字")
        }
        if (settings.vadSegment) add("VAD")
        if (settings.vocalSeparation) add("去BGM")
    }.joinToString(" · ")

    Surface(
        shape = RoundedCornerShape(26.dp),
        color = P.surface,
        border = BorderStroke(1.dp, P.border),
        shadowElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 8.dp)
    ) {
        Column(Modifier.padding(start = 16.dp, end = 10.dp, top = 14.dp, bottom = 10.dp)) {
            BasicTextField(
                value = text,
                onValueChange = viewModel::onUrlChange,
                maxLines = 4,
                textStyle = TextStyle(fontSize = 15.sp, color = P.text, lineHeight = 22.sp),
                cursorBrush = SolidColor(P.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                decorationBox = { inner ->
                    Box {
                        if (text.isEmpty()) {
                            Text(
                                "粘贴 B站 / 抖音 / 小红书 / 快手链接…",
                                fontSize = 15.sp,
                                color = P.text4,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        inner()
                    }
                }
            )

            Spacer(Modifier.height(11.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                // 左下「+」功能菜单
                Box {
                    RoundIcon(
                        icon = Icons.Rounded.Add,
                        onClick = { plusMenu = true },
                        style = "outline",
                        size = 38.dp,
                        iconSize = 20.dp
                    )
                    DropdownMenu(
                        expanded = plusMenu,
                        onDismissRequest = { plusMenu = false },
                        containerColor = P.surface,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        DropdownMenuItem(
                            text = { Text("粘贴剪贴板并提取", color = P.text, fontSize = 14.sp) },
                            leadingIcon = { LIcon(Icons.Rounded.ContentPaste, P.text2, 19.dp) },
                            onClick = { plusMenu = false; pasteAndExtract() }
                        )
                        DropdownMenuItem(
                            text = { Text("本地音频 / 视频转文字", color = P.text, fontSize = 14.sp) },
                            leadingIcon = { LIcon(Icons.Rounded.AudioFile, P.info, 19.dp) },
                            onClick = { plusMenu = false; onPickLocal() }
                        )
                        DropdownMenuItem(
                            text = { Text("模型引擎库（Cohere 2 Nano）", color = P.text, fontSize = 14.sp) },
                            leadingIcon = { LIcon(Icons.Rounded.AutoAwesome, P.brand, 19.dp) },
                            onClick = { plusMenu = false; onOpenModels() }
                        )
                        val ballRunning by FloatingBallService.isRunning.collectAsStateWithLifecycle()
                        DropdownMenuItem(
                            text = { Text(if (ballRunning) "关闭悬浮球" else "打开悬浮球", color = if (ballRunning) P.err else P.text, fontSize = 14.sp) },
                            leadingIcon = { LIcon(Icons.Rounded.BubbleChart, if (ballRunning) P.err else P.text2, 19.dp) },
                            onClick = { plusMenu = false; onLaunchFloatingBall() }
                        )
                    }
                }

                Spacer(Modifier.width(8.dp))

                // 选项状态胶囊（点击弹出底部快速设置面板）
                Box(Modifier.weight(1f).padding(end = 8.dp)) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(P.chip)
                            .border(1.dp, P.border, CircleShape)
                            .clickable(onClick = onOpenOptions)
                            .padding(start = 12.dp, end = 9.dp, top = 7.dp, bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LIcon(Icons.Rounded.Tune, P.text3, 14.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = optionSummary,
                            fontSize = 12.sp,
                            color = P.text2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(Modifier.width(3.dp))
                        LIcon(Icons.Rounded.KeyboardArrowDown, P.text3, 15.dp)
                    }
                }

                // 右下主控圆钮：提取中=停止 / 空输入=一键粘贴开提 / 有内容=陶土橙发送箭头
                when {
                    progress.isLoading -> RoundIcon(
                        icon = Icons.Rounded.Stop,
                        onClick = viewModel::cancelExtraction,
                        style = "danger",
                        size = 40.dp,
                        iconSize = 20.dp
                    )
                    text.isBlank() -> RoundIcon(
                        icon = Icons.Rounded.ContentPaste,
                        onClick = { pasteAndExtract() },
                        style = "primary",
                        size = 40.dp,
                        iconSize = 19.dp
                    )
                    else -> RoundIcon(
                        icon = Icons.Rounded.ArrowUpward,
                        onClick = {
                            focusManager.clearFocus()
                            viewModel.extractTranscript()
                        },
                        style = "accent",
                        size = 40.dp,
                        iconSize = 21.dp
                    )
                }
            }
        }
    }
}

/** 首页底部快捷引擎 & 提取选项面板（带 KeepUpwardScroll 防止向上滑动抖动）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickOptionsSheet(
    viewModel: MainViewModel,
    settings: AppSettings,
    statuses: List<ModelStatus>,
    onDismiss: () -> Unit,
    onOpenModelStore: () -> Unit
) {
    val keepUpwardScroll = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (available.y < 0f) Offset(0f, available.y) else Offset.Zero

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                if (available.y < 0f) Velocity(0f, available.y) else Velocity.Zero
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = P.bg,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxHeight(0.84f)
                .nestedScroll(keepUpwardScroll)
                .padding(start = 16.dp, end = 16.dp, bottom = 28.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("快速切换模型与选项", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                Spacer(Modifier.weight(1f))
                OutlineButton("全部模型", icon = Icons.Rounded.AutoAwesome, color = P.accent, onClick = onOpenModelStore)
            }

            QuickModelStrip(
                statuses = statuses,
                selectedId = settings.selectedModelId,
                useCloudModel = settings.useCloudModel,
                onSelect = { spec ->
                    viewModel.selectModel(spec.id)
                },
                onOpenStore = onOpenModelStore
            )

            SettingsGroup(title = "提取选项") {
                SettingsRow(title = "Cohere 2 Nano 精简文案 (Clean)", subtitle = "自动去除口水词与重复停顿") {
                    AgentSwitch(settings.cohereCleanMode) { v ->
                        viewModel.updateSettings { it.copy(cohereCleanMode = v) }
                    }
                }
                SettingsRow(title = "优先官方/AI 字幕", subtitle = "B站自带字幕秒出") {
                    AgentSwitch(settings.subtitleFirst) { v ->
                        viewModel.updateSettings { it.copy(subtitleFirst = v) }
                    }
                }
                SettingsRow(title = "VAD 智能切句", subtitle = "跳过纯音乐并生成时间轴") {
                    AgentSwitch(settings.vadSegment) { v ->
                        viewModel.updateSettings { it.copy(vadSegment = v) }
                    }
                }
                SettingsRow(title = "人声分离 (去 BGM)", subtitle = "GT-CRN 降噪增强", divider = false) {
                    AgentSwitch(settings.vocalSeparation) { v ->
                        viewModel.updateSettings { it.copy(vocalSeparation = v) }
                    }
                }
            }

            SettingsGroup(title = "识别语种") {
                Box(Modifier.padding(14.dp)) {
                    LanguageGrid(current = settings.language) { code ->
                        viewModel.updateSettings { it.copy(language = code) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppUpdateDialog(
    updateUi: UpdateUi,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit
) {
    val ctx = LocalContext.current
    val rel = updateUi.release ?: return
    AlertDialog(
        onDismissRequest = { if (!updateUi.downloading) onDismiss() },
        containerColor = P.surface,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WaveSpark(size = 20.dp, busy = updateUi.downloading, color = P.brand)
                Text("发现新版本 v${rel.version}", color = P.text, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "当前版本 v${BuildConfig.VERSION_NAME} → 新版 v${rel.version}" +
                        if (rel.publishedAt.isNotBlank()) " · ${rel.publishedAt}" else "",
                    fontSize = 12.sp,
                    color = P.text3
                )
                if (rel.notes.isNotBlank()) {
                    Text(
                        text = rel.notes.take(800),
                        fontSize = 13.sp,
                        color = P.text2,
                        lineHeight = 19.sp,
                        modifier = Modifier
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
                if (updateUi.downloading) {
                    ProgressLine(progress = updateUi.downloadProgress, color = P.accent, indeterminate = updateUi.downloadProgress < 0.02f)
                    Text("下载安装包中 ${(updateUi.downloadProgress * 100).toInt()}%…", fontSize = 12.sp, color = P.accent)
                }
                if (!updateUi.error.isNullOrBlank()) {
                    Text(updateUi.error, fontSize = 12.sp, color = P.err)
                }
            }
        },
        confirmButton = {
            if (updateUi.downloading) {
                TextButton(onClick = onCancel) { Text("取消下载", color = P.err) }
            } else {
                TextButton(onClick = onDownload) {
                    Text(
                        if (rel.canDirectDownload) "下载并安装" else "前往 GitHub 下载",
                        color = P.accent,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        },
        dismissButton = {
            Row {
                if (rel.canDirectDownload && !updateUi.downloading) {
                    TextButton(onClick = { AppUpdater.openReleasePage(ctx, rel.pageUrl) }) {
                        Text("浏览器打开", color = P.text3)
                    }
                }
                if (!updateUi.downloading) {
                    TextButton(onClick = onDismiss) { Text("稍后", color = P.text2) }
                }
            }
        }
    )
}

private fun readClipboardText(ctx: Context): String = try {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
} catch (_: Exception) {
    ""
}
