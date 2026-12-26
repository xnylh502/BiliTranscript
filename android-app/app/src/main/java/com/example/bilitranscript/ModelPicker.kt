package com.example.bilitranscript

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bilitranscript.theme.P
import kotlinx.coroutines.launch

/**
 * 模型与推理引擎库页面（v3.2）：
 *  - 支持官方模型 + 自由粘贴任意 HuggingFace / ModelScope / GitHub / 直链模型仓库导入
 *  - 支持内置 ORT KleidiAI / XNNPACK / NNAPI + 自由粘贴外部推理引擎仓库或本地/局域网 HTTP 推理服务
 *  - 右侧滑出「智能搭配顾问」抽屉，按已装模型 × 已拥有引擎实时核算最快/最强/最舒服搭配并一键应用
 *  - 集成后台 8 路高速下载保活提醒（一键忽略电池优化 + 通知权限 + 厂商后台白名单指引）
 */
@Composable
fun ModelStoreScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val statuses by viewModel.modelStatuses.collectAsStateWithLifecycle()
    val engines by viewModel.inferenceEngines.collectAsStateWithLifecycle()
    val engineProgress by viewModel.engineDownloadProgress.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val progress by viewModel.progressUi.collectAsStateWithLifecycle()
    val pairingReport by viewModel.pairingReport.collectAsStateWithLifecycle()
    val keepAlive by viewModel.keepAliveStatus.collectAsStateWithLifecycle()

    var activeTab by remember { mutableStateOf(if (settings.useCloudModel) "cloud" else "models") }
    var showAdvisorDrawer by remember { mutableStateOf(false) }
    var showImportModelDialog by remember { mutableStateOf(false) }
    var showImportEngineDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.refreshKeepAliveStatus()
    }

    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refreshKeepAliveStatus()
    }
    val batterySettingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.refreshKeepAliveStatus()
    }

    var importTarget by remember { mutableStateOf<AsrModelSpec?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val target = importTarget
        importTarget = null
        if (uri != null && target != null) {
            viewModel.toast("开始导入 ${target.name}…")
            viewModel.importModel(target, uri)
        }
    }

    val anyDownloading = statuses.any { it.downloading }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            TopBar(
                title = "模型引擎库",
                onBack = onBack,
                actions = {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(P.tintAccent)
                            .clickable {
                                viewModel.recomputePairingReport()
                                showAdvisorDrawer = true
                            }
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LIcon(Icons.Rounded.Tune, P.accent, 15.dp)
                        Text("推荐搭配", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = P.accent)
                    }
                    Spacer(Modifier.width(6.dp))
                }
            )

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. 运行时概览卡 + 一键打开右侧智能搭配顾问
                item(key = "runtime-banner") {
                    CardBox(containerColor = P.surface, padding = 14.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(P.tintAccent),
                                contentAlignment = Alignment.Center
                            ) {
                                LIcon(Icons.Rounded.Memory, P.accent, 21.dp)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    progress.engineName,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = P.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "后端：${progress.providerLabel} · ${settings.numThreads} 核 · ${pairingReport.device.socLabel}",
                                    fontSize = 12.sp,
                                    color = P.text3,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                            }
                            TagPill(
                                text = if (settings.useCloudModel) "云端" else "离线",
                                bg = if (settings.useCloudModel) P.tintInfo else P.tintOk,
                                fg = if (settings.useCloudModel) P.info else P.ok
                            )
                        }
                        pairingReport.bestPerformance?.let { best ->
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(P.subtle)
                                    .clickable {
                                        viewModel.recomputePairingReport()
                                        showAdvisorDrawer = true
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                LIcon(Icons.Rounded.AutoAwesome, P.brand, 15.dp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "顾问最优：${best.model.name} + ${best.engine.name}（${best.minuteEstimateText}）",
                                    fontSize = 11.sp,
                                    color = P.text2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("详情 ›", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = P.accent)
                            }
                        }
                    }
                }

                // 2. 后台高速下载保活提醒条（未完全放行电池优化/通知时自动提醒，防止切后台断流）
                if (!keepAlive.isAllReady || anyDownloading) {
                    item(key = "bg-keepalive-banner") {
                        BackgroundDownloadKeepAliveCard(
                            status = keepAlive,
                            downloading = anyDownloading,
                            onGrantBattery = {
                                batterySettingsLauncher.launch(BackgroundKeepAliveHelper.requestIgnoreBatteryIntent(ctx))
                            },
                            onGrantNotification = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    batterySettingsLauncher.launch(BackgroundKeepAliveHelper.openAppDetailsIntent(ctx))
                                }
                            },
                            onOpenAppSettings = {
                                batterySettingsLauncher.launch(BackgroundKeepAliveHelper.openAppDetailsIntent(ctx))
                            }
                        )
                    }
                }

                // 3. 三标签切换：离线模型 / 推理引擎 / 云端 API
                item(key = "store-tabs") {
                    SegmentedChoice(
                        options = listOf(
                            "models" to "离线模型 (${statuses.size})",
                            "engines" to "推理引擎 (${engines.size})",
                            "cloud" to "云端 API"
                        ),
                        selected = activeTab,
                        modifier = Modifier.fillMaxWidth()
                    ) { tab ->
                        activeTab = tab
                        if (tab == "cloud" && !settings.useCloudModel) {
                            viewModel.updateSettings { it.copy(useCloudModel = true) }
                        } else if (tab != "cloud" && settings.useCloudModel) {
                            viewModel.updateSettings { it.copy(useCloudModel = false) }
                        }
                    }
                }

                when (activeTab) {
                    "models" -> {
                        // 自由粘贴模型仓库链接入口
                        item(key = "import-model-repo-btn") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(P.tintAccent)
                                    .clickable { showImportModelDialog = true }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                LIcon(Icons.Rounded.Add, P.accent, 19.dp)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "复制模型仓库链接自由导入",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = P.accent
                                    )
                                    Text(
                                        "支持 HuggingFace / ModelScope / GitHub Release / .tar.bz2 / .gguf 直链",
                                        fontSize = 11.sp,
                                        color = P.text2,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TagPill("解析", P.surface, P.accent)
                            }
                        }

                        items(statuses, key = { it.spec.id }) { st ->
                            val isSelected = !settings.useCloudModel && settings.selectedModelId == st.spec.id
                            ModelStoreCard(
                                status = st,
                                selected = isSelected,
                                isFlagship = st.spec.id == ModelManager.COHERE_2_NANO.id,
                                onSelect = { viewModel.selectModel(st.spec.id) },
                                onDownload = { viewModel.downloadModel(st.spec) },
                                onCancelDownload = { viewModel.cancelModelDownload(st.spec.id) },
                                onImport = {
                                    importTarget = st.spec
                                    importLauncher.launch(arrayOf("application/zip", "application/x-bzip2", "application/octet-stream", "*/*"))
                                },
                                onDelete = { viewModel.deleteModel(st.spec) }
                            )
                        }

                        item(key = "footer-tip") {
                            Text(
                                "提示：所有下载均通过前台保活服务 8 路并发拉取并支持断点续传；点右上角「推荐搭配」可结合手机硬件查看当前已装模型与推理引擎的最优组合。",
                                fontSize = 12.sp,
                                color = P.text3,
                                lineHeight = 18.sp,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                            )
                        }
                    }

                    "engines" -> {
                        item(key = "import-engine-repo-btn") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(P.tintInfo)
                                    .clickable { showImportEngineDialog = true }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                LIcon(Icons.Rounded.Link, P.info, 19.dp)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "导入外部推理引擎仓库 / 本地服务",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = P.info
                                    )
                                    Text(
                                        "支持 whisper.cpp / MNN / ExecuTorch 仓库，或 Termux/局域网 HTTP 推理端口",
                                        fontSize = 11.sp,
                                        color = P.text2,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TagPill("添加", P.surface, P.info)
                            }
                        }

                        items(engines, key = { it.id }) { eng ->
                            val isSelected = !settings.useCloudModel && settings.selectedEngineId == eng.id
                            InferenceEngineCard(
                                engine = eng,
                                selected = isSelected,
                                downloadProgress = engineProgress[eng.id],
                                onSelect = { viewModel.selectEngine(eng.id) },
                                onPing = { viewModel.pingCustomEngine(eng) },
                                onDownloadAsset = { viewModel.downloadEngineAsset(eng) },
                                onRemove = { viewModel.removeCustomEngine(eng.id) }
                            )
                        }
                    }

                    else -> {
                        item(key = "cloud-hint") {
                            CardBox(containerColor = P.surface, padding = 16.dp) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    LIcon(Icons.Rounded.Cloud, P.info, 22.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Column {
                                        Text("当前已启用云端 API 引擎", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                                        Text(
                                            "模型：${settings.cloudModelName} · 请在「设置 → 云端 API 引擎」中修改接口地址与密钥。",
                                            fontSize = 12.sp,
                                            color = P.text3,
                                            lineHeight = 18.sp,
                                            modifier = Modifier.padding(top = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 右侧滑出「智能搭配顾问」抽屉
        PairingAdvisorSideDrawer(
            visible = showAdvisorDrawer,
            report = pairingReport,
            currentSettings = settings,
            onDismiss = { showAdvisorDrawer = false },
            onApply = { eval ->
                viewModel.applyPairing(eval)
                showAdvisorDrawer = false
            }
        )
    }

    if (showImportModelDialog) {
        ImportModelRepoDialog(
            onDismiss = { showImportModelDialog = false },
            onInspect = { url, name -> viewModel.inspectCustomModelRepo(url, name) },
            onConfirm = { spec, startNow ->
                showImportModelDialog = false
                viewModel.addCustomModel(spec, startDownload = startNow)
            }
        )
    }

    if (showImportEngineDialog) {
        ImportEngineDialog(
            onDismiss = { showImportEngineDialog = false },
            onInspect = { url, name, key, model -> viewModel.inspectCustomEngine(url, name, key, model) },
            onConfirm = { spec ->
                showImportEngineDialog = false
                viewModel.addCustomEngine(spec)
            }
        )
    }
}

@Composable
private fun BackgroundDownloadKeepAliveCard(
    status: BackgroundKeepAliveStatus,
    downloading: Boolean,
    onGrantBattery: () -> Unit,
    onGrantNotification: () -> Unit,
    onOpenAppSettings: () -> Unit
) {
    CardBox(
        containerColor = if (status.isAllReady) P.tintOk else P.tintWarn,
        borderColor = if (status.isAllReady) P.ok.copy(alpha = 0.35f) else P.warn.copy(alpha = 0.45f),
        padding = 12.dp
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LIcon(
                icon = if (status.isAllReady) Icons.Rounded.BatteryChargingFull else Icons.Rounded.NotificationsActive,
                tint = if (status.isAllReady) P.ok else P.warn,
                size = 18.dp
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (status.isAllReady) "后台保活已就绪（8路并发 + WakeLock + Wi-Fi 锁）"
                else if (downloading) "正在下载中：强烈建议开启后台保活，防切后台断流"
                else "后台下载提速与防中断提醒",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (status.isAllReady) P.ok else P.warn
            )
        }
        Text(
            text = status.oemHint,
            fontSize = 11.sp,
            color = P.text2,
            lineHeight = 16.sp,
            modifier = Modifier.padding(top = 5.dp)
        )
        if (!status.isAllReady) {
            Row(
                modifier = Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!status.ignoringBatteryOptimizations) {
                    OutlineButton(
                        text = "忽略电池优化",
                        icon = Icons.Rounded.BatteryChargingFull,
                        color = P.warn,
                        borderColor = P.warn.copy(alpha = 0.45f),
                        onClick = onGrantBattery
                    )
                }
                if (!status.notificationsGranted) {
                    OutlineButton(
                        text = "允许下载通知",
                        icon = Icons.Rounded.NotificationsActive,
                        color = P.accent,
                        onClick = onGrantNotification
                    )
                }
                OutlineButton(
                    text = "应用设置",
                    onClick = onOpenAppSettings
                )
            }
        }
    }
}

@Composable
private fun InferenceEngineCard(
    engine: InferenceEngineSpec,
    selected: Boolean,
    downloadProgress: Float?,
    onSelect: () -> Unit,
    onPing: () -> Unit,
    onDownloadAsset: () -> Unit,
    onRemove: () -> Unit
) {
    CardBox(
        containerColor = P.surface,
        borderColor = if (selected) P.accent else P.border,
        padding = 14.dp
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        engine.name,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = P.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (selected) TagPill("使用中", P.tintAccent, P.accent)
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 5.dp)
                ) {
                    TagPill(engine.kind.label, P.subtle, P.text2)
                    engine.formats.take(2).forEach { fmt ->
                        TagPill(fmt.label, P.tintInfo, P.info)
                    }
                }
            }
            if (!engine.builtIn) {
                RoundIcon(
                    icon = Icons.Rounded.DeleteOutline,
                    onClick = onRemove,
                    style = "danger",
                    size = 34.dp,
                    iconSize = 17.dp
                )
            }
        }

        if (engine.description.isNotBlank()) {
            Text(
                engine.description,
                fontSize = 12.sp,
                color = P.text2,
                lineHeight = 18.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
        if (engine.statusNote.isNotBlank()) {
            Text(
                engine.statusNote,
                fontSize = 11.sp,
                color = P.text3,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        if (downloadProgress != null) {
            Spacer(Modifier.height(8.dp))
            ProgressLine(progress = downloadProgress, color = P.info, height = 5.dp)
            Text("正在下载引擎资产 ${(downloadProgress * 100).toInt()}%…", fontSize = 11.sp, color = P.info, modifier = Modifier.padding(top = 4.dp))
        }

        Row(
            modifier = Modifier.padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (engine.isDirectlyExecutable && !selected) {
                PrimaryButton(text = "切换启用", icon = Icons.Rounded.Check, onClick = onSelect)
            }
            if (engine.kind == EngineKind.LOCAL_OR_LAN_HTTP) {
                OutlineButton(text = "延迟测速", icon = Icons.Rounded.Speed, color = P.info, onClick = onPing)
            }
            if (engine.kind == EngineKind.EXTERNAL_REPO_RUNTIME && engine.assetDownloadUrl.isNotBlank() && downloadProgress == null) {
                OutlineButton(
                    text = if (engine.isAssetDownloaded) "重新下载包" else "下载引擎包",
                    icon = Icons.Rounded.Download,
                    color = P.accent,
                    onClick = onDownloadAsset
                )
            }
        }
    }
}

@Composable
private fun ImportModelRepoDialog(
    onDismiss: () -> Unit,
    onInspect: suspend (url: String, name: String) -> ModelRepoInspectResult,
    onConfirm: (AsrModelSpec, startDownload: Boolean) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var customName by remember { mutableStateOf("") }
    var probing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<ModelRepoInspectResult?>(null) }

    AlertDialog(
        onDismissRequest = { if (!probing) onDismiss() },
        containerColor = P.surface,
        title = { Text("导入自定义模型仓库", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = P.text) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "粘贴 HuggingFace、ModelScope、GitHub Release 或 .tar.bz2/.gguf 直链，自动分析格式、镜像通道与端侧兼容性。",
                    fontSize = 12.sp,
                    color = P.text3,
                    lineHeight = 17.sp
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; preview = null; error = null },
                    label = { Text("模型仓库 / 直链 URL", fontSize = 12.sp) },
                    placeholder = { Text("https://huggingface.co/... 或 modelscope.cn/...", fontSize = 12.sp, color = P.text4) },
                    singleLine = true,
                    trailingIcon = {
                        RoundIcon(
                            icon = Icons.Rounded.ContentPaste,
                            onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty().trim()
                                if (clip.isNotBlank()) {
                                    url = clip
                                    preview = null
                                    error = null
                                }
                            },
                            size = 34.dp,
                            iconSize = 17.dp
                        )
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = P.accent,
                        unfocusedBorderColor = P.borderStrong,
                        focusedTextColor = P.text,
                        unfocusedTextColor = P.text
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customName,
                    onValueChange = { customName = it },
                    label = { Text("自定义显示名称（选填）", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = P.accent,
                        unfocusedBorderColor = P.borderStrong,
                        focusedTextColor = P.text,
                        unfocusedTextColor = P.text
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                if (probing) {
                    ProgressLine(progress = 0.4f, indeterminate = true, color = P.accent)
                    Text("正在实时探测仓库文件结构与镜像通道…", fontSize = 12.sp, color = P.accent)
                }
                if (!error.isNullOrBlank()) {
                    Text(error!!, fontSize = 12.sp, color = P.err, lineHeight = 17.sp)
                }
                preview?.let { res ->
                    CardBox(containerColor = P.bg, borderColor = if (res.canRunNatively) P.ok.copy(alpha = 0.45f) else P.warn.copy(alpha = 0.45f), padding = 11.dp) {
                        Text(res.spec.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                        Text(
                            "${res.sourcePlatform} · ${res.spec.format.label} · 约 ${res.spec.approxSizeMb} MB · ${res.detectedFiles.size} 个文件",
                            fontSize = 11.sp,
                            color = P.text3,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                        Text(
                            res.compatibilitySummary,
                            fontSize = 12.sp,
                            color = if (res.canRunNatively) P.ok else P.warn,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                        res.warning?.let { w ->
                            Text(w, fontSize = 11.sp, color = P.err, lineHeight = 16.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (preview != null) {
                TextButton(onClick = { onConfirm(preview!!.spec, true) }) {
                    Text("加入并下载", color = P.accent, fontWeight = FontWeight.SemiBold)
                }
            } else {
                TextButton(
                    enabled = !probing && url.isNotBlank(),
                    onClick = {
                        scope.launch {
                            probing = true
                            error = null
                            try {
                                preview = onInspect(url, customName)
                            } catch (e: Exception) {
                                error = e.message ?: "解析失败"
                            } finally {
                                probing = false
                            }
                        }
                    }
                ) {
                    Text("解析仓库", color = P.accent, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            Row {
                if (preview != null) {
                    TextButton(onClick = { onConfirm(preview!!.spec, false) }) {
                        Text("仅收藏", color = P.text2)
                    }
                }
                TextButton(onClick = onDismiss) { Text("取消", color = P.text3) }
            }
        }
    )
}

@Composable
private fun ImportEngineDialog(
    onDismiss: () -> Unit,
    onInspect: suspend (url: String, name: String, apiKey: String, model: String) -> EngineInspectResult,
    onConfirm: (InferenceEngineSpec) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var customName by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var defaultModel by remember { mutableStateOf("") }
    var probing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<EngineInspectResult?>(null) }

    AlertDialog(
        onDismissRequest = { if (!probing) onDismiss() },
        containerColor = P.surface,
        title = { Text("导入推理引擎 / 本地服务", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = P.text) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "可粘贴 GitHub 推理引擎仓库（如 whisper.cpp / MNN / ExecuTorch / sherpa-onnx），或填写手机 Termux / 局域网启动的推理服务地址（如 http://127.0.0.1:8080/inference）。",
                    fontSize = 12.sp,
                    color = P.text3,
                    lineHeight = 17.sp
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; preview = null; error = null },
                    label = { Text("引擎仓库或 HTTP 推理地址", fontSize = 12.sp) },
                    placeholder = { Text("https://github.com/ggml-org/whisper.cpp", fontSize = 12.sp, color = P.text4) },
                    singleLine = true,
                    trailingIcon = {
                        RoundIcon(
                            icon = Icons.Rounded.ContentPaste,
                            onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty().trim()
                                if (clip.isNotBlank()) {
                                    url = clip
                                    preview = null
                                    error = null
                                }
                            },
                            size = 34.dp,
                            iconSize = 17.dp
                        )
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = P.info,
                        unfocusedBorderColor = P.borderStrong,
                        focusedTextColor = P.text,
                        unfocusedTextColor = P.text
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customName,
                    onValueChange = { customName = it },
                    label = { Text("引擎名称（选填）", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (url.startsWith("http://", true) || url.contains("/v1/") || url.contains("/inference")) {
                    OutlinedTextField(
                        value = defaultModel,
                        onValueChange = { defaultModel = it },
                        label = { Text("默认模型名（选填，如 ggml-large-v3-turbo）", fontSize = 12.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("Bearer Token / Key（无认证留空）", fontSize = 12.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (probing) {
                    ProgressLine(progress = 0.4f, indeterminate = true, color = P.info)
                    Text("正在探测推理引擎版本与连通性…", fontSize = 12.sp, color = P.info)
                }
                if (!error.isNullOrBlank()) {
                    Text(error!!, fontSize = 12.sp, color = P.err, lineHeight = 17.sp)
                }
                preview?.let { res ->
                    CardBox(containerColor = P.bg, borderColor = P.info.copy(alpha = 0.45f), padding = 11.dp) {
                        Text(res.spec.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = P.text)
                        Text(
                            "${res.spec.kind.label} · ${res.spec.version}",
                            fontSize = 11.sp,
                            color = P.text3,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                        Text(res.compatHint, fontSize = 12.sp, color = P.text2, lineHeight = 17.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        },
        confirmButton = {
            if (preview != null) {
                TextButton(onClick = { onConfirm(preview!!.spec) }) {
                    Text("确认接入", color = P.info, fontWeight = FontWeight.SemiBold)
                }
            } else {
                TextButton(
                    enabled = !probing && url.isNotBlank(),
                    onClick = {
                        scope.launch {
                            probing = true
                            error = null
                            try {
                                preview = onInspect(url, customName, apiKey, defaultModel)
                            } catch (e: Exception) {
                                error = e.message ?: "探测失败"
                            } finally {
                                probing = false
                            }
                        }
                    }
                ) {
                    Text("探测引擎", color = P.info, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = P.text3) }
        }
    )
}

@Composable
private fun ModelStoreCard(
    status: ModelStatus,
    selected: Boolean,
    isFlagship: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onImport: () -> Unit,
    onDelete: () -> Unit
) {
    val spec = status.spec
    var expanded by remember { mutableStateOf(isFlagship || status.downloading || spec.custom) }

    val borderCol = when {
        selected -> P.accent
        isFlagship -> P.brand.copy(alpha = 0.45f)
        spec.custom -> P.info.copy(alpha = 0.35f)
        else -> P.border
    }

    CardBox(
        containerColor = P.surface,
        borderColor = borderCol,
        padding = 15.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isFlagship) {
                        LIcon(Icons.Rounded.AutoAwesome, P.brand, 16.dp)
                    }
                    Text(
                        text = spec.name,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = P.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 5.dp)
                ) {
                    TierBadge(spec.tier)
                    if (spec.custom) {
                        TagPill("自定义", P.tintInfo, P.info)
                    }
                    if (spec.format != ModelFormat.ONNX_SHERPA) {
                        TagPill(spec.format.label, P.tintWarn, P.warn)
                    }
                    Text(
                        text = "约 ${spec.approxSizeMb} MB",
                        fontSize = 12.sp,
                        color = P.text3
                    )
                    if (status.installed) {
                        TagPill(
                            text = if (selected) "使用中" else "已安装",
                            bg = if (selected) P.tintAccent else P.tintOk,
                            fg = if (selected) P.accent else P.ok
                        )
                    }
                }
            }
            LIcon(
                icon = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                tint = P.text3,
                size = 20.dp
            )
        }

        Text(
            text = spec.description,
            fontSize = 13.sp,
            color = P.text2,
            lineHeight = 19.sp,
            modifier = Modifier.padding(top = 8.dp)
        )

        AnimatedVisibility(
            visible = status.downloading,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            val stats = status.stats
            val isExtracting = stats?.isExtracting == true
            Column(Modifier.padding(top = 12.dp)) {
                ProgressLine(
                    progress = status.progress,
                    color = if (isExtracting) P.brand else P.accent,
                    indeterminate = !isExtracting && status.progress < 0.02f,
                    height = 6.dp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val infoText = if (stats != null) {
                        val phasePrefix = stats.phase.ifBlank { if (isExtracting) "解压中" else "后台下载" }
                        val pct = "${(status.progress * 100).toInt()}%"
                        val spd = when {
                            stats.bytesPerSec > 0 -> humanSpeed(stats.bytesPerSec)
                            isExtracting -> "写入中…"
                            else -> "连接中…"
                        }
                        val eta = if (stats.etaSec > 0) "剩 ${humanDuration(stats.etaSec)}" else ""
                        listOf("$phasePrefix $pct", spd, eta, stats.mirror)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                    } else {
                        "准备后台 8 路下载 ${(status.progress * 100).toInt()}%…"
                    }
                    Text(
                        text = infoText,
                        fontSize = 11.sp,
                        color = if (isExtracting) P.accent else P.text3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlineButton(
                        text = "暂停",
                        icon = Icons.Rounded.Close,
                        color = P.err,
                        borderColor = P.err.copy(alpha = 0.35f),
                        onClick = onCancelDownload
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = !status.downloading && !status.installed && !status.lastError.isNullOrBlank(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Text(
                text = "上次失败：${status.lastError.orEmpty()}",
                fontSize = 11.sp,
                color = P.err,
                lineHeight = 16.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(P.tintErr)
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(Modifier.padding(top = 10.dp)) {
                if (spec.longDescription.isNotBlank()) {
                    Text(
                        text = spec.longDescription,
                        fontSize = 12.sp,
                        color = P.text3,
                        lineHeight = 18.sp
                    )
                }
                if (spec.reliabilityNote.isNotBlank()) {
                    Text(
                        text = "通道：${spec.reliabilityNote}",
                        fontSize = 11.sp,
                        color = P.text4,
                        modifier = Modifier.padding(top = 5.dp)
                    )
                }
            }
        }

        if (!status.downloading) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when {
                    status.installed && selected -> {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(P.tintAccent)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LIcon(Icons.Rounded.Check, P.accent, 16.dp)
                            Spacer(Modifier.width(5.dp))
                            Text("当前生效", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = P.accent)
                        }
                    }
                    status.installed -> {
                        PrimaryButton(
                            text = "切换启用",
                            icon = Icons.Rounded.Check,
                            onClick = onSelect
                        )
                    }
                    spec.files.isNotEmpty() -> {
                        PrimaryButton(
                            text = "高速下载 (${spec.approxSizeMb}MB)",
                            icon = Icons.Rounded.Download,
                            accent = isFlagship,
                            onClick = onDownload
                        )
                    }
                }

                if (!spec.bundled) {
                    OutlineButton(
                        text = "导入",
                        icon = Icons.Rounded.FolderOpen,
                        onClick = onImport
                    )
                }

                Spacer(Modifier.weight(1f))

                if ((status.installed || spec.custom) && !spec.bundled) {
                    RoundIcon(
                        icon = Icons.Rounded.DeleteOutline,
                        onClick = onDelete,
                        style = "danger",
                        size = 36.dp,
                        iconSize = 18.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun TierBadge(tier: ModelTier) {
    val (bg, fg) = when (tier) {
        ModelTier.BUNDLED -> P.subtle to P.text2
        ModelTier.LIGHT -> P.tintOk to P.ok
        ModelTier.MID -> P.tintAccent to P.accent
        ModelTier.HEAVY -> P.tintWarn to P.warn
    }
    TagPill(text = tier.label, bg = bg, fg = fg)
}

/** 首页底部选项面板中使用的紧凑已安装模型快切条。 */
@Composable
fun QuickModelStrip(
    statuses: List<ModelStatus>,
    selectedId: String,
    useCloudModel: Boolean,
    onSelect: (AsrModelSpec) -> Unit,
    onOpenStore: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        statuses.filter { it.installed || it.spec.id == ModelManager.COHERE_2_NANO.id }.forEach { st ->
            val active = !useCloudModel && st.spec.id == selectedId
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (active) P.tintAccent else P.surface,
                border = BorderStroke(1.dp, if (active) P.accent else P.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable {
                        if (st.installed) onSelect(st.spec) else onOpenStore()
                    }
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            st.spec.name,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = P.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            if (st.installed) "已就绪 · 约 ${st.spec.approxSizeMb}MB"
                            else "未安装 · 去模型库一键下载 (${st.spec.approxSizeMb}MB)",
                            fontSize = 11.sp,
                            color = if (st.installed) P.text3 else P.accent
                        )
                    }
                    if (active) {
                        LIcon(Icons.Rounded.Check, P.accent, 19.dp)
                    } else if (!st.installed) {
                        TagPill("去下载", P.tintAccent, P.accent)
                    }
                }
            }
        }
    }
}

fun humanSpeed(bytesPerSec: Long): String = when {
    bytesPerSec >= 1024L * 1024 -> "%.1f MB/s".format(bytesPerSec / 1024.0 / 1024.0)
    bytesPerSec >= 1024L -> "%.0f KB/s".format(bytesPerSec / 1024.0)
    else -> "$bytesPerSec B/s"
}

fun humanDuration(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return when {
        h > 0 -> "${h}时${m}分"
        m > 0 -> "${m}分${s}秒"
        else -> "${s}秒"
    }
}
