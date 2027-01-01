package com.yiri.days

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 手表界面（OPPO Watch 2 这类 402×476 方形表）。
 * 只做三件事：看现在该做什么、勾完成、计时。新建与排程仍在手机版里做。
 */
class WatchActivity : AppCompatActivity() {

    private lateinit var store: Store
    private lateinit var clock: TextView
    private lateinit var head: TextView
    private lateinit var pageNow: LinearLayout
    private lateinit var pageToday: LinearLayout
    private lateinit var pageTodo: LinearLayout
    private lateinit var body: FrameLayout
    private lateinit var dots: LinearLayout
    private lateinit var root: FrameLayout

    private var page = 0
    private var curTask: Task? = null
    private var tvTip: TextView? = null
    private var btnTimer: TextView? = null
    private var tvRunning: TextView? = null
    private var lastStructCheck = 0L
    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            // 只刷文字，不重建视图：重建会打断滚动和点击
            clock.text = T.fmtTime(System.currentTimeMillis())
            if (page == 0) {
                refreshNowText()
                val now = System.currentTimeMillis()
                if (now - lastStructCheck > 20_000) {
                    lastStructCheck = now
                    renderNow(now, T.dayStart(now))
                }
            }
            ticker.postDelayed(this, 1000)
        }
    }

    private var downX = 0f
    private var downY = 0f
    private var swiped = false
    private var lastSwitch = 0L

    /** 左右滑动切页：按下记位置，抬起看位移，不依赖速度（慢速滑动也能用） */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; swiped = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (Math.abs(ev.x - downX) > dp(24)) swiped = true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (swiped && System.currentTimeMillis() - lastSwitch > 320) {
                    lastSwitch = System.currentTimeMillis()
                    go(if (ev.x < downX) 1 else -1)
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private val PAGES = arrayOf("现在", "今日", "待办")

    private fun startAutoSync() {
        if (!Prefs.autoSync(this)) return
        if (BtSync.adapter() == null) return
        if (!BtSync.hasPermissions(this)) {
            runCatching { requestPermissions(BtSync.permissions(), 77) }
            return
        }
        val app = applicationContext
        val st = Store.of(app)
        BtSync.startAuto(app, st, { _ -> }, { _ -> runOnUiThread { render() } })
    }

    /** 长按顶部时钟：看配对码 / 手动同步 / 开关自动同步 */
    private fun syncSheet() {
        val overlay = FrameLayout(this).apply { setBackgroundColor(0xCC000000.toInt()) }
        overlay.setOnClickListener { root.removeView(overlay) }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = round(0xFF1B2431.toInt(), 18)
            setOnClickListener { }
        }
        sheet.addView(TextView(this).apply {
            text = "与手机同步"
            setTextColor(0xFFF2F5F9.toInt())
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        })
        sheet.addView(TextView(this).apply {
            text = "配对码 " + Prefs.pairCode(this@WatchActivity) + "（手机版设置里填一样的）"
            setTextColor(0xFF8D96A3.toInt())
            textSize = 11f
            setPadding(0, dp(4), 0, dp(8))
        })
        sheet.addView(row("立即同步一次", 0xFF3D7BFF.toInt()) {
            root.removeView(overlay)
            if (!BtSync.hasPermissions(this)) {
                runCatching { requestPermissions(BtSync.permissions(), 77) }
                toast("请先允许附近设备权限")
                return@row
            }
            Prefs.setAutoSync(this, true)
            BtSync.nudge()
            startAutoSync()
            toast("正在与附近设备同步…")
        }, LinearLayout.LayoutParams(-1, dp(42)))
        sheet.addView(row("自动同步：" + if (Prefs.autoSync(this)) "已开" else "已关", 0xFF28A06A.toInt()) {
            val on = !Prefs.autoSync(this)
            Prefs.setAutoSync(this, on)
            if (on) startAutoSync() else BtSync.stopAuto()
            root.removeView(overlay)
            toast(if (on) "已开启自动同步" else "已关闭自动同步")
        }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })
        sheet.addView(row("关闭", 0xFF7C838F.toInt()) { root.removeView(overlay) },
            LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })

        overlay.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            marginStart = dp(10); marginEnd = dp(10); bottomMargin = dp(12)
        })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store.of(this)
        runCatching { TimerMan.reconcile(this) }
        buildUi()
        ticker.post(tick)
        // 到点提醒 + 与手机蓝牙同步（合并在同一个库里，两边看到的是同一份数据）
        runCatching { Remind.ensureChannel(this) }
        runCatching { Remind.scheduleAll(this, store) }
        startAutoSync()
        clock.setOnLongClickListener { syncSheet(); true }
    }

    override fun onDestroy() {
        ticker.removeCallbacks(tick)
        super.onDestroy()
    }

    // ---------------- 骨架 ----------------

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(0xFF07090D.toInt()) }
        setContentView(root)

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        // 顶部：日期 + 时钟
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(2))
        }
        head = TextView(this).apply {
            setTextColor(0xFF7C838F.toInt())
            textSize = 11f
        }
        clock = TextView(this).apply {
            setTextColor(0xFFE8EDF5.toInt())
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
        }
        bar.addView(head, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(clock)
        col.addView(bar, LinearLayout.LayoutParams(-1, -2))

        // 内容区
        body = FrameLayout(this)
        col.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        pageNow = pageBox()
        pageToday = pageBox()
        pageTodo = pageBox()
        body.addView(pageNow)
        body.addView(pageToday)
        body.addView(pageTodo)

        // 底部圆点
        dots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(8))
        }
        for (i in 0..2) {
            val d = View(this)
            val lp = LinearLayout.LayoutParams(dp(10), dp(10))
            lp.marginStart = dp(5)
            lp.marginEnd = dp(5)
            val idx = i
            d.setOnClickListener { show(idx) }
            dots.addView(d, lp)
        }
        col.addView(dots, LinearLayout.LayoutParams(-1, -2))

        // 兜底：万一系统吞掉 Activity 级手势，视图层也认一次
        root.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x; downY = ev.y; swiped = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (Math.abs(ev.x - downX) > dp(24)) swiped = true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (swiped && System.currentTimeMillis() - lastSwitch > 320) {
                        lastSwitch = System.currentTimeMillis()
                        go(if (ev.x < downX) 1 else -1)
                    }
                }
            }
            false
        }
        show(0)
    }

    private fun pageBox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setPadding(dp(12), dp(4), dp(12), dp(6))
    }

    private fun go(delta: Int) {
        show((page + delta + 3) % 3)
    }

    private fun show(p: Int) {
        page = p
        pageNow.visibility = if (p == 0) View.VISIBLE else View.GONE
        pageToday.visibility = if (p == 1) View.VISIBLE else View.GONE
        pageTodo.visibility = if (p == 2) View.VISIBLE else View.GONE
        for (i in 0 until dots.childCount) {
            val on = i == p
            val d = dots.getChildAt(i)
            d.setBackgroundColor(if (on) 0xFF3D7BFF.toInt() else 0xFF2A313C.toInt())
            val lp = d.layoutParams as LinearLayout.LayoutParams
            lp.width = dp(if (on) 22 else 10)
            d.layoutParams = lp
        }
        render()
    }

    // ---------------- 渲染 ----------------

    private fun render() {
        val now = System.currentTimeMillis()
        val day = T.dayStart(now)
        head.text = T.fmtDate(day) + " · " + PAGES[page]
        clock.text = T.fmtTime(now)
        if (page == 0) renderNow(now, day)
        if (page == 1) renderList(pageToday, store.tasksOfDay(day), "今天还没有安排")
        if (page == 2) renderList(pageTodo, store.pendingTasks(day), "待办区是空的")
    }

    private fun firstTimingTaskId(): Long = TimerMan.list(this).firstOrNull()?.taskId ?: 0L
    private fun firstTimingTitle(): String = TimerMan.list(this).firstOrNull()?.title ?: ""
    private fun firstTimingElapsed(): Long = TimerMan.list(this).firstOrNull()?.elapsed() ?: 0L

    private fun refreshNowText() {
        val t = curTask
        if (t == null) return
        val now = System.currentTimeMillis()
        val s = t.startMs
        if (s == null) {
            // 只有计时、没排时间段的任务
            tvTip?.text = fmtDur(firstTimingElapsed())
            return
        }
        val e = s + t.durMin * 60_000L
        val active = TimerMan.isRunning(this, t.id)
        val left = ((e - now) / 60_000L).toInt()
        tvTip?.text = when {
            active -> "计时中 " + fmtDur(firstTimingElapsed())
            left > 0 -> "还剩 $left 分钟"
            else -> "已超时 ${-left} 分钟"
        }
        tvTip?.setTextColor(
            when {
                active -> 0xFF3D7BFF.toInt()
                left > 0 -> 0xFF8D96A3.toInt()
                else -> 0xFFE15B4C.toInt()
            }
        )
        btnTimer?.text = if (active) "■ 停止" else "▶ 计时"
        if (TimerMan.list(this).any { it.taskId != t.id }) {
            tvRunning?.text = "⏱ " + firstTimingTitle() + "  " + fmtDur(firstTimingElapsed())
        }
    }

    private fun renderNow(now: Long, day: Long) {
        pageNow.removeAllViews()
        curTask = null
        tvTip = null
        btnTimer = null
        tvRunning = null
        val all = store.tasksOfDay(day)
        val cur = all.firstOrNull { !it.done && it.startMs != null && now >= it.startMs && now < it.startMs + it.durMin * 60_000L }
        val next = all.filter { !it.done && it.startMs != null && it.startMs > now }.minByOrNull { it.startMs!! }
        val doneCount = all.count { it.done }

        if (cur != null) {
            curTask = cur
            pageNow.addView(label("正在进行", 0xFF3D7BFF.toInt()))
            pageNow.addView(card(cur, now, true), tall())
            pageNow.addView(buttons(cur), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        } else if (next != null) {
            curTask = next
            pageNow.addView(label("接下来", 0xFF7C838F.toInt()))
            pageNow.addView(card(next, now, false), tall())
            pageNow.addView(buttons(next), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        } else if (TimerMan.isAnyRunning(this)) {
            // 没排时间段但正在计时：也要能看见、能停
            val ct = store.getTask(firstTimingTaskId())
            curTask = ct
            pageNow.addView(label("计时中", 0xFF3D7BFF.toInt()))
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = round(0xFF131A24.toInt(), 14)
            }
            box.addView(TextView(this).apply {
                text = firstTimingTitle()
                setTextColor(0xFFF2F5F9.toInt())
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 2
            }, LinearLayout.LayoutParams(-1, -2))
            tvTip = TextView(this).apply {
                text = fmtDur(firstTimingElapsed())
                setTextColor(0xFF3D7BFF.toInt())
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(6), 0, 0)
            }
            box.addView(tvTip)
            pageNow.addView(box, tall())
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            row.addView(bigButton("■ 停止", 0xFF3D7BFF.toInt()) {
                TimerMan.stop(this, firstTimingTaskId())
                toast("计时已停止")
                render()
            }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(8) })
            row.addView(bigButton("✓ 完成", 0xFF28A06A.toInt()) {
                if (ct != null) finishTask(ct) else { TimerMan.stop(this, firstTimingTaskId()); render() }
                toast("已完成")
            }, LinearLayout.LayoutParams(0, dp(42), 1f))
            pageNow.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        } else {
            pageNow.addView(label("现在没有安排", 0xFF7C838F.toInt()))
            val free = store.pendingTasks(day)
            val t = TextView(this).apply {
                text = if (free.isEmpty()) "今天已完成 $doneCount 项" else "待办区还有 ${free.size} 项\n左滑去看看"
                setTextColor(0xFFC9D1DC.toInt())
                textSize = 15f
                gravity = Gravity.CENTER
                setLineSpacing(dp(4).toFloat(), 1f)
            }
            pageNow.addView(t, LinearLayout.LayoutParams(-1, 0, 1f).apply { })
            t.gravity = Gravity.CENTER
        }
        addRunningHint()
    }

    /** 时间轴上没排但正在计时的任务，给一条小提示，点一下能停 */
    private fun addRunningHint() {
        if (!TimerMan.isAnyRunning(this)) return
        val tid = firstTimingTaskId()
        if (curTask?.id == tid) return
        val tv = TextView(this).apply {
            text = "⏱ " + firstTimingTitle() + "  " + fmtDur(firstTimingElapsed())
            setTextColor(0xFF3D7BFF.toInt())
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = round(0x223D7BFF, 10)
            setOnClickListener { menu(store.getTask(tid) ?: return@setOnClickListener) }
        }
        tvRunning = tv
        pageNow.addView(tv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    private fun tall() = LinearLayout.LayoutParams(-1, 0, 1f).apply {
        topMargin = dp(6)
        bottomMargin = dp(2)
    }

    private fun card(t: Task, now: Long, running: Boolean): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = round(0xFF131A24.toInt(), 14)
        }
        val s = t.startMs ?: 0L
        val e = s + t.durMin * 60_000L

        box.addView(TextView(this).apply {
            text = t.title
            setTextColor(0xFFF2F5F9.toInt())
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            maxLines = 2
        }, LinearLayout.LayoutParams(-1, -2))

        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        line.addView(TextView(this).apply {
            text = T.fmtTime(s) + " – " + T.fmtTime(e)
            setTextColor(0xFF8D96A3.toInt())
            textSize = 12f
        })

        val active = TimerMan.isRunning(this, t.id)
        val left = ((e - now) / 60_000L).toInt()
        val tip = TextView(this).apply {
            text = when {
                active -> "计时中 " + fmtDur(firstTimingElapsed())
                left > 0 -> "还剩 $left 分钟"
                else -> "已超时 " + (-left) + " 分钟"
            }
            setTextColor(
                when {
                    active -> 0xFF3D7BFF.toInt()
                    left > 0 -> 0xFF8D96A3.toInt()
                    else -> 0xFFE15B4C.toInt()
                }
            )
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.END
            setPadding(dp(6), 0, 0, 0)
        }
        tvTip = tip
        line.addView(tip, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(line)
        return box
    }

    private fun buttons(t: Task): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val active = TimerMan.isRunning(this, t.id)
        val done = bigButton("✓ 完成", 0xFF28A06A.toInt()) {
            finishTask(t)
            toast("已完成")
        }
        val timer = bigButton(if (active) "■ 停止" else "▶ 计时", 0xFF3D7BFF.toInt()) {
            if (TimerMan.isRunning(this, t.id)) {
                TimerMan.stop(this, firstTimingTaskId())
                toast("计时已停止")
            } else {
                if (TimerMan.isAnyRunning(this)) TimerMan.stop(this, firstTimingTaskId())
                TimerMan.start(this, t.id, t.title)
                toast("开始计时")
            }
            render()
        }
        btnTimer = timer
        row.addView(done, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(8) })
        row.addView(timer, LinearLayout.LayoutParams(0, dp(42), 1f))
        return row
    }

    private fun bigButton(text: String, color: Int, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = round(color, 21)
            setOnClickListener { onClick() }
        }

    private fun renderList(box: LinearLayout, list: List<Task>, empty: String) {
        box.removeAllViews()
        if (list.isEmpty()) {
            val t = TextView(this).apply {
                text = empty
                setTextColor(0xFF7C838F.toInt())
                textSize = 13f
                gravity = Gravity.CENTER
            }
            box.addView(t, LinearLayout.LayoutParams(-1, 0, 1f))
            return
        }
        val sv = ScrollView(this)
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sv.addView(inner)
        list.forEach { t ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(9), dp(10), dp(9))
                background = round(0xFF131A24.toInt(), 12)
                setOnClickListener { menu(t) }
            }
            val timing = TimerMan.isRunning(this, t.id)
            val mark = TextView(this).apply {
                text = if (timing) "▶" else if (t.done) "●" else "○"
                setTextColor(
                    when {
                        timing -> 0xFF3D7BFF.toInt()
                        t.done -> 0xFF28A06A.toInt()
                        else -> 0xFF566070.toInt()
                    }
                )
                textSize = 14f
                setPadding(0, 0, dp(8), 0)
            }
            val name = TextView(this).apply {
                text = t.title
                setTextColor(if (t.done) 0xFF6B7482.toInt() else 0xFFE8EDF5.toInt())
                textSize = 13f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                if (t.done) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
            }
            val tm = TextView(this).apply {
                text = t.startMs?.let { T.fmtTime(it) } ?: ""
                setTextColor(0xFF8D96A3.toInt())
                textSize = 11f
                setPadding(dp(6), 0, 0, 0)
            }
            row.addView(mark)
            if (t.startMs != null) row.addView(tm)
            row.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            inner.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
        box.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun label(text: String, color: Int): TextView = TextView(this).apply {
        this.text = text
        setTextColor(color)
        textSize = 11f
        setPadding(dp(2), dp(2), 0, 0)
    }

    /** 自绘底部弹层：系统对话框在 402×476 上太大，会被裁掉 */
    private fun menu(t: Task) {
        val overlay = FrameLayout(this).apply { setBackgroundColor(0xCC000000.toInt()) }
        overlay.setOnClickListener { root.removeView(overlay) }

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = round(0xFF1B2431.toInt(), 18)
            setOnClickListener { }
        }
        val name = TextView(this).apply {
            text = t.title
            setTextColor(0xFFF2F5F9.toInt())
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        sheet.addView(name, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        val playing = TimerMan.isRunning(this, t.id)
        sheet.addView(
            row(if (t.done) "撤销完成" else "✓ 标记完成", if (t.done) 0xFF7C838F.toInt() else 0xFF28A06A.toInt()) {
                overlay.let { root.removeView(it) }
                if (t.done) {
                    store.setDone(t.id, false, t.title)
                    toast("已撤销")
                } else finishTask(t)
            })
        sheet.addView(
            row(if (playing) "■ 停止计时" else "▶ 开始计时", 0xFF3D7BFF.toInt()) {
                root.removeView(overlay)
                if (TimerMan.isRunning(this, t.id)) {
                    TimerMan.stop(this, firstTimingTaskId())
                    toast("计时已停止")
                } else {
                    if (TimerMan.isAnyRunning(this)) TimerMan.stop(this, firstTimingTaskId())
                    TimerMan.start(this, t.id, t.title)
                    toast("开始计时")
                }
                render()
            }, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })
        sheet.addView(
            row("关闭", 0xFF7C838F.toInt()) { root.removeView(overlay) },
            LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })

        val lp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            marginStart = dp(10); marginEnd = dp(10); bottomMargin = dp(12)
        }
        overlay.addView(sheet, lp)
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    private fun row(text: String, color: Int, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        setTextColor(color)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = round(0x22FFFFFF, 12)
        setOnClickListener { onClick() }
    }

    /** 完成一条待办：本体任务跟着同步（周期任务记「这一轮做完了」） */
    private fun finishTask(t: Task) {
        android.app.AlertDialog.Builder(this)
            .setTitle("完成？")
            .setMessage(t.title)
            .setPositiveButton("完成") { _, _ -> doFinishTask(t) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doFinishTask(t: Task) {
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
        if (TimerMan.isRunning(this, t.id)) TimerMan.stop(this, firstTimingTaskId())
        render()
    }

    private fun fmtDur(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d".format(s / 60, s % 60)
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
        /** 手表判定：系统声明是手表，或屏幕窄到放不下手机版（OPPO Watch 2 约 197dp 宽） */
        fun isWatch(c: Context): Boolean {
            val cfg = c.resources.configuration
            val watch = (cfg.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_WATCH
            return watch || cfg.screenWidthDp < 240
        }
    }
}
