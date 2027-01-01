package com.yiri.days

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.ScrollView
import androidx.core.content.ContextCompat
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 一天 24 小时的时间轴。计划模式画日程块，回看模式画实际记录块。
 *
 * 交互（editable = true 时）：
 *  · 点块 → 弹窗
 *  · 长按块身拖动 → 改开始时间（5 分钟一档），拖到下方待办区松手 → 放回待办
 *  · 拖块的上/下边缘 → 改结束时间（即改持续时间）
 */
class TimelineView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : View(ctx, attrs) {

    data class Block(
        val id: Long,
        val title: String,
        val startMin: Int,
        val endMin: Int,
        val color: Int,
        val done: Boolean = false,
        val dot: Boolean = false,
        val sub: String? = null,
        val tag: Any? = null
    )

    var blocks: List<Block> = emptyList()
        set(v) {
            field = v
            invalidate()
        }

    var dragMin: Int = -1
        set(v) {
            field = v
            invalidate()
        }

    var showNow: Boolean = false
        set(v) {
            field = v
            invalidate()
        }

    /** 回看模式不可编辑 */
    var editable: Boolean = true

    var accentColor: Int = ContextCompat.getColor(ctx, R.color.primary)
        set(v) {
            field = v
            invalidate()
        }

    /** 拖动靠近上下边缘时用这个滚动 */
    var scrollHost: ScrollView? = null

    /** 待办区的屏幕 y 坐标，拖过这条线松手即放回待办 */
    var pendingZoneTop: Float = Float.MAX_VALUE

    var onBlockClick: ((Block) -> Unit)? = null
    var onEmptyLongPress: ((Int) -> Unit)? = null
    var onBlockMove: ((Block, Int) -> Unit)? = null
    var onBlockResize: ((Block, Int, Int) -> Unit)? = null
    var onBlockToPending: ((Block) -> Unit)? = null

