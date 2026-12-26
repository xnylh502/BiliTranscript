package com.example.bilitranscript

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Spa
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bilitranscript.theme.P

/**
 * 模型栏右侧滑出面板 ——「智能搭配顾问 / 推荐搭配设置」：
 *  - 根据手机真实硬件画像（SoC / 核数 / RAM / ARM64 KleidiAI）
 *    与当前已下载的模型 × 已拥有的推理引擎全矩阵交叉核算适配度
 *  - 给出「最快速度 / 最强综合性能 / 识别最舒服」三套动态推荐方案，支持一键应用（同步切模型、引擎、最优线程与去口水词/VAD）
 *  - 展开可查看全部搭配矩阵与兼容性技术理由（不兼容项清晰提示原因与解决路径）
 */
@Composable
fun PairingAdvisorSideDrawer(
    visible: Boolean,
    report: PairingAdvisorReport,
    currentSettings: AppSettings,
    onDismiss: () -> Unit,
    onApply: (PairingEvaluation) -> Unit
) {
    BackHandler(enabled = visible, onBack = onDismiss)

    Box(Modifier.fillMaxSize()) {
        // 半透明遮罩
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(180))
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )
        }

        // 右侧滑入面板（占屏宽 90%，保留左侧呼吸边）
        AnimatedVisibility(
            visible = visible,
            enter = slideInHorizontally(tween(240)) { it } + fadeIn(tween(180)),
            exit = slideOutHorizontally(tween(200)) { it } + fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            Surface(
                color = P.bg,
                shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
                shadowElevation = 14.dp,
                border = BorderStroke(1.dp, P.border),
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.90f)
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    // 顶栏
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(P.tintAccent),
                            contentAlignment = Alignment.Center
                        ) {
                            LIcon(Icons.Rounded.AutoAwesome, P.accent, 19.dp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "智能搭配顾问",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = P.text
                            )
                            Text(
                                "已装 ${report.installedModelCount} 模型 × ${report.availableEngineCount} 引擎实时核算",
                                fontSize = 11.sp,
                                color = P.text3
                            )
                        }
                        RoundIcon(
                            icon = Icons.Rounded.Close,
                            onClick = onDismiss,
                            size = 38.dp,
                            iconSize = 20.dp
                        )
                    }

                    Box(Modifier.fillMaxWidth().height(1.dp).background(P.border))

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // 1. 本机硬件画像与顾问诊断
                        item(key = "device-card") {
                            CardBox(containerColor = P.surface, padding = 13.dp) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    LIcon(Icons.Rounded.Memory, P.info, 18.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        report.device.summary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = P.text,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.height(7.dp))
                                Text(
                                    report.smartTip,
                                    fontSize = 12.sp,
                                    color = P.text2,
                                    lineHeight = 18.sp
                                )
                            }
                        }

                        // 2. 三大动态推荐方案卡片
                        item(key = "section-picks") {
                            Text(
                                "推荐搭配方案（一键生效）",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = P.text3,
                                modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                            )
                        }

                        report.fastest?.let { fast ->
                            item(key = "pick-fastest") {
                                HighlightPairingCard(
                                    badge = "跑得最快",
                                    badgeIcon = Icons.Rounded.Bolt,
                                    accentColor = P.ok,
                                    tintColor = P.tintOk,
                                    eval = fast,
                                    isActive = isCurrentlyApplied(fast, currentSettings),
                                    onApply = { onApply(fast) }
                                )
                            }
                        }

                        report.bestPerformance?.let { best ->
                            item(key = "pick-best") {
                                HighlightPairingCard(
                                    badge = "综合性能最强",
                                    badgeIcon = Icons.Rounded.RocketLaunch,
                                    accentColor = P.accent,
                                    tintColor = P.tintAccent,
                                    eval = best,
                                    isActive = isCurrentlyApplied(best, currentSettings),
                                    onApply = { onApply(best) }
                                )
                            }
                        }

                        report.mostComfortable?.let { comfy ->
                            item(key = "pick-comfy") {
                                HighlightPairingCard(
                                    badge = "识别最舒服",
                                    badgeIcon = Icons.Rounded.Spa,
                                    accentColor = P.info,
                                    tintColor = P.tintInfo,
                                    eval = comfy,
                                    isActive = isCurrentlyApplied(comfy, currentSettings),
                                    onApply = { onApply(comfy) }
                                )
                            }
                        }

                        // 3. 全量适配度矩阵
                        item(key = "section-matrix") {
                            Text(
                                "全部模型 × 引擎适配矩阵（${report.matrix.size} 组）",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = P.text3,
                                modifier = Modifier.padding(start = 4.dp, top = 6.dp)
                            )
                        }

                        items(
                            items = report.matrix,
                            key = { "${it.model.id}::${it.engine.id}" }
                        ) { eval ->
                            MatrixPairingRow(
                                eval = eval,
                                isActive = isCurrentlyApplied(eval, currentSettings),
                                onApply = { onApply(eval) }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun isCurrentlyApplied(eval: PairingEvaluation, s: AppSettings): Boolean =
    !s.useCloudModel && s.selectedModelId == eval.model.id && s.selectedEngineId == eval.engine.id

@Composable
private fun HighlightPairingCard(
    badge: String,
    badgeIcon: ImageVector,
    accentColor: Color,
    tintColor: Color,
    eval: PairingEvaluation,
    isActive: Boolean,
    onApply: () -> Unit
) {
    CardBox(
        containerColor = P.surface,
        borderColor = if (isActive) accentColor else accentColor.copy(alpha = 0.35f),
        padding = 14.dp
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(99.dp))
                    .background(tintColor)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LIcon(badgeIcon, accentColor, 14.dp)
                Text(badge, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = accentColor)
            }
            Spacer(Modifier.width(6.dp))
            CompatPill(eval.compatibility)
            Spacer(Modifier.weight(1f))
            if (eval.isMeasured) {
                TagPill("本机实测", P.tintOk, P.ok)
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = eval.model.name,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = P.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "搭配：${eval.engine.name} · 推荐 ${eval.recommendedThreads} 线程",
            fontSize = 12.sp,
            color = P.text2,
            modifier = Modifier.padding(top = 2.dp)
        )

        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ScoreMetric("速度", eval.speedScore, P.ok, Modifier.weight(1f))
            ScoreMetric("性能", eval.performanceScore, P.accent, Modifier.weight(1f))
            ScoreMetric("舒适", eval.comfortScore, P.info, Modifier.weight(1f))
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = "${eval.minuteEstimateText} · 峰值约 ${eval.estimatedPeakRamMb}MB" +
                if (eval.recommendedCohereClean) " · 自动去口水词" else "",
            fontSize = 11.sp,
            color = P.text3
        )

        eval.reasons.firstOrNull()?.let { r ->
            Text(
                text = r,
                fontSize = 11.sp,
                color = P.text2,
                lineHeight = 16.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isActive) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(tintColor)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LIcon(Icons.Rounded.Check, accentColor, 15.dp)
                    Spacer(Modifier.width(4.dp))
                    Text("当前已应用", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = accentColor)
                }
            } else {
                PrimaryButton(
                    text = "一键应用此搭配",
                    icon = Icons.Rounded.Check,
                    accent = true,
                    onClick = onApply
                )
            }
        }
    }
}

