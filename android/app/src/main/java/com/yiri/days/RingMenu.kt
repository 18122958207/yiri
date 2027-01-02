package com.yiri.days

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/**
 * 按住任务时，在手指位置浮出的一圈菜单：上删除 / 右复制 / 下待办 / 左取消。
 * 手指拖进某一相位区域 → 高亮并执行；拖出整圈 → 交回原来的拖拽逻辑（排到时间轴等）。
 */
class RingMenu(c: Context) : View(c) {

    private val d = resources.displayMetrics.density
    val innerPx = 34f * d
    val outerPx = 76f * d

    var hover = DropKind.NONE
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    /** 只保留「复制 / 取消」两个相位（拖的是已完成任务时用） */
    var copyOnly = false
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = 13f * d
        color = Color.WHITE
    }

    /** 完整四相：上、右、下、左，顺时针 */
    private val segsFull = listOf(
        Triple(DropKind.DELETE, -135f, 90f),
        Triple(DropKind.COPY, -45f, 90f),
        Triple(DropKind.PENDING, 45f, 90f),
        Triple(DropKind.CANCEL, 135f, 90f)
    )

    /** 两相：右半边复制、左半边取消 */
    private val segsCopy = listOf(
        Triple(DropKind.COPY, -90f, 180f),
        Triple(DropKind.CANCEL, 90f, 180f)
    )

    private fun segs(): List<Triple<Int, Float, Float>> = if (copyOnly) segsCopy else segsFull

    private fun colorOf(k: Int) = when (k) {
        DropKind.DELETE -> 0xFFF87171.toInt()
        DropKind.COPY -> 0xFF6E79FF.toInt()
        DropKind.PENDING -> 0xFF2DD4BF.toInt()
        else -> 0xFF8A8F98.toInt()
    }

    private fun labelOf(k: Int) = when (k) {
        DropKind.DELETE -> "删除"
        DropKind.COPY -> "复制"
        DropKind.PENDING -> "待办"
        else -> "取消"
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val mid = (innerPx + outerPx) / 2f
        val band = outerPx - innerPx
        val rect = RectF(cx - mid, cy - mid, cx + mid, cy + mid)

        fill.style = Paint.Style.STROKE
        fill.strokeWidth = band
        for ((k, st, sw) in segs()) {
            val on = k == hover
            fill.color = colorOf(k)
            fill.alpha = if (on) 240 else 115
            c.drawArc(rect, st, sw - 4f, false, fill)
        }

        for ((k, st, sw) in segs()) {
            val a = Math.toRadians((st + sw / 2).toDouble())
            val tx = cx + (mid * Math.cos(a)).toFloat()
            val ty = cy + (mid * Math.sin(a)).toFloat() + text.textSize / 3f
            c.drawText(labelOf(k), tx, ty, text)
        }

        // 中心留空：回到这里 = 放弃这次拖动
        fill.style = Paint.Style.FILL
        fill.color = 0xFF17191E.toInt()
        fill.alpha = 200
        c.drawCircle(cx, cy, innerPx * 0.74f, fill)
    }
}