    val hourHeightPx: Float = dp(58f)
    private val labelW: Float = dp(46f)
    private val padTop: Float = dp(8f)
    private val padBottom: Float = dp(12f)
    private val handleBand: Float = dp(11f)

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.line)
        strokeWidth = dp(1f)
    }
    private val halfPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.line)
        alpha = 90
        strokeWidth = dp(0.8f)
    }
    private val blockPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.textDim)
        textSize = dp(10f)
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.text)
        textSize = dp(13f)
    }
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.textDim)
        textSize = dp(10f)
    }
    private val nowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.now)
        strokeWidth = dp(1.4f)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ghostFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ghostStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(1.2f)
        pathEffect = DashPathEffect(floatArrayOf(dp(6f), dp(4f)), 0f)
    }
    private val ghostText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(11f)
        isFakeBoldText = true
    }
    private val ghostChip = Paint(Paint.ANTI_ALIAS_FLAG)

    private val hits = ArrayList<Pair<RectF, Block>>()
    private val handler = Handler(Looper.getMainLooper())

    private var downX = 0f
    private var downY = 0f
    private var lastRawY = 0f
    private var downTime = 0L
    private var touchSlop = 0f

    private var pressed: Block? = null
    private var pressedRect: RectF? = null

    private var mode = 0 // 0 无 1 移动 2 拖上边缘 3 拖下边缘
    private var pendingResize = 0 // 按在边缘上，等手指动了才算改时长
    private var active: Block? = null
    private var ghostStart = 0
    private var ghostEnd = 0
    private var grabOffsetMin = 0
    private var droppingToPending = false

    private val longPress = Runnable {
        val b = pressed ?: return@Runnable
        val r = pressedRect ?: return@Runnable
        mode = 1
        active = b
        ghostStart = b.startMin
        ghostEnd = b.endMin
        grabOffsetMin = (minuteAtScreenRaw(lastRawY) - b.startMin).coerceAtLeast(0)
        parent?.requestDisallowInterceptTouchEvent(true)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    init {
        touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        ghostText.color = ContextCompat.getColor(ctx, R.color.text)
    }

    private fun yOf(minute: Int): Float = padTop + minute / 60f * hourHeightPx

    private fun minuteOf(y: Float): Float = (y - padTop) / hourHeightPx * 60f

    fun minuteAt(y: Float): Int {
        val m = minuteOf(y)
        return (m / 15f).toInt() * 15
    }

    /** 不做吸附的分钟数（拖拽时按 5 分钟档位用） */
    private fun minuteAtScreenRaw(rawY: Float): Int {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val m = (rawY - loc[1] - padTop) / hourHeightPx * 60f
        return m.toInt().coerceIn(0, 1440)
    }

    private fun snap5(min: Int): Int = ((min + 2.5f) / 5).toInt() * 5

    /** 用屏幕坐标换算（拖拽时手指坐标是屏幕坐标）。 */
    fun minuteAtScreen(rawY: Float): Int {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val m = (rawY - loc[1] - padTop) / hourHeightPx * 60f
        return ((m / 15f).toInt() * 15).coerceIn(0, 1430)
    }

    private fun hitAt(x: Float, y: Float): Pair<RectF, Block>? =
        hits.firstOrNull { it.first.contains(x, y) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (24 * hourHeightPx + padTop + padBottom).toInt()
        setMeasuredDimension(w, h)
    }

    private fun darker(c: Int, f: Float): Int = Color.argb(
        255,
        (Color.red(c) * f).toInt().coerceIn(0, 255),
        (Color.green(c) * f).toInt().coerceIn(0, 255),
        (Color.blue(c) * f).toInt().coerceIn(0, 255)
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val right = width - dp(6f)
        val left = labelW

        for (h in 0..24) {
            val y = yOf(h * 60)
            canvas.drawText(
                String.format(java.util.Locale.US, "%02d:00", h % 24).let { if (h == 24) "" else it },
                dp(4f), y + dp(4f), labelPaint
            )
            if (h < 24) canvas.drawLine(left, y, right, y, gridPaint)
        }
        for (h in 0 until 24) {
            val y = yOf(h * 60 + 30)
            canvas.drawLine(left + dp(4f), y, right, y, halfPaint)
        }

        hits.clear()
        blocks.forEach { b ->
            val top = yOf(b.startMin)
            if (b.dot) {
                dotPaint.color = b.color
                dotPaint.alpha = 46
                canvas.drawCircle(right - dp(8f), top, dp(7f), dotPaint)
                dotPaint.alpha = 255
                canvas.drawCircle(right - dp(8f), top, dp(3.5f), dotPaint)
                return@forEach
            }
            val bottom = max(yOf(b.endMin), top + dp(22f))
            val rect = RectF(left + dp(6f), top + dp(1f), right - dp(2f), bottom - dp(1f))

            blockPaint.color = if (b.done) ContextCompat.getColor(context, R.color.done) else b.color
            blockPaint.alpha = 44
            canvas.drawRoundRect(rect, dp(6f), dp(6f), blockPaint)

            blockPaint.alpha = 255
            canvas.drawRoundRect(
                RectF(rect.left, rect.top, rect.left + dp(3f), rect.bottom),
                dp(2f), dp(2f), blockPaint
            )

            val textLeft = rect.left + dp(8f)
            val avail = rect.width() - dp(10f)
            val paint = titlePaint
            val text = TextUtils.ellipsize(b.title, paint, avail, TextUtils.TruncateAt.END).toString()
            canvas.drawText(text, textLeft, rect.top + dp(15f), paint)
            if (b.sub != null && rect.height() > dp(34f)) {
                canvas.drawText(b.sub, textLeft, rect.top + dp(29f), subPaint)
            }
            if (b.done) {
                val ly = rect.top + dp(11f)
                val p = Paint(blockPaint).apply {
                    color = ContextCompat.getColor(context, R.color.textDim)
                    strokeWidth = dp(1f)
                }
                canvas.drawLine(textLeft, ly, min(rect.right - dp(8f), textLeft + paint.measureText(text)), ly, p)
            }

            // 上下边缘的"可拖动"手感条
            if (editable && !b.done && rect.height() > dp(26f)) {
                handlePaint.color = darker(blockPaint.color, 0.72f)
                handlePaint.alpha = 150
                val inset = dp(26f)
                canvas.drawRoundRect(
                    RectF((rect.centerX() - inset / 2), rect.top + dp(2f), (rect.centerX() + inset / 2), rect.top + dp(4f)),
                    dp(1f), dp(1f), handlePaint
                )
                canvas.drawRoundRect(
                    RectF((rect.centerX() - inset / 2), rect.bottom - dp(4f), (rect.centerX() + inset / 2), rect.bottom - dp(2f)),
                    dp(1f), dp(1f), handlePaint
                )
            }
            hits.add(rect to b)
        }

        // 待办区落点的暗示线
        if (mode == 1 && droppingToPending) {
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            val ly = pendingZoneTop - loc[1]
            if (ly > 0) {
                nowPaint.color = ContextCompat.getColor(context, R.color.warn)
                nowPaint.alpha = 200
                canvas.drawLine(left, ly, right, ly, nowPaint)
                nowPaint.alpha = 255
            }
        }

        if (dragMin in 0..1440) {
            val y = yOf(dragMin)
            nowPaint.color = accentColor
            nowPaint.alpha = 200
            canvas.drawLine(left, y, right, y, nowPaint)
            nowPaint.alpha = 255
        }

        if (mode != 0 && active != null) drawGhost(canvas, left, right)

        if (showNow) {
            val nowMin = T.minutesOf(System.currentTimeMillis())
            val y = yOf(nowMin)
            nowPaint.color = ContextCompat.getColor(context, R.color.now)
            canvas.drawLine(left, y, right, y, nowPaint)
            canvas.drawCircle(left, y, dp(3f), nowPaint)
        }
    }

    private fun drawGhost(canvas: Canvas, left: Float, right: Float) {
        val top = yOf(ghostStart)
        val bottom = max(yOf(ghostEnd), top + dp(22f))
        val rect = RectF(left + dp(6f), top + dp(1f), right - dp(2f), bottom - dp(1f))
        ghostFill.color = accentColor
        ghostFill.alpha = 70
        canvas.drawRoundRect(rect, dp(6f), dp(6f), ghostFill)
        ghostStroke.color = accentColor
        canvas.drawRoundRect(rect, dp(6f), dp(6f), ghostStroke)

        val label = if (droppingToPending) "松手放回待办区"
        else String.format(
            java.util.Locale.US, "%02d:%02d–%02d:%02d", ghostStart / 60, ghostStart % 60, ghostEnd / 60, ghostEnd % 60
        )
        val tw = ghostText.measureText(label)
        val chipH = dp(22f)
        val chip = RectF(
            rect.left + dp(8f), rect.top - chipH - dp(2f),
            rect.left + dp(8f) + tw + dp(16f), rect.top - dp(2f)
        )
        if (chip.top > 0) {
            ghostChip.color = accentColor
            canvas.drawRoundRect(chip, dp(4f), dp(4f), ghostChip)
            ghostText.color = Color.WHITE
            canvas.drawText(label, chip.left + dp(8f), chip.bottom - dp(7f), ghostText)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                lastRawY = e.rawY
                downTime = System.currentTimeMillis()
                droppingToPending = false
                val hit = hitAt(e.x, e.y)
                pressed = hit?.second
                pressedRect = hit?.first
                mode = 0
                active = null
                pendingResize = 0
                if (hit != null && editable && !hit.second.done) {
                    val (rect, b) = hit
                    val topDist = e.y - rect.top
                    val botDist = rect.bottom - e.y
                    if (rect.height() > dp(30f) && topDist <= handleBand) {
                        pendingResize = 2
                    } else if (rect.height() > dp(30f) && botDist <= handleBand) {
                        pendingResize = 3
                    } else {
                        handler.postDelayed(longPress, 380)
                    }
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                lastRawY = e.rawY
                if (mode != 0) {
                    if (mode == 1) droppingToPending = e.rawY > pendingZoneTop
                    applyDrag(e.rawY)
                    autoScroll(e.rawY)
                    invalidate()
                    return true
                }
                val moved = hypot((e.x - downX).toDouble(), (e.y - downY).toDouble())
                if (moved > touchSlop) {
                    handler.removeCallbacks(longPress)
                    if (pendingResize != 0 && pressed != null) {
                        val m = pendingResize
                        pendingResize = 0
                        startResize(pressed!!, m)
                        applyDrag(e.rawY)
                        invalidate()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                if (mode != 0) {
                    commit(e.rawY)
                    resetDrag()
                    return true
                }
                val moved = hypot((e.x - downX).toDouble(), (e.y - downY).toDouble())
                if (moved < dp(12f) && System.currentTimeMillis() - downTime < 700) {
                    val b = pressed
                    if (b != null) onBlockClick?.invoke(b)
                    else onEmptyLongPress?.invoke(minuteAt(e.y))
                    performClick()
                }
                pressed = null
                pressedRect = null
                pendingResize = 0
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                resetDrag()
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    private fun startResize(b: Block, m: Int) {
        mode = m
        active = b
        ghostStart = b.startMin
        ghostEnd = b.endMin
        parent?.requestDisallowInterceptTouchEvent(true)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    private fun applyDrag(rawY: Float) {
        val a = active ?: return
        val m = snap5(minuteAtScreenRaw(rawY))
        when (mode) {
            1 -> {
                val span = a.endMin - a.startMin
                val ns = snap5(m - grabOffsetMin).coerceIn(0, max(0, 1440 - span))
                ghostStart = ns
                ghostEnd = min(1440, ns + span)
            }
            2 -> {
                val e = a.endMin
                ghostStart = m.coerceIn(0, max(0, e - 5))
                ghostEnd = e
            }
            3 -> {
                val s = a.startMin
                ghostStart = s
                ghostEnd = m.coerceIn(s + 5, 1440)
            }
        }
    }

    private fun autoScroll(rawY: Float) {
        val sc = scrollHost ?: return
        val loc = IntArray(2)
        sc.getLocationOnScreen(loc)
        val top = loc[1]
        val bottom = top + sc.height
        val edge = dp(44f)
        when {
            rawY < top + edge -> sc.scrollBy(0, -dp(14f).toInt())
            rawY > bottom - edge -> sc.scrollBy(0, dp(14f).toInt())
        }
    }

    private fun commit(rawY: Float) {
        val a = active ?: return
        if (mode == 1) {
            if (rawY > pendingZoneTop) {
                onBlockToPending?.invoke(a)
            } else if (ghostStart != a.startMin) {
                onBlockMove?.invoke(a, ghostStart)
            }
        } else {
            if (rawY > pendingZoneTop) return
            if (ghostStart != a.startMin || ghostEnd != a.endMin) {
                onBlockResize?.invoke(a, ghostStart, ghostEnd)
            }
        }
    }

    private fun resetDrag() {
        mode = 0
        active = null
        droppingToPending = false
        pressed = null
        pressedRect = null
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
