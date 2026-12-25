package com.example.bilitranscript

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bilitranscript.theme.P
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 设置页（v3：分组卡片布局）。
 * 支持三态外观切换（浅色/深色/OLED）、推理引擎后端、Cohere Clean 口语精简、云端 API 与应用内更新检查。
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
    val appContext = LocalContext.current.applicationContext

    val separationReady by produceState(initialValue = false) {
        value = withContext(Dispatchers.IO) {
            runCatching { AppGraph.separator(appContext).isAvailable() }.getOrDefault(false)
        }
    }
    val vadReady by produceState(initialValue = false) {
        value = withContext(Dispatchers.IO) {
            runCatching { VadSegmenter(appContext).isAvailable() }.getOrDefault(false)
        }
    }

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

            // 2. 识别模型与推理引擎
            SettingsGroup(title = "模型与推理引擎") {
                SettingsRow(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "模型引擎库",
                    subtitle = "当前：${progress.engineName}（含 Cohere 2 Nano / FireRedASR2 / Qwen3）",
                    onClick = onOpenModels
                ) {
                    LIcon(Icons.Rounded.ChevronRight, P.text3, 20.dp)
                }

                SettingsRow(
                    icon = Icons.Rounded.Memory,
                    title = "推理加速后端",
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
                        viewModel.updateSettings { it.copy(inferenceProvider = p.code) }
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
                    ThreadsSlider(numThreads = s.numThreads) { v ->
                        viewModel.updateSettings { it.copy(numThreads = v) }
                    }
                }
            }

            // 3. 提取与准确率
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
                    subtitle = if (vadReady) "识别前切掉纯音乐与静音，防止大模型编歌词，同时产出逐句时间轴"
                    else "未检测到内置 VAD 模型"
                ) {
                    AgentSwitch(checked = s.vadSegment) { v ->
                        if (v && !vadReady) viewModel.toast("未检测到 VAD 模型，请检查安装包")
                        else viewModel.updateSettings { it.copy(vadSegment = v) }
                    }
                }

                SettingsRow(
                    icon = Icons.Rounded.CleaningServices,
                    title = "GT-CRN 人声分离（去背景音乐）",
                    subtitle = if (separationReady) "识别前剥离背景音乐与底噪，强 BGM 视频推荐开启"
                    else "未检测到人声分离模型"
                ) {
                    AgentSwitch(checked = s.vocalSeparation) { v ->
                        if (v && !separationReady) viewModel.toast("未检测到人声分离模型")
                        else viewModel.updateSettings { it.copy(vocalSeparation = v) }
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

            // 4. 云端 API 引擎（可选）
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

            // 5. 通用与工具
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

                val ballRunning by FloatingBallService.isRunning.collectAsStateWithLifecycle()
                SettingsRow(
                    icon = Icons.Rounded.BubbleChart,
                    title = if (ballRunning) "桌面悬浮球（运行中）" else "启动桌面悬浮球",
                    subtitle = if (ballRunning) "点击关闭悬浮球，或在通知栏展开/取消任务"
                    else "在 B站 / 抖音内随时呼出后台提取",
                    onClick = onLaunchFloatingBall
                ) {
                    if (ballRunning) {
                        TagPill("关闭", P.tintErr, P.err)
                    } else {
                        LIcon(Icons.Rounded.ChevronRight, P.text3, 20.dp)
                    }
                }

                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LIcon(Icons.Rounded.Key, P.text2, 20.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("B站 Cookie（SESSDATA，选填）", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = P.text)
                    }
                    Text(
                        "用于抓取需要登录才能读取的 B站 官方/AI 字幕，留空则匿名请求",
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

            // 6. 应用更新与关于
            SettingsGroup(title = "更新与关于") {
                SettingsRow(
                    icon = Icons.Rounded.SystemUpdate,
                    title = "启动时静默检查更新",
                    subtitle = "仅在 GitHub 发现新版本时于首页顶部轻提示，不弹窗打扰"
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
                        else -> "当前版本 v${BuildConfig.VERSION_NAME} · sherpa-onnx 2.0.4+ (ORT 1.32)"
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
fun AgentSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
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
private fun ThreadsSlider(numThreads: Int, onCommit: (Int) -> Unit) {
    var local by remember(numThreads) { mutableStateOf(numThreads.toFloat()) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("CPU 推理线程数", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = P.text)
            Spacer(Modifier.weight(1f))
            TagPill("${local.toInt()} 核", P.tintAccent, P.accent)
        }
        Slider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = { onCommit(local.toInt().coerceIn(1, 8)) },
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
