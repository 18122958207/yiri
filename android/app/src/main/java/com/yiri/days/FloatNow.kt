package com.yiri.days

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * 跨应用的悬浮窗：显示「现在该做什么」，没有正在做的就显示「接下来」。
 *
 * - 浮在其它 App 之上（TYPE_APPLICATION_OVERLAY，要「显示在其他应用上层」权限）；
 * - 点右上角 × 收成一条小胶囊，点胶囊再展开（临时隐藏但随时能叫回来）；
 * - 长按拖动换位置，位置记住；
 * - 透明度、大小在设置里调，改完立刻生效；
 * - 点卡片本体回到 App。
 *
 * 窗口跟着进程走：App 在后台/切到别的 App 都在，被系统杀掉进程就没了（不额外挂前台服务，
 * 免得通知栏多一条常驻通知跟「现在该做什么」那条打架）。
 */
object FloatNow {

    private const val TAG_NOW = "现在"
    private const val TAG_NEXT = "接下来"
    private const val TAG_IDLE = "空档"

    private var wm: WindowManager? = null
    private var root: FrameLayout? = null
    private var card: LinearLayout? = null
    private var pill: TextView? = null
    private var tagView: TextView? = null
    private var titleView: TextView? = null
    private var subView: TextView? = null
    private var timerRow: LinearLayout? = null
    private var timerText: TextView? = null

    // 展开操作面板（点卡片弹出来，不直接跳 App）
    private var actionRow: LinearLayout? = null
    private var btnAct1: TextView? = null
    private var btnAct2: TextView? = null
    private var btnAct3: TextView? = null
    private var expanded = false
    private var curTaskId = 0L
    private var curTitle = ""
    private var curHasTask = false
    private var params: WindowManager.LayoutParams? = null
    private var appCtx: Context? = null

    private var store: Store? = null
    private var collapsed = false
    private var shown = false
    private var tickCount = 0

