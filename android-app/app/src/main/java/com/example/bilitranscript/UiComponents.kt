package com.example.bilitranscript

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bilitranscript.theme.P
import com.example.bilitranscript.theme.PlatformColors
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// =============================================================================
// 品牌动态星芒声波标志 WaveSpark（withFrameNanos 丝滑 60/120fps，零卡顿）
// =============================================================================

private val SPARK_RAYS = floatArrayOf(0.32f, 0.22f, 0.29f, 0.21f, 0.30f, 0.23f, 0.28f, 0.22f)

/**
 * 「文案绫波」动态星芒声波标志：
 *  - 静态态：精致 8 芒星芒 + 中心内核
 *  - 思考/识别态（busy = true）：各光芒随相位依次舒展脉动并微微缓转
 */
@Composable
fun WaveSpark(
    size: Dp,
    busy: Boolean = false,
    color: Color = P.brand,
    modifier: Modifier = Modifier
) {
    var t by remember { mutableFloatStateOf(-1f) }
    LaunchedEffect(busy) {
        if (!busy) {
            t = -1f
            return@LaunchedEffect
        }
        val start = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                t = (now - start) / 1e9f
            }
        }
    }
    Canvas(modifier.size(size)) {
        drawWaveSpark(color, if (busy) t.coerceAtLeast(0f) else null)
    }
}

private fun DrawScope.drawWaveSpark(color: Color, t: Float?) {
    val s = minOf(size.width, size.height)
    val cx = size.width / 2f
    val cy = size.height / 2f
    val period = 1.45f
    val globalRot = if (t == null) 0f else (t * 22f) % 360f

    translate(0f, 0f) {
        SPARK_RAYS.forEachIndexed { i, baseLen ->
            val wave = if (t == null) 1f else 1f + 0.20f * sin(t * 2f * PI.toFloat() / period - i * 0.78f)
            val len = baseLen * s * wave
            val angle = -90f + 45f * i + globalRot
            rotate(angle, pivot = Offset(cx, cy)) {
                drawPath(
                    taperedRay(cx, cy, len, wBase = 0.11f * s, wTip = 0.068f * s),
                    color
                )
            }
        }
        val coreScale = if (t == null) 1f else 1f + 0.08f * cos(t * 2f * PI.toFloat() / period)
        drawCircle(color, radius = 0.115f * s * coreScale, center = Offset(cx, cy))
    }
}

private fun taperedRay(cx: Float, cy: Float, length: Float, wBase: Float, wTip: Float): Path {
    val r = wTip / 2f
    val tipX = maxOf(length - r, r)
    return Path().apply {
        moveTo(cx, cy - wBase / 2f)
        lineTo(cx + tipX, cy - r)
        arcTo(Rect(cx + tipX - r, cy - r, cx + tipX + r, cy + r), -90f, 180f, false)
        lineTo(cx, cy + wBase / 2f)
        close()
    }
}

/**
 * 橙色神经元伸缩跳动动效（用于「文案总结排序 · 压缩中…」）：
 *  - 外层橙色能量光晕柔和呼吸扩散
 *  - 6 条橙色树突纤维与突触末梢沿放射轴依次弹性伸缩跳动
 *  - 中心神经元胞体随心跳节拍微微缩放，丝滑呈现聚合压缩感
 */
@Composable
fun NeuronCompressPulse(
    size: Dp = 44.dp,
    color: Color = P.brand,
    modifier: Modifier = Modifier
) {
    var t by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                t = (now - start) / 1e9f
            }
        }
    }
    Canvas(modifier.size(size)) {
        val s = minOf(this.size.width, this.size.height)
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val omega = 2f * PI.toFloat() / 1.18f

        // 1. 呼吸光晕涟漪（两圈错相）
        val pulseA = (t % 1.4f) / 1.4f
        val pulseB = ((t + 0.7f) % 1.4f) / 1.4f
        drawCircle(
            color = color.copy(alpha = (1f - pulseA) * 0.24f),
            radius = s * (0.18f + 0.30f * pulseA),
            center = Offset(cx, cy)
        )
        drawCircle(
            color = color.copy(alpha = (1f - pulseB) * 0.18f),
            radius = s * (0.16f + 0.28f * pulseB),
            center = Offset(cx, cy)
        )

        // 2. 6 条橙色神经元树突 + 末端突触球弹性伸缩跳动
        val rotDeg = (t * 28f) % 360f
        for (i in 0 until 6) {
            val phase = t * omega - i * 0.85f
            val stretch = 0.56f + 0.44f * (0.5f + 0.5f * sin(phase))
            val angleRad = Math.toRadians((i * 60.0 + rotDeg))
            val reach = s * 0.41f * stretch
            val tipX = cx + (cos(angleRad) * reach).toFloat()
            val tipY = cy + (sin(angleRad) * reach).toFloat()

            drawLine(
                color = color.copy(alpha = 0.55f + 0.40f * stretch),
                start = Offset(cx, cy),
                end = Offset(tipX, tipY),
                strokeWidth = s * (0.048f + 0.022f * stretch),
                cap = androidx.compose.ui.graphics.StrokeCap.Round
            )
            drawCircle(
                color = color,
                radius = s * (0.055f + 0.036f * stretch),
                center = Offset(tipX, tipY)
            )
        }

        // 3. 中心橙色神经元胞体弹性跳动
        val coreBeat = 0.86f + 0.26f * (0.5f + 0.5f * sin(t * omega * 1.15f))
        drawCircle(
            color = color,
            radius = s * 0.165f * coreBeat,
            center = Offset(cx, cy)
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.32f),
            radius = s * 0.065f * coreBeat,
            center = Offset(cx - s * 0.035f, cy - s * 0.035f)
        )
    }
}

