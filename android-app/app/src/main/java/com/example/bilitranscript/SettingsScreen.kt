package com.example.bilitranscript

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bilitranscript.theme.P
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 设置页（v3.2）：
 *  - 新增「前沿模型实时抓取雷达」（抓取近 3 个月 HuggingFace / ModelScope / sherpa-onnx / GitHub 新模型与下载通道）
 *  - 新增「后台高速下载保活」配置（电池优化白名单 + 下载通知权限 + 厂商后台指南）
 *  - 修复 CPU 线程滑块浮点截断与实际调度生效显示；人声分离 & VAD 缺模型时一键自动补齐
 *  - 修复文本输入框返回时不自动提交的问题（防抖 + 离屏自动保存）
 */
@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
    onLaunchFloatingBall: () -> Unit
) {
    val s by viewModel.settings.collectAsStateWithLifecycle()
    val progress by viewModel.progressUi.collectAsStateWithLifecycle()
    val updateUi by viewModel.updateUi.collectAsStateWithLifecycle()
    val keepAlive by viewModel.keepAliveStatus.collectAsStateWithLifecycle()
    val radarSnap by viewModel.radarSnapshot.collectAsStateWithLifecycle()
    val radarFetching by viewModel.radarFetching.collectAsStateWithLifecycle()
    val auxDownloading by viewModel.auxDownloading.collectAsStateWithLifecycle()
    val statuses by viewModel.modelStatuses.collectAsStateWithLifecycle()
    val appContext = LocalContext.current.applicationContext
    val activityCtx = LocalContext.current

    var auxRefreshNonce by remember { mutableIntStateOf(0) }
    var radarFilter by remember { mutableStateOf("all") }
    var radarExpanded by remember { mutableStateOf(true) }

    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refreshKeepAliveStatus()
    }
    val batterySettingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.refreshKeepAliveStatus()
    }

    LaunchedEffect(Unit) {
        viewModel.refreshKeepAliveStatus()
    }

    val sepSummary by produceState(initialValue = "检测中…", auxRefreshNonce) {
        value = withContext(Dispatchers.IO) {
            runCatching { AppGraph.separator(appContext).statusSummary() }.getOrDefault("未下载")
        }
    }
    val vadSummary by produceState(initialValue = "检测中…", auxRefreshNonce) {
        value = withContext(Dispatchers.IO) {
            runCatching { AppGraph.vad(appContext).statusSummary() }.getOrDefault("未下载")
        }
    }

    val currentSpec = statuses.firstOrNull { it.spec.id == s.selectedModelId }?.spec ?: ModelManager.BUNDLED_SENSEVOICE
    val threadPlanHint = SpeechRecognizer.describeThreadPlan(
        engine = currentSpec.engine,
        userThreads = s.numThreads,
        vadEnabled = s.vadSegment,
        highRam = viewModel.deviceProfile().isHighRam
    )

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        TopBar(title = "设置", onBack = onBack)

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // 1. 外观与主题
            SettingsGroup(title = "外观") {
                SettingsRow(
                    icon = Icons.Rounded.Palette,
                    title = "主题模式",
                    subtitle = "支持浅色暖白、深色炭灰与 OLED 纯黑省电模式",
                    divider = false
                ) {
                    SegmentedChoice(
                        options = ThemeMode.entries.map { it to it.label.replace("跟随", "自动").replace(" OLED", "") },
                        selected = s.resolvedThemeMode
                    ) { mode ->
                        viewModel.updateSettings { it.copy(themeMode = mode.code) }
                    }
                }
            }

            // 2. 前沿模型实时抓取栏（近 3 个月全网新模型与下载通道）
            SettingsGroup(title = "前沿模型实时抓取（近 ${s.radarWindowDays} 天）") {
                SettingsRow(
                    icon = Icons.Rounded.Radar,
                    title = "自动定时实时抓取",
                    subtitle = "并发抓取 sherpa-onnx / HuggingFace / ModelScope / GitHub 近 3 个月新转文字模型"
                ) {
                    AgentSwitch(checked = s.radarAutoRefresh) { v ->
                        viewModel.updateSettings { it.copy(radarAutoRefresh = v) }
                    }
                }

                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("时间窗口", fontSize = 13.sp, color = P.text2)
                        Spacer(Modifier.width(10.dp))
                        SegmentedChoice(
                            options = listOf(30 to "近 1 月", 90 to "近 3 月", 180 to "近半年"),
                            selected = s.radarWindowDays,
                            modifier = Modifier.weight(1f)
                        ) { days ->
                            viewModel.updateSettings { it.copy(radarWindowDays = days) }
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(
                            text = if (radarFetching) "正在实时抓取…" else "立即实时抓取",
                            icon = Icons.Rounded.Refresh,
                            accent = true,
                            enabled = !radarFetching,
                            onClick = { viewModel.refreshRadar(manual = true) }
                        )
                        OutlineButton(
                            text = if (radarExpanded) "收起列表" else "展开 (${radarSnap.items.size})",
                            onClick = { radarExpanded = !radarExpanded }
                        )
                        Spacer(Modifier.weight(1f))
                        if (radarSnap.fetchedAtMs > 0L) {
                            Text(
                                formatRadarTime(radarSnap.fetchedAtMs),
                                fontSize = 11.sp,
                                color = P.text3
                            )
                        }
                    }

                    if (radarFetching) {
                        ProgressLine(progress = 0.4f, indeterminate = true, color = P.accent)
                    }

                    if (radarSnap.sourceStats.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            radarSnap.sourceStats.forEach { (src, count) ->
                                TagPill("$src $count", P.subtle, P.text2)
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = radarExpanded && radarSnap.items.isNotEmpty(),
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SegmentedChoice(
                                options = listOf(
                                    "all" to "全部 (${radarSnap.items.size})",
                                    "native" to "原生可跑",
                                    "engine" to "推理引擎"
                                ),
                                selected = radarFilter,
                                modifier = Modifier.fillMaxWidth()
                            ) { radarFilter = it }

                            val filtered = remember(radarSnap.items, radarFilter) {
                                when (radarFilter) {
                                    "native" -> radarSnap.items.filter { it.runnableNatively }
                                    "engine" -> radarSnap.items.filter { it.itemType == "ENGINE" }
                                    else -> radarSnap.items
                                }.take(15)
                            }

                            if (filtered.isEmpty()) {
                                Text("该筛选下暂无条目，可切回「全部」查看。", fontSize = 12.sp, color = P.text3)
                            } else {
                                filtered.forEach { item ->
                                    RadarModelCard(
                                        item = item,
                                        onCopyChannel = {
                                            val link = item.downloadChannels.firstOrNull() ?: item.repoUrl
                                            viewModel.copyText(link, "已复制下载通道链接")
                                        },
                                        onImport = { viewModel.importFromRadar(item) }
                                    )
                                }
                            }
                        }
                    }

                    if (radarSnap.items.isEmpty() && !radarFetching) {
                        Text(
                            radarSnap.lastError ?: "点击「立即实时抓取」，实时获取近 3 个月全网最新语音转文字模型与国内加速下载通道。",
                            fontSize = 12.sp,
                            color = P.text3,
                            lineHeight = 17.sp
                        )
                    }
                }
            }

            // 3. 后台高速下载保活设置
            SettingsGroup(title = "后台下载加速与防中断") {
                SettingsRow(
                    icon = Icons.Rounded.BatteryChargingFull,
                    title = "忽略系统电池优化",
                    subtitle = if (keepAlive.ignoringBatteryOptimizations) "已开启：切后台或锁屏仍保持 8 路高速下载不断流"
                    else "未开启：切到后台后系统/厂商墓碑可能暂停模型下载",
                    onClick = {
                        batterySettingsLauncher.launch(BackgroundKeepAliveHelper.requestIgnoreBatteryIntent(activityCtx))
                    }
                ) {
                    TagPill(
                        text = if (keepAlive.ignoringBatteryOptimizations) "已放行" else "去开启",
                        bg = if (keepAlive.ignoringBatteryOptimizations) P.tintOk else P.tintWarn,
                        fg = if (keepAlive.ignoringBatteryOptimizations) P.ok else P.warn
                    )
                }

                SettingsRow(
                    icon = Icons.Rounded.NotificationsActive,
                    title = "下载前台保活通知权限",
                    subtitle = if (keepAlive.notificationsGranted) "已授权：通知栏实时显示网速、进度并可一键暂停"
                    else "未授权：开启后前台下载服务可显著降低后台被杀概率",
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            batterySettingsLauncher.launch(BackgroundKeepAliveHelper.openAppDetailsIntent(activityCtx))
                        }
                    }
                ) {
                    TagPill(
                        text = if (keepAlive.notificationsGranted) "已授权" else "去授权",
                        bg = if (keepAlive.notificationsGranted) P.tintOk else P.tintAccent,
                        fg = if (keepAlive.notificationsGranted) P.ok else P.accent
                    )
                }

                SettingsRow(
                    icon = Icons.Rounded.Tune,
                    title = "${keepAlive.manufacturerLabel} 厂商后台白名单指引",
                    subtitle = keepAlive.oemHint,
                    divider = false,
                    onClick = {
                        batterySettingsLauncher.launch(BackgroundKeepAliveHelper.openAppDetailsIntent(activityCtx))
                    }
                ) {
                    LIcon(Icons.Rounded.ChevronRight, P.text3, 20.dp)
                }
            }

            // 4. 识别模型与推理引擎
            SettingsGroup(title = "模型与推理引擎") {
                SettingsRow(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "模型引擎库 & 智能搭配顾问",
                    subtitle = "当前：${progress.engineName}（可自由导入仓库与右侧查看最优搭配）",
                    onClick = onOpenModels
                ) {
                    LIcon(Icons.Rounded.ChevronRight, P.text3, 20.dp)
                }

                SettingsRow(
                    icon = Icons.Rounded.Memory,
                    title = "内置推理加速后端",
                    subtitle = s.resolvedProvider.hint
                ) {
                    SegmentedChoice(
                        options = listOf(
                            InferenceProvider.CPU to "KleidiAI",
                            InferenceProvider.XNNPACK to "XNNPACK",
                            InferenceProvider.NNAPI to "NNAPI"
                        ),
                        selected = s.resolvedProvider
                    ) { p ->
                        viewModel.updateSettings { it.copy(inferenceProvider = p.code, selectedEngineId = p.engineId) }
                    }
                }

                SettingsRow(
                    icon = Icons.Rounded.Tune,
                    title = "Cohere 2 Nano 精简文案 (Clean)",
                    subtitle = if (s.cohereCleanMode) "开：自动去除「呃/嗯/那个」等口水词与重复停顿，适合出稿"
                    else "关：Verbatim 原声逐字保留，忠实记录所有语气词"
                ) {
                    AgentSwitch(checked = s.cohereCleanMode) { v ->
                        viewModel.updateSettings { it.copy(cohereCleanMode = v) }
                    }
                }

                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    ThreadsSlider(
                        numThreads = s.numThreads,
                        effectiveHint = threadPlanHint
                    ) { v ->
                        viewModel.updateSettings { it.copy(numThreads = v) }
                    }
                }
            }

            // 5. 提取与准确率
            SettingsGroup(title = "提取与准确率") {
                SettingsRow(
                    icon = Icons.Rounded.Subtitles,
                    title = "优先提取官方/AI 字幕",
                    subtitle = "B站视频自带字幕时直接秒出，无需下载音频与识别"
                ) {
                    AgentSwitch(checked = s.subtitleFirst) { v ->
                        viewModel.updateSettings { it.copy(subtitleFirst = v) }
                    }
                }

                SettingsRow(
                    icon = Icons.Rounded.GraphicEq,
                    title = "VAD 智能切句（跳过纯 BGM）",
                    subtitle = "$vadSummary · 识别前切掉纯音乐并生成时间轴"
                ) {
                    AgentSwitch(checked = s.vadSegment, enabled = !auxDownloading) { v ->
                        viewModel.toggleVadSegment(v) { auxRefreshNonce++ }
                    }
                }

                SettingsRow(
                    icon = Icons.Rounded.CleaningServices,
                    title = "GT-CRN 人声分离（去背景音乐）",
                    subtitle = "$sepSummary · 强 BGM 视频推荐开启，自动响应 CPU 线程数"
                ) {
                    AgentSwitch(checked = s.vocalSeparation, enabled = !auxDownloading) { v ->
                        viewModel.toggleVocalSeparation(v) { auxRefreshNonce++ }
                    }
                }

                SettingsRow(
                    icon = Icons.Rounded.Speed,
                    title = "下载最低码率音频流",
                    subtitle = "离线识别仅需 16kHz，省流量且解码更快、精度无损"
                ) {
                    AgentSwitch(checked = s.lowBitrateAudio) { v ->
                        viewModel.updateSettings { it.copy(lowBitrateAudio = v) }
                    }
                }

                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LIcon(Icons.Rounded.Language, P.text2, 20.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("识别语种", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = P.text)
                    }
                    Spacer(Modifier.height(10.dp))
                    LanguageGrid(current = s.language) { code ->
                        viewModel.updateSettings { it.copy(language = code) }
                    }
                }
            }

            // 6. 云端 API 引擎（可选）
            SettingsGroup(title = "云端 API 引擎（可选）") {
                SettingsRow(
                    icon = Icons.Rounded.Cloud,
                    title = "启用 OpenAI 兼容云端 ASR",
                    subtitle = "开启后跳过本地推理，上传 16kHz WAV 至自定义接口",
                    divider = s.useCloudModel
                ) {
                    AgentSwitch(checked = s.useCloudModel) { v ->
                        viewModel.updateSettings { it.copy(useCloudModel = v) }
                    }
                }

                if (s.useCloudModel) {
                    Column(
                        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SettingsInputRow("API URL 地址", s.cloudApiUrl, "https://api.openai.com/v1/audio/transcriptions") { v ->
                            viewModel.updateSettings { it.copy(cloudApiUrl = v) }
                        }
                        SettingsInputRow("API Key", s.cloudApiKey, "sk-...", secret = true) { v ->
                            viewModel.updateSettings { it.copy(cloudApiKey = v) }
                        }
                        SettingsInputRow("模型名称", s.cloudModelName, "whisper-1 / gpt-4o-transcribe") { v ->
                            viewModel.updateSettings { it.copy(cloudModelName = v) }
                        }
                    }
                }
            }

            // 7. 通用与工具
            SettingsGroup(title = "通用与工具") {
                SettingsRow(
                    icon = Icons.Rounded.ContentCopy,
                    title = "提取完成自动复制",
                    subtitle = "识别结束后自动把文案写入剪贴板"
                ) {
                    AgentSwitch(checked = s.autoCopy) { v ->
                        viewModel.updateSettings { it.copy(autoCopy = v) }
                    }
                }

                SettingsRow(
                    icon = Icons.Rounded.History,
                    title = "自动保存历史与时间轴",
                    subtitle = "历史记录支持搜索、收藏与随时重提"
                ) {
                    AgentSwitch(checked = s.saveHistory) { v ->
                        viewModel.updateSettings { it.copy(saveHistory = v) }
                    }
                }

                SettingsRow(
                    icon = Icons.Rounded.BubbleChart,
                    title = "启动桌面悬浮球",
                    subtitle = "在 B站 / 抖音内随时呼出后台提取",
                    onClick = onLaunchFloatingBall
                ) {
                    LIcon(Icons.Rounded.ChevronRight, P.text3, 20.dp)
                }

                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LIcon(Icons.Rounded.Key, P.text2, 20.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("B站 Cookie（SESSDATA，选填）", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = P.text)
                    }
                    Text(
                        "用于抓取需要登录的 B站官方字幕并在 VPN/风控节点提高抗 412 稳定性，输入后自动保存",
                        fontSize = 12.sp,
                        color = P.text3,
                        modifier = Modifier.padding(top = 3.dp, bottom = 8.dp)
                    )
                    SettingsInputRow("", s.sessdata, "粘贴 SESSDATA…", secret = true) { v ->
                        viewModel.updateSettings { it.copy(sessdata = v) }
                    }
                }

                Box(Modifier.padding(start = 50.dp).fillMaxWidth().height(1.dp).background(P.border))

                SettingsRow(
                    icon = Icons.Rounded.CleaningServices,
                    title = "清理临时音视频缓存",
                    subtitle = "仅清理临时缓存文件，不会删除已下载的离线模型",
                    divider = false,
                    onClick = {
                        val freed = TranscriptionPipeline.sweepCache(appContext)
                        val msg = if (freed > 0) "已清理 %.1f MB 缓存".format(freed / 1024.0 / 1024.0) else "缓存已是干净状态"
                        viewModel.toast(msg)
                    }
                ) {
                    TagPill("清理", P.subtle, P.text2)
                }
            }

            // 8. 应用更新与关于
            SettingsGroup(title = "更新与关于") {
                SettingsRow(
                    icon = Icons.Rounded.SystemUpdate,
                    title = "启动时静默检查更新",
                    subtitle = "仅在 GitHub 发现新版本时于首页顶部轻提示，后续版本支持直接覆盖安装保留模型"
                ) {
                    AgentSwitch(checked = s.checkUpdateOnLaunch) { v ->
                        viewModel.updateSettings { it.copy(checkUpdateOnLaunch = v) }
                    }
                }

                SettingsRow(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "检查新版本",
                    subtitle = when {
                        updateUi.checking -> "正在连接 GitHub Releases…"
                        updateUi.release != null -> "发现新版本 v${updateUi.release!!.version}，点击更新"
                        else -> "当前版本 v${BuildConfig.VERSION_NAME} · 固定签名覆盖升级 · ORT 1.32"
                    },
                    subtitleColor = if (updateUi.release != null) P.accent else null,
                    divider = false,
                    onClick = {
                        if (updateUi.release != null) viewModel.openUpdateDialog()
                        else viewModel.checkForUpdates(manual = true)
                    }
                ) {
                    TagPill(
                        text = if (updateUi.release != null) "有新版" else "检查",
                        bg = if (updateUi.release != null) P.tintAccent else P.subtle,
                        fg = if (updateUi.release != null) P.accent else P.text2
                    )
                }
            }
        }
    }
}

