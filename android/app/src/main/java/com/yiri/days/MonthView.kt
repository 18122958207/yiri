package com.yiri.days

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import java.time.LocalDate

/**
 * 待办页时间轴的「月视图」：月历。每天格子里最多画 3 条任务色条，点某天跳过去。
 */
class MonthView(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var dataOf: ((Long) -> List<Task>)? = null
    var onPickDay: ((Long) -> Unit)? = null

    private var monthFirst: LocalDate = LocalDate.now().withDayOfMonth(1)
    private var curDay: Long = T.dayStart(System.currentTimeMillis())

    private val pText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(10f) }
    private val pNum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(11f)
        textAlign = Paint.Align.CENTER
    }
    private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(0.6f)
        color = ContextCompat.getColor(ctx, R.color.line)
    }
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pBar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pWeek = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(9f)
        textAlign = Paint.Align.CENTER
    }

    fun setDay(dayMs: Long) {
        curDay = T.dayStart(dayMs)
        monthFirst = T.dateOf(curDay).withDayOfMonth(1)
        requestLayout()
        invalidate()
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity

    private fun rows(): Int {
        val firstDow = monthFirst.dayOfWeek.value // 1=周一
        val len = monthFirst.lengthOfMonth()
        return ((firstDow - 1 + len + 6) / 7).coerceAtLeast(4)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val head = dp(18f)
        val top = paddingTop.toFloat()
        val rowH = ((MeasureSpec.getSize(heightMeasureSpec) - top - head) / rows()).coerceAtLeast(dp(46f))
        setMeasuredDimension(w, (top + head + rowH * rows()).toInt())
    }

    @SuppressLint("DrawAllocation")
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val head = dp(18f)
        val top = paddingTop.toFloat()
        val rowH = (height - top - head) / rows()
        val colW = w / 7f
        val accent = Prefs.accentColor(context)
        val dim = ContextCompat.getColor(context, R.color.textDim)
        val text = ContextCompat.getColor(context, R.color.text)
        val today = T.dayStart(System.currentTimeMillis())

        // 星期表头
        pWeek.color = dim
        for (i in 0 until 7) {
            canvas.drawText("一二三四五六日"[i].toString(), colW * i + colW / 2f, top + dp(12f), pWeek)
        }

        val firstDow = monthFirst.dayOfWeek.value
        val len = monthFirst.lengthOfMonth()
        val total = rows() * 7
        for (idx in 0 until total) {
            val dayNum = idx - (firstDow - 1) + 1
            val col = idx % 7
            val row = idx / 7
            val x = colW * col
            val y = top + head + rowH * row
            canvas.drawRect(x, y, x + colW, y + rowH, pLine.apply { style = Paint.Style.STROKE })
            if (dayNum < 1 || dayNum > len) continue
            val d = T.dayStartOf(monthFirst.withDayOfMonth(dayNum))
            val isToday = d == today
            val isCur = d == curDay
            if (isCur) {
                pFill.color = (accent and 0x00FFFFFF) or 0x22000000
                canvas.drawRect(x, y, x + colW, y + rowH, pFill)
            }
            pNum.color = when {
                isToday -> accent
                else -> text
            }
            canvas.drawText(dayNum.toString(), x + colW / 2f, y + dp(13f), pNum)
            if (isToday) {
                pFill.color = accent
                pFill.style = Paint.Style.FILL
                canvas.drawCircle(x + colW / 2f, y + dp(17f), dp(1.6f), pFill)
            }
            // 任务色条
            val list = runCatching { dataOf?.invoke(d) ?: emptyList() }.getOrDefault(emptyList())
            list.take(3).forEachIndexed { i, t ->
                val by = y + dp(20f) + i * dp(8f)
                if (by + dp(6f) > y + rowH) return@forEachIndexed
                pBar.color = Ui.prioColor(context, t.prio)
                pBar.alpha = if (t.done) 70 else 170
                canvas.drawRoundRect(RectF(x + dp(2f), by, x + colW - dp(2f), by + dp(6f)), dp(1.6f), dp(1.6f), pBar)
            }
            if (list.size > 3) {
                pText.color = dim
                canvas.drawText("+${list.size - 3}", x + colW - dp(12f), y + rowH - dp(3f), pText)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val w = width.toFloat()
            val head = dp(18f)
            val rowH = (height - head) / rows()
            val colW = w / 7f
            if (event.y < head) return true
            val col = (event.x / colW).toInt().coerceIn(0, 6)
            val row = ((event.y - head) / rowH).toInt().coerceIn(0, rows() - 1)
            val dayNum = row * 7 + col - (monthFirst.dayOfWeek.value - 1) + 1
            if (dayNum in 1..monthFirst.lengthOfMonth()) {
                onPickDay?.invoke(T.dayStartOf(monthFirst.withDayOfMonth(dayNum)))
            }
            return true
        }
        return true
    }
}
