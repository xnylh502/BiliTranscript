package com.example.bilitranscript

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bilitranscript.theme.P

/**
 * 独立模型引擎库页面（支持 Cohere Transcribe 2.0 Nano、FireRedASR2、Fun-ASR-Nano、Paraformer、Qwen3-ASR 等）。
 * 支持一键多段并行下载、即时取消（保留断点续传）、本地 .tar.bz2/.zip 导入、删除清理与后端概览。
 */
@Composable
fun ModelStoreScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val statuses by viewModel.modelStatuses.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val progress by viewModel.progressUi.collectAsStateWithLifecycle()

    var importTarget by remember { mutableStateOf<AsrModelSpec?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val target = importTarget
        importTarget = null
        if (uri != null && target != null) {
            viewModel.toast("开始导入 ${target.name}…")
            viewModel.importModel(target, uri)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        TopBar(title = "模型引擎库", onBack = onBack)

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 运行时引擎概览卡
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
                                "sherpa-onnx 2.0.4+ · ORT 1.32",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = P.text
                            )
                            Text(
                                "当前后端：${progress.providerLabel} · ${settings.numThreads} 线程 · 端侧离线",
                                fontSize = 12.sp,
                                color = P.text3,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        TagPill(
                            text = if (settings.useCloudModel) "云端" else "离线",
                            bg = if (settings.useCloudModel) P.tintInfo else P.tintOk,
                            fg = if (settings.useCloudModel) P.info else P.ok
                        )
                    }
                }
            }

            // 本地离线 / 云端模式切换
            item(key = "mode-switch") {
                SegmentedChoice(
                    options = listOf(false to "本地离线模型", true to "云端 API 引擎"),
                    selected = settings.useCloudModel,
                    modifier = Modifier.fillMaxWidth()
                ) { cloud ->
                    viewModel.updateSettings { it.copy(useCloudModel = cloud) }
                }
            }

            if (settings.useCloudModel) {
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
            } else {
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
                        "提示：模型均存储在手机本地目录（不占用 APK 体积），支持断点续传；如网络慢可在电脑下好 .tar.bz2 / .zip 后展开卡片选择「导入」。",
                        fontSize = 12.sp,
                        color = P.text3,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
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
    var expanded by remember { mutableStateOf(isFlagship || status.downloading) }

    val borderCol = when {
        selected -> P.accent
        isFlagship -> P.brand.copy(alpha = 0.45f)
        else -> P.border
    }

    CardBox(
        containerColor = P.surface,
        borderColor = borderCol,
        padding = 15.dp
    ) {
        // 顶行：标题 + 徽标 + 展开按钮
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

        // 简介
        Text(
            text = spec.description,
            fontSize = 13.sp,
            color = P.text2,
            lineHeight = 19.sp,
            modifier = Modifier.padding(top = 8.dp)
        )

        // 下载/解压进度条（实时速度 / 剩余时间 / 镜像源或已解出大小 + 取消按钮）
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
                    indeterminate = status.progress < 0.01f,
                    height = 6.dp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val infoText = if (stats != null) {
                        val phasePrefix = stats.phase.ifBlank { if (isExtracting) "解压中" else "下载中" }
                        val pct = "${(status.progress * 100).toInt()}%"
                        val spd = when {
                            stats.bytesPerSec > 0 -> humanSpeed(stats.bytesPerSec)
                            isExtracting -> "准备解压…"
                            else -> "连接中…"
                        }
                        val eta = if (stats.etaSec > 0) "剩 ${humanDuration(stats.etaSec)}" else ""
                        listOf("$phasePrefix $pct", spd, eta, stats.mirror)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                    } else {
                        "准备下载 ${(status.progress * 100).toInt()}%…"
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
                        text = "取消",
                        icon = Icons.Rounded.Close,
                        color = P.err,
                        borderColor = P.err.copy(alpha = 0.35f),
                        onClick = onCancelDownload
                    )
                }
            }
        }

        // 上次失败原因提示（方便用户定位空间不足 / 网络 / 压缩包损坏）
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

        // 展开详情：详细介绍 + 镜像可靠性 + 操作区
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

        // 主操作行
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
                            text = "下载 (${spec.approxSizeMb}MB)",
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

                if (status.installed && !spec.bundled) {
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
