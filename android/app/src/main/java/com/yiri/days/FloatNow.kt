package com.yiri.days

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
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
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.yiri.days.control.ScFloat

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
/** 悬浮窗「现在 / 接下来」要显示的内容：同一时间有多个任务时 titles 里全部列出 */
internal data class NowPane(
    val tag: String,
    val titles: List<String>,
    val primaryId: Long,
    val sub: String
)

/**
 * 纯计算：从当天已排任务里算出悬浮窗该显示什么。
 * - 正在进行：列出所有 start <= now < end 且未完成的任务（同一时段多个就都显示）；
 * - 没有进行中：取最近一个开始时间，把同一时间开始的任务全部列出；
 * - 都没有：空档文案。
 */
internal fun computeNowPane(plan: List<Task>, now: Long, doneCount: Int): NowPane {
    val active = plan.filter {
        val s = it.startMs
        s != null && !it.done && s <= now && now < s + it.durMin * 60_000L
    }.sortedWith(compareBy({ it.startMs }, { it.id }))
    if (active.isNotEmpty()) {
        val first = active.first()
        val s = first.startMs!!
        val e = s + first.durMin * 60_000L
        val sub = if (active.size == 1) {
            val left = ((e - now) / 60_000L) + 1
            "${T.fmtTime(s)}–${T.fmtTime(e)} · 还剩 $left 分钟"
        } else {
            val earliestEnd = active.minOf { it.startMs!! + it.durMin * 60_000L }
            val left = ((earliestEnd - now) / 60_000L) + 1
            val sameRange = active.all { it.startMs == s && it.durMin == first.durMin }
            if (sameRange) "${T.fmtTime(s)}–${T.fmtTime(e)} · 还剩 $left 分钟 · 共 ${active.size} 项同时进行"
            else "共 ${active.size} 项同时进行 · 最早还剩 $left 分钟"
        }
        return NowPane("现在", active.map { it.title }, first.id, sub)
    }
    val upcoming = plan.filter { it.startMs != null && it.startMs!! > now && !it.done }
    if (upcoming.isNotEmpty()) {
        val s = upcoming.minOf { it.startMs!! }
        val group = upcoming.filter { it.startMs == s }.sortedWith(compareBy({ it.startMs }, { it.id }))
        val left = ((s - now) / 60_000L) + 1
        val many = if (group.size > 1) " · 共 ${group.size} 项同时开始" else ""
        val sub = if (left <= 60) "${T.fmtTime(s)} 开始 · 还有 $left 分钟$many"
        else "${T.fmtTime(s)} 开始 · 还有 ${left / 60} 小时 ${left % 60} 分$many"
        return NowPane("接下来", group.map { it.title }, group.first().id, sub)
    }
    val idleTitle = if (plan.isEmpty()) "今天还没安排" else "今天的都做完了"
    val idleSub = if (plan.isEmpty()) "点开 App 排一下今天" else "已完成 $doneCount 项，休息一下"
    return NowPane("空档", emptyList(), 0L, idleSub)
}

/** 标题超过 4 条时前 4 条逐行列出，剩下的用「+N 项」带过，避免浮窗被撑得太长 */
internal fun nowTitleText(titles: List<String>, max: Int = 4): String =
    if (titles.size <= max) titles.joinToString("\n")
    else titles.take(max).joinToString("\n") + "\n+${titles.size - max} 项同时进行"

object FloatNow {

    private const val TAG_NOW = "现在"
    private const val TAG_NEXT = "接下来"
    private const val TAG_IDLE = "空档"

    private const val MODE_CARD = 0
    private const val MODE_PILL = 1
    private const val MODE_BIG = 2

    private var wm: WindowManager? = null
    private var root: FrameLayout? = null
    private var card: LinearLayout? = null
    /** 胶囊：两行小条 —— 第一行是现在做什么（或计时），第二行是屏幕控制（没有屏幕控制内容时只显示第一行） */
    private var pill: LinearLayout? = null
    private var pillMain: TextView? = null
    /** 计时任务和当前任务不同时多出来的第二行：「现在/接下来 · xxx」 */
    private var pillNow: TextView? = null
    private var pillSc: TextView? = null
    private var pillNowBase = ""
    private var big: LinearLayout? = null