// =============================================================================
// 基础容器与按钮（高质感细边框 + 胶囊操作按钮）
// =============================================================================

@Composable
fun AppBackground(content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(P.bg),
        content = content
    )
}

@Composable
fun LIcon(
    icon: ImageVector,
    tint: Color = P.text2,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier
) {
    Icon(icon, contentDescription = null, tint = tint, modifier = modifier.size(size))
}

/** 极简圆角卡片 + 1dp 细边框（浅色纯白 / 深色炭灰 / OLED #121212）。 */
@Composable
fun CardBox(
    modifier: Modifier = Modifier,
    containerColor: Color = P.surface,
    borderColor: Color = P.border,
    radius: Dp = 18.dp,
    padding: Dp = 16.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(radius)
    Surface(
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier)
    ) {
        Column(Modifier.padding(padding), content = content)
    }
}

/** 主按钮：深墨底白字胶囊（深色模式反色）。 */
@Composable
fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    accent: Boolean = false,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = when {
            !enabled && accent -> P.accentOff
            !enabled -> P.primaryOff
            accent -> P.accent
            else -> P.primary
        },
        animationSpec = tween(180),
        label = "btnBg"
    )
    val fg = if (accent) P.onAccent else P.onPrimary
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            LIcon(icon, fg, 17.dp)
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** 次要按钮：细边框胶囊。 */
@Composable
fun OutlineButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    color: Color = P.text,
    borderColor: Color = P.borderStrong,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .border(1.dp, borderColor, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            LIcon(icon, color, 16.dp)
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** 圆形图标按钮：ghost / outline / primary / accent / soft / danger */
@Composable
fun RoundIcon(
    icon: ImageVector,
    onClick: () -> Unit,
    style: String = "ghost",
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp,
    tint: Color? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val bg = when (style) {
        "primary" -> if (enabled) P.primary else P.primaryOff
        "accent" -> if (enabled) P.accent else P.accentOff
        "soft" -> P.subtle
        "danger" -> P.tintErr
        else -> Color.Transparent
    }
    val fg = tint ?: when (style) {
        "primary" -> P.onPrimary
        "accent" -> P.onAccent
        "danger" -> P.err
        else -> if (enabled) P.text2 else P.text4
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .then(if (style == "outline") Modifier.border(1.dp, P.borderStrong, CircleShape) else Modifier)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        LIcon(icon, fg, iconSize)
    }
}

/** 平台徽标：彩色小圆点 + 平台名 */
@Composable
fun PlatformTag(name: String, modifier: Modifier = Modifier) {
    if (name.isBlank()) return
    Row(
        modifier = modifier
            .clip(CircleShape)
            .border(1.dp, P.borderStrong, CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(PlatformColors[name] ?: P.brand)
        )
        Spacer(Modifier.width(5.dp))
        Text(name, fontSize = 11.sp, color = P.text2, maxLines = 1, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun TagPill(
    text: String,
    bg: Color = P.tintAccent,
    fg: Color = P.accent,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Text(
        text = text,
        color = fg,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

/** 丝滑流光进度条：带 spring 平滑填充 + 流动高光条。 */
@Composable
fun ProgressLine(
    progress: Float,
    color: Color = P.accent,
    modifier: Modifier = Modifier,
    indeterminate: Boolean = false,
    height: Dp = 5.dp
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "progressLine"
    )
    var shimmer by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(indeterminate) {
        if (!indeterminate) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                shimmer = ((now - start) / 1e9f % 1.5f) / 1.5f
            }
        }
    }
    val track = P.track
    Canvas(modifier.fillMaxWidth().height(height)) {
        val r = CornerRadius(size.height / 2f)
        drawRoundRect(track, cornerRadius = r)
        if (animatedProgress > 0f) {
            drawRoundRect(
                color = color,
                size = Size(maxOf(size.height, size.width * animatedProgress), size.height),
                cornerRadius = r
            )
        }
        if (indeterminate) {
            val seg = size.width * 0.28f
            val x = -seg + (size.width + seg) * shimmer
            drawRoundRect(
                color = if (animatedProgress > 0f) Color.White.copy(alpha = 0.42f) else color,
                topLeft = Offset(x, 0f),
                size = Size(seg, size.height),
                cornerRadius = r
            )
        }
    }
}

/** 页面顶栏：返回箭头 + 居中标题 + 右侧操作 */
@Composable
fun TopBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 6.dp)
    ) {
        RoundIcon(
            icon = Icons.AutoMirrored.Rounded.ArrowBack,
            onClick = onBack,
            size = 44.dp,
            iconSize = 22.dp,
            tint = P.text,
            modifier = Modifier.align(Alignment.CenterStart)
        )
        Text(
            text = title,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = P.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 52.dp)
        )
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
            content = actions
        )
    }
}

