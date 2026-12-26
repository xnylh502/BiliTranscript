package com.example.bilitranscript

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val SHORT_DATE_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM-dd").withZone(ZoneId.systemDefault())

private fun dateBucketLabel(ts: Long, today: LocalDate): String {
    val date = runCatching { Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalDate() }
        .getOrNull() ?: return "更早"
    return when {
        date == today -> "今天"
        date == today.minusDays(1) -> "昨天"
        date.isAfter(today.minusDays(7)) -> "近 7 天"
        else -> "更早"
    }
}

private fun formatShortDate(ts: Long): String =
    runCatching { SHORT_DATE_FMT.format(Instant.ofEpochMilli(ts)) }.getOrDefault("")

/**
 * 极简 AI 风格历史文案页（一行一条，与侧边栏「最近提取」同款清爽质感）：
 *  - 按「今天 / 昨天 / 近 7 天 / 更早」自然分组
 *  - 每条仅展示单行标题 + 极简字数，点击直接打开全文
 *  - 长按或轻点右侧「⋯」呼出复制、收藏、重提、删除操作，彻底杜绝大卡片拉长与文字挤压
 */
@OptIn(ExperimentalFoundationApi::class)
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

    val grouped = remember(filtered) {
        val today = LocalDate.now(ZoneId.systemDefault())
        val order = listOf("今天", "昨天", "近 7 天", "更早")
        val map = filtered.groupBy { dateBucketLabel(it.createdAt, today) }
        order.mapNotNull { label ->
            val list = map[label]
            if (list.isNullOrEmpty()) null else label to list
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
                placeholder = "搜索历史标题或正文…",
                singleLine = true
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SegmentedChoice(
                    options = listOf(
                        false to "全部 (${all.size})",
                        true to "收藏 (${all.count { it.favorite }})"
                    ),
                    selected = onlyFavorites
                ) { onlyFavorites = it }
            }
        }

        Spacer(Modifier.height(8.dp))

        if (filtered.isEmpty()) {
            EmptyHistory(isFiltered = query.isNotBlank() || onlyFavorites)
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 28.dp)
            ) {
                grouped.forEach { (bucket, records) ->
                    item(key = "hdr_$bucket") {
                        Text(
                            text = bucket,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = P.text3,
                            modifier = Modifier.padding(start = 10.dp, top = 12.dp, bottom = 4.dp)
                        )
                    }
                    items(records, key = { it.id }) { record ->
                        MinimalHistoryRow(
                            record = record,
                            showDate = bucket == "更早",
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MinimalHistoryRow(
    record: HistoryRecord,
    showDate: Boolean,
    onClick: () -> Unit,
    onCopy: () -> Unit,
    onFavorite: () -> Unit,
    onReExtract: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val canReExtract = !record.bvid.startsWith("local_") &&
        !record.bvid.startsWith("summary_") &&
        record.bvid.isNotBlank()

    Box(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuExpanded = true }
                )
                .padding(start = 10.dp, end = 4.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (record.favorite) {
                LIcon(Icons.Rounded.Star, P.brand, 14.dp)
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = record.title.ifBlank { "未命名文案" },
                color = P.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (showDate) formatShortDate(record.createdAt) else "${record.wordCount}字",
                fontSize = 12.sp,
                color = P.text4,
                maxLines = 1
            )
            RoundIcon(
                icon = Icons.Rounded.MoreHoriz,
                onClick = { menuExpanded = true },
                tint = P.text4,
                size = 32.dp,
                iconSize = 18.dp
            )
        }

        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            containerColor = P.surface,
            shape = RoundedCornerShape(14.dp)
        ) {
            DropdownMenuItem(
                text = { Text("复制文案", color = P.text, fontSize = 14.sp) },
                leadingIcon = { LIcon(Icons.Rounded.ContentCopy, P.text2, 18.dp) },
                onClick = { menuExpanded = false; onCopy() }
            )
            DropdownMenuItem(
                text = { Text(if (record.favorite) "取消收藏" else "收藏", color = P.text, fontSize = 14.sp) },
                leadingIcon = { LIcon(if (record.favorite) Icons.Rounded.StarOutline else Icons.Rounded.Star, P.brand, 18.dp) },
                onClick = { menuExpanded = false; onFavorite() }
            )
            if (canReExtract) {
                DropdownMenuItem(
                    text = { Text("用当前模型重提", color = P.accent, fontSize = 14.sp) },
                    leadingIcon = { LIcon(Icons.Rounded.Refresh, P.accent, 18.dp) },
                    onClick = { menuExpanded = false; onReExtract() }
                )
            }
            DropdownMenuItem(
                text = { Text("删除", color = P.err, fontSize = 14.sp) },
                leadingIcon = { LIcon(Icons.Rounded.DeleteOutline, P.err, 18.dp) },
                onClick = { menuExpanded = false; onDelete() }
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
                    .size(52.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(P.subtle),
                contentAlignment = Alignment.Center
            ) {
                LIcon(if (isFiltered) Icons.Rounded.Search else Icons.Rounded.History, P.text3, 26.dp)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = if (isFiltered) "没有匹配的文案记录" else "还没有提取记录",
                color = P.text2,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