@Composable
private fun ScoreMetric(label: String, score: Int, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(P.subtle)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 10.sp, color = P.text3)
            Spacer(Modifier.weight(1f))
            Text("$score", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = color)
        }
        Spacer(Modifier.height(4.dp))
        ProgressLine(progress = (score / 100f).coerceIn(0f, 1f), color = color, height = 4.dp)
    }
}

@Composable
private fun MatrixPairingRow(
    eval: PairingEvaluation,
    isActive: Boolean,
    onApply: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val incompatible = eval.compatibility == PairingCompatibility.INCOMPATIBLE

    CardBox(
        containerColor = P.surface,
        borderColor = when {
            isActive -> P.accent
            incompatible -> P.err.copy(alpha = 0.25f)
            else -> P.border
        },
        padding = 12.dp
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
                    CompatPill(eval.compatibility)
                    if (isActive) TagPill("当前", P.tintAccent, P.accent)
                }
                Text(
                    "${eval.model.name} × ${eval.engine.name}",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (incompatible) P.text3 else P.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 5.dp)
                )
                Text(
                    if (incompatible) eval.headline
                    else "速度 ${eval.speedScore} · 性能 ${eval.performanceScore} · 舒适 ${eval.comfortScore} · ${eval.minuteEstimateText}",
                    fontSize = 11.sp,
                    color = if (incompatible) P.err else P.text3,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            LIcon(
                icon = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                tint = P.text3,
                size = 20.dp
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                eval.reasons.forEach { reason ->
                    Row(verticalAlignment = Alignment.Top) {
                        if (incompatible) {
                            LIcon(Icons.Rounded.WarningAmber, P.err, 13.dp, Modifier.padding(top = 2.dp))
                            Spacer(Modifier.width(5.dp))
                        } else {
                            Text("• ", fontSize = 11.sp, color = P.accent)
                        }
                        Text(reason, fontSize = 11.sp, color = P.text2, lineHeight = 16.sp)
                    }
                }
                if (eval.canApplyDirectly && !isActive) {
                    Spacer(Modifier.height(4.dp))
                    OutlineButton(
                        text = "应用此组合（${eval.recommendedThreads}核）",
                        icon = Icons.Rounded.Check,
                        color = P.accent,
                        onClick = onApply
                    )
                }
            }
        }
    }
}

@Composable
private fun CompatPill(compat: PairingCompatibility) {
    val (bg, fg) = when (compat) {
        PairingCompatibility.PERFECT -> P.tintOk to P.ok
        PairingCompatibility.GOOD -> P.tintInfo to P.info
        PairingCompatibility.LIMITED -> P.tintWarn to P.warn
        PairingCompatibility.INCOMPATIBLE -> P.tintErr to P.err
    }
    TagPill(text = compat.label, bg = bg, fg = fg)
}
