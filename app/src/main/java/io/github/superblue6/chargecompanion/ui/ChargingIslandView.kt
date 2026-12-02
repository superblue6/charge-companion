package io.github.superblue6.chargecompanion.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator
import io.github.superblue6.chargecompanion.core.ChargeState
import io.github.superblue6.chargecompanion.core.EtaStatus
import io.github.superblue6.chargecompanion.core.PowerSource
import io.github.superblue6.chargecompanion.data.LiveSnapshot
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.min

/** App-owned charging UI. This view does not modify or represent an OEM island template. */
class ChargingIslandView(context: Context) : View(context) {
    companion object {
        private const val DESIGN_WIDTH = 248f
        private const val DESIGN_HEIGHT = 44f
        private val FOREGROUND = Color.rgb(241, 255, 247)
        private val SECONDARY = Color.rgb(167, 223, 195)
        private val ACTIVE = Color.rgb(98, 213, 179)
        private val PAUSED = Color.rgb(232, 204, 145)
    }

    var cameraGapDp: Float = 30f
        set(value) {
            field = value.takeIf { it.isFinite() }?.coerceIn(20f, 36f) ?: 30f
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arcBounds = RectF()
    private val face = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val supportingFace = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val surface = LinearGradient(
        0f, 0f, DESIGN_WIDTH, 0f,
        intArrayOf(Color.rgb(16, 48, 36), Color.rgb(8, 18, 14), Color.rgb(16, 40, 33)),
        floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP
    )
    private var motionEnabled = true
    private var attached = false
    private var aggregatedVisible = true
    private var animator: ValueAnimator? = null
    private var phase = 0f
    private var etaText = "—"
    private var etaUnit = ""
    private var powerText = "等待读数"
    private var rateText = "—"
    private var activeCharging = false
    private var paused = false

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "充电信息，等待读数"
    }

    fun setSnapshot(snapshot: LiveSnapshot?, simulated: Boolean = false) {
        val prediction = snapshot?.prediction
        val reading = snapshot?.reading
        val remaining = prediction?.remainingTimeMs?.takeIf { it >= 0 }
        val rate = snapshot?.chargeRate?.microAhPerMinute?.takeIf { it.isFinite() }
        etaUnit = ""
        etaText = when (prediction?.status) {
            EtaStatus.SYSTEM_FULL -> "已充满"
            EtaStatus.TARGET_REACHED -> "已达标"
            EtaStatus.PAUSED -> "已暂停"
            EtaStatus.NOT_PLUGGED -> "未接电"
            EtaStatus.ESTIMATING -> if (remaining != null) {
                etaUnit = "min"
                ceil(remaining / 60_000.0).toLong().coerceAtLeast(1).toString()
            } else "估算中"
            else -> if (snapshot == null) "—" else "估算中"
        }
        val current = reading?.currentMicroAmps
        val voltage = reading?.voltageMilliVolts
        powerText = if (current != null && voltage != null && voltage > 0) {
            String.format(Locale.US, "%.1f W", current / 1_000_000.0 * voltage / 1000.0)
        } else if (snapshot == null) "等待读数" else "— W"
        rateText = if (rate != null && prediction?.status != EtaStatus.SYSTEM_FULL &&
            prediction?.status != EtaStatus.NOT_PLUGGED && prediction?.status != EtaStatus.PAUSED
        ) String.format(Locale.US, "%.1f", rate / 1000.0) else "—"
        activeCharging = reading?.chargeState == ChargeState.CHARGING &&
            reading.powerSource != PowerSource.NONE && reading.powerSource != PowerSource.UNKNOWN &&
            prediction?.status == EtaStatus.ESTIMATING && rate != null && rate > 0
        paused = prediction?.status == EtaStatus.PAUSED
        contentDescription = buildString {
            if (simulated) append("模拟数据，")
            append(if (etaUnit.isNotEmpty()) "预计剩余 $etaText 分钟" else etaText)
            append("，电池侧功率 $powerText，净充入速度 $rateText mAh/m")
        }
        synchronizeAnimation()
        invalidate()
    }

