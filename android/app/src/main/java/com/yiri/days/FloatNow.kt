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
 * 跨应用的悬浮窗：显示「现在该做什么 / 接下来是什么」，并承载所有正在进行的计时。
 *
 * v3.5 三态：
 * - 卡片态：小卡片，点一下 → 放大成「大面板」（不再直接跳 App），× 收成胶囊；
 * - 胶囊态：贴屏幕边缘自动吸附；
 * - 大面板：约 2/3 屏宽、半屏高，显示任务名、大号计时、今日进度、接下来两条，可直接
 *   暂停/继续/停止/完成，也能打开 App。
 *
 * 计时读的是数据库里的 sessions（未写 end_ms 的都算在跑），所以另一台设备同步过来后
 * 这边也能看到同一个计时；多条计时会分行显示。
 */
object FloatNow {

    private const val TAG_NOW = "现在"
    private const val TAG_NEXT = "接下来"
    private const val TAG_IDLE = "空档"
    private const val TEMP_TITLE = "临时"

    private const val MODE_CARD = 0
    private const val MODE_PILL = 1
    private const val MODE_BIG = 2

    private const val ZONE_NONE = 0
    private const val ZONE_DONE = 1
    private const val ZONE_TIMER = 2
    private const val ZONE_OUT = 3

    private var wm: WindowManager? = null
    private var root: FrameLayout? = null
    private var card: LinearLayout? = null
    private var pill: TextView? = null
    private var big: LinearLayout? = null

    private var tagView: TextView? = null
    private var titleView: TextView? = null
    private var subView: TextView? = null

    // 大面板里的控件
    private var bigTag: TextView? = null
    private var bigTitle: TextView? = null
    private var bigSub: TextView? = null
    private var bigStat: TextView? = null
    private var bigTimerBox: LinearLayout? = null
    private var bigNextBox: LinearLayout? = null
    private var bigBtn1: TextView? = null
    private var bigBtn2: TextView? = null

    private var cardTimerBox: LinearLayout? = null

    private val cardRows = ArrayList<TimerRow>()
    private val bigRows = ArrayList<TimerRow>()

    private var mode = MODE_CARD
    private var curTaskId = 0L
    private var curTitle = ""
    private var curHasTask = false
    private var anchorX = -1
    private var anchorY = -1

    /** 胶囊贴哪一边：0 = 左，1 = 右。切换形态时不重新猜，避免在平板上左右乱跳 */
    private var side = 1
    private var params: WindowManager.LayoutParams? = null
    private var appCtx: Context? = null
    private var store: Store? = null
    private var shown = false
    private var tickCount = 0

    /** 悬浮窗里暂停/停止计时后通知界面刷新 */
    var onTimerChanged: (() -> Unit)? = null

    private class TimerRow(
        val view: View,
        val tv: TextView,
        val pause: TextView,
        val stop: TextView
    ) {
        var sid = 0L
    }

    private var confirmDoneAt = 0L

    // 卡片长按滑动手势：按住 0.75 秒后卡片锁住不再跟手，往上滑 = 完成、往下滑 = 开始/结束计时，
    // 滑出上下那一段（超过 170dp）就当没滑过，松手什么也不做。
    private var holdLocked = false
    private var holdMoved = false
    private var holdZone = ZONE_NONE
    private var holdPrompt = ""
    private var holdRunnable: Runnable? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            tickCount++
            runCatching { renderTimer() }.onFailure { android.util.Log.e("FloatNow", "renderTimer " + it) }
            if (tickCount % 15 == 0) runCatching { render() }.onFailure { android.util.Log.e("FloatNow", "render " + it) }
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

    fun isShown() = shown

    /** 从浮窗跳进 App 后，先按住几秒别再弹出来，避免刚收起又出现 */
    private var muteUntil = 0L

    /** App 自己在前台时浮窗不消失，只收成贴在边上的胶囊；进 App 前的形态记下来，退出时还原 */
    var appForeground = false
    private var modeBeforeApp = MODE_CARD

    fun mute(ms: Long) {
        muteUntil = System.currentTimeMillis() + ms
    }

    /** 进入 App：浮窗一直存在，形态收成胶囊 */
    fun enterApp(c: Context, s: Store) {
        appCtx = c.applicationContext
        store = s
        appForeground = true
        if (!Prefs.floatOn(c) || !canDraw(c)) {
            hide()
            return
        }
        if (!shown) show(c)
        if (mode != MODE_PILL) {
            modeBeforeApp = mode
            toPill()
        } else {
            modeBeforeApp = MODE_PILL
        }
    }

