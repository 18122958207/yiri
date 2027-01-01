package com.yiri.days

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat

/**
 * 待办页时间轴的「周视图」：课表形式，横向 7 天、纵向 24 小时。
 * 只读展示这一周排上时间轴的任务，点某天/某块直接跳到那一天的日视图。
 */
class WeekView(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var dataOf: ((Long) -> List<Task>)? = null
    var onPickDay: ((Long) -> Unit)? = null

    /** 一次显示几天：3 = 三日视图，7 = 周视图（课表） */
    var span: Int = 7

    private var startDay: Long = 0L
    private val padTop = dp(26f)
    private val hourH = dp(30f)
    private val labelW = dp(26f)

    private val pText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(9f) }
    private val pHead = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(10f) }
    private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(0.6f)
        color = ContextCompat.getColor(ctx, R.color.line)
    }
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pBlock = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setDay(dayMs: Long) {
        val d = T.dayStart(dayMs)
        startDay = if (span <= 3) {
            // 三日视图：当前日期就是最左边这一列
            d
        } else {
            val dow = T.dateOf(d).dayOfWeek.value // 1=周一
            T.addDays(d, -(dow - 1).toLong())
        }
        requestLayout()
        invalidate()
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (padTop + 24 * hourH).toInt()
        setMeasuredDimension(w, h)
    }

    @SuppressLint("DrawAllocation")
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val n = span.coerceAtLeast(1)
        val colW = (w - labelW) / n
        val today = T.dayStart(System.currentTimeMillis())
        val accent = Prefs.accentColor(context)
        val dim = ContextCompat.getColor(context, R.color.textDim)
        val text = ContextCompat.getColor(context, R.color.text)

        // 表头：周几 + 日期；今天高亮
        for (i in 0 until n) {
            val d = T.addDays(startDay, i.toLong())
            val x = labelW + colW * i
            val isToday = d == today
            if (isToday) {
                pFill.color = (accent and 0x00FFFFFF) or 0x1A000000
                canvas.drawRect(x, 0f, x + colW, height.toFloat(), pFill)
            }
            pHead.color = if (isToday) accent else dim
            val dd = T.dateOf(d)
            canvas.drawText(
                "周" + "一二三四五六日"[T.dateOf(d).dayOfWeek.value - 1], x + colW / 2f, dp(11f),
                pHead.apply { textAlign = Paint.Align.CENTER }
            )
            canvas.drawText(
                "${dd.monthValue}/${dd.dayOfMonth}", x + colW / 2f, dp(21f), pHead
            )
            pHead.textAlign = Paint.Align.LEFT
        }

        // 网格
        for (h in 0..24) {
            val y = padTop + h * hourH
            canvas.drawLine(labelW, y, w, y, pLine)
            if (h % 3 == 0 && h < 24) {
                pText.color = dim
                canvas.drawText(String.format("%02d", (T.startHour + h) % 24), dp(2f), y + dp(8f), pText)
            }
        }
        for (i in 0..n) {
            val x = labelW + colW * i
            canvas.drawLine(x, padTop, x, height.toFloat(), pLine)
        }

        // 任务块
        val dataOf = dataOf ?: return
        for (i in 0 until n) {
            val d = T.addDays(startDay, i.toLong())
            val x = labelW + colW * i + dp(1f)
            val list = runCatching { dataOf(d) }.getOrDefault(emptyList())
            list.forEach { t ->
                val startMs = t.startMs ?: return@forEach
                val s = T.minutesOf(startMs).coerceIn(0, 24 * 60 - 1)
                val e = (s + t.durMin).coerceAtMost(24 * 60)
                val y1 = padTop + hourH * (s / 60f)
                val y2 = padTop + hourH * (e / 60f)
                val h = (y2 - y1).coerceAtLeast(dp(9f))
                pBlock.color = Ui.prioColor(context, t.prio)
                pBlock.alpha = if (t.done) 60 else 120
                canvas.drawRoundRect(RectF(x, y1, x + colW - dp(2f), y1 + h), dp(2f), dp(2f), pBlock)
                pBlock.alpha = 255
                pBlock.color = Ui.prioColor(context, t.prio)
                canvas.drawRect(x, y1, x + dp(2f), y1 + h, pBlock)
                if (colW > dp(24f)) {
                    pText.color = text
                    val txt = TextUtils.ellipsize(t.title, android.text.TextPaint(pText), colW - dp(6f), TextUtils.TruncateAt.END).toString()
                    canvas.save()
                    canvas.clipRect(x + dp(3f), y1, x + colW - dp(2f), y1 + h)
                    canvas.drawText(txt, x + dp(3f), y1 + dp(9f), pText)
                    canvas.restore()
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val n = span.coerceAtLeast(1)
            val colW = (width - labelW) / n
            val i = ((event.x - labelW) / colW).toInt().coerceIn(0, n - 1)
            onPickDay?.invoke(T.addDays(startDay, i.toLong()))
            return true
        }
        return true
    }
}
