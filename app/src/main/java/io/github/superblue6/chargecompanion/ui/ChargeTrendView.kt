package io.github.superblue6.chargecompanion.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import io.github.superblue6.chargecompanion.core.BatteryReading
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LevelMeter(context: Context, private val fill: Int, private val track: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var level: Int? = null
    fun setLevel(value: Int?) { level = value?.coerceIn(0, 100); contentDescription = value?.let { "电量 $it%" } ?: "电量不可用"; invalidate() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        paint.color = track
        val bounds = RectF(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(bounds, height / 2f, height / 2f, paint)
        paint.color = fill
        val fraction = (level ?: 0) / 100f
        bounds.right *= fraction
        canvas.drawRoundRect(bounds, height / 2f, height / 2f, paint)
    }
}

/** SOC only, with labelled axes; actual long gaps break the line instead of inventing observations. */
class ChargeTrendView(context: Context, private val accent: Int, private val muted: Int, private val grid: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var readings = emptyList<BatteryReading>()
    private val density get() = resources.displayMetrics.density
    fun setReadings(values: List<BatteryReading>) {
        readings = values.filter { it.levelPercent != null }.sortedBy { it.elapsedRealtimeMs }
        contentDescription = if (readings.size < 2) "暂无连续充电曲线" else "充电电量从${readings.first().levelPercent}%到${readings.last().levelPercent}%"
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 35f * density
        val top = 12f * density
        val bottom = height - 25f * density
        val right = width - 4f * density
        paint.textSize = 10f * density
        paint.strokeWidth = density
        paint.style = Paint.Style.FILL
        for (percent in listOf(0, 50, 100)) {
            val y = bottom - (bottom - top) * percent / 100f
            paint.color = grid
            canvas.drawLine(left, y, right, y, paint)
            paint.color = muted
            paint.textAlign = Paint.Align.LEFT
            canvas.drawText("$percent%", 0f, y + 3f * density, paint)
        }
        if (readings.size < 2) {
            paint.color = muted
            paint.textSize = 12f * density
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("积累读数后，曲线会出现在这里", (left + right) / 2, (top + bottom) / 2, paint)
            return
        }
        val start = readings.first().elapsedRealtimeMs
        val span = (readings.last().elapsedRealtimeMs - start).coerceAtLeast(1)
        val path = Path()
        var previous: BatteryReading? = null
        readings.forEach { reading ->
            val x = left + (right - left) * (reading.elapsedRealtimeMs - start).toFloat() / span
            val y = bottom - (bottom - top) * reading.levelPercent!!.coerceIn(0, 100) / 100f
            if (previous == null || reading.elapsedRealtimeMs - previous!!.elapsedRealtimeMs > 120_000) path.moveTo(x, y)
            else path.lineTo(x, y)
            previous = reading
        }
        paint.color = accent
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f * density
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(path, paint)
        paint.style = Paint.Style.FILL
        paint.color = muted
        paint.textSize = 10f * density
        val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(formatter.format(Date(readings.first().timestampEpochMs)), left, height - 3f * density, paint)
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText(formatter.format(Date(readings.last().timestampEpochMs)), right, height - 3f * density, paint)
    }
}