@Composable
private fun RadarModelCard(
    item: RadarModelItem,
    onCopyChannel: () -> Unit,
    onImport: () -> Unit
) {
    CardBox(
        containerColor = P.bg,
        borderColor = if (item.runnableNatively) P.ok.copy(alpha = 0.35f) else P.border,
        padding = 12.dp
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TagPill(item.source, P.subtle, P.text2)
            TagPill(
                text = if (item.runnableNatively) "原生可跑" else item.formatLabel,
                bg = if (item.runnableNatively) P.tintOk else P.tintInfo,
                fg = if (item.runnableNatively) P.ok else P.info
            )
            Spacer(Modifier.weight(1f))
            Text(item.publishedDate, fontSize = 11.sp, color = P.text3)
        }
        Text(
            item.title,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = P.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp)
        )
        if (item.summary.isNotBlank()) {
            Text(
                item.summary,
                fontSize = 11.sp,
                color = P.text2,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp)
            )
        }
        Row(
            modifier = Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlineButton(
                text = if (item.itemType == "ENGINE") "导入引擎" else "导入下载",
                icon = Icons.Rounded.Download,
                color = P.accent,
                onClick = onImport
            )
            OutlineButton(
                text = "复制通道 (${item.downloadChannels.size.coerceAtLeast(1)})",
                icon = Icons.Rounded.ContentCopy,
                onClick = onCopyChannel
            )
        }
    }
}

