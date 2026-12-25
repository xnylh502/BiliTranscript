package com.example.bilitranscript

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val HISTORY_DATE_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())

private fun formatHistoryDate(ts: Long): String =
    runCatching { HISTORY_DATE_FMT.format(Instant.ofEpochMilli(ts)) }.getOrDefault("")

private fun platformOfBvid(bvid: String): String = when {
    bvid.startsWith("dy_") -> "抖音"
    bvid.startsWith("xhs_") -> "小红书"
    bvid.startsWith("ks_") -> "快手"
    bvid.startsWith("local_") -> "本地文件"
    bvid.startsWith("BV") -> "B站"
    else -> ""
}

/**
 * 历史文案页（v3）：
 *  - 支持全文/标题实时搜索 + 全部/仅收藏筛选
 *  - 卡片展示平台徽标、识别模型、字数、时间轴标识
 *  - 支持一键复制、使用当前新引擎（如 Cohere 2 Nano）重新提取、收藏与删除
 */
@Composable
fun HistoryScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onOpen: (HistoryRecord) -> Unit,
    onReExtract: (HistoryRecord) -> Unit
) {
    val all by viewModel.history.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var onlyFavorites by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }

    val filtered = remember(all, query, onlyFavorites) {
        all.filter { rec ->
            val favOk = !onlyFavorites || rec.favorite
            val queryOk = query.isBlank() ||
                rec.title.contains(query, ignoreCase = true) ||
                rec.text.contains(query, ignoreCase = true) ||
                rec.source.contains(query, ignoreCase = true)
            favOk && queryOk
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        TopBar(
            title = "历史文案 (${all.size})",
            onBack = onBack,
            actions = {
                if (all.isNotEmpty()) {
                    RoundIcon(
                        icon = Icons.Rounded.DeleteOutline,
                        onClick = { showClearDialog = true },
                        tint = P.err,
                        size = 42.dp,
                        iconSize = 20.dp
                    )
                }
            }
        )

        Column(Modifier.padding(horizontal = 16.dp)) {
            AgentTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索标题、文案正文或模型名…",
                singleLine = true
            )
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SegmentedChoice(
                    options = listOf(false to "全部 (${all.size})", true to "收藏 (${all.count { it.favorite }})"),
                    selected = onlyFavorites
                ) { onlyFavorites = it }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (filtered.isEmpty()) {
            EmptyHistory(isFiltered = query.isNotBlank() || onlyFavorites)
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)
            ) {
                items(filtered, key = { it.id }) { record ->
                    HistoryCard(
                        record = record,
                        onClick = { onOpen(record) },
                        onCopy = { viewModel.copyText(record.text, "已复制「${record.title.take(12)}」") },
                        onFavorite = { viewModel.toggleFavorite(record.id) },
                        onReExtract = { onReExtract(record) },
                        onDelete = { viewModel.deleteHistory(record.id) }
                    )
                }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            containerColor = P.surface,
            title = { Text("清空全部历史文案？", color = P.text, fontWeight = FontWeight.SemiBold) },
            text = { Text("此操作会删除所有已保存的历史记录，且不可恢复。", color = P.text2, fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = { viewModel.clearHistory(); showClearDialog = false }) {
                    Text("清空", color = P.err, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("取消", color = P.text2)
                }
            }
        )
    }
}

@Composable
private fun HistoryCard(
    record: HistoryRecord,
    onClick: () -> Unit,
    onCopy: () -> Unit,
    onFavorite: () -> Unit,
    onReExtract: () -> Unit,
    onDelete: () -> Unit
) {
    val starColor by animateColorAsState(if (record.favorite) P.brand else P.text4, label = "star")
    val platform = platformOfBvid(record.bvid)
    val canReExtract = !record.bvid.startsWith("local_") && record.bvid.isNotBlank()

    CardBox(onClick = onClick, padding = 14.dp, radius = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = record.title.ifBlank { "未命名文案" },
                color = P.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(6.dp))
            RoundIcon(
                icon = if (record.favorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                onClick = onFavorite,
                tint = starColor,
                size = 34.dp,
                iconSize = 20.dp
            )
        }

        Text(
            text = record.text,
            color = P.text2,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp)
        )

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (platform.isNotEmpty()) PlatformTag(platform)
            TagPill(record.source, P.tintAccent, P.accent)
            if (record.segments.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(P.subtle)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LIcon(Icons.Rounded.Subtitles, P.text3, 12.dp)
                    Spacer(Modifier.width(3.dp))
                    Text("SRT", fontSize = 10.sp, color = P.text3, fontWeight = FontWeight.Medium)
                }
            }
            Spacer(Modifier.weight(1f))
            Text("${record.wordCount} 字 · ${formatHistoryDate(record.createdAt)}", fontSize = 11.sp, color = P.text4)
        }

        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(P.border))
        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlineButton("复制", icon = Icons.Rounded.ContentCopy, onClick = onCopy)
            if (canReExtract) {
                OutlineButton("重提", icon = Icons.Rounded.Refresh, color = P.accent, onClick = onReExtract)
            }
            Spacer(Modifier.weight(1f))
            RoundIcon(
                icon = Icons.Rounded.DeleteOutline,
                onClick = onDelete,
                tint = P.err.copy(alpha = 0.85f),
                size = 34.dp,
                iconSize = 18.dp
            )
        }
    }
}

@Composable
private fun EmptyHistory(isFiltered: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(P.subtle),
                contentAlignment = Alignment.Center
            ) {
                LIcon(if (isFiltered) Icons.Rounded.Search else Icons.Rounded.History, P.text3, 28.dp)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = if (isFiltered) "没有匹配的文案记录" else "还没有提取记录",
                color = P.text2,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = if (isFiltered) "换个关键词或取消收藏筛选试试" else "每次提取完成后会自动保存在这里，支持随时回看与导出 SRT",
                color = P.text3,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}
