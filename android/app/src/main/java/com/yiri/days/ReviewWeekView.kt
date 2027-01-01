package com.yiri.days

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat

/**
 * 一日页的「周视图」：横向 7 天（周一到周日）、纵向 24 小时（从一天的起始时间算）。
 * 只画两样：专注·完成（每列左半边：专注时段色条 + 完成的圆点）和软件使用（每列右半边）。
 * 点某一列 → 跳到那一天的日视图。
 */
class ReviewWeekView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : View(ctx, attrs) {

    /** 每天一条：专注时段 / 完成标记，key = 当天 dayStart */
    var focus: Map<Long, List<TimelineView.Track>> = emptyMap()
        set(v) { field = v; invalidate() }

    /** 每天一条：软件使用区间，key = 当天 dayStart */
    var usage: Map<Long, List<TimelineView.UsageBar>> = emptyMap()
        set(v) { field = v; invalidate() }

    var onPickDay: ((Long) -> Unit)? = null

    private var startDay: Long = 0L
    private val padTop = dp(26f)
    private val hourH = dp(26f)
    private val labelW = dp(26f)

    private val pText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(9f) }
    private val pHead = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(10f) }
    private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(0.6f)
        color = ContextCompat.getColor(ctx, R.color.line)
    }
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pBlock = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pNow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(1.2f)
        color = ContextCompat.getColor(ctx, R.color.now)
    }

    fun setDay(dayMs: Long) {
        val d = T.dayStart(dayMs)
        val dow = T.dateOf(d).dayOfWeek.value // 1 = 周一
        startDay = T.addDays(d, -(dow - 1).toLong())
        requestLayout()
        invalidate()
    }

    /** 这一屏显示的是哪一周的第一天（周一） */
    fun weekStart(): Long = startDay

    /** 「现在」这条红线在画布里的纵坐标（像素），用于打开周视图时自动滚到当前时刻 */
    fun yOfNow(): Int {
        return (padTop + hourH * (T.minutesOf(System.currentTimeMillis()) / 60f)).toInt()
            .coerceIn(0, (padTop + 24 * hourH).toInt())
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (padTop + 24 * hourH).toInt())
    }

    @SuppressLint("DrawAllocation")
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        if (w <= 0f) return
        val n = 7
        val colW = (w - labelW) / n
        val today = T.dayStart(System.currentTimeMillis())
        val accent = Prefs.accentColor(context)
        val dim = ContextCompat.getColor(context, R.color.textDim)
        val green = ContextCompat.getColor(context, R.color.doneGreen)
        val gridBottom = padTop + 24 * hourH

        // 表头：周几 + 日期；今天那一列淡色底
        for (i in 0 until n) {
            val d = T.addDays(startDay, i.toLong())
            val x = labelW + colW * i
            val isToday = d == today
            if (isToday) {
                pFill.color = (accent and 0x00FFFFFF) or 0x14000000
                canvas.drawRect(x, 0f, x + colW, gridBottom, pFill)
            }
            pHead.color = if (isToday) accent else dim
            pHead.textAlign = Paint.Align.CENTER
            val dd = T.dateOf(d)
            canvas.drawText(
                "周" + "一二三四五六日"[T.dateOf(d).dayOfWeek.value - 1], x + colW / 2f, dp(11f), pHead
            )
            canvas.drawText("${dd.monthValue}/${dd.dayOfMonth}", x + colW / 2f, dp(21f), pHead)
            pHead.textAlign = Paint.Align.LEFT
        }

        // 网格
        for (h in 0..24) {
            val y = padTop + h * hourH
            canvas.drawLine(labelW, y, w, y, pLine)
            if (h % 3 == 0 && h < 24) {
                pText.color = dim
                canvas.drawText(
                    String.format(java.util.Locale.US, "%02d", (T.startHour + h) % 24),
                    dp(2f), y + dp(8f), pText
                )
            }
        }
        for (i in 0..n) {
            val x = labelW + colW * i
            canvas.drawLine(x, padTop, x, gridBottom, pLine)
        }

        // 每列里：左半边 专注·完成，右半边 软件使用（中间一条淡竖线隔开）
        pLine.alpha = 90
        for (i in 0 until n) {
            val d = T.addDays(startDay, i.toLong())
            val x = labelW + colW * i
            val mid = x + colW / 2f
            canvas.drawLine(mid, padTop, mid, gridBottom, pLine)

            val fl = x + dp(1.2f)
            val fr = mid - dp(1.2f)
            val ul = mid + dp(1.2f)
            val ur = x + colW - dp(1.2f)

            // 专注时段 + 完成圆点
            focus[d].orEmpty().forEach { tr ->
                val y1 = padTop + hourH * (tr.startMin / 60f)
                val y2 = padTop + hourH * (tr.endMin / 60f)
                if (tr.marked) {
                    pBlock.color = tr.color
                    pBlock.alpha = 255
                    canvas.drawCircle((fl + fr) / 2f, y1, dp(2.2f), pBlock)
                } else {
                    pBlock.color = tr.color
                    pBlock.alpha = 150
                    val h = (y2 - y1).coerceAtLeast(dp(3f))
                    canvas.drawRoundRect(RectF(fl, y1, fr, y1 + h), dp(2f), dp(2f), pBlock)
                }
                pBlock.alpha = 255
            }

            // 软件使用：同一列重叠的条自动并排分道，避免互相盖住
            val bars = usage[d].orEmpty().sortedBy { it.startMin }
            if (bars.isNotEmpty()) {
                val laneEnds = ArrayList<Int>()
                bars.forEach { u ->
                    var lane = laneEnds.indexOfFirst { it <= u.startMin }
                    if (lane < 0) {
                        laneEnds.add(u.endMin)
                        lane = laneEnds.size - 1
                    } else {
                        laneEnds[lane] = u.endMin
                    }
                    val lanes = laneEnds.size.coerceAtLeast(1)
                    val laneW = (ur - ul) / lanes
                    val l = ul + laneW * lane
                    val top = padTop + hourH * (u.startMin / 60f) + dp(0.8f)
                    val bot = (padTop + hourH * (u.endMin / 60f)).coerceAtLeast(top + dp(2.5f))
                    pBlock.color = u.color
                    pBlock.alpha = 170
                    canvas.drawRoundRect(RectF(l, top, l + laneW - dp(0.6f), bot), dp(1.6f), dp(1.6f), pBlock)
                    pBlock.alpha = 255
                }
            }

            // 今天这一列画一条当前时刻的红线
            if (d == today) {
                val ny = padTop + hourH * (T.minutesOf(System.currentTimeMillis()) / 60f)
                canvas.drawLine(x, ny, x + colW, ny, pNow)
            }
        }
        pLine.alpha = 255
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val colW = (width - labelW) / 7f
            if (colW > 0f && event.x >= labelW) {
                val i = ((event.x - labelW) / colW).toInt().coerceIn(0, 6)
                onPickDay?.invoke(T.addDays(startDay, i.toLong()))
            }
            return true
        }
        return true
    }
}