    private var tagView: TextView? = null
    private var titleView: TextView? = null
    private var subView: TextView? = null
    /** 屏幕控制（原自律锁悬浮球）并进来以后的那一行：剩余额度 / 锁定倒计时 / 睡眠 / 今日已用 */
    private var scView: TextView? = null
    private var bigSc: TextView? = null
    private var scPanel: View? = null
    private var pillBase = ""
    private var lastPillSc = ""
    private var lastPillMain = ""

    // 大面板里的控件
    private var bigTag: TextView? = null
    private var bigTitle: TextView? = null
    private var bigSub: TextView? = null
    private var bigStat: TextView? = null
    private var bigTimerBox: LinearLayout? = null
    private var bigNextBox: LinearLayout? = null
    private var bigBtn1: TextView? = null
    private var bigBtn2: TextView? = null
    private var bigTempBtn: TextView? = null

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

    private val handler = Handler(Looper.getMainLooper())
    /** 定时关闭到点后自动恢复 */
    private val restoreRunnable = Runnable {
        val c = appCtx ?: return@Runnable
        restoreAfterHide(c)
    }

    internal const val ACTION_FLOAT_RESTORE = "com.yiri.days.action.FLOAT_RESTORE"

    /** 定时隐藏到点后恢复显示（Alarm 与进程内定时都会调用） */
    fun restoreAfterHide(c: Context) {
        appCtx = c.applicationContext
        Prefs.setFloatHideUntil(c, 0L)
        cancelRestoreAlarm(c)
        if (!Prefs.floatOn(c) || Prefs.floatTempHidden(c)) return
        val st = store ?: runCatching { Store.of(c) }.getOrNull() ?: return
        store = st
        sync(c, st)
        refresh()
    }

    private fun restoreIntent(c: Context): PendingIntent {
        val i = Intent(c, FloatRestoreReceiver::class.java).setAction(ACTION_FLOAT_RESTORE)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(c, 0x46, i, flags)
    }

