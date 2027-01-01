package com.yiri.days

import android.app.Activity
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView

/**
 * 备忘录事项 → 待办区 的拖拽。
 * 手指按住一条事项的 ⋮⋮ 不放 → 出现跟手小卡片 + 屏幕底部「拖到这里 → 加入待办区」的投放条，
 * 松手落在条上就生成一条待办任务，落在别处就取消。
 *
 * 跟手卡片和投放条在 prepare() 里一次建好挂到 root（GONE），拖动只改文字/位置/可见性。
 * 以前是每次起拖 addView、松手 removeView，在触摸回调里改视图树，竖向布局下偶发闪退。
 */
class MemoDrag(
    private val act: Activity,
    private val root: ViewGroup
) {
    var onDrop: ((Memo, String) -> Unit)? = null
    /** 拖起 / 放下时回调，界面可以顺便收起或展开一些东西 */
    var onStateChange: ((Boolean) -> Unit)? = null

    private var memo: Memo? = null
    private var item: String = ""
    private var over = false
    private var prepared = false

    private fun dp(v: Int): Int = (v * act.resources.displayMetrics.density).toInt()

    private fun accent(): Int = Prefs.accentColor(act)

    private val card: TextView by lazy {
        TextView(act).apply {
            textSize = 12.5f
            setTextColor(android.graphics.Color.WHITE)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = dp(220)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(9).toFloat()
                setColor(accent())
            }
            elevation = dp(6).toFloat()
            visibility = View.GONE
        }
    }

    private val bar: TextView by lazy {
        TextView(act).apply {
            text = "拖到这里  →  加入待办区"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(accent())
            }
            alpha = 0.92f
            visibility = View.GONE
        }
    }

    val dragging: Boolean get() = memo != null

    /** 由外面在 onCreate 里调一次 */
    fun prepare() {
        if (prepared) return
        prepared = true
        root.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(
            bar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                gravity = Gravity.BOTTOM
                leftMargin = dp(14)
                rightMargin = dp(14)
                bottomMargin = dp(62)
            }
        )
    }

    fun begin(m: Memo, text: String, rawX: Float, rawY: Float) {
        if (dragging) return
        prepare()
        memo = m
        item = text
        over = false

        val (rx, ry) = rootLocation()
        card.text = text
        card.background = GradientDrawable().apply {
            cornerRadius = dp(9).toFloat()
            setColor(accent())
        }
        card.visibility = View.VISIBLE
        card.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        placeCard(rawX - rx, rawY - ry)

        bar.visibility = View.VISIBLE
        bar.scaleX = 1f
        bar.scaleY = 1f
        bar.alpha = 0.92f
        onStateChange?.invoke(true)
    }

    private fun placeCard(localX: Float, localY: Float) {
        val lp = card.layoutParams as? FrameLayout.LayoutParams ?: return
        lp.leftMargin = (localX - card.measuredWidth / 2f).toInt()
        lp.topMargin = (localY - card.measuredHeight / 2f).toInt()
        card.layoutParams = lp
    }

    fun move(rawX: Float, rawY: Float) {
        if (!dragging) return
        val (rx, ry) = rootLocation()
        placeCard(rawX - rx, rawY - ry)

        val inside = barRect()?.contains(rawX.toInt(), rawY.toInt()) == true
        if (inside != over) {
            over = inside
            bar.scaleX = if (inside) 1.03f else 1f
            bar.scaleY = if (inside) 1.12f else 1f
            bar.alpha = if (inside) 1f else 0.92f
        }
    }

    fun end(rawX: Float, rawY: Float) {
        val m = memo
        val text = item
        val inside = barRect()?.contains(rawX.toInt(), rawY.toInt()) == true
        clear()
        if (inside && m != null && text.isNotBlank()) onDrop?.invoke(m, text)
    }

    fun cancel() = clear()

    private fun clear() {
        if (memo == null) return
        card.visibility = View.GONE
        bar.visibility = View.GONE
        memo = null
        item = ""
        over = false
        onStateChange?.invoke(false)
    }

    private fun rootLocation(): Pair<Int, Int> {
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        return loc[0] to loc[1]
    }

    private fun barRect(): Rect? {
        if (bar.visibility != View.VISIBLE) return null
        val loc = IntArray(2)
        bar.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + bar.width, loc[1] + bar.height)
    }
}