private fun formatRadarTime(epochMs: Long): String = runCatching {
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))
}.getOrDefault("")

@Composable
fun AgentSwitch(checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        enabled = enabled,
        onCheckedChange = onChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = P.onAccent,
            checkedTrackColor = P.accent,
            uncheckedThumbColor = P.text3,
            uncheckedTrackColor = P.subtle,
            uncheckedBorderColor = P.borderStrong
        )
    )
}

@Composable
private fun ThreadsSlider(numThreads: Int, effectiveHint: String, onCommit: (Int) -> Unit) {
    var local by remember(numThreads) { mutableStateOf(numThreads.toFloat()) }
    val rounded = local.roundToInt().coerceIn(1, 8)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("CPU 推理线程数", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = P.text)
            Spacer(Modifier.weight(1f))
            TagPill("$rounded 核", P.tintAccent, P.accent)
        }
        Text(
            effectiveHint,
            fontSize = 11.sp,
            color = P.text3,
            modifier = Modifier.padding(top = 3.dp)
        )
        Slider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = {
                val target = local.roundToInt().coerceIn(1, 8)
                local = target.toFloat()
                onCommit(target)
            },
            valueRange = 1f..8f,
            steps = 6,
            colors = SliderDefaults.colors(
                thumbColor = P.accent,
                activeTrackColor = P.accent,
                inactiveTrackColor = P.track
            )
        )
    }
}