    /** 悬浮窗里暂停/停止计时后，通知界面刷新 */
    var onTimerChanged: (() -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            tickCount++
            runCatching { renderTimer() }
            if (tickCount % 15 == 0) runCatching { render() }
            handler.postDelayed(this, 1000)
        }
    }

    // ---------- 权限 ----------

    fun canDraw(c: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(c) else true

    fun askPermission(c: Context) {
        runCatching {
            val i = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + c.packageName)
            )
            if (c !is android.app.Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            c.startActivity(i)
        }
    }

    // ---------- 显示 / 隐藏 ----------

    fun isShown() = shown

    /** 按设置同步一次：该显示就建/刷新，该关就拆掉 */
    fun sync(c: Context, s: Store) {
        appCtx = c.applicationContext
        store = s
        val want = Prefs.floatOn(c) && canDraw(c)
        if (want) show(c) else hide()
    }

    fun show(c: Context) {
        appCtx = c.applicationContext
        if (shown) {
            render()
            return
        }
        val w = c.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        wm = w
        val dm = c.resources.displayMetrics
        val d = dm.density

        root = FrameLayout(c).apply { setPadding(0, 0, 0, 0) }

        // 展开态：一张小卡片
        card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(ContextCompat.getColor(c, R.color.panel), 16f * d)
            setPadding((12 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (9 * d).toInt())
        }
        val topRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tagView = TextView(c).apply {
            text = TAG_NOW
            setTextColor(ContextCompat.getColor(c, R.color.primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val close = TextView(c).apply {
            text = "×"
            textSize = 13f
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            setPadding((14 * d).toInt(), 0, (2 * d).toInt(), 0)
            setOnClickListener {
                collapsed = true
                applyMode()
            }
        }
        topRow.addView(tagView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(close)
        card!!.addView(topRow)

        // 计时行：跟「现在该做什么」放在同一个悬浮窗里，有计时才出现
        timerRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, (4 * d).toInt(), 0, (1 * d).toInt())
        }
        timerText = TextView(c).apply {
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(c, R.color.primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val btnPause = TextView(c).apply {
            text = "⏸"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(c, R.color.primary))
            background = roundBg(ContextCompat.getColor(c, R.color.panel), 10f * d)
            setPadding((8 * d).toInt(), (2 * d).toInt(), (8 * d).toInt(), (2 * d).toInt())
            setOnClickListener { toggleTimerPause() }
        }
        val btnStop = TextView(c).apply {
            text = "■"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            background = roundBg(ContextCompat.getColor(c, R.color.panel), 10f * d)
            setPadding((8 * d).toInt(), (2 * d).toInt(), (8 * d).toInt(), (2 * d).toInt())
            setOnClickListener { stopTimer(false) }
            setOnLongClickListener { stopTimer(true); true }
        }
        timerRow!!.addView(timerText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        timerRow!!.addView(btnPause, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = (6 * d).toInt() })
        timerRow!!.addView(btnStop, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = (4 * d).toInt() })
        card!!.addView(timerRow)

        // 点一下弹出的操作面板：计时 / 完成 / 打开 App
        actionRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, (6 * d).toInt(), 0, 0)
        }
        fun chip(txt: String, primary: Boolean, onClick: () -> Unit): TextView =
            TextView(c).apply {
                text = txt
                textSize = 11f
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(c, if (primary) R.color.primary else R.color.textDim))
                background = roundBg(ContextCompat.getColor(c, R.color.panel), 10f * d)
                setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
                setOnClickListener { onClick() }
            }
        val a1 = chip("⏱ 计时", true) { actionTimer() }
        val a2 = chip("✓ 完成", false) { actionDone() }
        val a3 = chip("↗ 打开", false) { openApp() }
        btnAct1 = a1; btnAct2 = a2; btnAct3 = a3
        val lpChip = { mStart: Int ->
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = mStart
            }
        }
        actionRow!!.addView(a1, lpChip(0))
        actionRow!!.addView(a2, lpChip((5 * d).toInt()))
        actionRow!!.addView(a3, lpChip((5 * d).toInt()))
        card!!.addView(actionRow)

        titleView = TextView(c).apply {
            setTextColor(ContextCompat.getColor(c, R.color.text))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (2 * d).toInt(), 0, 0)
        }
        subView = TextView(c).apply {
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            maxLines = 1
        }
        card!!.addView(titleView)
        card!!.addView(subView)

        // 收起态：一条小胶囊
        pill = TextView(c).apply {
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(c, R.color.primary))
            background = roundBg(ContextCompat.getColor(c, R.color.panel), 14f * d)
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            visibility = View.GONE
            setOnClickListener {
                collapsed = false
                applyMode()
            }
        }

        root!!.addView(card, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        root!!.addView(pill, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))

        val screenW = dm.widthPixels
        val sx = Prefs.floatX(c)
        val sy = Prefs.floatY(c)
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (sx >= 0) sx else screenW - (240 * d).toInt()
            y = if (sy >= 0) sy else (90 * d).toInt()
        }

        val ok = runCatching { w.addView(root, params) }.isSuccess
        if (!ok) {
            root = null; card = null; pill = null; params = null
            return
        }
        shown = true
        collapsed = false
        tickCount = 0
        attachTouch()
        applyStyle()
        applyMode()
        render()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 15_000)
    }

    fun hide() {
        handler.removeCallbacks(ticker)
        val w = wm
        val r = root
        runCatching { if (w != null && r != null) w.removeViewImmediate(r) }
        root = null
        card = null
        pill = null
        tagView = null
        titleView = null
        subView = null
        timerRow = null
        timerText = null
        actionRow = null
        btnAct1 = null
        btnAct2 = null
        btnAct3 = null
        expanded = false
        params = null
        shown = false
    }

    /** 数据变了（完成、改时间、同步合并）就刷一次文本 */
    fun refresh() {
        if (shown) render()
    }

    fun styled() {
        if (shown) applyStyle()
    }

    fun resetPosition(c: Context) {
        Prefs.setFloatPos(c, -1, -1)
        val p = params ?: return
        val dm = c.resources.displayMetrics
        p.x = dm.widthPixels - (240 * dm.density).toInt()
        p.y = (90 * dm.density).toInt()
        runCatching { wm?.updateViewLayout(root, p) }
    }

    // ---------- 样式 ----------

    private fun applyStyle() {
        val c = appCtx ?: return
        val d = c.resources.displayMetrics.density
        val alpha = Prefs.floatAlpha(c).coerceIn(30, 100) / 100f
        val scale = when (Prefs.floatSize(c)) {
            0 -> 0.85f
            2 -> 1.18f
            else -> 1f
        }
        root?.alpha = alpha
        card?.let {
            it.setPadding(
                (12 * d * scale).toInt(), (8 * d * scale).toInt(),
                (10 * d * scale).toInt(), (9 * d * scale).toInt()
            )
            it.background = roundBg(ContextCompat.getColor(c, R.color.panel), 16f * d * scale)
        }
        tagView?.textSize = 10f * scale
        titleView?.textSize = 15f * scale
        subView?.textSize = 11f * scale
        pill?.textSize = 11f * scale
        pill?.setPadding(
            (12 * d * scale).toInt(), (6 * d * scale).toInt(),
            (12 * d * scale).toInt(), (6 * d * scale).toInt()
        )
        pill?.background = roundBg(ContextCompat.getColor(c, R.color.panel), 14f * d * scale)
    }

    private fun applyMode() {
        card?.visibility = if (collapsed) View.GONE else View.VISIBLE
        pill?.visibility = if (collapsed) View.VISIBLE else View.GONE
    }

    private fun roundBg(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        setStroke((1 * (appCtx?.resources?.displayMetrics?.density ?: 1f)).toInt(), 0x14000000)
    }

    // ---------- 触摸：拖动 / 点击回 App ----------

    private fun attachTouch() {
        var downX = 0f
        var downY = 0f
        var winX = 0
        var winY = 0
        var moved = false

        root?.setOnTouchListener { _, ev ->
            val p = params ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    winX = p.x
                    winY = p.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (Math.abs(dx) > 8 || Math.abs(dy) > 8) moved = true
                    if (moved) {
                        p.x = winX + dx.toInt()
                        p.y = winY + dy.toInt()
                        runCatching { wm?.updateViewLayout(root, p) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        runCatching { appCtx?.let { Prefs.setFloatPos(it, p.x, p.y) } }
                    } else if (!collapsed) {
                        toggleExpand()
                    }
                    return@setOnTouchListener true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (moved) runCatching { appCtx?.let { Prefs.setFloatPos(it, p.x, p.y) } }
                }
            }
            true
        }
        // × 和胶囊自己处理点击，别被外层拖动吃掉
    }

    private fun openApp() {
        val c = appCtx ?: return
        runCatching {
            c.startActivity(Intent(c, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        }
    }

    // ---------- 操作面板 ----------

    private fun toggleExpand() {
        expanded = !expanded
        actionRow?.visibility = if (expanded) View.VISIBLE else View.GONE
        if (expanded) syncActions()
    }

    private fun collapse() {
        if (!expanded) return
        expanded = false
        actionRow?.visibility = View.GONE
    }

    /** 按钮文案跟着「有没有任务 / 是不是正在给它计时」变 */
    private fun syncActions() {
        val c = appCtx ?: return
        val a1 = btnAct1 ?: return
        val a2 = btnAct2 ?: return
        val a3 = btnAct3 ?: return
        val active = TimerMan.isActive(c) && TimerMan.taskId(c) == curTaskId && curTaskId > 0
        when {
            !curHasTask -> {
                a1.visibility = View.GONE
                a2.visibility = View.GONE
                a3.text = "↗ 打开 App"
            }
            active -> {
                a1.visibility = View.VISIBLE
                a2.visibility = View.VISIBLE
                a1.text = if (TimerMan.isPaused(c)) "▶ 继续" else "⏸ 暂停"
                a2.text = "✓ 完成"
            }
            else -> {
                a1.visibility = View.VISIBLE
                a2.visibility = View.VISIBLE
                a1.text = "⏱ 计时"
                a2.text = "✓ 完成"
            }
        }
    }

    private fun actionTimer() {
        val c = appCtx ?: return
        if (!curHasTask || curTaskId <= 0L) return
        val active = TimerMan.isActive(c) && TimerMan.taskId(c) == curTaskId
        when {
            active && TimerMan.isPaused(c) -> TimerMan.resume(c)
            active -> TimerMan.pause(c)
            else -> TimerMan.start(c, curTaskId, curTitle)
        }
        syncActions()
        renderTimer()
        onTimerChanged?.invoke()
    }

    private fun actionDone() {
        val c = appCtx ?: return
        if (!curHasTask || curTaskId <= 0L) return
        if (TimerMan.isActive(c) && TimerMan.taskId(c) == curTaskId) {
            TimerMan.stop(c)
        }
        Store.of(c).setDone(curTaskId, true, curTitle)
        collapse()
        render()
        onTimerChanged?.invoke()
        runCatching {
            android.widget.Toast.makeText(c, "已完成：$curTitle", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- 计时 ----------

    private fun renderTimer() {
        val c = appCtx ?: return
        val row = timerRow ?: return
        if (!TimerMan.isActive(c)) {
            row.visibility = View.GONE
            return
        }
        row.visibility = View.VISIBLE
        val paused = TimerMan.isPaused(c)
        val t = TimerMan.title(c)
        timerText?.text = (if (paused) "⏸ " else "⏱ ") + T.fmtDur(TimerMan.elapsed(c)) +
            (if (t.isBlank()) "" else " · " + t)
    }

    private fun toggleTimerPause() {
        val c = appCtx ?: return
        if (!TimerMan.isActive(c)) return
        if (TimerMan.isPaused(c)) TimerMan.resume(c) else TimerMan.pause(c)
        renderTimer()
        onTimerChanged?.invoke()
    }

    private fun stopTimer(complete: Boolean) {
        val c = appCtx ?: return
        if (!TimerMan.isActive(c)) return
        val taskId = TimerMan.taskId(c)
        val title = TimerMan.title(c)
        val ms = TimerMan.stop(c)
        if (complete && taskId > 0) Store.of(c).setDone(taskId, true, title)
        renderTimer()
        render()
        onTimerChanged?.invoke()
        runCatching {
            android.widget.Toast.makeText(c, "计时结束 · 用时 " + T.fmtMinutes((ms / 60000).toInt()),
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- 文案 ----------

    private fun render() {
        val c = appCtx ?: return
        val st = store ?: return
        val now = System.currentTimeMillis()
        val day = T.dayStart(now)
        val plan = runCatching { st.scheduledOfDay(day) }.getOrDefault(emptyList())
            .filter { it.startMs != null }
            .sortedBy { it.startMs }

        val running = plan.firstOrNull {
            val s = it.startMs!!
            !it.done && s <= now && now < s + it.durMin * 60000L
        }
        val next = plan.firstOrNull { it.startMs!! > now && !it.done }

        val tag: String
        val title: String
        val sub: String
        when {
            running != null -> {
                val s = running.startMs!!
                val e = s + running.durMin * 60000L
                val left = ((e - now) / 60000L) + 1
                tag = TAG_NOW
                title = running.title
                sub = "${T.fmtTime(s)}–${T.fmtTime(e)} · 还剩 $left 分钟"
            }
            next != null -> {
                val s = next.startMs!!
                val left = ((s - now) / 60000L) + 1
                tag = TAG_NEXT
                title = next.title
                sub = if (left <= 60) "${T.fmtTime(s)} 开始 · 还有 $left 分钟"
                else "${T.fmtTime(s)} 开始 · 还有 ${left / 60} 小时 ${left % 60} 分"
            }
            else -> {
                val doneCount = plan.count { it.done }
                tag = TAG_IDLE
                title = if (plan.isEmpty()) "今天还没安排" else "今天的都做完了"
                sub = if (plan.isEmpty()) "点开App排一下今天" else "已完成 $doneCount 项，休息一下"
            }
        }

        curHasTask = (running ?: next) != null
        curTaskId = (running ?: next)?.id ?: 0L
        curTitle = (running ?: next)?.title ?: ""
        syncActions()
        renderTimer()

        tagView?.text = tag
        titleView?.text = title
        subView?.text = sub
        pill?.text = "$tag · ${if (title.length > 10) title.take(10) + "…" else title}"

        // 位置首次算好后写回，避免每次启动都从默认位置开始
        val p = params
        if (p != null && root != null) {
            root!!.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val dm = c.resources.displayMetrics
            var moved = false
            if (p.x + root!!.measuredWidth > dm.widthPixels) {
                p.x = (dm.widthPixels - root!!.measuredWidth - (8 * dm.density).toInt()).coerceAtLeast(0)
                moved = true
            }
            if (p.x < 0) { p.x = 0; moved = true }
            if (p.y < 0) { p.y = 0; moved = true }
            if (p.y > dm.heightPixels - root!!.measuredHeight) {
                p.y = (dm.heightPixels - root!!.measuredHeight).coerceAtLeast(0); moved = true
            }
            if (moved) runCatching { wm?.updateViewLayout(root, p) }
        }
    }
}
