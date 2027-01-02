package com.yiri.days

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat

/**
 * 一日页的统计环：几片扇形 + 中心两行文字。
 * 数据由 MainActivity.refreshReview 按「口径 × 分类」算好后塞进来。
 */
class DonutView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : View(ctx, attrs) {

    data class Slice(val label: String, val value: Float, val color: Int)

    private var slices: List<Slice> = emptyList()
    private var centerTitle = ""
    private var centerSub = ""
    /** 空态第一行文案（日视图「今天」/ 周视图「本周」） */
    var emptyTop: String = "今天还没有数据"

    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val t1 = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        color = ContextCompat.getColor(ctx, R.color.text)
    }
    private val t2 = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = ContextCompat.getColor(ctx, R.color.textDim)
    }
    private val empty = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = ContextCompat.getColor(ctx, R.color.textDim)
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    fun setData(list: List<Slice>, title: String, sub: String) {
        slices = list
        centerTitle = title
        centerSub = sub
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val stroke = minOf(w, h) * 0.28f
        val r = minOf(w, h) / 2f - stroke / 2f - dp(5f)
        if (r <= 0f) return

        arc.strokeWidth = stroke
        base.strokeWidth = stroke
        base.color = 0xFF23252A.toInt()
        val box = RectF(cx - r, cy - r, cx + r, cy + r)
        canvas.drawCircle(cx, cy, r, base)

        t1.textSize = dp(if (minOf(w, h) < dp(110f)) 13f else 16f)
        t2.textSize = dp(9.5f)
        empty.textSize = dp(10f)

        val total = slices.sumOf { it.value.toDouble() }.toFloat()
        if (total <= 0f) {
            canvas.drawText(emptyTop, cx, cy - dp(2f), empty)
            canvas.drawText("开始计时或完成任务", cx, cy + dp(12f), empty)
            return
        }
        var start = -90f
        val gapDeg = if (slices.size <= 1) 0f else 2.4f
        slices.filter { it.value > 0f }.forEach { s ->
            val sweep = s.value / total * 360f
            arc.color = s.color
            val drawSweep = (sweep - gapDeg).coerceAtLeast(0.8f)
            canvas.drawArc(box, start + gapDeg / 2f, drawSweep, false, arc)
            start += sweep
        }
        canvas.drawText(centerTitle, cx, cy + t1.textSize * 0.36f, t1)
        canvas.drawText(centerSub, cx, cy + t1.textSize * 0.36f + dp(14f), t2)
    }
}
