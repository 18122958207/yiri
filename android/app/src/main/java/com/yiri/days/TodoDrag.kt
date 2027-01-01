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

    /**
     * 跟手浮层提前建好放进去（GONE），拖动时只改文字/位置/可见性。
     * 以前是每次起拖再 addView、松手 removeView —— 在触摸回调里改视图树，
     * 竖向布局（手机）时偶发 FrameLayout.onMeasure 读到空子视图而闪退。
     */
    private val chip: TextView by lazy {
        TextView(act).apply {
            textSize = 13f
            maxWidth = dp(210f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(ContextCompat.getColor(act, R.color.text))
            setBackgroundResource(R.drawable.bg_chip_sel)
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            elevation = dp(10f).toFloat()
            visibility = View.GONE
        }
    }

    /** 由外面在 onCreate 里调一次，把浮层挂进 root（之后不再增删） */
    fun prepare() {
        if (chip.parent == null) {
            root.addView(chip, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
    }
    private var task: Task? = null
    private var active = false
    private var hoverZone = DropKind.NONE
    private var ghostW = 0
    private var ghostH = 0
    private val rootLoc = IntArray(2)
    private var lastAutoAt = 0L

    private fun dp(v: Float): Int = Ui.dp(act, v).toInt()

    fun begin(t: Task, rawX: Float, rawY: Float) {
        if (active) return
        active = true
        task = t
        root.getLocationOnScreen(rootLoc)

        prepare()
        chip.text = t.title
        chip.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        ghostW = chip.measuredWidth
        ghostH = chip.measuredHeight
        val c = chip
        c.layoutParams = FrameLayout.LayoutParams(ghostW, ghostH)
        c.visibility = View.VISIBLE
        c.alpha = 1f
        ghost = c
        hoverZone = DropKind.NONE
        onDragState(true)
        // 起拖瞬间待办区正在收起，scroll 高度还没更新，先别滚，等布局稳定
        lastAutoAt = System.currentTimeMillis() + 160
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

        // 只有手指真的在时间轴视口里、并且贴着它的上下边缘才滚。
        // 这里必须用 scroll 自己的实时高度：刚起拖时待办区才刚收起，
        // 用旧高度算边缘会让「还没进时间轴」的手势被当成到了底边，一下滑到底。
        val sc = IntArray(2)
        scroll.getLocationOnScreen(sc)
        val vTop = sc[1].toFloat()
        val vBottom = (sc[1] + scroll.height).toFloat()
        if (scroll.height > 0 && rawY >= vTop && rawY <= vBottom) {
            val edge = dp(44f).toFloat()
            val up = (vTop + edge - rawY) / edge
            val down = (rawY - (vBottom - edge)) / edge
            val ratio = max(up, down).coerceIn(0f, 1f)
            if (ratio > 0f) {
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastAutoAt >= 45) {
                    lastAutoAt = nowMs
                    val step = (dp(2f) + dp(6f) * ratio).toInt().coerceAtLeast(1)
                    scroll.scrollBy(0, if (up > 0f) -step else step)
                }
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

    /** 当前被拖动的那条待办（没在拖时为 null） */
    val draggingTask: Task?
        get() = if (active) task else null

    fun cancel() {
        cleanup()
    }

    private fun cleanup() {
        val was = active
        ghost?.visibility = View.GONE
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
