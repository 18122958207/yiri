package com.yiri.days

import android.graphics.PixelFormat
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.math.min

/**
 * 自定义拖拽：不用系统 Drag&Drop，改为手指跟手的浮层 + 松手判定。
 * 系统 DnD 在 ScrollView 内部的下发过于依赖厂商实现，容易“拖了没反应”，这里自己做。
 */
class TodoDrag(
    private val act: AppCompatActivity,
    private val root: ViewGroup,
    private val scroll: ScrollView,
    private val timeline: TimelineView,
    private val onDrop: (Task, Int) -> Unit,
    /** 拖动时右侧三个投放框（删除 / 复制 / 待办） */
    private val zones: () -> List<DropZone> = { emptyList() },
    /** 松手落在某个投放框上 */
    private val onZone: (Task, Int) -> Unit = { _, _ -> },
    /** 手指悬停在哪个框上（0 = 没有），用来点亮框 */
    private val onZoneHover: (Int) -> Unit = {},
    /** 拖动开始 / 结束时通知外面把待办区收起、时间轴展开 */
    private val onDragState: (Boolean) -> Unit = {},
    /** 位置 → 投放意图（环形菜单用，优先于 zones 的矩形） */
    private val zoneAtFn: ((Float, Float) -> Int)? = null
) {

    private var ghost: TextView? = null
    private var task: Task? = null
    private var active = false
    private var hoverZone = DropKind.NONE
    private var ghostW = 0
    private var ghostH = 0
    private val rootLoc = IntArray(2)

    private fun dp(v: Float): Int = Ui.dp(act, v).toInt()

    fun begin(t: Task, rawX: Float, rawY: Float) {
        if (active) return
        active = true
        task = t
        root.getLocationOnScreen(rootLoc)

        val chip = TextView(act).apply {
            text = t.title
            textSize = 13f
            maxWidth = dp(210f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(ContextCompat.getColor(act, R.color.text))
            setBackgroundResource(R.drawable.bg_chip_sel)
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            elevation = dp(10f).toFloat()
        }
        chip.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        ghostW = chip.measuredWidth
        ghostH = chip.measuredHeight
        root.addView(chip, FrameLayout.LayoutParams(ghostW, ghostH))
        ghost = chip
        hoverZone = DropKind.NONE
        onDragState(true)
        move(rawX, rawY)
        if (root.height > 0) chip.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
    }

    fun move(rawX: Float, rawY: Float) {
        val g = ghost ?: return
        val x = rawX - rootLoc[0]
        val y = rawY - rootLoc[1]
        val lp = g.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = (x - ghostW / 2f).toInt()
        lp.topMargin = (y - ghostH / 2f).toInt()
        g.layoutParams = lp

        // 只在手指已经进入时间轴区域时，贴近上下边缘才自动滚动
        if (hitTimeline(rawY)) {
            val sc = IntArray(2)
            scroll.getLocationOnScreen(sc)
            val topEdge = sc[1] + dp(36f)
            val bottomEdge = sc[1] + scroll.height - dp(36f)
            when {
                rawY < topEdge -> scroll.scrollBy(0, -dp(16f))
                rawY > bottomEdge -> scroll.scrollBy(0, dp(16f))
            }
        }

        timeline.dragMin = if (hitTimeline(rawY)) timeline.minuteAtScreen(rawY) else -1
        val z = zoneAt(rawX, rawY)
        if (z != hoverZone) {
            hoverZone = z
            onZoneHover(z)
        }
    }

    fun end(rawX: Float, rawY: Float) {
        val t = task
        val zone = zoneAt(rawX, rawY)
        val hit = hitTimeline(rawY)
        val minute = if (hit) timeline.minuteAtScreen(rawY) else -1
        cleanup()
        when {
            t == null -> {}
            zone != DropKind.NONE -> onZone(t, zone)
            minute >= 0 -> onDrop(t, minute)
        }
    }

    private fun zoneAt(rawX: Float, rawY: Float): Int {
        zoneAtFn?.let { return it(rawX, rawY) }
        var kind = DropKind.NONE
        zones().forEach { if (it.rect.contains(rawX.toInt(), rawY.toInt())) kind = it.kind }
        return kind
    }

    fun isActive(): Boolean = active

    fun cancel() {
        cleanup()
    }

    private fun cleanup() {
        val was = active
        ghost?.let { root.removeView(it) }
        ghost = null
        task = null
        active = false
        timeline.dragMin = -1
        if (hoverZone != DropKind.NONE) {
            hoverZone = DropKind.NONE
            onZoneHover(DropKind.NONE)
        }
        if (was) onDragState(false)
    }

    /** 判断手指是否落在时间轴的可见区域内。 */
    private fun hitTimeline(rawY: Float): Boolean {
        val tl = IntArray(2)
        timeline.getLocationOnScreen(tl)
        val sc = IntArray(2)
        scroll.getLocationOnScreen(sc)
        val top = max(tl[1], sc[1])
        val bottom = min(tl[1] + timeline.height, sc[1] + scroll.height)
        return rawY >= top.toFloat() && rawY <= bottom.toFloat()
    }
}