    /** 离开 App：回到卡片（进 App 前本来就是胶囊的，就保持胶囊） */
    fun leaveApp(c: Context, s: Store) {
        appCtx = c.applicationContext
        store = s
        appForeground = false
        if (!Prefs.floatOn(c) || !canDraw(c)) {
            hide()
            return
        }
        if (!shown) show(c)
        if (mode == MODE_PILL && modeBeforeApp != MODE_PILL) toCard()
        modeBeforeApp = MODE_CARD
    }

    fun sync(c: Context, s: Store) {
        appCtx = c.applicationContext
        store = s
        if (System.currentTimeMillis() < muteUntil) {
            hide()
            return
        }
        if (Prefs.floatOn(c) && canDraw(c)) {
            // App 在前台时也要有浮窗，只是收成胶囊
            if (!shown) {
                show(c)
                if (appForeground) toPill()
            }
        } else {
            hide()
        }
    }

    // ---------- 创建 ----------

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

        root = FrameLayout(c)

        buildCard(c, d)
        buildPill(c, d)
        buildBig(c, d, dm.widthPixels, dm.heightPixels)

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
            // 存下来的位置可能来自胶囊贴边状态，按卡片尺寸收敛一下，别让卡片露出屏幕
            val maxX = (dm.widthPixels - 200 * d).toInt().coerceAtLeast(0)
            val maxY = (dm.heightPixels - 120 * d).toInt().coerceAtLeast(0)
            x = (if (sx >= 0) sx else dm.widthPixels - (240 * d).toInt()).coerceIn(0, maxX)
            y = (if (sy >= 0) sy else (90 * d).toInt()).coerceIn(0, maxY)
        }
        anchorX = params!!.x
        anchorY = params!!.y
        side = if (params!!.x + (200 * d) / 2 < dm.widthPixels / 2) 0 else 1

        val ok = runCatching { w.addView(root, params) }.isSuccess
        if (!ok) {
            root = null; card = null; pill = null; big = null; params = null
            return
        }
        shown = true
        mode = MODE_CARD
        tickCount = 0
        attachTouch()
        applyStyle()
        applyMode()
        render()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 15_000)
        handler.post(ticker)
        handler.postDelayed({
            runCatching {
                android.util.Log.d("FloatNow", "dbg shown=$shown attached=${root?.isAttachedToWindow} w=${root?.width} h=${root?.height} rootVis=${root?.visibility} cardVis=${card?.visibility} alpha=${root?.alpha} pos=${params?.x},${params?.y} mode=$mode")
            }.onFailure { android.util.Log.e("FloatNow", "dbg " + it) }
        }, 1500)
    }

    fun hide() {
        handler.removeCallbacks(ticker)
        val w = wm
        val r = root
        runCatching { if (w != null && r != null) w.removeViewImmediate(r) }
        root = null
        card = null
        pill = null
        big = null
        tagView = null
        titleView = null
        subView = null
        bigTag = null
        bigTitle = null
        bigSub = null
        bigStat = null
        bigTimerBox = null
        bigNextBox = null
        bigBtn1 = null
        bigBtn2 = null
        cardTimerBox = null
        cardRows.clear()
        bigRows.clear()
        params = null
        shown = false
        mode = MODE_CARD
    }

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
        anchorX = p.x
        anchorY = p.y
        side = if (p.x < dm.widthPixels / 2) 0 else 1
        runCatching { wm?.updateViewLayout(root, p) }
    }

    // ---------- 卡片态 ----------

    private fun buildCard(c: Context, d: Float) {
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
            textSize = 10f
            setTextColor(ContextCompat.getColor(c, R.color.primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        topRow.addView(tagView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card!!.addView(topRow)

        cardTimerBox = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (2 * d).toInt(), 0, 0)
        }
        val rows = (0 until 3).map { buildTimerRow(c, d, false) }
        rows.forEach { r ->
            cardTimerBox!!.addView(r.view)
            cardRows.add(r)
        }
        card!!.addView(cardTimerBox)

        titleView = TextView(c).apply {
            textSize = 15f
            setTextColor(ContextCompat.getColor(c, R.color.text))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (2 * d).toInt(), 0, 0)
        }
        subView = TextView(c).apply {
            textSize = 11f
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            maxLines = 1
        }
        card!!.addView(titleView)
        card!!.addView(subView)

        root!!.addView(card, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun buildPill(c: Context, d: Float) {
        pill = TextView(c).apply {
            textSize = 11f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (c.resources.displayMetrics.widthPixels - (32 * d).toInt()).coerceAtLeast((120 * d).toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(c, R.color.primary))
            background = roundBg(ContextCompat.getColor(c, R.color.panel), 14f * d)
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            visibility = View.GONE
        }
        root!!.addView(pill, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    // ---------- 大面板 ----------

    private fun buildBig(c: Context, d: Float, screenW: Int, screenH: Int) {
        val boxW = (screenW * 0.82f).toInt().coerceAtLeast((280 * d).toInt())
        big = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(ContextCompat.getColor(c, R.color.panel), 20f * d)
            setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (14 * d).toInt())
            minimumHeight = (screenH * 0.5f).toInt()
            visibility = View.GONE
        }

        val header = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bigTag = TextView(c).apply {
            text = TAG_NOW
            textSize = 11f
            setTextColor(ContextCompat.getColor(c, R.color.primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val shrink = TextView(c).apply {
            text = "⌄"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            background = roundBg(0xFFEDEFF3.toInt(), 21f * d)
            layoutParams = LinearLayout.LayoutParams((38 * d).toInt(), (38 * d).toInt()).apply {
                marginEnd = (6 * d).toInt()
            }
            setOnClickListener { toCard() }
        }
        val close = TextView(c).apply {
            text = "×"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            background = roundBg(0xFFEDEFF3.toInt(), 21f * d)
            layoutParams = LinearLayout.LayoutParams((38 * d).toInt(), (38 * d).toInt())
            setOnClickListener { toPill() }
        }
        header.addView(bigTag, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(shrink)
        header.addView(close)
        big!!.addView(header)

        bigTitle = TextView(c).apply {
            textSize = 19f
            setTextColor(ContextCompat.getColor(c, R.color.text))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (6 * d).toInt(), 0, 0)
        }
        big!!.addView(bigTitle)

        bigSub = TextView(c).apply {
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            maxLines = 2
            setPadding(0, (2 * d).toInt(), 0, 0)
        }
        big!!.addView(bigSub)

        bigTimerBox = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (6 * d).toInt(), 0, 0)
        }
        val rows = (0 until 3).map { buildTimerRow(c, d, true) }
        rows.forEach { r ->
            bigTimerBox!!.addView(r.view)
            bigRows.add(r)
        }
        big!!.addView(bigTimerBox)

        bigStat = TextView(c).apply {
            textSize = 10.5f
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        big!!.addView(bigStat)

        val line = View(c).apply {
            setBackgroundColor(0x14000000)
        }
        big!!.addView(line, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, (1 * d).toInt().coerceAtLeast(1)
        ).apply { topMargin = (8 * d).toInt() })

        bigNextBox = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        big!!.addView(bigNextBox, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val btns = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10 * d).toInt(), 0, 0)
        }
        fun bigBtn(txt: String, primary: Boolean, onClick: () -> Unit): TextView =
            TextView(c).apply {
                text = txt
                textSize = 12f
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(
                    ContextCompat.getColor(
                        c,
                        if (primary) android.R.color.white else R.color.textDim
                    )
                )
                background = if (primary) solidBg(ContextCompat.getColor(c, R.color.primary), 12f * d)
                else roundBg(ContextCompat.getColor(c, R.color.panel), 12f * d)
                setPadding((8 * d).toInt(), (9 * d).toInt(), (8 * d).toInt(), (9 * d).toInt())
                setOnClickListener { onClick() }
            }
        val b1 = bigBtn("⏱ 计时", true) { bigTimerAction() }
        val b2 = bigBtn("✓ 完成", false) { bigDone() }
        val b3 = bigBtn("↗ App", false) { openApp() }
        bigBtn1 = b1
        bigBtn2 = b2
        val lp = { start: Int -> LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = start } }
        btns.addView(b1, lp(0))
        btns.addView(b2, lp((6 * d).toInt()))
        btns.addView(b3, lp((6 * d).toInt()))
        big!!.addView(btns)

        root!!.addView(big, FrameLayout.LayoutParams(
            boxW, FrameLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun buildTimerRow(c: Context, d: Float, large: Boolean): TimerRow {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, (2 * d).toInt(), 0, (2 * d).toInt())
        }
        val tv = TextView(c).apply {
            textSize = if (large) 17f else 12.5f
            setTextColor(ContextCompat.getColor(c, R.color.primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val pause = TextView(c).apply {
            text = "⏸"
            textSize = if (large) 13f else 12f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(c, R.color.primary))
            background = roundBg(0xFFF1F3F6.toInt(), 10f * d)
            setPadding(((if (large) 6 else 9) * d).toInt(), (3 * d).toInt(), ((if (large) 6 else 9) * d).toInt(), (3 * d).toInt())
        }
        val stop = TextView(c).apply {
            text = "■"
            textSize = if (large) 13f else 12f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            background = roundBg(0xFFF1F3F6.toInt(), 10f * d)
            setPadding(((if (large) 6 else 9) * d).toInt(), (3 * d).toInt(), ((if (large) 6 else 9) * d).toInt(), (3 * d).toInt())
        }
        row.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(pause, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = (6 * d).toInt() })
        row.addView(stop, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = (4 * d).toInt() })

        val holder = TimerRow(row, tv, pause, stop)
        pause.setOnClickListener { rowTimerAction(holder, true) }
        stop.setOnClickListener { rowTimerAction(holder, false) }
        stop.setOnLongClickListener {
            val c2 = appCtx
            if (c2 != null) {
                val s = TimerMan.list(c2).firstOrNull { it.id == holder.sid }
                if (s != null) stopRow(holder, s, true)
            }
            true
        }
        return holder
    }

    // ---------- 三态切换 ----------

    /** 当前窗口中心靠哪边：0 = 左，1 = 右 */
    private fun detectSide(): Int {
        val p = params ?: return side
        val dm = appCtx?.resources?.displayMetrics ?: return side
        val w = root?.width ?: 0
        return if (p.x + w / 2 < dm.widthPixels / 2) 0 else 1
    }

    private fun toCard() {
        endHoldArm()
        holdLocked = false
        holdZone = ZONE_NONE
        card?.minimumWidth = 0
        val dm = appCtx?.resources?.displayMetrics ?: return
        val p = params ?: return
        val fromPill = mode == MODE_PILL
        mode = MODE_CARD
        applyMode()
        if (fromPill) {
            // 从胶囊回来：留在原来那一侧（之前拖到别侧的，就跟着胶囊走），纵向不动
            root?.post {
                val w = card?.width?.takeIf { it > 0 } ?: root?.measuredWidth ?: 0
                val h = card?.height?.takeIf { it > 0 } ?: root?.measuredHeight ?: 0
                val margin = (8 * dm.density).toInt()
                val anchorSide =
                    if (anchorX >= 0 && anchorX + w / 2 < dm.widthPixels / 2) 0 else 1
                if (anchorX >= 0 && anchorY >= 0 && anchorSide == side) {
                    // 同一侧：横向回到卡片上一次的位置，纵向跟着胶囊走
                    p.x = anchorX
                    p.y = p.y.coerceIn(0, (dm.heightPixels - h).coerceAtLeast(0))
                } else {
                    p.x = if (side == 0) margin else (dm.widthPixels - w - margin).coerceAtLeast(margin)
                    p.y = p.y.coerceIn(0, (dm.heightPixels - h).coerceAtLeast(0))
                }
                if (p.x + w > dm.widthPixels) p.x = (dm.widthPixels - w - margin).coerceAtLeast(0)
                if (p.x < 0) p.x = 0
                if (p.y < 0) p.y = 0
                if (p.y > dm.heightPixels - h) p.y = (dm.heightPixels - h).coerceAtLeast(0)
                anchorX = p.x
                anchorY = p.y
                runCatching { wm?.updateViewLayout(root, p) }
            }
        } else {
            if (anchorX >= 0) p.x = anchorX
            if (anchorY >= 0) p.y = anchorY
            root?.post {
                val w = card?.width?.takeIf { it > 0 } ?: root?.measuredWidth ?: 0
                val h = card?.height?.takeIf { it > 0 } ?: root?.measuredHeight ?: 0
                val margin = (8 * dm.density).toInt()
                if (p.x + w > dm.widthPixels) p.x = (dm.widthPixels - w - margin).coerceAtLeast(0)
                if (p.x < 0) p.x = 0
                if (p.y < 0) p.y = 0
                if (p.y > dm.heightPixels - h) p.y = (dm.heightPixels - h).coerceAtLeast(0)
                anchorX = p.x
                anchorY = p.y
                side = detectSide()
                runCatching { wm?.updateViewLayout(root, p) }
            }
        }
    }

    private fun toPill() {
        endHoldArm()
        holdLocked = false
        holdZone = ZONE_NONE
        card?.minimumWidth = 0
        appCtx ?: return
        if (mode == MODE_CARD) {
            anchorX = params?.x ?: anchorX
            anchorY = params?.y ?: anchorY
            side = detectSide()
        }
        // 从大面板收起时沿用进入面板前记住的那一侧，不再按面板中心重新猜
        mode = MODE_PILL
        applyMode()
        snapPill()
    }

    /** 胶囊贴边：按记住的那一侧贴，纵向保持原位置，留 8dp 边距 */
    private fun snapPill() {
        val c = appCtx ?: return
        val p = params ?: return
        val dm = c.resources.displayMetrics
        val margin = (8 * dm.density).toInt()
        root?.post {
            val w = pill?.width?.takeIf { it > 0 } ?: root?.measuredWidth ?: 0
            val h = pill?.height?.takeIf { it > 0 } ?: root?.measuredHeight ?: 0
            p.x = if (side == 0) margin else (dm.widthPixels - w - margin).coerceAtLeast(margin)
            if (p.y < 0) p.y = 0
            if (p.y > dm.heightPixels - h) p.y = (dm.heightPixels - h).coerceAtLeast(0)
            runCatching { wm?.updateViewLayout(root, p) }
        }
    }

    private fun toBig() {
        endHoldArm()
        holdLocked = false
        holdZone = ZONE_NONE
        card?.minimumWidth = 0
        val c = appCtx ?: return
        val p = params ?: return
        if (mode == MODE_CARD) {
            anchorX = p.x
            anchorY = p.y
        }
        mode = MODE_BIG
        applyMode()
        val dm = c.resources.displayMetrics
        root?.post {
            val w = big?.width ?: 0
            val h = big?.height ?: 0
            p.x = ((dm.widthPixels - w) / 2).coerceAtLeast(0)
            p.y = ((dm.heightPixels * 0.16f).toInt()).coerceAtLeast((60 * dm.density).toInt())
            if (h > 0 && p.y + h > dm.heightPixels) {
                p.y = (dm.heightPixels - h - (16 * dm.density).toInt()).coerceAtLeast(0)
            }
            runCatching { wm?.updateViewLayout(root, p) }
        }
    }

    private fun applyMode() {
        card?.visibility = if (mode == MODE_CARD) View.VISIBLE else View.GONE
        pill?.visibility = if (mode == MODE_PILL) View.VISIBLE else View.GONE
        big?.visibility = if (mode == MODE_BIG) View.VISIBLE else View.GONE
        val ca = appCtx
        if (ca != null) {
            root?.alpha = if (mode == MODE_BIG) 1f
            else Prefs.floatAlpha(ca).coerceIn(30, 100) / 100f
        }
        if (mode == MODE_BIG) renderBigExtra()
    }

    private fun roundBg(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        setStroke((1 * (appCtx?.resources?.displayMetrics?.density ?: 1f)).toInt(), 0x14000000)
    }

    private fun solidBg(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

    // ---------- 触摸：拖动 / 点击 ----------

    private fun attachTouch() {
        var downX = 0f
        var downY = 0f
        var winX = 0
        var winY = 0
        var moved = false
        var swipeUp = false
        val dd = root?.resources?.displayMetrics?.density ?: 2f

        // 监听挂在三个面板本体上：子按钮（暂停/停止/×/∨）先消费事件，空白处才走拖动/点击
        val listener = View.OnTouchListener lbl@{ _, ev ->
            val p = params ?: return@lbl false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    winX = p.x
                    winY = p.y
                    moved = false
                    swipeUp = false
                    beginHold()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    // 长按锁住之后：只认上下滑，窗口一点都不动
                    if (holdLocked) {
                        cardZone(dx, dy)
                        return@lbl true
                    }
                    // 大面板：明显往上滑（竖着走）→ 认作「上滑收起」，别再把窗口往上拖
                    if (mode == MODE_BIG && !swipeUp && dy < -(26 * dd) && Math.abs(dy) > Math.abs(dx) * 1.4f) {
                        swipeUp = true
                        moved = true
                    }
                    if (swipeUp) return@lbl true
                    if (Math.abs(dx) > 8 || Math.abs(dy) > 8) moved = true
                    // 手指在原处微微晃不算拖：只有移出 10dp 才算「这是要拖窗口」，长按就作废
                    if (Math.abs(dx) > 10 * dd || Math.abs(dy) > 10 * dd) {
                        holdMoved = true
                        endHoldArm()
                    }
                    if (moved) {
                        p.x = winX + dx.toInt()
                        p.y = winY + dy.toInt()
                        runCatching { wm?.updateViewLayout(root, p) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (holdLocked) {
                        val z = holdZone
                        releaseHold()
                        when (z) {
                            ZONE_DONE -> cardDoneNow()
                            ZONE_TIMER -> cardToggleTimer()
                            else -> Unit
                        }
                        return@lbl true
                    }
                    endHoldArm()
                    if (swipeUp) {
                        swipeUp = false
                        moved = false
                        toPill()
                        return@lbl true
                    }
                    if (moved) {
                        if (mode == MODE_CARD || mode == MODE_BIG) {
                            // 拖到左右边缘就自动收成胶囊
                            val dm = root?.resources?.displayMetrics
                            val sw = dm?.widthPixels ?: 0
                            val edge = (28 * dd).toInt()
                            val w = root?.width ?: 0
                            if (sw > 0) side = if (p.x + w / 2 < sw / 2) 0 else 1
                            if (sw > 0 && (p.x <= edge || p.x + w >= sw - edge)) {
                                toPill()
                                return@lbl true
                            }
                            if (mode == MODE_CARD) {
                                anchorX = p.x
                                anchorY = p.y
                            }
                        }
                        if (mode == MODE_PILL) {
                            val sw = root?.resources?.displayMetrics?.widthPixels ?: 0
                            val w = root?.width ?: 0
                            if (sw > 0) side = if (p.x + w / 2 < sw / 2) 0 else 1
                            snapPill()
                        }
                        runCatching { appCtx?.let { Prefs.setFloatPos(it, p.x, p.y) } }
                    } else {
                        when (mode) {
                            MODE_CARD -> toBig()
                            MODE_PILL -> toCard()
                            MODE_BIG -> Unit
                        }
                    }
                    return@lbl true
                }
                MotionEvent.ACTION_CANCEL -> {
                    endHoldArm()
                    if (holdLocked) releaseHold()
                    swipeUp = false
                    if (moved) runCatching { appCtx?.let { Prefs.setFloatPos(it, p.x, p.y) } }
                }
            }
            true
        }
        card?.setOnTouchListener(listener)
        pill?.setOnTouchListener(listener)
        big?.setOnTouchListener(listener)
    }

    // ---------- 卡片长按手势 ----------

    private fun beginHold() {
        endHoldArm()
        holdLocked = false
        holdMoved = false
        holdZone = ZONE_NONE
        if (mode != MODE_CARD) return
        val r = Runnable {
            holdRunnable = null
            if (holdMoved || mode != MODE_CARD) return@Runnable
            holdLocked = true
            holdZone = ZONE_NONE
            // 先把卡片宽度钉住，换提示文案时卡片不会缩一下
            card?.let { it.minimumWidth = it.width }
            runCatching {
                card?.performHapticFeedback(
                    android.view.HapticFeedbackConstants.LONG_PRESS,
                    android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                )
            }
            paintHold(ZONE_NONE)
        }
        holdRunnable = r
        handler.postDelayed(r, 750L)
    }

    private fun endHoldArm() {
        holdRunnable?.let { handler.removeCallbacks(it) }
        holdRunnable = null
    }

    /** 把手指位置换算成三档：上区完成 / 下区计时 / 出界不操作 */
    private fun cardZone(dx: Float, dy: Float) {
        val c = appCtx ?: return
        val d = c.resources.displayMetrics.density
        val near = 34 * d
        val far = 170 * d
        val vertical = Math.abs(dy) >= Math.abs(dx) * 0.8f
        val z = when {
            Math.abs(dy) > far -> ZONE_OUT
            !vertical -> ZONE_NONE
            dy <= -near -> ZONE_DONE
            dy >= near -> ZONE_TIMER
            else -> ZONE_NONE
        }
        if (z == holdZone) return
        holdZone = z
        if (z != ZONE_NONE) {
            runCatching {
                card?.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
        }
        paintHold(z)
    }

    /** 反馈只改卡片自己的底色和顶部小字，位置、尺寸都不动 */
    private fun paintHold(zone: Int) {
        val c = appCtx ?: return
        val d = c.resources.displayMetrics.density
        val scale = when (Prefs.floatSize(c)) {
            0 -> 0.85f
            2 -> 1.18f
            else -> 1f
        }
        val txt: String
        val bg: Int
        when (zone) {
            ZONE_DONE -> { txt = "松手 · 完成"; bg = 0xFFE3F2E5.toInt() }
            ZONE_TIMER -> { txt = "松手 · 计时"; bg = 0xFFE5EDFB.toInt() }
            ZONE_OUT -> { txt = "出界 · 不操作"; bg = 0xFFECEDF0.toInt() }
            else -> { txt = "↑完成 ↓计时"; bg = ContextCompat.getColor(c, R.color.panel) }
        }
        holdPrompt = txt
        runCatching {
            tagView?.text = txt
            card?.background = roundBg(bg, 16f * d * scale)
        }
    }

    private fun releaseHold() {
        holdLocked = false
        holdZone = ZONE_NONE
        holdPrompt = ""
        holdMoved = false
        endHoldArm()
        card?.minimumWidth = 0
        runCatching { applyStyle() }
        runCatching { render() }
    }

    private fun cardToggleTimer() {
        val c = appCtx ?: return
        val id = curTaskId.takeIf { it > 0L } ?: tempTask(c)
        if (id <= 0L) return
        val title = titleOf(c, id)
        val s = TimerMan.activeFor(c, id)
        if (s == null) TimerMan.start(c, id, title) else TimerMan.stop(c, id)
        renderTimer()
        render()
        onTimerChanged?.invoke()
    }

    private fun cardDoneNow() {
        val c = appCtx ?: return
        val id = curTaskId.takeIf { it > 0L } ?: tempTask(c)
        if (id <= 0L) return
        val title = titleOf(c, id)
        TimerMan.stop(c, id)
        Store.of(c).setDone(id, true, title)
        renderTimer()
        render()
        onTimerChanged?.invoke()
        runCatching {
            android.widget.Toast.makeText(c, "已完成：$title", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun titleOf(c: Context, id: Long): String =
        Store.of(c).allTasks().firstOrNull { it.id == id }?.title ?: "临时"

    /**
     * 空档（今天没有正在做 / 接下来要做的）时用的「临时」任务：
     * 有正在计时的就接上那条，没有就找今天新开还没完成的那条，都没有才新建一条。
     * 新建的是任务页「临时」象限里的本体任务，不进待办、也不占时间轴。
     */
    private fun tempTask(c: Context): Long {
        val st = Store.of(c)
        runCatching {
            TimerMan.list(c).firstOrNull { it.taskId > 0L }?.let { return it.taskId }
        }
        val day = T.dayStart(System.currentTimeMillis())
        st.allTasks().filter {
            it.title == TEMP_TITLE && it.quad == 3 && !it.done &&
                it.startMs == null && it.createdMs >= day
        }.maxByOrNull { it.id }?.let { return it.id }
        return runCatching {
            st.addTask(
                title = TEMP_TITLE,
                note = null,
                prio = 2,
                startMs = null,
                durMin = 0,
                inTodo = 0,
                isBody = 1,
                quad = 3
            )
        }.getOrDefault(0L)
    }

    private fun openApp() {
        val c = appCtx ?: return
        runCatching {
            c.startActivity(Intent(c, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                // 进 App 后直接定位到「现在该做什么」
                putExtra(MainActivity.EXTRA_FOCUS_NOW, true)
            })
        }
        // 进 App 后不隐藏，收成胶囊留在边上
        if (mode != MODE_PILL) {
            modeBeforeApp = mode
            toPill()
        }
    }

    // ---------- 计时 ----------

    private fun renderTimer() {
        val c = appCtx ?: return
        val list = runCatching { TimerMan.list(c) }.getOrDefault(emptyList())
        bindRows(cardRows, list, false)
        bindRows(bigRows, list, true)
        cardTimerBox?.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        bigTimerBox?.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        if (mode == MODE_BIG) syncBigButtons()
    }

    private fun bindRows(rows: List<TimerRow>, list: List<Session>, large: Boolean) {
        val shownCount = if (large) 3 else 3
        rows.forEachIndexed { i, r ->
            val s = list.getOrNull(i)
            if (s == null) {
                r.view.visibility = View.GONE
                r.sid = 0L
            } else {
                r.view.visibility = View.VISIBLE
                r.sid = s.id
                val paused = s.pausedAt > 0L
                val more = if (i == shownCount - 1 && list.size > shownCount) " +${list.size - shownCount}" else ""
                r.tv.text = (if (paused) "⏸ " else "⏱ ") + T.fmtDur(s.elapsed()) +
                    (if (s.title.isBlank()) "" else " · " + s.title) + more
                r.pause.text = if (paused) "▶" else "⏸"
            }
        }
    }

    private fun rowTimerAction(row: TimerRow, pauseClicked: Boolean) {
        val c = appCtx ?: return
        val s = TimerMan.list(c).firstOrNull { it.id == row.sid } ?: return
        if (pauseClicked) {
            TimerMan.togglePause(c, s.taskId)
        } else {
            stopRow(row, s, false)
        }
        renderTimer()
        onTimerChanged?.invoke()
    }

    private fun stopRow(row: TimerRow, s: Session, complete: Boolean) {
        val c = appCtx ?: return
        val ms = TimerMan.stop(c, s.taskId)
        if (complete && s.taskId > 0) Store.of(c).setDone(s.taskId, true, s.title)
        renderTimer()
        render()
        onTimerChanged?.invoke()
        runCatching {
            android.widget.Toast.makeText(
                c,
                (if (complete) "已完成 · " else "计时结束 · ") + "用时 " + T.fmtMinutes((ms / 60000).toInt()),
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    /** 大面板底部主按钮：没在计时就开计时，在计时就暂停/继续 */
    private fun bigTimerAction() {
        val c = appCtx ?: return
        if (curTaskId <= 0L) return
        val s = TimerMan.activeFor(c, curTaskId)
        when {
            s == null -> TimerMan.start(c, curTaskId, curTitle)
            s.pausedAt > 0L -> TimerMan.resume(c, curTaskId)
            else -> TimerMan.pause(c, curTaskId)
        }
        renderTimer()
        render()
        onTimerChanged?.invoke()
    }

    /** 面板里的「完成」要连点两次才算确认，避免误触把任务结了 */
    private fun bigDone() {
        val c = appCtx ?: return
        if (curTaskId <= 0L) return
        val now = System.currentTimeMillis()
        if (now - confirmDoneAt > 2800L) {
            confirmDoneAt = now
            bigBtn2?.text = "再点确认"
            handler.postDelayed({
                if (bigBtn2?.text == "再点确认") bigBtn2?.text = "✓ 完成"
            }, 2900)
            return
        }
        confirmDoneAt = 0L
        TimerMan.stop(c, curTaskId)
        Store.of(c).setDone(curTaskId, true, curTitle)
        renderTimer()
        render()
        onTimerChanged?.invoke()
        runCatching {
            android.widget.Toast.makeText(c, "已完成：$curTitle", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun syncBigButtons() {
        val c = appCtx ?: return
        val b1 = bigBtn1 ?: return
        if (!curHasTask) {
            b1.visibility = View.GONE
            bigBtn2?.visibility = View.GONE
            return
        }
        b1.visibility = View.VISIBLE
        bigBtn2?.visibility = View.VISIBLE
        val s = TimerMan.activeFor(c, curTaskId)
        b1.text = when {
            s == null -> "⏱ 开始计时"
            s.pausedAt > 0L -> "▶ 继续"
            else -> "⏸ 暂停"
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
        val doneCount = plan.count { it.done }

        val running = plan.firstOrNull {
            val s = it.startMs!!
            !it.done && s <= now && now < s + it.durMin * 60000L
        }
        val next = plan.firstOrNull { it.startMs!! > now && !it.done }

        val open = runCatching { TimerMan.list(c) }.getOrDefault(emptyList())
        val tag: String
        val title: String
        val sub: String
        when {
            running == null && next == null && open.isNotEmpty() -> {
                val s = open.first()
                tag = TAG_NOW
                title = s.title
                sub = "临时计时中 · " + T.fmtMinutes((s.elapsed() / 60000L).toInt())
            }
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
                tag = TAG_IDLE
                title = if (plan.isEmpty()) "今天还没安排" else "今天的都做完了"
                sub = if (plan.isEmpty()) "点开 App 排一下今天" else "已完成 $doneCount 项，休息一下"
            }
        }

        curHasTask = (running ?: next) != null
        curTaskId = (running ?: next)?.id ?: 0L
        curTitle = (running ?: next)?.title ?: ""

        tagView?.text = if (holdLocked) holdPrompt else tag
        titleView?.text = title
        subView?.text = sub
        val timerPrefix = if (TimerMan.isAnyRunning(c)) "⏱ " else ""
        pill?.text = timerPrefix + "$tag · ${if (title.length > 10) title.take(10) + "…" else title}"

        bigTag?.text = tag
        bigTitle?.text = title
        bigSub?.text = sub
        runCatching {
            val st2 = st.statsOfDay(day)
            val focusMin = (TimerMan.list(c).sumOf { it.elapsed() } + 0L) / 60000L
            bigStat?.text = "今天 完成 ${st2.second}/${st2.first} · 专注 ${st2.third / 60000} 分" +
                if (focusMin > 0) "（另有 $focusMin 分在计时）" else ""
        }
        renderNext()
        renderTimer()
        syncBigButtons()
        clampToScreen()
    }

    private fun renderNext() {
        val c = appCtx ?: return
        val box = bigNextBox ?: return
        box.removeAllViews()
        val st = store ?: return
        val now = System.currentTimeMillis()
        val day = T.dayStart(now)
        val plan = runCatching { st.scheduledOfDay(day) }.getOrDefault(emptyList())
            .filter { it.startMs != null && it.startMs!! > now && !it.done }
            .sortedBy { it.startMs }
            .take(2)
        if (plan.isEmpty()) {
            val tv = TextView(c).apply {
                text = "接下来没有安排"
                textSize = 10.5f
                setTextColor(ContextCompat.getColor(c, R.color.textDim))
            }
            box.addView(tv)
            return
        }
        plan.forEach { t ->
            val tv = TextView(c).apply {
                text = "${T.fmtTime(t.startMs!!)}  ${t.title}"
                textSize = 11f
                setTextColor(ContextCompat.getColor(c, R.color.text))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, (2 * c.resources.displayMetrics.density).toInt(), 0, 0)
            }
            box.addView(tv)
        }
    }

    private fun renderBigExtra() {
        renderNext()
        renderTimer()
    }

    private fun clampToScreen() {
        val c = appCtx ?: return
        val p = params ?: return
        val dm = c.resources.displayMetrics
        root?.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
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
}
