package com.example.bilitranscript

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 原生 View 版「文案绫波」8 芒声波星标（与 Compose [WaveSpark] 视觉一致）。
 * 完全在 [onDraw] 内完成呼吸/脉冲旋转动画，零 WindowManager IPC 开销。
 */
class WaveSparkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val rayLengths = floatArrayOf(0.32f, 0.22f, 0.29f, 0.21f, 0.30f, 0.23f, 0.28f, 0.22f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFD97757.toInt()
    }
    private val path = Path()
    private val tipRect = RectF()

    private var busy = false
    private var animTimeSec = -1f
    private var animator: ValueAnimator? = null

    fun setSparkColor(color: Int) {
        paint.color = color
        invalidate()
    }

    fun setBusy(isBusy: Boolean) {
        if (busy == isBusy && animator?.isRunning == true) return
        busy = isBusy
        restartAnimatorIfAttached()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restartAnimatorIfAttached()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private fun restartAnimatorIfAttached() {
        animator?.cancel()
        animator = null
        if (!isAttachedToWindow) {
            animTimeSec = -1f
            return
        }
        if (!busy) {
            // 静态微呼吸仅在悬浮球闲置时使用低功耗 scale，不在 busy=false 时持续重绘
            animTimeSec = -1f
            invalidate()
            return
        }
        val startNs = System.nanoTime()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1450L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                animTimeSec = (System.nanoTime() - startNs) / 1e9f
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = minOf(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom).toFloat()
        if (s <= 0f) return
        val cx = paddingLeft + (width - paddingLeft - paddingRight) / 2f
        val cy = paddingTop + (height - paddingTop - paddingBottom) / 2f
        val t = if (busy && animTimeSec >= 0f) animTimeSec else null
        val period = 1.45f
        val globalRot = if (t == null) 0f else (t * 28f) % 360f

        for (i in rayLengths.indices) {
            val wave = if (t == null) 1f else 1f + 0.20f * sin(t * 2f * PI.toFloat() / period - i * 0.78f)
            val len = rayLengths[i] * s * wave
            val angle = -90f + 45f * i + globalRot
            val wBase = 0.11f * s
            val wTip = 0.068f * s
            val r = wTip / 2f
            val tipX = maxOf(len - r, r)

            path.reset()
            path.moveTo(cx, cy - wBase / 2f)
            path.lineTo(cx + tipX, cy - r)
            tipRect.set(cx + tipX - r, cy - r, cx + tipX + r, cy + r)
            path.arcTo(tipRect, -90f, 180f, false)
            path.lineTo(cx, cy + wBase / 2f)
            path.close()

            canvas.save()
            canvas.rotate(angle, cx, cy)
            canvas.drawPath(path, paint)
            canvas.restore()
        }

        val coreScale = if (t == null) 1f else 1f + 0.08f * cos(t * 2f * PI.toFloat() / period)
        canvas.drawCircle(cx, cy, 0.115f * s * coreScale, paint)
    }
}
