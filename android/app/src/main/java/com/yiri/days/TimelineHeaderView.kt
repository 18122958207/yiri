package com.yiri.days

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat

/**
 * 一日页时间轴顶部的固定列标题（计划 / 专注 · 完成 / 使用）。
 * 不放在 ScrollView 里，所以时间轴上下滑动时它一直停在顶部；
 * 三栏宽度拖动时由 TimelineView.onColsChanged 通知重画，标题跟着栏宽居中和截断。
 */
class TimelineHeaderView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : View(ctx, attrs) {

    var timeline: TimelineView? = null

    private val labelW: Float = ctx.resources.getDimension(R.dimen.timeline_label)
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.textDim)
        textSize = dp(9.5f)
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val tv = timeline ?: return
        if (!tv.usageColumn) return
        val left = labelW
        val right = width - dp(6f)
        val inner = right - left
        if (inner <= 0f) return
        val f = tv.colFractions()
        val gap = dp(3f)
        val x1 = left + inner * f[0]
        val x2 = left + inner * f[1]
        val y = height / 2f - (paint.descent() + paint.ascent()) / 2f
        drawTitle(canvas, "计划", left, x1 - gap, y)
        drawTitle(canvas, "专注 · 完成", x1 + gap, x2 - gap, y)
        drawTitle(canvas, "使用", x2 + gap, right, y)
    }

    private fun drawTitle(canvas: Canvas, text: String, l: Float, r: Float, y: Float) {
        val avail = (r - l - dp(6f)).coerceAtLeast(dp(10f))
        val t = TextUtils.ellipsize(text, paint, avail, TextUtils.TruncateAt.END).toString()
        val tw = paint.measureText(t)
        val x = l + ((r - l) - tw) / 2f
        canvas.save()
        canvas.clipRect(l, 0f, r, height.toFloat())
        canvas.drawText(t, x.coerceAtLeast(l + dp(1f)), y, paint)
        canvas.restore()
    }
}