@Composable
fun LanguageGrid(current: String, onSelect: (String) -> Unit) {
    val all = RecognizeLanguage.entries
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(all.take(3), all.drop(3)).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { lang ->
                    val active = lang.code == current
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) P.primary else P.subtle)
                            .clickable { onSelect(lang.code) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = lang.label,
                            color = if (active) P.onPrimary else P.text2,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsInputRow(
    label: String,
    value: String,
    placeholder: String,
    secret: Boolean = false,
    onCommit: (String) -> Unit
) {
    var local by remember(value) { mutableStateOf(value) }
    var visible by remember { mutableStateOf(!secret) }
    val latestCommit by rememberUpdatedState(onCommit)
    val latestValue by rememberUpdatedState(value)

    // 500ms 防抖自动保存 + 离开页面自动兜底提交，避免直接点返回丢值
    LaunchedEffect(local) {
        val trimmed = local.trim()
        if (trimmed != latestValue) {
            delay(500)
            latestCommit(trimmed)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            val trimmed = local.trim()
            if (trimmed != latestValue) latestCommit(trimmed)
        }
    }

    Column {
        if (label.isNotEmpty()) {
            Text(label, fontSize = 12.sp, color = P.text3, modifier = Modifier.padding(bottom = 4.dp))
        }
        OutlinedTextField(
            value = local,
            onValueChange = { local = it },
            placeholder = { Text(placeholder, color = P.text4, fontSize = 13.sp) },
            singleLine = true,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = if (secret) {
                {
                    RoundIcon(
                        icon = if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        onClick = { visible = !visible },
                        size = 34.dp,
                        iconSize = 18.dp
                    )
                }
            } else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                if (local.trim() != value) onCommit(local.trim())
            }),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = P.text,
                unfocusedTextColor = P.text,
                focusedBorderColor = P.accent,
                unfocusedBorderColor = P.borderStrong,
                focusedContainerColor = P.bg,
                unfocusedContainerColor = P.bg,
                cursorColor = P.accent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { f ->
                    if (!f.isFocused && local.trim() != value) onCommit(local.trim())
                }
        )
    }
}
