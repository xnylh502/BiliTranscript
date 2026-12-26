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
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.material.icons.rounded.FormatListNumbered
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
 * 极简 Agent 风格首页（v3.3）：
 *  - 空白桌面极致留白：仅保留橙色动态星芒 + 一句趣味问候语（其余入口全收进底部「+」菜单与侧边栏）
 *  - 支持同一对话连续提取多条视频文案，不覆盖历史结果
 *  - 「+」菜单内置「文案总结排序」：触发橙色神经元伸缩跳动「压缩中…」动效，将本对话 1..N 条文案编号整理为一条完整汇总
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
    val sessionItems by viewModel.sessionItems.collectAsStateWithLifecycle()
    val summaryProgress by viewModel.summaryProgress.collectAsStateWithLifecycle()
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

    val extractableCount = remember(sessionItems) {
        sessionItems.count { !it.isSummary && it.transcript.isNotBlank() }
    }
    val hasConversation = sessionItems.isNotEmpty() || summaryProgress.isCompressing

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
            hasConversation = hasConversation,
            onOpenDrawer = onOpenDrawer,
            onTapEngine = { showOptionsSheet = true },
            onNewOrHistory = {
                if (hasConversation) viewModel.newSession() else onOpenHistory()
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

        // ---- 3. 中央工作区（纯净欢迎态 ↔ 首次执行态 ↔ 多轮对话流）----
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val modeKey = when {
                hasConversation -> "stream"
                progress.isLoading -> "loading"
                else -> "welcome"
            }

            AnimatedContent(
                targetState = modeKey,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
                label = "homeWorkspace"
            ) { state ->
                when (state) {
                    "loading" -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        AgentExecutionCard(
                            progress = progress,
                            onCancel = viewModel::cancelExtraction
                        )
                    }
                    "stream" -> SessionConversationStream(
                        items = sessionItems,
                        progress = progress,
                        summaryProgress = summaryProgress,
                        onCancelExtraction = viewModel::cancelExtraction,
                        onCopyItem = { r ->
                            viewModel.copyText(
                                r.transcript,
                                if (r.isSummary) "已复制全部排序汇总文案" else "已复制全文到剪贴板"
                            )
                        },
                        onCopySegment = { seg -> viewModel.copyText(seg.text, "已复制该句") },
                        onCopyTimestamped = { r ->
                            viewModel.copyText(SrtExporter.toTimestampedText(r.segments), "已复制带时间轴文案")
                        },
                        onShareItem = { r -> viewModel.shareTranscript(r) },
                        onExportTxt = { r ->
                            onRequestDownload(r.title.ifBlank { "文案" }, r.transcript, "txt", "text/plain")
                        },
                        onExportSrt = { r ->
                            onRequestDownload(r.title.ifBlank { "字幕" }, SrtExporter.toSrt(r.segments), "srt", "application/x-subrip")
                        },
                        onExportMd = { r ->
                            onRequestDownload(
                                r.title.ifBlank { "文案" },
                                SrtExporter.toMarkdown(r.title, r.sourceLabel, r.transcript, r.segments),
                                "md",
                                "text/markdown"
                            )
                        },
                        onRemoveItem = { r -> viewModel.removeSessionItem(r.entryId) }
                    )
                    else -> WelcomeCanvas(
                        viewModel = viewModel,
                        error = progress.error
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
            extractableCount = extractableCount,
            isCompressingSummary = summaryProgress.isCompressing,
            onOpenOptions = { showOptionsSheet = true },
            onOpenModels = onOpenModels,
            onPickLocal = openLocalPicker,
            onSummarizeOrdered = viewModel::compileOrderedSummary,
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
    hasConversation: Boolean,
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
            icon = if (hasConversation) Icons.Rounded.Add else Icons.Rounded.History,
            onClick = onNewOrHistory,
            size = 44.dp,
            iconSize = 22.dp,
            tint = P.text
        )
    }
}

