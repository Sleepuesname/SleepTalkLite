package com.local.sleeptalk

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.round

private fun tlAlpha(color: Int, alpha: Int): Int {
    return (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}

// ============================================================
// 整晚时间线：24 根柱子对应 0~23 点，柱高 = 该小时录到的总时长
// 点柱子 → 回调该小时，播放这一小时里最长的一段
// ============================================================
class NightTimelineView(context: Context) : View(context) {

    var accentColor: Int = Color.parseColor("#38BDF8")
    var onHourTap: ((Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private fun fdp(v: Float) = v * d

    private val buckets = FloatArray(24)
    private val hasData = BooleanArray(24)
    private var selected = -1
    private var maxVal = 1f

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 9f * resources.displayMetrics.scaledDensity
        color = Color.parseColor("#9FB3C8")
    }
    private val hourPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 10f * resources.displayMetrics.scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = Color.parseColor("#F8FAFC")
    }
    private val rect = RectF()

    fun setData(values: FloatArray) {
        maxVal = 1f
        for (i in 0 until 24) {
            val v = if (i < values.size) values[i] else 0f
            buckets[i] = v
            hasData[i] = v > 0.001f
            if (v > maxVal) maxVal = v
        }
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                val hour = (event.x / width * 24).toInt().coerceIn(0, 23)
                if (hasData[hour]) {
                    selected = hour
                    invalidate()
                    onHourTap?.invoke(hour)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val bottom = h - fdp(16f)
        val top = fdp(16f)
        val step = w / 24f
        val bw = step * 0.62f

        // 底线
        barPaint.color = Color.argb(60, 180, 200, 220)
        rect.set(0f, bottom, w, bottom + fdp(1f))
        canvas.drawRect(rect, barPaint)

        for (i in 0 until 24) {
            val cx = (i + 0.5f) * step
            val v = buckets[i]
            val frac = if (maxVal > 0f) (v / maxVal).coerceIn(0f, 1f) else 0f
            val bh = if (hasData[i]) max(fdp(3f), (bottom - top) * (0.15f + 0.85f * frac)) else fdp(3f)
            val left = cx - bw / 2f
            rect.set(left, bottom - bh, left + bw, bottom)
            val isSel = i == selected
            barPaint.color = when {
                !hasData[i] -> Color.argb(45, 160, 180, 200)
                isSel -> Color.WHITE
                else -> tlAlpha(accentColor, 150 + (90 * frac).toInt())
            }
            canvas.drawRoundRect(rect, bw / 2f, bw / 2f, barPaint)

            // 峰值圆点标注
            if (hasData[i] && i % 3 == 0 || hasData[i] && frac > 0.98f) {
                // 不画额外元素，保持简洁
            }
            if (i % 3 == 0) {
                canvas.drawText(i.toString(), cx, h - fdp(3f), textPaint)
            }
            if (isSel) {
                canvas.drawText("${i}点", cx.coerceIn(fdp(12f), w - fdp(12f)), fdp(11f), hourPaint)
            }
        }
        if (selected < 0) {
            // 提示文字
            textPaint.color = Color.parseColor("#7F93A8")
            canvas.drawText("点一根柱子，播放那个时段最长的一段", w / 2f, fdp(11f), textPaint)
            textPaint.color = Color.parseColor("#9FB3C8")
        }
    }
}