/** 设置分组容器（分组卡片）。 */
@Composable
fun SettingsGroup(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier) {
        if (title != null) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = P.text3,
                modifier = Modifier.padding(start = 6.dp, bottom = 7.dp)
            )
        }
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = P.surface,
            border = BorderStroke(1.dp, P.border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(content = content)
        }
    }
}

/** 自适应宽度的设置行：右侧控件宽时自动折到下方，避免窄屏/大字号挤压竖排。 */
@Composable
fun SettingsRow(
    icon: ImageVector? = null,
    title: String,
    subtitle: String? = null,
    subtitleColor: Color? = null,
    divider: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                LIcon(icon, P.text2, 21.dp)
                Spacer(Modifier.width(13.dp))
            }
            Layout(
                modifier = Modifier.weight(1f),
                content = {
                    Column {
                        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = P.text)
                        if (!subtitle.isNullOrEmpty()) {
                            Text(
                                text = subtitle,
                                fontSize = 12.sp,
                                color = subtitleColor ?: P.text3,
                                lineHeight = 17.sp,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                    Box { trailing?.invoke() }
                }
            ) { measurables, constraints ->
                val gap = 10.dp.roundToPx()
                val trailingPlaceable = measurables[1].measure(Constraints(maxWidth = constraints.maxWidth))
                val side = constraints.maxWidth - (if (trailingPlaceable.width > 0) trailingPlaceable.width + gap else 0)
                if (trailingPlaceable.width == 0 || side >= constraints.maxWidth * 0.52f) {
                    val textPlaceable = measurables[0].measure(Constraints(maxWidth = side.coerceAtLeast(0)))
                    val h = maxOf(textPlaceable.height, trailingPlaceable.height)
                    layout(constraints.maxWidth, h) {
                        textPlaceable.place(0, (h - textPlaceable.height) / 2)
                        trailingPlaceable.place(constraints.maxWidth - trailingPlaceable.width, (h - trailingPlaceable.height) / 2)
                    }
                } else {
                    val textPlaceable = measurables[0].measure(Constraints(maxWidth = constraints.maxWidth))
                    layout(constraints.maxWidth, textPlaceable.height + gap + trailingPlaceable.height) {
                        textPlaceable.place(0, 0)
                        trailingPlaceable.place(0, textPlaceable.height + gap)
                    }
                }
            }
        }
        if (divider) {
            Box(
                Modifier
                    .padding(start = if (icon != null) 50.dp else 16.dp)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(P.border)
            )
        }
    }
}

/** 分段胶囊选择器（平滑颜色过渡）。 */
@Composable
fun <T> SegmentedChoice(
    options: List<Pair<T, String>>,
    selected: T,
    modifier: Modifier = Modifier,
    onSelect: (T) -> Unit
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .background(P.subtle)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            val bg by animateColorAsState(if (active) P.surface else Color.Transparent, tween(160), label = "segBg")
            val fg by animateColorAsState(if (active) P.text else P.text3, tween(160), label = "segFg")
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(bg)
                    .clickable { onSelect(value) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = fg,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1
                )
            }
        }
    }
}

/** 底部悬浮胶囊提示（代替系统 Toast，带顺滑入场/退场动画）。 */
@Composable
fun ToastHost(
    message: String,
    seq: Int,
    bottomPadding: Dp = 96.dp
) {
    var shown by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }

    LaunchedEffect(seq) {
        if (seq == 0 || message.isBlank()) return@LaunchedEffect
        shown = message
        visible = true
        delay(2200L + minOf(2200L, shown.length * 40L))
        visible = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = bottomPadding, start = 20.dp, end = 20.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(180)) + slideInVertically(spring(dampingRatio = 0.8f)) { it / 2 },
            exit = fadeOut(tween(180)) + slideOutVertically(tween(180)) { it / 2 }
        ) {
            val isErr = listOf("失败", "错误", "没有", "无法", "取消").any { it in shown }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(P.tooltip)
                    .padding(horizontal = 15.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LIcon(
                    icon = if (isErr) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                    tint = if (isErr) P.err else P.ok,
                    size = 18.dp
                )
                Spacer(Modifier.width(9.dp))
                Text(shown, color = P.onTooltip, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** 通用主题自适应输入框 */
@Composable
fun AgentTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder, color = P.text4, fontSize = 14.sp) },
        modifier = modifier.fillMaxWidth(),
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = P.text,
            unfocusedTextColor = P.text,
            focusedBorderColor = P.accent,
            unfocusedBorderColor = P.borderStrong,
            focusedContainerColor = P.surface,
            unfocusedContainerColor = P.surface,
            cursorColor = P.accent
        )
    )
}
