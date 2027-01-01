package com.yiri.days

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 手表版（OPPO Watch 2 这类 402×476 方形表）。
 *
 * 只保留三件事：
 * 1. 今天的任务（仅显示已安排时间的），长按开始/停止计时，点击弹「完成 / 取消」；
 * 2. 右滑进设置，只有 WiFi 同步和版本信息；
 * 3. 到点提醒（待办通知）。
 *
 * 新建、排程、拖拽、统计等全部留在手机/平板版里做。
 */
class WatchActivity : AppCompatActivity() {

    private lateinit var store: Store
    private lateinit var root: FrameLayout
    private lateinit var head: TextView
    private lateinit var clock: TextView
    private lateinit var body: FrameLayout
    private lateinit var pageTasks: LinearLayout
    private lateinit var pageSet: LinearLayout
    private lateinit var dots: LinearLayout

    /** 0 = 今天的任务，1 = 设置 */
    private var page = 0

    /** 每条任务行右侧的计时文本，按任务 id 记住，每秒只改字不重建视图 */
    private val timingViews = HashMap<Long, TextView>()

    private var lastStructCheck = 0L
    private var lastSetRefresh = 0L

    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            clock.text = T.fmtTime(System.currentTimeMillis())
            if (page == PAGE_TASKS) {
                refreshTiming()
                val now = System.currentTimeMillis()
                // 每 20 秒核对一次结构：跨天、任务被手机端改了、有任务到点
                if (now - lastStructCheck > 20_000) {
                    lastStructCheck = now
                    renderTasks()
                }
            } else {
                val now = System.currentTimeMillis()
                if (now - lastSetRefresh > 3_000) {
                    lastSetRefresh = now
                    renderSettings()
                }
            }
            ticker.postDelayed(this, 1000)
        }
    }

    private var downX = 0f
    private var downY = 0f
    private var swiped = false
    private var lastSwitch = 0L

    /** 任务页右滑进设置，设置页任意左/右滑回任务页 */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; swiped = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = Math.abs(ev.x - downX)
                val dy = Math.abs(ev.y - downY)
                if (dx > dp(22) && dx > dy) swiped = true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (swiped && System.currentTimeMillis() - lastSwitch > 300) {
                    lastSwitch = System.currentTimeMillis()
                    if (page == PAGE_TASKS && ev.x > downX) {
                        show(PAGE_SETTINGS)
                        return true
                    }
                    if (page == PAGE_SETTINGS) {
                        show(PAGE_TASKS)
                        return true
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store.of(this)
        runCatching { TimerMan.reconcile(this) }
        buildUi()
        // 到点提醒（待办通知）与 WiFi 同步
        runCatching { Remind.ensureChannel(this) }
        runCatching { Remind.scheduleAll(this, store) }
        startWifi()
        ticker.post(tick)
    }

    override fun onResume() {
        super.onResume()
        runCatching { TimerMan.reconcile(this) }
        render()
        runCatching { Remind.scheduleAll(this, store) }
        startWifi()
    }

    override fun onDestroy() {
        ticker.removeCallbacks(tick)
        super.onDestroy()
    }

    /** WiFi 同步：开关来自手机/平板同步过来的同一个偏好 */
    private fun startWifi() {
        if (!Prefs.lanSync(this)) {
            WifiSync.stop()
            SyncService.stop(this)
            return
        }
        SyncService.start(this)
        if (WifiSync.isRunning()) return
        runCatching { WifiSync.start(this, store) }
    }

    // ---------------- 骨架 ----------------

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(0xFF07090D.toInt()) }
        setContentView(root)

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        // 顶部：日期（左） + 时钟（右）。点时钟回任务页
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(0))
        }
        head = TextView(this).apply {
            setTextColor(0xFF7C838F.toInt())
            textSize = 11f
        }
        clock = TextView(this).apply {
            setTextColor(0xFFE8EDF5.toInt())
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setOnClickListener { if (page != PAGE_TASKS) show(PAGE_TASKS) }
        }
        bar.addView(head, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(clock)
        col.addView(bar, LinearLayout.LayoutParams(-1, -2))

        body = FrameLayout(this)
        col.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        pageTasks = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(2), dp(10), dp(2))
        }
        pageSet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(2), dp(10), dp(2))
        }
        body.addView(pageTasks)
        body.addView(pageSet)

        // 两个小圆点：左边任务、右边设置，直接在屏幕上点也行
        dots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(1), 0, dp(6))
        }
        for (i in 0..1) {
            val d = View(this)
            val lp = LinearLayout.LayoutParams(dp(9), dp(9))
            lp.marginStart = dp(5)
            lp.marginEnd = dp(5)
            val idx = i
            d.setOnClickListener { show(idx) }
            dots.addView(d, lp)
        }
        col.addView(dots, LinearLayout.LayoutParams(-1, -2))

        // 兜底：系统吞掉 Activity 级手势时，视图层也认一次
        root.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x; downY = ev.y; swiped = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = Math.abs(ev.x - downX)
                    val dy = Math.abs(ev.y - downY)
                    if (dx > dp(22) && dx > dy) swiped = true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (swiped && System.currentTimeMillis() - lastSwitch > 300) {
                        lastSwitch = System.currentTimeMillis()
                        if (page == PAGE_TASKS && ev.x > downX) show(PAGE_SETTINGS)
                        else if (page == PAGE_SETTINGS) show(PAGE_TASKS)
                    }
                }
            }
            false
        }
        show(PAGE_TASKS)
    }

    private fun show(p: Int) {
        page = p
        pageTasks.visibility = if (p == PAGE_TASKS) View.VISIBLE else View.GONE
        pageSet.visibility = if (p == PAGE_SETTINGS) View.VISIBLE else View.GONE
        for (i in 0 until dots.childCount) {
            val on = i == p
            val d = dots.getChildAt(i)
            d.setBackgroundColor(if (on) 0xFF3D7BFF.toInt() else 0xFF2A313C.toInt())
            val lp = d.layoutParams as LinearLayout.LayoutParams
            lp.width = dp(if (on) 20 else 9)
            d.layoutParams = lp
        }
        render()
    }

    private fun render() {
        val now = System.currentTimeMillis()
        clock.text = T.fmtTime(now)
        if (page == PAGE_TASKS) renderTasks() else renderSettings()
    }

    // ---------------- 今天的任务 ----------------

    private fun renderTasks() {
        val now = System.currentTimeMillis()
        val day = T.dayStart(now)
        val list = store.tasksOfDay(day)
        head.text = T.fmtDate(day) + " · " + list.count { it.done } + "/" + list.size

        pageTasks.removeAllViews()
        timingViews.clear()

        if (list.isEmpty()) {
            pageTasks.addView(empty("今天还没有安排\n在手机或平板上把任务拖进时间轴"))
            return
        }

        val sv = ScrollView(this)
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // 抬手就能看：今天专注多久 + 一键开始下一个
        val focus = runCatching { store.statsOfDay(day).third }.getOrDefault(0L)
        val next = list.firstOrNull { !it.done && !TimerMan.isRunning(this, it.id) && (it.startMs ?: 0L) >= now }
            ?: list.firstOrNull { !it.done && !TimerMan.isRunning(this, it.id) }
        inner.addView(focusBar(focus, next), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        sv.addView(inner)
        list.forEach { t ->
            inner.addView(taskRow(t, now), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
        pageTasks.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))

        refreshTiming()
    }

    /** 顶部一条：左边专注总时长，右边「▶ 下一个」点了直接开计时 */
    private fun focusBar(focusMs: Long, next: Task?): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = round(0xFF141B26.toInt(), 12)
        }
        row.addView(TextView(this).apply {
            text = "专注 " + T.fmtDurCn(focusMs)
            setTextColor(0xFF7C838F.toInt())
            textSize = 10f
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val btn = TextView(this).apply {
            val name = next?.title ?: "无任务"
            text = "▶ " + if (name.length > 6) name.take(6) + "…" else name
            setTextColor(if (next == null) 0xFF4A5260.toInt() else 0xFF7FB2FF.toInt())
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        btn.setOnClickListener {
            val t = next ?: return@setOnClickListener
            toggleTimer(t)
        }
        row.addView(btn, LinearLayout.LayoutParams(-2, -2))
        return row
    }

    private fun taskRow(t: Task, now: Long): View {
        val running = TimerMan.isRunning(this, t.id)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(7), dp(9), dp(7))
            background = round(
                when {
                    running -> 0xFF16263F.toInt()
                    t.done -> 0xFF10151C.toInt()
                    else -> 0xFF131A24.toInt()
                }, 12
            )
            isClickable = true
            isLongClickable = true
        }

        // 左侧竖条：计时中蓝、已完成绿、普通灰
        val bar = View(this)
        bar.setBackgroundColor(
            when {
                running -> 0xFF3D7BFF.toInt()
                t.done -> 0xFF28A06A.toInt()
                else -> 0xFF2E3541.toInt()
            }
        )
        box.addView(bar, LinearLayout.LayoutParams(dp(3), dp(38)).apply { marginEnd = dp(8) })

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val s = t.startMs ?: now
        val e = s + t.durMin * 60_000L
        top.addView(TextView(this).apply {
            text = T.fmtTime(s) + "–" + T.fmtTime(e)
            setTextColor(
                when {
                    running -> 0xFF8FB4FF.toInt()
                    t.done -> 0xFF5E6875.toInt()
                    e < now -> 0xFFB0876B.toInt()
                    else -> 0xFF8D96A3.toInt()
                }
            )
            textSize = 11f
        })
        val gap = View(this)
        top.addView(gap, LinearLayout.LayoutParams(0, 1, 1f))

        val timing = TextView(this).apply {
            setTextColor(0xFF3D7BFF.toInt())
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            visibility = View.GONE
            setPadding(dp(6), 0, 0, 0)
        }
        timingViews[t.id] = timing
        top.addView(timing)
        col.addView(top, LinearLayout.LayoutParams(-1, -2))

        col.addView(TextView(this).apply {
            text = t.title
            setTextColor(if (t.done) 0xFF6B7482.toInt() else 0xFFE8EDF5.toInt())
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
            if (t.done) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
        }, LinearLayout.LayoutParams(-1, -2))

        box.addView(col, LinearLayout.LayoutParams(0, -2, 1f))

        // 长按：开始 / 停止计时；点击：弹「完成 / 取消」
        box.setOnLongClickListener {
            toggleTimer(t)
            true
        }
        box.setOnClickListener { actionSheet(t) }
        return box
    }

    private fun refreshTiming() {
        if (timingViews.isEmpty()) return
        timingViews.forEach { (id, tv) ->
            val s = TimerMan.activeFor(this, id)
            if (s != null) {
                tv.visibility = View.VISIBLE
                tv.text = "⏱ " + fmtDur(s.elapsed())
            } else {
                tv.visibility = View.GONE
            }
        }
    }

    private fun toggleTimer(t: Task) {
        if (t.done) {
            toast("已完成的任务不用计时")
            return
        }
        if (TimerMan.isRunning(this, t.id)) {
            TimerMan.stop(this, t.id)
            toast("计时已停止")
        } else {
            TimerMan.start(this, t.id, t.title)
            toast("开始计时，长按可停止")
        }
        renderTasks()
    }

    /** 点击任务：只问「完成 / 取消」，取消就是误触 */
    private fun actionSheet(t: Task) {
        val overlay = FrameLayout(this).apply { setBackgroundColor(0xCC000000.toInt()) }
        overlay.setOnClickListener { root.removeView(overlay) }

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = round(0xFF1B2431.toInt(), 16)
            setOnClickListener { }
        }
        sheet.addView(TextView(this).apply {
            text = t.title
            setTextColor(0xFFF2F5F9.toInt())
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        sheet.addView(TextView(this).apply {
            text = if (t.done) "已完成" else T.fmtTime(t.startMs ?: 0L) + " 开始 · " + t.durMin + " 分钟"
            setTextColor(0xFF8D96A3.toInt())
            textSize = 11f
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        if (!t.done) {
            sheet.addView(btn("✓ 完成", 0xFF28A06A.toInt()) {
                root.removeView(overlay)
                finishTask(t)
            }, LinearLayout.LayoutParams(-1, dp(40)))
        }
        sheet.addView(btn("取消", 0xFF7C838F.toInt()) {
            root.removeView(overlay)
        }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(6) })

        overlay.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            marginStart = dp(10); marginEnd = dp(10); bottomMargin = dp(10)
        })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    /** 完成：停掉它的计时，本体任务一起同步；到点提醒重排 */
    private fun finishTask(t: Task) {
        if (TimerMan.isRunning(this, t.id)) TimerMan.stop(this, t.id)
        store.setDone(t.id, true, t.title)
        if (t.originId > 0) {
            val b = store.getTask(t.originId)
            if (b != null && b.cycle > 0) {
                val now = System.currentTimeMillis()
                store.writeRaw(
                    "UPDATE tasks SET last_done_ms = ?, updated_ms = ? WHERE _id = ?",
                    arrayOf(now.toString(), now.toString(), b.id.toString())
                )
            } else if (b != null) {
                store.setDoneCascade(b.id, true, false)
            }
        }
        toast("已完成")
        runCatching { Remind.scheduleAll(this, store) }
        renderTasks()
    }

    // ---------------- 设置：只有 WiFi 同步与版本 ----------------

    private fun renderSettings() {
        val now = System.currentTimeMillis()
        val day = T.dayStart(now)
        head.text = T.fmtDate(day) + " · 设置"
        pageSet.removeAllViews()

        pageSet.addView(label("WiFi 同步"), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })

        val syncOn = Prefs.lanSync(this)
        pageSet.addView(infoRow("自动同步", if (syncOn) "已开" else "已关", if (syncOn) 0xFF3D7BFF.toInt() else 0xFF7C838F.toInt()) {
            val on = !Prefs.lanSync(this)
            Prefs.setLanSync(this, on)
            if (on) {
                startWifi()
                WifiSync.nudge()
                toast("已开启自动同步")
            } else {
                WifiSync.stop()
                SyncService.stop(this)
                toast("已关闭自动同步")
            }
            renderSettings()
        })
        pageSet.addView(infoRow("状态", WifiSync.statusText(this), 0xFF8D96A3.toInt()) {
            if (!WifiSync.isRunning()) {
                Prefs.setLanSync(this, true)
                startWifi()
            }
            WifiSync.nudge()
            toast("正在扫描附近的设备…")
            renderSettings()
        })
        pageSet.addView(infoRow("本机地址", WifiSync.localIp() ?: "未连接 WiFi", 0xFF8D96A3.toInt()))
        pageSet.addView(infoRow("配对码", Prefs.pairCode(this), 0xFF8D96A3.toInt()))

        pageSet.addView(TextView(this).apply {
            text = "手机和手表连同一个 WiFi 后会自动同步；点「状态」立即扫描一次。"
            setTextColor(0xFF6B7482.toInt())
            textSize = 10f
            setPadding(dp(2), dp(6), dp(2), dp(2))
        }, LinearLayout.LayoutParams(-1, -2))

        pageSet.addView(label("版本信息"), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        pageSet.addView(infoRow("一日", versionName(), 0xFFE8EDF5.toInt()))
        pageSet.addView(infoRow("包名", packageName, 0xFF8D96A3.toInt()))
        pageSet.addView(infoRow("设备", Build.MANUFACTURER + " " + Build.MODEL, 0xFF8D96A3.toInt()))

        pageSet.addView(TextView(this).apply {
            text = "右滑或点上面的圆点回任务页"
            setTextColor(0xFF566070.toInt())
            textSize = 10f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun versionName(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    }.getOrDefault("")

    private fun infoRow(key: String, value: String, color: Int, onClick: (() -> Unit)? = null): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(7), dp(9), dp(7))
            background = round(0xFF131A24.toInt(), 10)
            if (onClick != null) setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = key
            setTextColor(0xFFC9D1DC.toInt())
            textSize = 11f
        })
        val sp = View(this)
        row.addView(sp, LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(TextView(this).apply {
            text = value
            setTextColor(color)
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6), 0, 0, 0)
        })
        return row.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(5) } }
    }

    // ---------------- 小工具 ----------------

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(0xFF7C838F.toInt())
        textSize = 11f
        setPadding(dp(2), 0, 0, dp(4))
    }

    private fun empty(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(0xFF7C838F.toInt())
        textSize = 12f
        gravity = Gravity.CENTER
        setLineSpacing(dp(3).toFloat(), 1f)
        layoutParams = LinearLayout.LayoutParams(-1, -1)
    }

    private fun btn(text: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(0xFFFFFFFF.toInt())
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = round(color, 20)
        setOnClickListener { onClick() }
    }

    private fun fmtDur(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    private fun round(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun toast(s: String) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val PAGE_TASKS = 0
        private const val PAGE_SETTINGS = 1

        /** 手表判定：系统声明是手表，或屏幕窄到放不下手机版（OPPO Watch 2 约 197dp 宽） */
        fun isWatch(c: Context): Boolean {
            val cfg = c.resources.configuration
            val watch = (cfg.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_WATCH
            return watch || cfg.screenWidthDp < 240
        }
    }
}
