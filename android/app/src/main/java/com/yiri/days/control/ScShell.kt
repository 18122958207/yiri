package com.yiri.days.control

import com.yiri.days.ThemeKit
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** 四个页签：监督、睡眠、使用、设置。 */
class ScShell : AppCompatActivity() {

    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout
    /** 从通知 / 一日设置进来时可以指定先看哪个页签：0 监督 1 睡眠 2 使用 3 设置 */
    private var index = 0

    private val tabs = arrayOf("监督", "睡眠", "使用", "设置")
    private val glyphs = arrayOf("⏱", "🌙", "▤", "⚙")

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeKit.applySc(this)
        super.onCreate(savedInstanceState)
        ScStore.init(this)
        ScUsage.init(this)
        index = intent?.getIntExtra("tab", 0)?.coerceIn(0, 3) ?: 0
        if (ScStore.cfg.master) ScGuard.start(this)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(C.bg)

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        nav = LinearLayout(this)
        nav.orientation = LinearLayout.HORIZONTAL
        nav.setBackgroundColor(C.card)
        nav.setPadding(0, dp(6f), 0, dp(6f))
        root.addView(nav, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        for (i in tabs.indices) {
            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.gravity = Gravity.CENTER
            item.setPadding(0, dp(6f), 0, dp(4f))
            val g = V.text(this, glyphs[i], 17f, C.muted)
            g.gravity = Gravity.CENTER
            item.addView(g)
            val t = V.text(this, tabs[i], 10f, C.muted)
            t.gravity = Gravity.CENTER
            t.setPadding(0, dp(2f), 0, 0)
            item.addView(t)
            item.setOnClickListener { select(i) }
            nav.addView(item, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        setContentView(root)
        select(index)
    }

    override fun onResume() {
        super.onResume()
        ScStore.init(this)
        ScUsage.init(this)
        render(index)
        runCatching { com.yiri.days.FloatNow.refresh() }
    }

    fun select(i: Int) {
        index = i
        for (k in 0 until nav.childCount) {
            val item = nav.getChildAt(k) as LinearLayout
            val on = k == i
            (item.getChildAt(0) as TextView).setTextColor(if (on) C.ink else C.muted)
            (item.getChildAt(1) as TextView).setTextColor(if (on) C.ink else C.muted)
            (item.getChildAt(1) as TextView).typeface =
                if (on) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
        }
        render(i)
    }

    fun render(i: Int) {
        content.removeAllViews()
        val view = when (i) {
            0 -> SuperviseTab.build(this)
            1 -> SleepTab.build(this)
            2 -> UsageTab.build(this)
            else -> ScSettingsTab.build(this)
        }
        content.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    fun editSupervise(id: Int) {
        startActivity(Intent(this, ScTaskEditPage::class.java).putExtra(ScTaskEditPage.EXTRA_ID, id).putExtra(ScTaskEditPage.EXTRA_KIND, ScTaskEditPage.KIND_SUP))
    }

    fun editSleep(id: Int) {
        startActivity(Intent(this, ScTaskEditPage::class.java).putExtra(ScTaskEditPage.EXTRA_ID, id).putExtra(ScTaskEditPage.EXTRA_KIND, ScTaskEditPage.KIND_SLEEP))
    }

    fun newTask(kind: String) {
        startActivity(Intent(this, ScTaskEditPage::class.java).putExtra(ScTaskEditPage.EXTRA_ID, 0).putExtra(ScTaskEditPage.EXTRA_KIND, kind))
    }

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()
}

/** 页签里的滚动容器：返回滚动视图与其中竖排内容。 */
fun scrollPage(a: Context): Pair<ScrollView, LinearLayout> {
    val scroll = ScrollView(a)
    scroll.setBackgroundColor(C.bg)
    scroll.isFillViewport = true
    scroll.overScrollMode = View.OVER_SCROLL_NEVER
    val col = LinearLayout(a)
    col.orientation = LinearLayout.VERTICAL
    col.setPadding(a.dp(18f), a.dp(14f), a.dp(18f), a.dp(24f))
    scroll.addView(col, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    return scroll to col
}

/** 空状态提示 */
fun emptyHint(a: Context, mg: String): TextView {
    val t = V.text(a, mg, 13f, C.muted)
    t.gravity = Gravity.CENTER
    t.setPadding(0, a.dp(26f), 0, a.dp(26f))
    return t
}

/** 应用小图标（拿不到就画一个方块字） */
fun appIcon(a: Context, pkg: String, size: Float = 30f): View {
    val d = ScApps.icon(a, pkg)
    if (d != null) {
        val img = android.widget.ImageView(a)
        img.setImageDrawable(d)
        img.layoutParams = LinearLayout.LayoutParams(a.dp(size), a.dp(size))
        return img
    }
    val box = LinearLayout(a)
    box.gravity = Gravity.CENTER
    box.background = V.round(C.soft, 10f, a)
    val t = V.text(a, ScApps.label(a, pkg).take(1), 13f, C.muted, true)
    t.gravity = Gravity.CENTER
    box.addView(t)
    box.layoutParams = LinearLayout.LayoutParams(a.dp(size), a.dp(size))
    return box
}