    fun setMotionEnabled(enabled: Boolean) {
        motionEnabled = enabled
        synchronizeAnimation()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        setMeasuredDimension(
            resolveSize((DESIGN_WIDTH * density).toInt(), widthMeasureSpec),
            resolveSize((DESIGN_HEIGHT * density).toInt(), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = min(width / DESIGN_WIDTH, height / DESIGN_HEIGHT)
        if (scale <= 0f) return
        val checkpoint = canvas.save()
        canvas.translate((width - DESIGN_WIDTH * scale) / 2, (height - DESIGN_HEIGHT * scale) / 2)
        canvas.scale(scale, scale)
        paint.style = Paint.Style.FILL
        paint.shader = surface
        paint.alpha = 255
        canvas.drawRoundRect(0f, 0f, DESIGN_WIDTH, DESIGN_HEIGHT, 22f, 22f, paint)
        paint.shader = null

        val middle = DESIGN_WIDTH / 2
        val cameraRadius = cameraGapDp / 2
        paint.color = Color.BLACK
        canvas.drawCircle(middle, 22f, cameraRadius, paint)
        val ringRadius = cameraRadius + 2f
        arcBounds.set(middle - ringRadius, 22f - ringRadius, middle + ringRadius, 22f + ringRadius)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.25f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = Color.rgb(48, 88, 70)
        canvas.drawOval(arcBounds, paint)
        paint.color = if (paused) PAUSED else ACTIVE
        paint.alpha = if (activeCharging) 255 else 150
        canvas.drawArc(arcBounds, -90f + phase * 360f, if (activeCharging) 75f else 36f, false, paint)
        if (activeCharging) {
            paint.alpha = 105
            canvas.drawArc(arcBounds, 54f + phase * 360f, 25f, false, paint)
        }
        paint.alpha = 255
        paint.style = Paint.Style.FILL

        val sideInset = ringRadius + 8f
        val leftStart = 13f
        val leftEnd = middle - sideInset
        val rightStart = middle + sideInset
        val rightEnd = DESIGN_WIDTH - 13f
        drawPair(canvas, etaText, etaUnit, leftStart, leftEnd, 22.5f, 21f, 9f,
            if (paused) PAUSED else FOREGROUND)
        drawCenteredText(canvas, powerText, (leftStart + leftEnd) / 2, 36f, 10f,
            leftEnd - leftStart, SECONDARY, supportingFace)
        drawPair(canvas, rateText, "mAh/m", rightStart, rightEnd, 29f, 23f, 9f, FOREGROUND)
        canvas.restoreToCount(checkpoint)
    }

    /** Separate draws preserve plain unit glyphs, their own size, and every decimal digit. */
    private fun drawPair(
        canvas: Canvas, number: String, unit: String, start: Float, end: Float,
        baseline: Float, numberSize: Float, unitSize: Float, color: Int
    ) {
        val fontScale = resources.configuration.fontScale
        val gap = if (unit.isEmpty()) 0f else 3f
        paint.typeface = supportingFace
        paint.textSize = unitSize * fontScale
        val measuredUnit = paint.measureText(unit)
        val unitWidth = min(measuredUnit, (end - start) * .42f)
        val fittedUnitSize = if (measuredUnit > 0) paint.textSize * unitWidth / measuredUnit else paint.textSize
        paint.typeface = face
        paint.textSize = numberSize * fontScale
        val measuredNumber = paint.measureText(number)
        val numberWidth = min(measuredNumber, (end - start - unitWidth - gap).coerceAtLeast(1f))
        if (measuredNumber > 0) paint.textSize *= numberWidth / measuredNumber
        val x = start + (end - start - numberWidth - unitWidth - gap) / 2
        paint.color = color
        canvas.drawText(number, x, baseline, paint)
        if (unit.isNotEmpty()) {
            paint.typeface = supportingFace
            paint.textSize = fittedUnitSize
            paint.color = SECONDARY
            canvas.drawText(unit, x + numberWidth + gap, baseline - 1f, paint)
        }
    }

    private fun drawCenteredText(
        canvas: Canvas, text: String, center: Float, baseline: Float, size: Float,
        maxWidth: Float, color: Int, typeface: Typeface
    ) {
        paint.typeface = typeface
        paint.textSize = size * resources.configuration.fontScale
        val measured = paint.measureText(text)
        if (measured > maxWidth) paint.textSize *= maxWidth / measured
        paint.color = color
        canvas.drawText(text, center - paint.measureText(text) / 2, baseline, paint)
    }

    private fun synchronizeAnimation() {
        val shouldAnimate = attached && aggregatedVisible && isShown && windowVisibility == VISIBLE && motionEnabled &&
            activeCharging && ValueAnimator.areAnimatorsEnabled()
        if (shouldAnimate) {
            val animation = animator ?: ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 2_800
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    phase = it.animatedValue as Float
                    invalidate()
                }
            }.also { animator = it }
            if (!animation.isStarted) animation.start()
        } else {
            animator?.cancel()
            phase = 0f
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        synchronizeAnimation()
    }

    override fun onDetachedFromWindow() {
        attached = false
        synchronizeAnimation()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        aggregatedVisible = isVisible
        synchronizeAnimation()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        synchronizeAnimation()
    }
}
