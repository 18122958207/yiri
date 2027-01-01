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
 * 一天 24 小时的时间轴。
 *
 * 重叠的日程不再叠在一起：按重叠关系自动分列，一列一个任务，宽度均分。
 * 交互（editable = true 时）：点块弹窗；长按块身拖动改开始时间；拖上/下边缘改时长；
 * 拖到下方待办区松手放回待办。过去时段默认不再限制（可以补记），压暗与限制由 pastLimitMin 控制。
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

    /** 屏幕控制同步来的软件使用区间：按记录样式显示在第三列，不参与拖动，点一下看详情 */
    data class UsageBar(
        val startMin: Int,
        val endMin: Int,
        val color: Int,
        val label: String,
        val device: String,
        val deviceName: String = "",
        val durMin: Int = 0
    )

    var usage: List<UsageBar> = emptyList()
        set(v) {
            field = v
            invalidate()
        }

    /** 右轨条目：一日页用来画「专注时段」与「完成时间」 */
    data class Track(
        val startMin: Int,
        val endMin: Int,
        val label: String,
        val color: Int,
        val marked: Boolean = false,
        val tag: Any? = null
    )

    var track: List<Track> = emptyList()
        set(v) {
            field = v
            invalidate()
        }

    /** 点右轨某条记录（专注条 / 完成标记） */
    var onTrackClick: ((Track) -> Unit)? = null
    /** 点右轨空白：参数是落点的「当天第几分钟」，用来「在这一点加一条记录」 */
    var onTrackEmptyClick: ((Int) -> Unit)? = null

    /** 左右分栏：左边计划任务块，右边实际专注 / 完成 */
    var splitTracks: Boolean = false
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    /**
     * 一日页三列模式：计划 | 专注·完成 | 软件使用。
     * 打开后时间轴按三列排布，第三列铺屏幕控制同步来的应用使用色带，
     * 色带旁用同色文字标出「应用 · 设备」，底部还有一条图例。
     */
    var usageColumn: Boolean = false
        set(v) {
            if (field == v) return
            field = v
            headerPad = if (v) dp(16f) else 0f
            requestLayout()
            invalidate()
        }

    private class Lay(val block: Block, val rect: RectF)

    /** 点第三列某条使用记录 → 看详情（应用、设备、起止、时长） */
    var onUsageClick: ((UsageBar) -> Unit)? = null

    /** 右栏每条记录在屏上的矩形，供点击命中 */
    private val trackHits = ArrayList<Pair<RectF, Track>>()
    /** 第三列每条使用记录的矩形，供点击命中 */
    private val usageHits = ArrayList<Pair<RectF, UsageBar>>()
    private var contentRx = 0f
    private var pressedTrack: Track? = null
    private var pressedUsage: UsageBar? = null

    /** 三列两条分隔线的位置（0..1，相对可用宽度），默认三列均分，可手动拖 */
    private var colSplit1: Float = 1f / 3f
    private var colSplit2: Float = 2f / 3f
    private var colLeft = 0f
    private var colRight = 0f
    private var trackLx = 0f
    private var trackRx = 0f
    private var usageLx = 0f
    private var usageRx = 0f
    private var dragDivider: Int = 0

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

    /** 这次拖动是不是「已完成任务的复制」（只认复制 / 取消） */
    private var copyOnly = false

    var showNow: Boolean = false
        set(v) {
            field = v
            invalidate()
        }

    /** 回看模式不可编辑 */
    var editable: Boolean = true

    /** 这个分钟之前视为"已过去"（压暗并限制落点）。默认 -1，即不限制过去 */
    var pastLimitMin: Int = -1
        set(v) {
            field = v
            invalidate()
        }

    var accentColor: Int = ContextCompat.getColor(ctx, R.color.primary)
        set(v) {
            field = v
            invalidate()
        }

    var scrollHost: ScrollView? = null

    /** 编辑模式：此时才能长按拖动 / 拉上下边缘；平时点一下只看详情 */
    var editMode: Boolean = false
        set(v) {
            field = v
            if (!v) resetDrag()
            invalidate()
        }

    /** 待办区的屏幕矩形；拖到这里松手就放回待办 */
    var pendingRect: android.graphics.Rect? = null

    /** 拖动开始时通知外面显示"复制投放区"，结束时隐藏 */
    var onDragState: ((Boolean) -> Unit)? = null

    /** 拖动时右侧三个投放框（删除 / 复制 / 待办） */
    var dropZones: (() -> List<DropZone>)? = null

    /** 长按起拖时把按下位置告诉外面（用来在手指处浮出环形菜单）；第三个参数 = 这是「已完成任务的复制」模式 */
    var onDragBegin: ((Float, Float, Boolean) -> Unit)? = null

    /** 已完成的块拖进环形菜单的「复制」：复制一份到待办区（不带时间、不勾完成） */
    var onDoneCopy: ((Block) -> Unit)? = null

    /** 允许长按拖动已完成的块（点了只给「复制 / 取消」两个选项） */
    var copyDoneEnabled: Boolean = false

    /** 位置 → 投放意图，优先于 dropZones 的矩形判定 */
    var zoneAtFn: ((Float, Float) -> Int)? = null
    /** 松手落在某个投放框上 */
    var onZoneDrop: ((Block, Int) -> Unit)? = null
    /** 手指当前悬停在哪个投放框上（0 = 没有），用来点亮框 */
    var onZoneHover: ((Int) -> Unit)? = null

    /** 定位后高亮的块 id（0 = 不高亮） */
    var flashId: Long = 0
        set(v) {
            field = v
            invalidate()
        }

    var onBlockClick: ((Block) -> Unit)? = null
    var onEmptyLongPress: ((Int) -> Unit)? = null
    var onBlockMove: ((Block, Int) -> Unit)? = null
    var onBlockResize: ((Block, Int, Int) -> Unit)? = null
    var onBlockToPending: ((Block) -> Unit)? = null

    val hourHeightPx: Float = ctx.resources.getDimension(R.dimen.timeline_hour)
    private val labelW: Float = ctx.resources.getDimension(R.dimen.timeline_label)
    private val basePadTop: Float = dp(8f)
    /** 三列模式下顶部的列标题占的高度 */
    private var headerPad: Float = 0f
    private val padTop: Float get() = basePadTop + headerPad
    private val padBottom: Float = dp(12f)
    private val handleBand: Float = dp(11f)
    private val gapBetweenLanes: Float = dp(3f)

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.line)
        strokeWidth = dp(1f)
    }
    private val halfPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.line)
        alpha = 90
        strokeWidth = dp(0.8f)
    }
    private val pastPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pastText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(26f)
        color = ContextCompat.getColor(ctx, R.color.textDim)
        alpha = 45
        isFakeBoldText = true
    }
    private val blockPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.textDim)
        textSize = dp(10f)
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.text)
        textSize = dp(12.5f)
    }
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.textDim)
        textSize = dp(9.5f)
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
    private val flashStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
    }

    private val hits = ArrayList<Pair<RectF, Block>>()
    private val lays = ArrayList<Lay>()
    private val handler = Handler(Looper.getMainLooper())

    private var downX = 0f
    private var downY = 0f
    private var lastRawY = 0f
    private var lastRawX = 0f
    private var downTime = 0L
    private var touchSlop = 0f

    private var pressed: Block? = null
    private var pressedRect: RectF? = null

    private var mode = 0
    private var pendingResize = 0
    private var active: Block? = null
    private var ghostStart = 0
    private var ghostEnd = 0
    private var grabOffsetMin = 0
    private var droppingToPending = false
    private var hoverZone = DropKind.NONE

    private val longPress = Runnable {
        val b = pressed ?: return@Runnable
        mode = 1
        active = b
        copyOnly = copyDoneEnabled && b.done
        ghostStart = b.startMin
        ghostEnd = b.endMin
        grabOffsetMin = (minuteAtScreenRaw(lastRawY) - b.startMin).coerceAtLeast(0)
        parent?.requestDisallowInterceptTouchEvent(true)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onDragState?.invoke(true)
        onDragBegin?.invoke(lastRawX, lastRawY, copyOnly)
        noScrollUntil = System.currentTimeMillis() + 160
        invalidate()
    }

    fun isDragging(): Boolean = mode != 0

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    init {
        touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        ghostText.color = ContextCompat.getColor(ctx, R.color.text)
        val sp = Prefs.dayColSplit(ctx)
        colSplit1 = sp[0]
        colSplit2 = sp[1]
    }

    /** 按当前分隔线位置算出三列的左右边界 */
    private fun computeCols() {
        val left = labelW
        val right = width - dp(6f)
        val inner = right - left
        val gap = dp(3f)
        colLeft = left
        colRight = right
        if (usageColumn) {
            val x1 = left + inner * colSplit1
            val x2 = left + inner * colSplit2
            trackLx = x1 + gap
            trackRx = x2 - gap
            usageLx = x2 + gap
            usageRx = right
        } else {
            trackLx = 0f
            trackRx = 0f
            usageLx = 0f
            usageRx = 0f
        }
    }

    /** 按下的位置离哪条分隔线最近（1 / 2，没碰到返回 0） */
    private fun dividerAt(x: Float): Int {
        if (!usageColumn || colRight <= colLeft) return 0
        val inner = colRight - colLeft
        val x1 = colLeft + inner * colSplit1
        val x2 = colLeft + inner * colSplit2
        val band = dp(11f)
        if (kotlin.math.abs(x - x1) <= band) return 1
        if (kotlin.math.abs(x - x2) <= band) return 2
        return 0
    }

    private fun yOf(minute: Int): Float = padTop + minute / 60f * hourHeightPx

    private fun minuteAtScreenRaw(rawY: Float): Int {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val m = (rawY - loc[1] - padTop) / hourHeightPx * 60f
        return m.toInt().coerceIn(0, 1440)
    }

    /** 上下边缘的「改时间」热区。短块的高只有 22dp 左右，块内判定会把整块吃掉，
     *  所以短块改成判块外 14dp：块上方=拖开始，块下方=拖结束，块内部仍可长按拖动。 */
    private fun handleAt(x: Float, y: Float): Pair<Block, Int>? {
        if (!editMode || !editable) return null
        var best: Pair<Block, Int>? = null
        var bestD = Float.MAX_VALUE
        val outBand = dp(14f)
        for ((rect, b) in hits) {
            if (b.done) continue
            if (x < rect.left || x > rect.right) continue
            if (rect.height() >= dp(30f)) {
                if (y >= rect.top && y <= rect.top + handleBand) {
                    val d = y - rect.top
                    if (d < bestD) { bestD = d; best = b to 2 }
                }
                if (y <= rect.bottom && y >= rect.bottom - handleBand) {
                    val d = rect.bottom - y
                    if (d < bestD) { bestD = d; best = b to 3 }
                }
            } else {
                if (y <= rect.top && y >= rect.top - outBand) {
                    val d = rect.top - y
                    if (d < bestD) { bestD = d; best = b to 2 }
                }
                if (y >= rect.bottom && y <= rect.bottom + outBand) {
                    val d = y - rect.bottom
                    if (d < bestD) { bestD = d; best = b to 3 }
                }
            }
        }
        return best
    }

    private fun snap5(min: Int): Int = ((min + 2.5f) / 5).toInt() * 5

    fun minuteAt(y: Float): Int {
        val m = (y - padTop) / hourHeightPx * 60f
        return (m / 15f).toInt() * 15
    }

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

    /** 按重叠关系分列，算出每块的矩形 */
    private fun buildLayout(left: Float, right: Float) {
        lays.clear()
        hits.clear()
        val list = blocks.filter { !it.dot }.sortedBy { it.startMin }
        val contentLeft = left + dp(6f)
        val contentW = right - contentLeft
        var i = 0
        while (i < list.size) {
            var clusterEnd = list[i].endMin
            var j = i + 1
            while (j < list.size && list[j].startMin < clusterEnd) {
                clusterEnd = max(clusterEnd, list[j].endMin)
                j++
            }
            val n = j - i
            val laneEnds = ArrayList<Int>()
            val laneOf = IntArray(n)
            for (k in 0 until n) {
                val b = list[i + k]
                var lane = laneEnds.indexOfFirst { it <= b.startMin }
                if (lane < 0) {
                    laneEnds.add(b.endMin)
                    lane = laneEnds.size - 1
                } else {
                    laneEnds[lane] = b.endMin
                }
                laneOf[k] = lane
            }
            val lanes = max(1, laneEnds.size)
            val laneW = contentW / lanes
            for (k in 0 until n) {
                val b = list[i + k]
                val l = contentLeft + laneW * laneOf[k]
                val r = l + laneW - gapBetweenLanes
                val top = yOf(b.startMin) + dp(1f)
                val bottom = max(yOf(b.endMin), top + dp(22f)) - dp(1f)
                val rect = RectF(l, top, r, bottom)
                lays.add(Lay(b, rect))
                hits.add(rect to b)
            }
            i = j
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val right = width - dp(6f)
        val left = labelW

        for (h in 0..24) {
            val y = yOf(h * 60)
            canvas.drawText(
                String.format(java.util.Locale.US, "%02d:00", (T.startHour + h) % 24)
                    .let { if (h == 24) "" else it },
                dp(4f), y + dp(4f), labelPaint
            )
            if (h < 24) canvas.drawLine(left, y, right, y, gridPaint)
        }
        for (h in 0 until 24) {
            val y = yOf(h * 60 + 30)
            canvas.drawLine(left + dp(4f), y, right, y, halfPaint)
        }

        // 已经过去的时间压暗
        if (pastLimitMin >= 0 && showNow) {
            val y = yOf(pastLimitMin.coerceIn(0, 1440))
            pastPaint.color = ContextCompat.getColor(context, R.color.textDim)
            pastPaint.alpha = 16
            canvas.drawRect(left, padTop, right, y, pastPaint)
            if (y > padTop + dp(20f)) {
                canvas.drawText("已过去", left + dp(10f), padTop + dp(22f), pastText)
            }
        }

        val inner = right - left
        // 三列：计划 / 专注·完成 / 使用（宽度可拖动）；两列：计划 / 专注·完成；单列：计划
        val contentR: Float
        var trackL = 0f
        var trackR = 0f
        var usageL = 0f
        var usageR = 0f
        when {
            usageColumn -> {
                val gap = dp(3f)
                val x1 = left + inner * colSplit1
                val x2 = left + inner * colSplit2
                contentR = x1 - gap
                trackL = x1 + gap
                trackR = x2 - gap
                usageL = x2 + gap
                usageR = right
            }
            splitTracks -> {
                contentR = left + inner * 0.44f
                trackL = contentR + dp(5f)
                trackR = right
            }
            else -> contentR = right
        }
        contentRx = if (usageColumn) trackL else contentR
        if (splitTracks || usageColumn) {
            // 中缝：浅色分隔线
            halfPaint.color = ContextCompat.getColor(context, R.color.line)
            halfPaint.alpha = 150
            if (usageColumn) {
                val x1 = left + inner * colSplit1
                val x2 = left + inner * colSplit2
                canvas.drawLine(x1, padTop, x1, yOf(1440), halfPaint)
                canvas.drawLine(x2, padTop, x2, yOf(1440), halfPaint)
                // 分隔线上的小把手（告诉这里可以拖）
                handlePaint.color = ContextCompat.getColor(context, R.color.textDim)
                handlePaint.alpha = 110
                val midY = (padTop + yOf(1440)) / 2f
                canvas.drawRoundRect(
                    RectF(x1 - dp(1.6f), midY - dp(15f), x1 + dp(1.6f), midY + dp(15f)),
                    dp(1.6f), dp(1.6f), handlePaint
                )
                canvas.drawRoundRect(
                    RectF(x2 - dp(1.6f), midY - dp(15f), x2 + dp(1.6f), midY + dp(15f)),
                    dp(1.6f), dp(1.6f), handlePaint
                )
                handlePaint.alpha = 255
            } else {
                canvas.drawLine(contentR + dp(2f), padTop, contentR + dp(2f), yOf(1440), halfPaint)
            }
            halfPaint.alpha = 90
        }
        if (usageColumn) drawColumnHeaders(canvas, left, contentR, trackL, trackR, usageL, usageR)
        buildLayout(left, contentR)
        if (usageColumn) drawUsageColumn(canvas, usageL, usageR)
        lays.forEach { lay -> drawBlock(canvas, lay) }
        if (splitTracks || usageColumn) drawTrack(canvas, trackL, trackR)
        if (flashId != 0L) {
            flashStroke.color = accentColor
            flashStroke.alpha = 255
            lays.forEach { lay ->
                if (lay.block.id == flashId) {
                    canvas.drawRoundRect(lay.rect, dp(6f), dp(6f), flashStroke)
                }
            }
        }

        blocks.filter { it.dot }.forEach { b ->
            val x = right - dp(8f)
            val y = yOf(b.startMin)
            dotPaint.color = b.color
            dotPaint.alpha = 46
            canvas.drawCircle(x, y, dp(7f), dotPaint)
            dotPaint.alpha = 255
            canvas.drawCircle(x, y, dp(3.5f), dotPaint)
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
            val y = yOf(T.minutesOf(System.currentTimeMillis()))
            nowPaint.color = ContextCompat.getColor(context, R.color.now)
            canvas.drawLine(left, y, right, y, nowPaint)
            canvas.drawCircle(left, y, dp(3f), nowPaint)
        }

        computeCols()
    }

    /** 三列模式的列标题：计划 / 专注·完成 / 使用 */
    private fun drawColumnHeaders(
        canvas: Canvas,
        planL: Float, planR: Float,
        trackL: Float, trackR: Float,
        usageL: Float, usageR: Float
    ) {
        val old = subPaint.textSize
        subPaint.textSize = dp(9.5f)
        subPaint.color = ContextCompat.getColor(context, R.color.textDim)
        val baseY = basePadTop + dp(10.5f)
        drawColumnTitle(canvas, "计划", planL, planR, baseY)
        drawColumnTitle(canvas, "专注 · 完成", trackL, trackR, baseY)
        drawColumnTitle(canvas, "使用", usageL, usageR, baseY)
        subPaint.textSize = old
        subPaint.color = ContextCompat.getColor(context, R.color.textDim)
    }

    private fun drawColumnTitle(canvas: Canvas, text: String, l: Float, r: Float, y: Float) {
        // 标题跟着这一栏的宽度走：在栏内居中，窄了就省略号截断，拖动分隔线时一起变
        val avail = (r - l - dp(6f)).coerceAtLeast(dp(10f))
        val t = TextUtils.ellipsize(text, subPaint, avail, TextUtils.TruncateAt.END).toString()
        val tw = subPaint.measureText(t)
        val x = l + ((r - l) - tw) / 2f
        canvas.save()
        canvas.clipRect(l, 0f, r, padTop)
        canvas.drawText(t, x.coerceAtLeast(l + dp(1f)), y, subPaint)
        canvas.restore()
    }

    /** 文字用的同色（加深一点，白底上看得清） */
    private fun inkOf(c: Int): Int = Color.rgb(
        (Color.red(c) * 0.66f).toInt().coerceIn(0, 255),
        (Color.green(c) * 0.66f).toInt().coerceIn(0, 255),
        (Color.blue(c) * 0.66f).toInt().coerceIn(0, 255)
    )

    /**
     * 第三列：软件使用。按记录（专注时段那种）的样式画：
     * 半透明色块 + 左边一条同色竖条 + 色块里写应用名，时间重叠时自动分列，
     * 点一下色块看详细（应用、设备、起止、时长）。
     */
    private fun drawUsageColumn(canvas: Canvas, l: Float, r: Float) {
        usageHits.clear()
        if (usage.isEmpty()) return
        val full = r - l
        if (full < dp(10f)) return
        val bars = usage.sortedBy { it.startMin }
        // 按重叠关系分列：同一时间有多条就并排，不互相压住
        val laneEnds = ArrayList<Int>()
        val laneOf = IntArray(bars.size)
        for (i in bars.indices) {
            val b = bars[i]
            var lane = laneEnds.indexOfFirst { it <= b.startMin }
            if (lane < 0) {
                laneEnds.add(b.endMin)
                lane = laneEnds.size - 1
            } else {
                laneEnds[lane] = b.endMin
            }
            laneOf[i] = lane
        }
        val lanes = max(1, laneEnds.size)
        val laneW = full / lanes
        bars.forEachIndexed { idx, u ->
            val left = l + laneW * laneOf[idx]
            val top = yOf(u.startMin.coerceIn(0, 1440)) + dp(1.5f)
            val bottom = max(yOf(u.endMin.coerceIn(0, 1440)), top + dp(14f)) - dp(1.5f)
            val rect = RectF(left, top, left + laneW - dp(1.5f), bottom)
            usageHits.add(rect to u)
            blockPaint.color = u.color
            blockPaint.alpha = 46
            canvas.drawRoundRect(rect, dp(4f), dp(4f), blockPaint)
            blockPaint.alpha = 255
            canvas.drawRoundRect(
                RectF(rect.left, rect.top, rect.left + dp(2.5f), rect.bottom),
                dp(1.5f), dp(1.5f), blockPaint
            )
            val ty = (rect.top + rect.bottom) / 2f + dp(3.4f)
            val old = subPaint.textSize
            if (rect.width() < dp(76f)) subPaint.textSize = dp(9.5f)
            val avail = (rect.width() - dp(9f)).coerceAtLeast(dp(8f))
            val txt = TextUtils.ellipsize(u.label, subPaint, avail, TextUtils.TruncateAt.END).toString()
            canvas.save()
            canvas.clipRect(rect.left + dp(4f), rect.top, rect.right - dp(2f), rect.bottom + dp(2f))
            subPaint.color = inkOf(u.color)
            canvas.drawText(txt, rect.left + dp(7f), ty, subPaint)
            canvas.restore()
            subPaint.textSize = old
            subPaint.color = ContextCompat.getColor(context, R.color.textDim)
        }
    }

    /**
     * 右栏：专注时段（半透明色条 + 左竖条）与完成时间（圆点 + 文字）。
     * 专注时段互相重叠时跟左栏一样自动分列，一列一条，宽度均分；完成圆点仍占满整栏。
     */
    private fun drawTrack(canvas: Canvas, l: Float, r: Float) {
        trackHits.clear()
        if (track.isEmpty()) return
        val full = (r - l) * 0.92f
        val bars = ArrayList<Track>()
        val dots = ArrayList<Track>()
        track.forEach { if (it.marked) dots.add(it) else bars.add(it) }
        bars.sortBy { it.startMin }

        // 按重叠关系分列（只在同一段互相压着的记录之间分）
        val rectOf = HashMap<Int, RectF>()
        var i = 0
        while (i < bars.size) {
            var clusterEnd = bars[i].endMin
            var j = i + 1
            while (j < bars.size && bars[j].startMin < clusterEnd) {
                clusterEnd = max(clusterEnd, bars[j].endMin)
                j++
            }
            val n = j - i
            val laneEnds = ArrayList<Int>()
            val laneOf = IntArray(n)
            for (k in 0 until n) {
                val t = bars[i + k]
                var lane = laneEnds.indexOfFirst { it <= t.startMin }
                if (lane < 0) {
                    laneEnds.add(t.endMin)
                    lane = laneEnds.size - 1
                } else {
                    laneEnds[lane] = t.endMin
                }
                laneOf[k] = lane
            }
            val lanes = max(1, laneEnds.size)
            val laneW = full / lanes
            for (k in 0 until n) {
                val t = bars[i + k]
                val top = yOf(t.startMin.coerceIn(0, 1440)) + dp(1.5f)
                val bottom = max(yOf(t.endMin.coerceIn(0, 1440)), top + dp(14f)) - dp(1.5f)
                val left = l + laneW * laneOf[k]
                rectOf[i + k] = RectF(left, top, left + laneW - dp(1.5f), bottom)
            }
            i = j
        }

        bars.forEachIndexed { idx, t ->
            val rect = rectOf[idx] ?: return@forEachIndexed
            trackHits.add(rect to t)
            blockPaint.color = t.color
            blockPaint.alpha = 46
            canvas.drawRoundRect(rect, dp(4f), dp(4f), blockPaint)
            blockPaint.alpha = 255
            blockPaint.color = t.color
            canvas.drawRoundRect(
                RectF(rect.left, rect.top, rect.left + dp(2.5f), rect.bottom),
                dp(1.5f), dp(1.5f), blockPaint
            )
            val ty = (rect.top + rect.bottom) / 2f + dp(3.4f)
            val old = subPaint.textSize
            if (rect.width() < dp(76f)) subPaint.textSize = dp(9.5f)
            canvas.save()
            canvas.clipRect(rect.left + dp(1f), rect.top, rect.right - dp(2f), rect.bottom + dp(2f))
            subPaint.color = ContextCompat.getColor(context, R.color.text)
            canvas.drawText(t.label, rect.left + dp(9f), ty, subPaint)
            subPaint.color = ContextCompat.getColor(context, R.color.textDim)
            canvas.restore()
            subPaint.textSize = old
        }

        // 完成时间也一样：同一段时间里完成好多项时并排分列，别叠成一坨
        dots.sortBy { it.startMin }
        val dotRect = HashMap<Int, RectF>()
        val minSpanMin = (dp(16f) / hourHeightPx * 60f).toInt().coerceAtLeast(1)
        run {
            var i = 0
            while (i < dots.size) {
                var clusterEnd = dots[i].startMin + minSpanMin
                var j = i + 1
                while (j < dots.size && dots[j].startMin < clusterEnd) {
                    clusterEnd = max(clusterEnd, max(dots[j].endMin, dots[j].startMin + minSpanMin))
                    j++
                }
                val n = j - i
                val laneEnds = ArrayList<Int>()
                val laneOf = IntArray(n)
                for (k in 0 until n) {
                    val t0 = dots[i + k]
                    val effEnd = max(t0.endMin, t0.startMin + minSpanMin)
                    var lane = laneEnds.indexOfFirst { it <= t0.startMin }
                    if (lane < 0) {
                        laneEnds.add(effEnd)
                        lane = laneEnds.size - 1
                    } else {
                        laneEnds[lane] = effEnd
                    }
                    laneOf[k] = lane
                }
                val lanes = max(1, laneEnds.size)
                val laneW = full / lanes
                for (k in 0 until n) {
                    val t0 = dots[i + k]
                    val left = l + laneW * laneOf[k]
                    val top = yOf(t0.startMin.coerceIn(0, 1440)) + dp(1.5f)
                    val bottom = max(yOf(t0.endMin.coerceIn(0, 1440)), top + dp(14f)) - dp(1.5f)
                    dotRect[i + k] = RectF(left, top, left + laneW, bottom)
                }
                i = j
            }
        }

        dots.forEachIndexed { idx, t ->
            val rect = dotRect[idx] ?: return@forEachIndexed
            trackHits.add(rect to t)
            dotPaint.color = t.color
            canvas.drawCircle(rect.left + dp(4f), (rect.top + rect.bottom) / 2f, dp(3.2f), dotPaint)
            val ty = (rect.top + rect.bottom) / 2f + dp(3.4f)
            val old = subPaint.textSize
            if (rect.width() < dp(76f)) subPaint.textSize = dp(9.5f)
            canvas.save()
            canvas.clipRect(rect.left + dp(1f), rect.top, rect.right - dp(2f), rect.bottom + dp(2f))
            subPaint.color = ContextCompat.getColor(context, R.color.doneGreen)
            // 分成多列时列会很窄：只留「时:分」，任务名放不下就别硬塞
            val txt = if (rect.width() < dp(96f)) {
                t.label.removePrefix("✓ ").trim().take(5)
            } else t.label
            canvas.drawText(txt, rect.left + dp(7f), ty, subPaint)
            subPaint.color = ContextCompat.getColor(context, R.color.textDim)
            canvas.restore()
            subPaint.textSize = old
        }
    }

    private fun drawBlock(canvas: Canvas, lay: Lay) {
        val b = lay.block
        val rect = lay.rect
        blockPaint.color = if (b.done) ContextCompat.getColor(context, R.color.done) else b.color
        blockPaint.alpha = 44
        canvas.drawRoundRect(rect, dp(5f), dp(5f), blockPaint)

        blockPaint.alpha = 255
        canvas.drawRoundRect(
            RectF(rect.left, rect.top, rect.left + dp(3f), rect.bottom),
            dp(2f), dp(2f), blockPaint
        )

        val textLeft = rect.left + dp(7f)
        val avail = rect.width() - dp(9f)
        // 分列后列很窄时缩小字号，避免标题挤在一起
        val oldTitle = titlePaint.textSize
        val oldSub = subPaint.textSize
        if (rect.width() < dp(104f)) {
            titlePaint.textSize = dp(10f)
            subPaint.textSize = dp(8.5f)
        }
        val text = TextUtils.ellipsize(b.title, titlePaint, avail, TextUtils.TruncateAt.END).toString()
        canvas.drawText(text, textLeft, rect.top + dp(14f), titlePaint)

        if (!b.sub.isNullOrEmpty() && rect.height() > dp(33f) && avail > dp(56f)) {
            val sub = TextUtils.ellipsize(b.sub, subPaint, avail, TextUtils.TruncateAt.END).toString()
            canvas.drawText(sub, textLeft, rect.top + dp(27f), subPaint)
        }
        titlePaint.textSize = oldTitle
        subPaint.textSize = oldSub
        if (b.done) {
            val ly = rect.top + dp(10f)
            val p = Paint(blockPaint).apply {
                color = ContextCompat.getColor(context, R.color.textDim)
                strokeWidth = dp(1f)
            }
            canvas.drawLine(textLeft, ly, min(rect.right - dp(6f), textLeft + titlePaint.measureText(text)), ly, p)
        }

        if (editMode && editable && !b.done && rect.width() > dp(64f)) {
            handlePaint.color = darker(blockPaint.color, 0.72f)
            handlePaint.alpha = 170
            val inset = dp(18f)
            val cx = rect.centerX()
            if (rect.height() > dp(30f)) {
                canvas.drawRoundRect(
                    RectF(cx - inset / 2, rect.top + dp(2f), cx + inset / 2, rect.top + dp(4f)),
                    dp(1f), dp(1f), handlePaint
                )
                canvas.drawRoundRect(
                    RectF(cx - inset / 2, rect.bottom - dp(4f), cx + inset / 2, rect.bottom - dp(2f)),
                    dp(1f), dp(1f), handlePaint
                )
            } else {
                // 太矮：把手挪到块外上下，别压住文字
                canvas.drawRoundRect(
                    RectF(cx - inset / 2, rect.top - dp(7f), cx + inset / 2, rect.top - dp(4.5f)),
                    dp(1.5f), dp(1.5f), handlePaint
                )
                canvas.drawRoundRect(
                    RectF(cx - inset / 2, rect.bottom + dp(4.5f), cx + inset / 2, rect.bottom + dp(7f)),
                    dp(1.5f), dp(1.5f), handlePaint
                )
            }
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

        val label = when {
            copyOnly && hoverZone != DropKind.COPY -> "松手取消"
            copyOnly -> "松手复制到待办区"
            droppingToPending -> "松手放回待办区"
            hoverZone == DropKind.DELETE -> "松手删除"
            hoverZone == DropKind.COPY -> "松手复制一份"
            else -> {
                // ghostStart/End 是「当天第几分钟」，必须用起点换算成钟点再显示，
                // 否则改了「一天的起始时间」后提示会差出起点那几个小时
                val a = T.clockOfMin(ghostStart)
                val b = T.clockOfMin(ghostEnd)
                String.format(
                    java.util.Locale.US, "%02d:%02d–%02d:%02d",
                    a / 60, a % 60, b / 60, b % 60
                )
            }
        }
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
                lastRawX = e.rawX
                downTime = System.currentTimeMillis()
                droppingToPending = false
                // 三列模式下按在分隔线附近 → 拖宽度
                if (usageColumn) {
                    val dv = dividerAt(e.x)
                    if (dv != 0) {
                        dragDivider = dv
                        pressed = null
                        pressedRect = null
                        pressedTrack = null
                        pressedUsage = null
                        mode = 0
                        pendingResize = 0
                        active = null
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
                val hit = hitAt(e.x, e.y)
                pressed = hit?.second
                pressedRect = hit?.first
                val inTrack = splitTracks && if (usageColumn) {
                    e.x >= trackLx && e.x <= trackRx && pressed == null
                } else e.x >= contentRx
                val inUsage = usageColumn && e.x >= usageLx && pressed == null
                pressedTrack = if (inTrack) {
                    trackHits.firstOrNull { it.first.contains(e.x, e.y) }?.second
                } else null
                pressedUsage = if (inUsage) {
                    usageHits.firstOrNull { it.first.contains(e.x, e.y) }?.second
                } else null
                if (pressedTrack != null || inTrack) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                mode = 0
                pendingResize = 0
                active = null
                // 编辑模式：先看是不是按在上下手柄上（短块的手柄在块外）
                val hh = handleAt(e.x, e.y)
                if (hh != null) {
                    pressed = hh.first
                    pendingResize = hh.second
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                // 编辑模式按在块上：先别让外层 ScrollView 把手势抢去当滚动
                if (hit != null && editMode && editable) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (hit != null && editable && (!hit.second.done || copyDoneEnabled)) {
                    handler.postDelayed(longPress, 380)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                lastRawY = e.rawY
                lastRawX = e.rawX
                if (dragDivider != 0) {
                    val inner = (colRight - colLeft).coerceAtLeast(1f)
                    val f = ((e.x - colLeft) / inner).coerceIn(0f, 1f)
                    // 每列至少留 54dp，别把哪一列拖没了
                    val minF = (dp(54f) / inner).coerceAtMost(0.25f)
                    val minGap = (dp(54f) / inner).coerceAtMost(0.25f)
                    if (dragDivider == 1) {
                        colSplit1 = f.coerceIn(minF, (colSplit2 - minGap).coerceAtLeast(minF))
                    } else {
                        colSplit2 = f.coerceIn((colSplit1 + minGap).coerceAtMost(1f - minF), 1f - minF)
                    }
                    invalidate()
                    return true
                }
                if (mode != 0) {
                    val z = if (mode == 1) zoneAt(e.rawX, e.rawY) else DropKind.NONE
                    droppingToPending = z == DropKind.PENDING
                    if (z != hoverZone) {
                        hoverZone = z
                        onZoneHover?.invoke(z)
                    }
                    applyDrag(e.rawY)
                    autoScroll(e.rawX, e.rawY)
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
                if (dragDivider != 0) {
                    dragDivider = 0
                    Prefs.setDayColSplit(context, colSplit1, colSplit2)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
                if (mode != 0) {
                    commit(e)
                    resetDrag()
                    return true
                }
                val moved = hypot((e.x - downX).toDouble(), (e.y - downY).toDouble())
                if (moved < dp(12f) && System.currentTimeMillis() - downTime < 700) {
                    val b = pressed
                    val tr = pressedTrack
                    val us = pressedUsage
                    if (b != null) {
                        onBlockClick?.invoke(b)
                    } else if (tr != null) {
                        onTrackClick?.invoke(tr)
                    } else if (us != null) {
                        onUsageClick?.invoke(us)
                    } else if (usageColumn && e.x >= usageLx && e.x <= usageRx) {
                        // 点「使用」列空白：不做事（不触发待办/记录的新建）
                    } else if (splitTracks && e.x >= contentRx && e.x <= (if (usageColumn) trackRx else Float.MAX_VALUE) && onTrackEmptyClick != null) {
                        // 点右栏空白 = 在这一点加一条记录
                        onTrackEmptyClick?.invoke(minuteAt(e.y))
                    } else if (!usageColumn || e.x < usageLx) {
                        val m = minuteAt(e.y)
                        if (pastLimitMin < 0 || m >= pastLimitMin) onEmptyLongPress?.invoke(m)
                    }
                    performClick()
                }
                pressed = null
                pressedRect = null
                pressedTrack = null
                pressedUsage = null
                pendingResize = 0
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                pressedTrack = null
                pressedUsage = null
                dragDivider = 0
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
        val floorMin = if (pastLimitMin >= 0) pastLimitMin else 0
        when (mode) {
            1 -> {
                val span = a.endMin - a.startMin
                val ns = snap5(m - grabOffsetMin).coerceIn(floorMin, max(floorMin, 1440 - span))
                ghostStart = ns
                ghostEnd = min(1440, ns + span)
            }
            2 -> {
                val e = a.endMin
                ghostStart = m.coerceIn(floorMin, max(floorMin, e - 5))
                ghostEnd = e
            }
            3 -> {
                val s = a.startMin
                ghostStart = s
                ghostEnd = m.coerceIn(max(s + 5, floorMin), 1440)
            }
        }
    }

    private var lastAutoAt = 0L
    private var noScrollUntil = 0L

    /** 拖到上下边缘时慢慢滚：速度按「扎进去多深」线性变化，并且节流，避免一下滚过几个小时 */
    private fun autoScroll(rawX: Float, rawY: Float) {
        val sc = scrollHost ?: return
        if (System.currentTimeMillis() < noScrollUntil) return
        if (zoneAt(rawX, rawY) != DropKind.NONE) return
        val loc = IntArray(2)
        sc.getLocationOnScreen(loc)
        val top = loc[1]
        val bottom = top + sc.height
        val edge = dp(34f)
        val up = ((top + edge) - rawY) / edge
        val down = (rawY - (bottom - edge)) / edge
        val ratio = maxOf(up, down).coerceIn(0f, 1f)
        if (ratio <= 0f) return
        val now = System.currentTimeMillis()
        if (now - lastAutoAt < 28) return
        lastAutoAt = now
        val speed = (dp(0.9f) + dp(2.1f) * ratio).toInt().coerceAtLeast(1)
        sc.scrollBy(0, if (up > 0f) -speed else speed)
    }

    /** 手指落在哪个投放框上（屏幕绝对坐标） */
    private fun zoneAt(rawX: Float, rawY: Float): Int {
        zoneAtFn?.let { return it(rawX, rawY) }
        var kind = DropKind.NONE
        dropZones?.invoke()?.forEach {
            if (it.rect.contains(rawX.toInt(), rawY.toInt())) kind = it.kind
        }
        return kind
    }

    private fun commit(e: MotionEvent) {
        val a = active ?: return
        runCatching {
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            android.util.Log.d("YIRI", "commit raw=${e.rawX},${e.rawY} loc=${loc[1]} pad=$padTop hh=$hourHeightPx ghost=$ghostStart zones=${dropZones?.invoke()?.joinToString { "${it.kind}:${it.rect}" }}")
        }
        val zone = zoneAt(e.rawX, e.rawY)
        // 已完成的块：只认「复制」，其余位置松手一律什么都不做（不移动历史记录）
        if (copyOnly) {
            if (zone == DropKind.COPY) onDoneCopy?.invoke(a)
            return
        }
        if (zone != DropKind.NONE) {
            onZoneDrop?.invoke(a, zone)
            return
        }
        if (mode == 1) {
            if (ghostStart != a.startMin) {
                onBlockMove?.invoke(a, ghostStart)
            }
        } else {
            if (ghostStart != a.startMin || ghostEnd != a.endMin) {
                onBlockResize?.invoke(a, ghostStart, ghostEnd)
            }
        }
    }

    private fun resetDrag() {
        if (mode != 0) {
            onDragState?.invoke(false)
            onZoneHover?.invoke(DropKind.NONE)
        }
        mode = 0
        active = null
        copyOnly = false
        droppingToPending = false
        hoverZone = DropKind.NONE
        pressed = null
        pressedRect = null
        pendingResize = 0
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