    private fun scheduleRestoreAlarm(c: Context, until: Long) {
        runCatching {
            val am = c.getSystemService(AlarmManager::class.java) ?: return
            val pi = restoreIntent(c)
            runCatching {
                if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, until, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, until, pi)
                }
            }.onFailure { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, until, pi) }
        }
    }

    private fun cancelRestoreAlarm(c: Context) {
        runCatching {
            val am = c.getSystemService(AlarmManager::class.java) ?: return
            am.cancel(restoreIntent(c))
        }
    }
    private val ticker = object : Runnable {
        override fun run() {
            tickCount++
            runCatching { renderTimer() }.onFailure { android.util.Log.e("FloatNow", "renderTimer " + it) }
            runCatching { renderSc() }.onFailure { android.util.Log.e("FloatNow", "renderSc " + it) }
            if (tickCount % 30 == 0) runCatching { render() }.onFailure { android.util.Log.e("FloatNow", "render " + it) }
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
        // 临时关闭的悬浮窗，下次打开 App 时恢复；定时关闭则等到时间结束
        if (Prefs.floatTempHidden(c)) Prefs.setFloatTempHidden(c, false)
        val until = Prefs.floatHideUntil(c)
        if (until > System.currentTimeMillis()) {
            hide()
            scheduleRestore(until - System.currentTimeMillis())
            return
        }
        if (until > 0L) Prefs.setFloatHideUntil(c, 0L)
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
        if (Prefs.floatTempHidden(c) || Prefs.floatHideUntil(c) > System.currentTimeMillis()) {
            hide()
            return
        }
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
        if (Prefs.floatTempHidden(c)) {
            hide()
            return
        }
        val until = Prefs.floatHideUntil(c)
        if (until > System.currentTimeMillis()) {
            hide()
            scheduleRestore(until - System.currentTimeMillis())
            return
        }
        if (until > 0L) Prefs.setFloatHideUntil(c, 0L)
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
        ThemeKit.sync(c)
        appCtx = c.applicationContext
        if (Prefs.floatTempHidden(c)) return
        val until = Prefs.floatHideUntil(c)
        if (until > System.currentTimeMillis()) {
            scheduleRestore(until - System.currentTimeMillis())
            return
        }
        if (until > 0L) Prefs.setFloatHideUntil(c, 0L)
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
        handler.removeCallbacks(restoreRunnable)
        appCtx?.let { cancelRestoreAlarm(it) }
        val w = wm
        val r = root
        runCatching { if (w != null && r != null) w.removeViewImmediate(r) }
        root = null
        card = null
        pill = null
        pillMain = null
        pillNow = null
        pillSc = null
        big = null
        tagView = null
        titleView = null
        subView = null
        scView = null
        bigSc = null
        closeScPanel()
        pillBase = ""
        pillNowBase = ""
        lastPillSc = ""
        lastPillMain = ""
        bigTag = null
        bigTitle = null
        bigSub = null
        bigStat = null
        bigTimerBox = null
        bigNextBox = null
        bigBtn1 = null
        bigBtn2 = null
        bigTempBtn = null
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

    /** 直接关闭悬浮窗：只隐藏本次，不关设置，打开一日后恢复 */
    fun closeTemporarily() {
        val c = appCtx ?: return
        Prefs.setFloatTempHidden(c, true)
        Prefs.setFloatHideUntil(c, 0L)
        hide()
        runCatching { Toast.makeText(c, "悬浮窗已隐藏", Toast.LENGTH_SHORT).show() }
    }

    /** 定时关闭悬浮窗，到点自动恢复 */
    fun hideFor(ms: Long) {
        val c = appCtx ?: return
        val until = System.currentTimeMillis() + ms.coerceAtLeast(1000L)
        Prefs.setFloatTempHidden(c, false)
        Prefs.setFloatHideUntil(c, until)
        hide()
        scheduleRestore(ms)
        val txt = if (ms >= 3600_000L) "悬浮窗已隐藏 1 小时" else "悬浮窗已隐藏 30 分钟"
        runCatching { Toast.makeText(c, txt, Toast.LENGTH_SHORT).show() }
    }

    private fun scheduleRestore(ms: Long) {
        val wait = ms.coerceAtLeast(1000L)
        val c = appCtx
        if (c != null) scheduleRestoreAlarm(c, System.currentTimeMillis() + wait)
        handler.removeCallbacks(restoreRunnable)
        handler.postDelayed(restoreRunnable, wait)
    }


    fun styled() {
        if (shown) {
            applyStyle()
            if (mode == MODE_PILL) snapPill()
        }
    }

    /** 测试钩子：直接绑定 Store 并弹窗（不经过悬浮窗权限检查） */
    internal fun showForTest(c: Context, s: Store) {
        appCtx = c.applicationContext
        store = s
        show(c)
    }

    internal fun debugCard(): View? = card
    internal fun debugBig(): View? = big
    internal fun toBigForTest() { toBig() }
    internal fun scPanelViewForTest(): View? = scPanel
    internal fun scPanelCloseForTest() = closeScPanel()

    internal fun debugTexts(): Triple<String, String, String> =
        Triple(tagView?.text?.toString() ?: "", titleView?.text?.toString() ?: "", subView?.text?.toString() ?: "")

    internal fun debugPill(): String = pillBase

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
            background = roundBg(ThemeKit.color(c, R.color.panel), 16f * d)
            setPadding((12 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (9 * d).toInt())
        }
        val topRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tagView = TextView(c).apply {
            text = TAG_NOW
            textSize = 10f
            setTextColor(ThemeKit.color(c, R.color.primary))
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
            setTextColor(ThemeKit.color(c, R.color.text))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (2 * d).toInt(), 0, 0)
        }
        subView = TextView(c).apply {
            textSize = 11f
            setTextColor(ThemeKit.color(c, R.color.textDim))
            maxLines = 2
        }
        card!!.addView(titleView)
        card!!.addView(subView)

        scView = TextView(c).apply {
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, (3 * d).toInt(), 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
            setOnLongClickListener { showScMenu(); true }
        }
        card!!.addView(scView)

        root!!.addView(card, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun buildPill(c: Context, d: Float) {
        pillMain = TextView(c).apply {
            textSize = 11f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ThemeKit.color(c, R.color.primary))
        }
        pillNow = TextView(c).apply {
            textSize = 10f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(ThemeKit.color(c, R.color.text))
            setPadding(0, (2 * d).toInt(), 0, 0)
            visibility = View.GONE
        }
        pillSc = TextView(c).apply {
            textSize = 10f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ThemeKit.color(c, R.color.primary))
            setPadding(0, (2 * d).toInt(), 0, 0)
            visibility = View.GONE
        }
        pill = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(ThemeKit.color(c, R.color.panel), 14f * d)
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            visibility = View.GONE
            addView(pillMain, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(pillNow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(pillSc, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        // 自适应：胶囊宽 = 内容自然宽度，但不超过用户在设置里设的「胶囊宽度」；超过就省略号
        applyPillWidth()
        root!!.addView(pill, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    /** 把「胶囊宽度」设置作为两行文字的最大宽度：内容短就自动贴合，内容长才截断 */
    private fun applyPillWidth() {
        val c = appCtx ?: return
        val d = c.resources.displayMetrics.density
        val scale = pillScale(c)
        val pad = (12 * d * scale).toInt()
        val maxW = ((Prefs.floatPillW(c) * d * scale).toInt() - pad * 2).coerceAtLeast((40 * d).toInt())
        pillMain?.maxWidth = maxW
        pillNow?.maxWidth = maxW
        pillSc?.maxWidth = maxW
        pillMain?.requestLayout()
        pillNow?.requestLayout()
        pillSc?.requestLayout()
    }

    private fun pillScale(c: Context): Float = when (Prefs.floatSize(c)) {
        0 -> 0.85f
        2 -> 1.18f
        else -> 1f
    }

    /** 胶囊内容变了（第二行出现/消失、字数变化）时，按新宽度重新贴边 */
    private fun snapPillAfterContentChange() {
        if (mode != MODE_PILL) return
        root?.postDelayed({ runCatching { snapPill() } }, 80)
    }

    // ---------- 大面板 ----------

    private fun buildBig(c: Context, d: Float, screenW: Int, screenH: Int) {
        val boxW = (screenW * 0.82f).toInt().coerceAtLeast((280 * d).toInt())
        big = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(ThemeKit.color(c, R.color.panel), 20f * d)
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
            setTextColor(ThemeKit.color(c, R.color.primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val shrink = TextView(c).apply {
            text = "⌄"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(ThemeKit.color(c, R.color.textDim))
            background = roundBg(if (ThemeKit.isNavy()) ThemeKit.color(c, R.color.panel2) else 0xFFEDEFF3.toInt(), 21f * d)
            layoutParams = LinearLayout.LayoutParams((38 * d).toInt(), (38 * d).toInt()).apply {
                marginEnd = (6 * d).toInt()
            }
            setOnClickListener { toCard() }
        }
        val close = TextView(c).apply {
            text = "×"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(ThemeKit.color(c, R.color.textDim))
            background = roundBg(if (ThemeKit.isNavy()) ThemeKit.color(c, R.color.panel2) else 0xFFEDEFF3.toInt(), 21f * d)
            layoutParams = LinearLayout.LayoutParams((38 * d).toInt(), (38 * d).toInt())
            setOnClickListener { toPill() }
        }
        header.addView(bigTag, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(shrink)
        header.addView(close)
        big!!.addView(header)

        bigTitle = TextView(c).apply {
            textSize = 19f
            setTextColor(ThemeKit.color(c, R.color.text))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (6 * d).toInt(), 0, 0)
        }
        big!!.addView(bigTitle)

        bigSub = TextView(c).apply {
            textSize = 11.5f
            setTextColor(ThemeKit.color(c, R.color.textDim))
            maxLines = 2
            setPadding(0, (2 * d).toInt(), 0, 0)
        }
        big!!.addView(bigSub)

        bigSc = TextView(c).apply {
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, (4 * d).toInt(), 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
            setOnLongClickListener { showScMenu(); true }
        }
        big!!.addView(bigSc)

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
            setTextColor(ThemeKit.color(c, R.color.textDim))
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        big!!.addView(bigStat)

        val line = View(c).apply {
            setBackgroundColor(if (ThemeKit.isNavy()) ThemeKit.color(c, R.color.line) else 0x14000000)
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
                    ThemeKit.color(
                        c,
                        if (primary) android.R.color.white else R.color.textDim
                    )
                )
                background = if (primary) solidBg(ThemeKit.color(c, R.color.primary), 12f * d)
                else roundBg(ThemeKit.color(c, R.color.panel), 12f * d)
                setPadding((8 * d).toInt(), (9 * d).toInt(), (8 * d).toInt(), (9 * d).toInt())
                setOnClickListener { onClick() }
            }
        val lp = { start: Int -> LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = start } }
        // 第一排：关悬浮窗 / 临时计时
        val topBtns = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10 * d).toInt(), 0, 0)
        }
        val closeWin = bigBtn("隐藏悬浮窗", false) { showCloseMenu() }
        val tempTimer = bigBtn("⏱ 临时计时", false) { bigTempTimer() }
        bigTempBtn = tempTimer
        topBtns.addView(closeWin, lp(0))
        topBtns.addView(tempTimer, lp((6 * d).toInt()))
        big!!.addView(topBtns)
        // 第二排：计时 / 完成 / 打开 App
        val b1 = bigBtn("⏱ 计时", true) { bigTimerAction() }
        val b2 = bigBtn("✓ 完成", false) { bigDone() }
        val b3 = bigBtn("↗ App", false) { openApp() }
        bigBtn1 = b1
        bigBtn2 = b2
        btns.setPadding(0, (6 * d).toInt(), 0, 0)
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
            setTextColor(ThemeKit.color(c, R.color.primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val pause = TextView(c).apply {
            text = "⏸"
            textSize = if (large) 13f else 12f
            gravity = Gravity.CENTER
            setTextColor(ThemeKit.color(c, R.color.primary))
            background = roundBg(if (ThemeKit.isNavy()) ThemeKit.color(c, R.color.panel2) else 0xFFF1F3F6.toInt(), 10f * d)
            setPadding(((if (large) 6 else 9) * d).toInt(), (3 * d).toInt(), ((if (large) 6 else 9) * d).toInt(), (3 * d).toInt())
        }
        val stop = TextView(c).apply {
            text = "■"
            textSize = if (large) 13f else 12f
            gravity = Gravity.CENTER
            setTextColor(ThemeKit.color(c, R.color.textDim))
            background = roundBg(if (ThemeKit.isNavy()) ThemeKit.color(c, R.color.panel2) else 0xFFF1F3F6.toInt(), 10f * d)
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
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    // 大面板：明显往上滑（竖着走）→ 认作「上滑收起」，别再把窗口往上拖
                    if (mode == MODE_BIG && !swipeUp && dy < -(26 * dd) && Math.abs(dy) > Math.abs(dx) * 1.4f) {
                        swipeUp = true
                        moved = true
                    }
                    if (swipeUp) return@lbl true
                    if (Math.abs(dx) > 8 || Math.abs(dy) > 8) moved = true
                    if (moved) {
                        p.x = winX + dx.toInt()
                        p.y = winY + dy.toInt()
                        runCatching { wm?.updateViewLayout(root, p) }
                    }
                }
                MotionEvent.ACTION_UP -> {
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
                (if (complete) "已完成 · " else "计时结束 · ") + "用时 " + T.fmtDurCn(ms),
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun tempTask(c: Context): Long {
        val st = Store.of(c)
        val day = T.dayStart(System.currentTimeMillis())
        st.findTempTask(day, "临时")?.let { return it.id }
        return runCatching {
            st.addTask(
                title = "临时",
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

    /** 大面板第一排的「临时计时」：无任务时也可开一条独立计时 */
    private fun bigTempTimer() {
        val c = appCtx ?: return
        val id = tempTask(c)
        if (id <= 0L) return
        val s = TimerMan.activeFor(c, id)
        when {
            s == null -> TimerMan.start(c, id, "临时")
            s.pausedAt > 0L -> TimerMan.resume(c, id)
            else -> TimerMan.pause(c, id)
        }
        renderTimer()
        render()
        onTimerChanged?.invoke()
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
        val st = store
        val tempId = if (st != null) st.findTempTask(T.dayStart(System.currentTimeMillis()), "临时")?.id ?: 0L else 0L
        val ts = if (tempId > 0L) TimerMan.activeFor(c, tempId) else null
        bigTempBtn?.text = when {
            ts == null -> "⏱ 临时计时"
            ts.pausedAt > 0L -> "▶ 继续临时计时"
            else -> "⏸ 暂停临时计时"
        }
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

        val pane = computeNowPane(plan, now, doneCount)
        val title = nowTitleText(pane.titles)
        val sub = pane.sub
        val tag = pane.tag

        curHasTask = pane.titles.isNotEmpty()
        curTaskId = pane.primaryId
        curTitle = pane.titles.firstOrNull() ?: ""

        tagView?.text = tag
        titleView?.text = title
        subView?.text = sub
        // 胶囊：计时任务 == 当前主任务（或没在计时）→ 保持原来那一行；
        // 计时的是别的任务 → 第一行显示「⏱ 计时任务」，第二行再显示「现在/接下来 · 当前任务」
        val timers = runCatching { TimerMan.list(c) }.getOrDefault(emptyList())
        val timer = timers.firstOrNull()
        // 同一时间多个任务：胶囊里用顿号并排列出，超长再截断
        val summary = if (pane.titles.size <= 1) (pane.titles.firstOrNull() ?: "")
        else pane.titles.joinToString("、")
        val shortTitle = if (summary.length > 10) summary.take(10) + "…" else summary
        if (timer != null && timer.taskId != curTaskId) {
            val tt = timer.title.ifBlank { "计时" }
            val tShort = if (tt.length > 10) tt.take(10) + "…" else tt
            pillBase = "⏱ $tShort"
            pillNowBase = "$tag · $shortTitle"
        } else {
            val timerPrefix = if (timer != null) "⏱ " else ""
            pillBase = timerPrefix + "$tag · $shortTitle"
            pillNowBase = ""
        }
        syncPillText()

        bigTag?.text = tag
        bigTitle?.text = title
        bigSub?.text = sub
        runCatching {
            val st2 = st.statsOfDay(day)
            val focusMin = (TimerMan.list(c).sumOf { it.elapsed() } + 0L) / 60000L
            bigStat?.text = "今天 完成 ${st2.second}/${st2.first} · 专注 ${T.fmtDurCn(st2.third)}" +
                if (focusMin > 0) "（另有 $focusMin 分在计时）" else ""
        }
        renderNext()
        renderTimer()
        renderSc()
        syncBigButtons()
        clampToScreen()
    }

    // ---------- 屏幕控制（原自律锁悬浮窗）并进来 ----------

    /** 把 pillBase / pillNowBase 同步到胶囊的三行文字上，内容变化时重新贴边 */
    private fun syncPillText() {
        pillMain?.text = pillBase
        pillNow?.let {
            if (pillNowBase.isEmpty()) {
                it.visibility = View.GONE
            } else {
                it.visibility = View.VISIBLE
                it.text = pillNowBase
            }
        }
        val key = pillBase + "\u0001" + pillNowBase
        if (lastPillMain != key) {
            lastPillMain = key
            snapPillAfterContentChange()
        }
    }

    /** 每秒刷新一次：剩余额度 / 锁定倒计时 / 睡眠时段 / 今日已用，显示在卡片、大面板和胶囊上 */
    private fun renderSc() {
        val c = appCtx ?: return
        val now = System.currentTimeMillis()
        val line = runCatching { ScFloat.status(c, now) }.getOrNull()
        val color = ThemeKit.color(c, if (line?.alert == true) R.color.warn else R.color.primary)
        val full = line?.text
        scView?.let {
            if (line == null) {
                it.visibility = View.GONE
            } else {
                it.visibility = View.VISIBLE
                it.text = full
                it.setTextColor(color)
            }
        }
        bigSc?.let {
            if (line == null) {
                it.visibility = View.GONE
            } else {
                it.visibility = View.VISIBLE
                it.text = full
                it.setTextColor(color)
            }
        }
        syncPillText()
        pillSc?.let {
            if (line == null) {
                it.visibility = View.GONE
            } else {
                it.visibility = View.VISIBLE
                it.text = line.text
                it.setTextColor(color)
            }
        }
        val scKey = line?.text ?: ""
        if (lastPillSc != scKey) {
            lastPillSc = scKey
            snapPillAfterContentChange()
        }
    }

    /** 长按屏幕控制那一行：快速隐藏 / 恢复 */
    private fun showScMenu() {
        showOverlayMenu(
            "屏幕控制",
            ScFloat.hideLabels().mapIndexed { i, label -> label to {
                ScFloat.hide(i)
                renderSc()
            } }
        )
    }

    /** 大面板第一排「关悬浮窗」：选定时长或直接关闭 */
    private fun showCloseMenu() {
        showOverlayMenu(
            "隐藏悬浮窗",
            listOf(
                "隐藏 30 分钟" to { hideFor(30 * 60_000L) },
                "隐藏 1 小时" to { hideFor(60 * 60_000L) },
                "直接隐藏" to { closeTemporarily() }
            )
        )
    }

    private fun showOverlayMenu(title: String, items: List<Pair<String, () -> Unit>>) {
        val c = appCtx ?: return
        ThemeKit.sync(c)
        val w = wm ?: return
        if (scPanel != null) return
        val d = c.resources.displayMetrics.density
        val rootBox = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0x66000000.toInt())
            gravity = Gravity.CENTER
            setOnClickListener { closeScPanel() }
        }
        val cardBox = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(if (ThemeKit.isNavy()) ThemeKit.color(c, R.color.panel) else 0xFFFFFFFF.toInt(), 18f * d)
            setPadding((18 * d).toInt(), (14 * d).toInt(), (18 * d).toInt(), (8 * d).toInt())
            setOnClickListener { }
        }
        cardBox.addView(TextView(c).apply {
            text = title
            textSize = 15f
            setTextColor(if (ThemeKit.isNavy()) ThemeKit.color(c, R.color.text) else 0xFF17181A.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        items.forEach { (label, action) ->
            cardBox.addView(TextView(c).apply {
                text = label
                textSize = 14f
                setTextColor(if (ThemeKit.isNavy()) ThemeKit.color(c, R.color.text) else 0xFF17181A.toInt())
                setPadding(0, (11 * d).toInt(), 0, (11 * d).toInt())
                setOnClickListener {
                    closeScPanel()
                    action()
                }
            })
        }
        rootBox.addView(cardBox, LinearLayout.LayoutParams(
            c.resources.displayMetrics.widthPixels - (56 * d).toInt(),
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        )
        runCatching {
            w.addView(rootBox, lp)
            scPanel = rootBox
        }.onFailure { scPanel = null }
    }

    private fun closeScPanel() {
        scPanel?.let {
            runCatching { wm?.removeView(it) }
        }
        scPanel = null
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
            .sortedWith(compareBy({ it.startMs }, { it.id }))
        if (plan.isEmpty()) {
            val tv = TextView(c).apply {
                text = "接下来没有安排"
                textSize = 10.5f
                setTextColor(ThemeKit.color(c, R.color.textDim))
            }
            box.addView(tv)
            return
        }
        // 接下来：同一开始时间的全部列出（最多 6 行，再多折叠成 +N 项）
        val s0 = plan.first().startMs!!
        val group = plan.filter { it.startMs == s0 }
        val show = group.take(6)
        show.forEachIndexed { i, t ->
            val tv = TextView(c).apply {
                text = (if (i == 0) "${T.fmtTime(t.startMs!!)}  " else "        ") + t.title
                textSize = 11f
                setTextColor(ThemeKit.color(c, R.color.text))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, (2 * c.resources.displayMetrics.density).toInt(), 0, 0)
            }
            box.addView(tv)
        }
        if (group.size > show.size) {
            box.addView(TextView(c).apply {
                text = "        +${group.size - show.size} 项同时开始"
                textSize = 10.5f
                setTextColor(ThemeKit.color(c, R.color.textDim))
                setPadding(0, (2 * c.resources.displayMetrics.density).toInt(), 0, 0)
            })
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
            it.background = roundBg(ThemeKit.color(c, R.color.panel), 16f * d * scale)
        }
        tagView?.textSize = 10f * scale
        titleView?.textSize = 15f * scale
        subView?.textSize = 11f * scale
        scView?.textSize = 11f * scale
        bigSc?.textSize = 12f * scale
        pillMain?.textSize = 11f * scale
        pillNow?.textSize = 10f * scale
        pillNow?.setPadding(0, (2 * d * scale).toInt(), 0, 0)
        pillSc?.textSize = 10f * scale
        pillSc?.setPadding(0, (2 * d * scale).toInt(), 0, 0)
        pill?.setPadding(
            (12 * d * scale).toInt(), (6 * d * scale).toInt(),
            (12 * d * scale).toInt(), (6 * d * scale).toInt()
        )
        pill?.background = roundBg(ThemeKit.color(c, R.color.panel), 14f * d * scale)
        applyPillWidth()
    }
}

/** 定时隐藏悬浮窗到点恢复 */
class FloatRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != FloatNow.ACTION_FLOAT_RESTORE) return
        runCatching { FloatNow.restoreAfterHide(context.applicationContext) }
    }
}