/** 极致纯净桌面：只留中央橙色星芒 + 一句俏皮问候语（其余入口全收在「+」与抽屉里）。 */
@Composable
private fun WelcomeCanvas(
    viewModel: MainViewModel,
    error: String?
) {
    val ctx = LocalContext.current
    val greeting = remember { Greetings.pick() }
    val clipLink = remember { readClipboardText(ctx).takeIf { BiliDownloader.looksLikeSupportedLink(it) } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        WaveSpark(size = 54.dp, busy = false, color = P.brand)
        Spacer(Modifier.height(18.dp))
        Text(
            text = greeting,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            color = P.text,
            textAlign = TextAlign.Center,
            lineHeight = 31.sp
        )

        // 仅当剪贴板检测到支持的视频链接时，提供一条极简一键提取条
        if (clipLink != null) {
            val plat = BiliDownloader.detectPlatform(clipLink)
            Spacer(Modifier.height(22.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(P.tintAccent)
                    .border(1.dp, P.accent.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
                    .clickable { viewModel.extractTranscript(clipLink) }
                    .padding(horizontal = 13.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LIcon(Icons.Rounded.ContentPaste, P.accent, 18.dp)
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text("检测到剪贴板 $plat 链接", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = P.accent)
                    Text(clipLink.trim(), fontSize = 11.sp, color = P.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                TagPill("提取", P.accent, P.onAccent)
            }
        }

        AnimatedVisibility(visible = error != null) {
            CardBox(
                modifier = Modifier.padding(top = 16.dp),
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

/**
 * 多轮连续提取对话流：
 *  - 依次展示本对话提取的第 1、2、3… 条文案卡片
 *  - 若正在提取新视频或正在执行「文案总结排序」，在对话最底部实时展示进度 / 橙色神经元「压缩中…」卡片
 */
@Composable
private fun SessionConversationStream(
    items: List<ResultUi>,
    progress: ProgressUi,
    summaryProgress: SummaryProgressUi,
    onCancelExtraction: () -> Unit,
    onCopyItem: (ResultUi) -> Unit,
    onCopySegment: (TranscriptSegment) -> Unit,
    onCopyTimestamped: (ResultUi) -> Unit,
    onShareItem: (ResultUi) -> Unit,
    onExportTxt: (ResultUi) -> Unit,
    onExportSrt: (ResultUi) -> Unit,
    onExportMd: (ResultUi) -> Unit,
    onRemoveItem: (ResultUi) -> Unit
) {
    val listState = rememberLazyListState()
    val totalNodes = items.size +
        (if (progress.isLoading) 1 else 0) +
        (if (summaryProgress.isCompressing) 1 else 0) +
        (if (progress.error != null) 1 else 0)

    LaunchedEffect(totalNodes) {
        if (totalNodes > 0) {
            runCatching { listState.animateScrollToItem(totalNodes - 1) }
        }
    }

    var normalOrder = 0
    val indexedOrder = remember(items) {
        var seq = 0
        items.map { item -> if (item.isSummary) 0 else ++seq }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        itemsIndexed(items, key = { _, it -> it.entryId.ifBlank { it.bvid + it.title } }) { idx, item ->
            normalOrder = indexedOrder.getOrElse(idx) { idx + 1 }
            TranscriptItemCard(
                result = item,
                orderIndex = normalOrder,
                onCopyAll = { onCopyItem(item) },
                onCopySegment = onCopySegment,
                onCopyTimestamped = { onCopyTimestamped(item) },
                onShare = { onShareItem(item) },
                onExportTxt = { onExportTxt(item) },
                onExportSrt = { onExportSrt(item) },
                onExportMd = { onExportMd(item) },
                onClose = { onRemoveItem(item) }
            )
        }

        if (progress.isLoading) {
            item(key = "active-extraction") {
                AgentExecutionCard(progress = progress, onCancel = onCancelExtraction)
            }
        }

        if (summaryProgress.isCompressing) {
            item(key = "neuron-compressing") {
                NeuronCompressingCard(summaryProgress = summaryProgress)
            }
        }

        if (progress.error != null) {
            item(key = "stream-error") {
                CardBox(
                    containerColor = P.tintErr,
                    borderColor = P.err.copy(alpha = 0.35f),
                    radius = 14.dp,
                    padding = 13.dp
                ) {
                    Text(
                        text = progress.error,
                        fontSize = 13.sp,
                        color = P.err,
                        lineHeight = 19.sp
                    )
                }
            }
        }
    }
}

/** 点击「+ → 文案总结排序」后在对话底部展示的橙色神经元伸缩跳动「压缩中…」动效卡片。 */
@Composable
private fun NeuronCompressingCard(summaryProgress: SummaryProgressUi) {
    CardBox(
        containerColor = P.surface,
        borderColor = P.brand.copy(alpha = 0.45f),
        radius = 20.dp,
        padding = 16.dp
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            NeuronCompressPulse(size = 46.dp, color = P.brand)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = summaryProgress.stage.ifBlank { "压缩中…" },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = P.accent
                )
                if (summaryProgress.detail.isNotBlank()) {
                    Text(
                        text = summaryProgress.detail,
                        fontSize = 12.sp,
                        color = P.text3,
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        ProgressLine(progress = 0.35f, color = P.brand, indeterminate = true, height = 5.dp)
    }
}

/** 分步执行进度卡片（含实时耗时计时器与即时取消）。 */
@Composable
private fun AgentExecutionCard(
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

/** 单条文案或「文案总结排序」汇总卡片（支持纯文本/时间轴双视图、文内搜索高亮与多格式导出）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TranscriptItemCard(
    result: ResultUi,
    orderIndex: Int,
    onCopyAll: () -> Unit,
    onCopySegment: (TranscriptSegment) -> Unit,
    onCopyTimestamped: () -> Unit,
    onShare: () -> Unit,
    onExportTxt: () -> Unit,
    onExportSrt: () -> Unit,
    onExportMd: () -> Unit,
    onClose: () -> Unit
) {
    var timelineMode by remember(result.entryId) { mutableStateOf(false) }
    var searchOpen by remember(result.entryId) { mutableStateOf(false) }
    var query by remember(result.entryId) { mutableStateOf("") }

    val borderCol = if (result.isSummary) P.brand.copy(alpha = 0.55f) else P.border

    CardBox(radius = 20.dp, padding = 16.dp, borderColor = borderCol) {
        // 标题行
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    if (result.isSummary) {
                        WaveSpark(size = 18.dp, busy = false, color = P.brand)
                    } else if (orderIndex > 0) {
                        TagPill("#$orderIndex", P.subtle, P.text2)
                    }
                    Text(
                        text = result.title.ifBlank { "提取文案" },
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = P.text,
                        lineHeight = 22.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                FlowRow(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (result.platform.isNotBlank()) PlatformTag(result.platform)
                    result.sourceLabel?.takeIf { it.isNotBlank() }?.let { src ->
                        TagPill(
                            text = src.substringBefore("（").trim().ifBlank { src },
                            bg = P.tintAccent,
                            fg = P.accent
                        )
                    }
                    Text(
                        text = buildList {
                            add("${result.wordCount} 字")
                            if (result.elapsedMs > 0) add("%.1fs".format(result.elapsedMs / 1000.0))
                        }.joinToString(" · "),
                        fontSize = 12.sp,
                        color = P.text3,
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }
            }
            RoundIcon(Icons.Rounded.Close, onClose, size = 34.dp, iconSize = 18.dp, tint = P.text3)
        }

        Spacer(Modifier.height(10.dp))

        // 视图切换 + 文内搜索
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
                TagPill(if (result.isSummary) "按序汇总" else "全文视图", P.subtle, P.text2)
            }
            Spacer(Modifier.weight(1f))
            RoundIcon(
                icon = Icons.Rounded.Search,
                onClick = {
                    searchOpen = !searchOpen
                    if (!searchOpen) query = ""
                },
                style = if (searchOpen) "soft" else "ghost",
                size = 34.dp,
                iconSize = 18.dp,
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

        Spacer(Modifier.height(10.dp))

        // 正文展示区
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
                        .heightIn(max = 360.dp)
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
                            .heightIn(max = if (result.isSummary) 440.dp else 360.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // 主操作区
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PrimaryButton(
                text = if (result.isSummary) "复制全部排序汇总" else "复制全文",
                icon = Icons.Rounded.ContentCopy,
                accent = result.isSummary,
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

        // 导出格式快捷条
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

/** 底部悬浮 Agent Composer（移动端圆角输入胶囊，左下「+」内置文案总结排序与全部扩展功能）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentComposer(
    viewModel: MainViewModel,
    focusRequester: FocusRequester,
    settings: AppSettings,
    progress: ProgressUi,
    extractableCount: Int,
    isCompressingSummary: Boolean,
    onOpenOptions: () -> Unit,
    onOpenModels: () -> Unit,
    onPickLocal: () -> Unit,
    onSummarizeOrdered: () -> Unit,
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
                // 左下「+」功能菜单（含文案总结排序 + 本地文件 + 模型库 + 悬浮球）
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
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("文案总结排序", color = P.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    if (extractableCount > 0) {
                                        Spacer(Modifier.width(6.dp))
                                        TagPill("${extractableCount}条", P.tintAccent, P.accent)
                                    }
                                }
                            },
                            leadingIcon = { LIcon(Icons.Rounded.FormatListNumbered, P.accent, 19.dp) },
                            enabled = !isCompressingSummary,
                            onClick = { plusMenu = false; onSummarizeOrdered() }
                        )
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
                            text = { Text("模型引擎库", color = P.text, fontSize = 14.sp) },
                            leadingIcon = { LIcon(Icons.Rounded.AutoAwesome, P.brand, 19.dp) },
                            onClick = { plusMenu = false; onOpenModels() }
                        )
                        DropdownMenuItem(
                            text = { Text("打开悬浮球", color = P.text, fontSize = 14.sp) },
                            leadingIcon = { LIcon(Icons.Rounded.BubbleChart, P.text2, 19.dp) },
                            onClick = { plusMenu = false; onLaunchFloatingBall() }
                        )
                    }
                }

                Spacer(Modifier.width(8.dp))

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

/** 首页底部快捷引擎 & 提取选项面板。 */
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
                onSelect = { spec -> viewModel.selectModel(spec.id) },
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
                SettingsRow(title = "VAD 智能切句", subtitle = "跳过纯音乐并生成时间轴（缺失自动补齐）") {
                    AgentSwitch(settings.vadSegment) { v ->
                        viewModel.toggleVadSegment(v)
                    }
                }
                SettingsRow(title = "人声分离 (去 BGM)", subtitle = "GT-CRN 降噪增强（响应线程数，缺失自动补齐）", divider = false) {
                    AgentSwitch(settings.vocalSeparation) { v ->
                        viewModel.toggleVocalSeparation(v)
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
