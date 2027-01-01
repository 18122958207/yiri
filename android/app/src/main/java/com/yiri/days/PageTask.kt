package com.yiri.days

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import kotlin.math.abs

/**
 * 任务页（v3.17 全新）：一条任务就是一个本体，层级靠父子关系表达。
 * - 每条右边「待」= 生成一张今天的待办；「√」= 完成 / 取消完成（变灰）
 * - 长按一行进入拖动：上下移动换顺序，左右移动换层级
 * - 周期、分级都是任务的可选功能，不再有「分组任务」这一层
 */

/** 多级任务默认收起：只有被点开过的任务才展开（新增的子任务会自动展开父任务） */
internal val taskExpanded = HashSet<Long>()
/** 「已完成 N 项」折成一行；点开过的父任务记在这里 */
internal val taskDoneExpanded = HashSet<Long>()
internal fun taskIsExpanded(id: Long) = taskExpanded.contains(id)
internal val taskRowViews = LinkedHashMap<Long, View>()
internal val taskRowTasks = HashMap<Long, Task>()
internal val taskRowLevels = HashMap<Long, Int>()
internal val taskGroupViews = HashMap<Long, View>()

// 长按拖动：→ 指到哪里 — 任务之间 = 调顺序，任务里面 = 变成它的子任务
internal var taskDrag: Task? = null
internal var taskDragDownX = 0f
internal var taskDragDownY = 0f
internal var taskDragMoved = false
internal var taskDragGhost: TextView? = null
internal var taskDragHint: TextView? = null
internal var taskDragLine: View? = null
internal var taskDragHi: View? = null
internal var taskDragKind = 0          // 0 无 / 1 调顺序 / 2 变子任务 / 3 不可放
internal var taskDragTargetId = -1L
internal var taskDragInsertIndex = -1
internal var taskDragLevel = 0

// 滑任务条：从左到右 = 完成 / 取消完成；从右到左 = 移到今日待办
internal var taskSwipe: Task? = null
internal var taskSwipeView: View? = null
internal var taskSwipeStartX = 0f
internal var taskSwipeStartY = 0f
internal var taskSwipeDx = 0f
internal var taskSwipeActive = false
internal var taskSwipeHint: TextView? = null

/** 任务条：卡片白底由外层分组提供；这里只负责按子任务完成比例从左到右铺一层淡绿 */
internal class TaskRowView(ctx: Context) : LinearLayout(ctx) {
    var progress = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    /** 分组卡片的第一行 / 最后一行：绿色填充要跟着卡片圆角裁掉两个角 */
    var roundTop = false
    var roundBottom = false
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x6622A06B }
    private val clip = android.graphics.Path()
    private val rr = 14f * resources.displayMetrics.density

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        if (progress > 0f && width > 0 && height > 0) {
            val radii = floatArrayOf(
                if (roundTop) rr else 0f, if (roundTop) rr else 0f,
                if (roundTop) rr else 0f, if (roundTop) rr else 0f,
                if (roundBottom) rr else 0f, if (roundBottom) rr else 0f,
                if (roundBottom) rr else 0f, if (roundBottom) rr else 0f
            )
            clip.reset()
            clip.addRoundRect(android.graphics.RectF(0f, 0f, width * progress, height.toFloat()), radii, android.graphics.Path.Direction.CW)
            val save = canvas.save()
            canvas.clipPath(clip)
            canvas.drawPaint(fill)
            canvas.restoreToCount(save)
        }
    }
}

// ---------------------------------------------------------------- 列表

internal fun MainActivity.refreshTaskPage() {
    val box = findViewById<LinearLayout>(R.id.taskList) ?: return
    box.removeAllViews()
    taskRowViews.clear()
    taskRowTasks.clear()
    taskRowLevels.clear()
    taskGroupViews.clear()

    val bodies = store.bodiesOrdered()
    val byParent = bodies.groupBy { it.parentId }
    val order = compareBy<Task>({ it.done }, { it.ord }, { it.createdMs })

    val cols = Array(2) { LinearLayout(this).apply { orientation = LinearLayout.VERTICAL } }
    val wrap = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP }
    wrap.addView(cols[0], LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = p(4) })
    wrap.addView(cols[1], LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = p(4) })
    box.addView(wrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    fun countRows(id: Long): Int {
        if (!taskIsExpanded(id)) return 1
        val kids = byParent[id] ?: emptyList()
        if (kids.isEmpty()) return 1
        var n = 1
        kids.filter { !it.done }.forEach { n += countRows(it.id) }
        val done = kids.filter { it.done }
        n += if (done.size > 2 && !taskDoneExpanded.contains(id)) 1
        else done.sumOf { countRows(it.id) } + if (done.size > 2) 1 else 0
        return n
    }

    // 一棵树（根任务 + 展开的子任务）放在同一张卡片框里
    fun addRows(t: Task, level: Int, group: LinearLayout) {
        val all = byParent[t.id] ?: emptyList()
        val kids = all.sortedWith(order)
        if (group.childCount > 0) {
            group.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = p(10) }
                setBackgroundColor(ContextCompat.getColor(this@refreshTaskPage, R.color.line))
            })
        }
        val row = taskRow(t, level, kids.isNotEmpty())
        group.addView(row)
        taskRowViews[t.id] = row
        taskRowTasks[t.id] = t
        taskRowLevels[t.id] = level
        if (kids.isEmpty() || !taskIsExpanded(t.id)) return
        // 未完成的子任务照常摊开；已完成的超过两条就先折成一行，点开再看
        kids.filter { !it.done }.forEach { addRows(it, level + 1, group) }
        val done = kids.filter { it.done }
        if (done.isEmpty()) return
        val open = taskDoneExpanded.contains(t.id)
        if (done.size > 2 && !open) {
            group.addView(doneGroupRow(t.id, done.size, false, level + 1))
        } else {
            done.forEach { addRows(it, level + 1, group) }
            if (done.size > 2) group.addView(doneGroupRow(t.id, done.size, true, level + 1))
        }
    }

    fun addGroup(root: Task, col: LinearLayout) {
        val group = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@refreshTaskPage, R.drawable.bg_card)
            clipToOutline = true
        }
        val glp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        glp.topMargin = p(3)
        glp.bottomMargin = p(3)
        group.layoutParams = glp
        col.addView(group)
        taskGroupViews[root.id] = group
        addRows(root, 0, group)
        // 第一行 / 最后一行标上圆角，绿色进度填充好跟着卡片圆角裁切
        val rowKids = (0 until group.childCount).map { group.getChildAt(it) }.filterIsInstance<TaskRowView>()
        if (rowKids.isNotEmpty()) {
            rowKids.first().roundTop = true
            rowKids.last().roundBottom = true
        }
    }

    // 两列按「先左列、后右列」的顺序连续分：整行数尽量对半，拖动落位时列里的上下顺序和全局顺序一致
    val roots = (byParent[0L] ?: emptyList()).sortedWith(order)
    val sizes = roots.map { countRows(it.id) }
    val totalRows = sizes.sum()
    var split = roots.size
    var bestMax = totalRows
    var prefix = 0
    for (i in 0 until roots.size) {
        prefix += sizes[i]
        val m = maxOf(prefix, totalRows - prefix)
        if (m < bestMax) {
            bestMax = m
            split = i + 1
        }
    }
    roots.forEachIndexed { i, root -> addGroup(root, cols[if (i < split) 0 else 1]) }

    findViewById<TextView>(R.id.tvTaskEmpty).visibility =
        if (bodies.isEmpty()) View.VISIBLE else View.GONE
    findViewById<TextView>(R.id.tvTreeSub).text =
        if (bodies.isEmpty()) "点右下角 ＋ 新建；任务条右侧 ＋ 加子任务"
        else "${bodies.count { !it.done }} 项未完成 · 已标记 ${bodies.count { it.marked }} 项 · 点任务看详情 · 右滑标记 · 左滑待办 · 长按拖动"
}

/** 「已完成 3 项」折成一行（层叠的小横线提示好几条收在一块），点一下展开 / 再点收起 */
private fun MainActivity.doneGroupRow(parentId: Long, n: Int, open: Boolean, level: Int): View {
    val dim = ContextCompat.getColor(this, R.color.textDim)
    val green = ContextCompat.getColor(this, R.color.doneGreen)
    val row = LinearLayout(this)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(p(2) + p(8) * level.coerceAtMost(5) + p(28), p(5), p(10), p(5))

    val stack = LinearLayout(this)
    stack.orientation = LinearLayout.VERTICAL
    stack.gravity = Gravity.CENTER
    stack.layoutParams = LinearLayout.LayoutParams(p(16), ViewGroup.LayoutParams.WRAP_CONTENT)
    listOf(11, 16, 11).forEachIndexed { i, w ->
        stack.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(p(w), p(2)).apply { topMargin = if (i == 0) 0 else p(1) }
            setBackgroundColor(if (i == 1) green else dim)
            alpha = if (i == 1) 0.85f else 0.4f
        })
    }
    row.addView(stack)

    row.addView(TextView(this).apply {
        text = if (open) "  收起这 $n 项" else "  已完成 $n 项"
        textSize = 11.5f
        setTextColor(if (open) dim else green)
        maxLines = 1
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    row.addView(TextView(this).apply {
        text = if (open) "▾" else "▸"
        textSize = 12f
        gravity = Gravity.CENTER
        setTextColor(dim)
        layoutParams = LinearLayout.LayoutParams(p(20), p(22))
    })
    row.setOnClickListener {
        if (taskDoneExpanded.contains(parentId)) taskDoneExpanded.remove(parentId) else taskDoneExpanded.add(parentId)
        refreshTaskPage()
    }
    return row
}

/** 子任务进度比例：有子任务按叶子算（已标记或已完成的叶子 / 全部叶子），叶子任务自己标记或完成算 1 */
internal fun MainActivity.taskProgress(t: Task): Float {
    if (t.done) return 1f
    val kids = store.childrenOf(t.id)
    if (kids.isEmpty()) return if (t.marked) 1f else 0f
    fun stat(x: Task): IntArray {
        val c = store.childrenOf(x.id)
        if (c.isEmpty()) return intArrayOf(if (x.done || x.marked) 1 else 0, 1)
        val out = intArrayOf(0, 0)
        c.forEach { s -> val q = stat(s); out[0] += q[0]; out[1] += q[1] }
        return out
    }
    var d = 0
    var n = 0
    kids.forEach { val q = stat(it); d += q[0]; n += q[1] }
    return if (n <= 0) 0f else d.toFloat() / n
}

private fun MainActivity.taskRow(t: Task, level: Int, hasKids: Boolean): View {
    val accent = Prefs.accentColor(this)
    val dim = ContextCompat.getColor(this, R.color.textDim)
    val text = ContextCompat.getColor(this, R.color.text)

    val row = TaskRowView(this)
    row.progress = taskProgress(t)
    row.setPadding(p(2) + p(8) * level.coerceAtMost(5), p(6), p(5), p(6))

    // 左侧折叠箭头：符号和可点区域都加大（28 × 36dp）
    val arrow = TextView(this)
    arrow.tag = "arrow"
    arrow.textSize = 15f
    arrow.gravity = Gravity.CENTER
    arrow.setTextColor(if (hasKids) accent else dim)
    arrow.text = if (!hasKids) "" else if (taskIsExpanded(t.id)) "▼" else "▶"
    arrow.layoutParams = LinearLayout.LayoutParams(p(28), p(36))
    if (hasKids) arrow.setOnClickListener {
        if (taskIsExpanded(t.id)) taskExpanded.remove(t.id) else taskExpanded.add(t.id)
        refreshTaskPage()
    }
    row.addView(arrow)

    // 标题（不再显示安排状态 / 子任务进度那行小字）
    val title = TextView(this)
    title.text = t.title
    title.textSize = 13f
    title.setTextColor(if (t.done) dim else text)
    title.typeface = Typeface.DEFAULT_BOLD
    if (t.done) title.paintFlags = title.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
    title.maxLines = 3
    title.ellipsize = android.text.TextUtils.TruncateAt.END
    title.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    row.addView(title)

    fun sideBtn(label: String, size: Float, color: Int, tagName: String): TextView {
        val tv = TextView(this)
        tv.text = label
        tv.tag = tagName
        tv.textSize = size
        tv.gravity = Gravity.CENTER
        tv.setTextColor(color)
        tv.background = ContextCompat.getDrawable(this, R.drawable.bg_chip)
        val lp = LinearLayout.LayoutParams(p(26), p(26))
        lp.marginStart = p(3)
        tv.layoutParams = lp
        return tv
    }

    // 已标记的小徽标（不占副标题，也不上时间轴）
    val badge = sideBtn("标", 11f, 0xFF15945F.toInt(), "mark")
    badge.typeface = Typeface.DEFAULT_BOLD
    badge.visibility = if (t.marked) View.VISIBLE else View.GONE
    row.addView(badge)

    // 右侧只剩「+」：标记/取消标记 = 从左到右滑，待办 = 从右到左滑
    val btnAddSub = sideBtn("+", 16f, accent, "plus")
    btnAddSub.typeface = Typeface.DEFAULT_BOLD
    btnAddSub.setOnClickListener {
        taskExpanded.add(t.id)
        showTaskEditor(null, t.id)
    }
    row.addView(btnAddSub)

    row.setOnClickListener { taskRowMenu(t) }
    return row
}

/** 一行下面那行灰字：周期规则 + 现在待办落在哪 */
internal fun MainActivity.bodySubText(t: Task): String {
    val parts = ArrayList<String>()
    if (t.done) parts.add("已完成")
    if (t.cycle > 0) {
        parts.add(cycleLabel(t))
        parts.add(
            when (t.cycInto) {
                2 -> "自由待办"
                else -> if (t.bodyTime >= 0) "时间轴 " + clockText(t.bodyTime) else "今日待办"
            }
        )
        if (bodyDoneInPeriod(t)) parts.add("本轮已完成")
    } else {
        val today = T.dayStart(System.currentTimeMillis())
        val inst = store.instanceOfDay(t.id, today)
        val free = store.pendingTasks(today).any { it.originId == t.id }
        parts.add(
            when {
                inst != null && inst.startMs != null -> "已排 " + T.fmtTime(inst.startMs)
                inst != null -> "今日待办"
                free -> "自由待办"
                else -> "未安排"
            }
        )
    }
    if (store.childrenOf(t.id).isNotEmpty()) parts.add("子 " + store.childrenOf(t.id).count { !it.done } + "/" + store.childrenOf(t.id).size)
    return parts.joinToString(" · ")
}

internal fun MainActivity.cycleLabel(t: Task): String = when (t.cycle) {
    1 -> "每天"
    2 -> "每周" + (t.cycleDays ?: "").split(",").filter { it.isNotBlank() }
        .mapNotNull { it.trim().toIntOrNull() }
        .sorted().joinToString("") { WEEK_CN.getOrElse(it - 1) { "" } }
    3 -> "每 ${t.cycleN} 天"
    4 -> "完成后 ${t.cycleN} 天"
    else -> ""
}

private val WEEK_CN = arrayOf("一", "二", "三", "四", "五", "六", "日")

/** 分钟数 → HH:mm，只用于显示 */
internal fun MainActivity.clockText(min: Int): String =
    T.fmtTime(T.at(T.dayStart(System.currentTimeMillis()), min))

/** 周期任务「这一轮算不算做完了」，只影响显示，下一轮自动恢复 */
internal fun MainActivity.bodyDoneInPeriod(t: Task): Boolean {
    if (t.cycle <= 0 || t.lastDoneMs <= 0) return false
    val last = T.dayStart(t.lastDoneMs)
    val today = T.dayStart(System.currentTimeMillis())
    return when (t.cycle) {
        1 -> last >= today
        2 -> {
            val dow = T.dateOf(today).dayOfWeek.value // 1=周一
            val monday = T.addDays(today, -(dow - 1).toLong())
            last >= monday
        }
        3 -> (today - last) / T.DAY < t.cycleN.coerceAtLeast(1)
        4 -> true
        else -> false
    }
}

// ---------------------------------------------------------------- 行操作

/** 周期任务下一次出现的日子（今天起算；本轮已完成就从明天算） */
internal fun MainActivity.cycleNextDay(t: Task): Long? {
    if (t.cycle <= 0) return null
    val today = T.dayStart(System.currentTimeMillis())
    var d = if (bodyDoneInPeriod(t)) T.addDays(today, 1) else today
    var i = 0
    while (i < 400) {
        if (runCatching { store.cycleDue(t, d) }.getOrDefault(false)) return d
        d = T.addDays(d, 1)
        i++
    }
    return null
}

/** 「下一次」的说法：今天 / 明天 / N 天后（12月27日 周六） */
internal fun MainActivity.cycleNextText(t: Task): String {
    val d = cycleNextDay(t) ?: return "不再重复"
    val diff = (d - T.dayStart(System.currentTimeMillis())) / T.DAY
    val w = when (diff) {
        0L -> "今天"
        1L -> "明天"
        2L -> "后天"
        else -> "$diff 天后"
    }
    return "$w（${T.fmtDateOnly(d)} ${T.weekday(d)}）"
}

/**
 * 点任务条弹出的信息框：和待办 / 一日时间轴点任务是同一种框（信息 + 一排按钮）。
 * 周期任务在这里写清规则、下一次几天后、每次落在哪里。
 */
internal fun MainActivity.taskRowMenu(t: Task) {
    val latest = store.getTask(t.id) ?: t
    val doneNow = if (latest.cycle > 0) bodyDoneInPeriod(latest) else latest.done
    val today = T.dayStart(System.currentTimeMillis())
    val dp = { v: Float -> Ui.dp(this, v).toInt() }
    val dim = ContextCompat.getColor(this, R.color.textDim)
    val accent = Prefs.accentColor(this)

    val box = LinearLayout(this)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(dp(18f), dp(2f), dp(18f), 0)

    fun info(value: String, color: Int = dim, bold: Boolean = false): TextView {
        val tv = TextView(this)
        tv.text = value
        tv.textSize = 13f
        tv.setTextColor(color)
        if (bold) tv.typeface = Typeface.DEFAULT_BOLD
        tv.setLineSpacing(dp(3f).toFloat(), 1f)
        tv.setPadding(0, dp(3f), 0, 0)
        box.addView(tv)
        return tv
    }

    // 状态
    val state = when {
        latest.done -> "已完成"
        latest.cycle > 0 && doneNow -> "本轮已完成（下一轮会自动恢复）"
        latest.marked -> "已标记（标记不上时间轴、不算完成）"
        else -> "未完成"
    }
    info("状态：$state" + if (latest.flag == 1 && !latest.done) " · 逾期未完成" else "")

    // 层级（子任务才有）：只写上级，标题本身就是它自己
    if (latest.parentId != 0L) {
        val parent = store.getTask(latest.parentId)
        info("所在层级：" + (parent?.let { runCatching { pathTitle(it) }.getOrDefault(it.title) } ?: "上级任务"))
    }

    // 周期：规则 + 下一次 + 落在哪
    if (latest.cycle > 0) {
        info("周期：${cycleLabel(latest)}", accent, true)
        info("下一次：${cycleNextText(latest)}", accent, true)
        val into = when {
            latest.bodyTime >= 0 -> "时间轴 " + clockText(latest.bodyTime)
            latest.cycInto == 2 -> "自由待办"
            else -> "今日待办"
        }
        val left = store.instancesOf(latest.id).count { !it.done }
        info("每次出现在：$into" + if (left > 0) " · 现在还有 $left 条没做完" else "")
        if (latest.lastDoneMs > 0) {
            info("上一次完成：${T.fmtDate(latest.lastDoneMs)} ${T.fmtTime(latest.lastDoneMs)}")
        }
    } else {
        val inst = store.instanceOfDay(latest.id, today)
        val free = store.pendingTasks(today).any { it.originId == latest.id }
        val where = when {
            inst?.startMs != null -> "今天已排 " + T.fmtTime(inst.startMs) + "–" +
                T.fmtTime(inst.startMs + latest.durMin.toLong() * 60000)
            inst != null -> "今日待办"
            free -> "自由区"
            else -> "还没安排"
        }
        info("安排：$where")
    }

    // 子任务概况
    val kids = store.childrenOf(latest.id)
    if (kids.isNotEmpty()) {
        var d = 0
        var n = 0
        fun stat(x: Task) {
            val c = store.childrenOf(x.id)
            if (c.isEmpty()) {
                n++
                if (x.done || x.marked) d++
            } else c.forEach { stat(it) }
        }
        kids.forEach { stat(it) }
        info("子任务：$n 条，完成 $d/$n")
    }

    info("优先级：" + Ui.prioLabel(latest.prio) +
        (latest.tag?.trim()?.takeIf { it.isNotEmpty() }?.let { " · 标签 #$it" } ?: ""))
    if (!latest.note.isNullOrBlank()) info("备注：" + latest.note)

    // 按钮：跟时间轴那块一样，一排排圆角按钮
    var dlgRef: AlertDialog? = null
    fun btnRow(vararg defs: Triple<String, Boolean, Boolean>): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, dp(8f), 0, 0)
        defs.forEach { (label, primary, danger) ->
            val tv = TextView(this)
            tv.text = label
            tv.textSize = 12.5f
            tv.gravity = Gravity.CENTER
            tv.setPadding(0, dp(9f), 0, dp(9f))
            tv.setTextColor(
                when {
                    primary -> Color.WHITE
                    danger -> ContextCompat.getColor(this, R.color.warn)
                    else -> accent
                }
            )
            tv.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(
                    when {
                        primary -> accent
                        danger -> ContextCompat.getColor(this@taskRowMenu, R.color.warnSoft)
                        else -> ContextCompat.getColor(this@taskRowMenu, R.color.primarySoft)
                    }
                )
            }
            tv.setOnClickListener {
                dlgRef?.dismiss()
                when (label) {
                    "修改任务" -> showTaskEditor(latest)
                    "加子任务" -> {
                        taskExpanded.add(latest.id)
                        showTaskEditor(null, latest.id)
                    }
                    "安排到今天" -> pushBodyToToday(latest, silent = false)
                    "放到时间轴" -> pickTimeForBody(latest)
                    "完成", "取消完成" -> {
                        if (latest.cycle > 0 || latest.done) toggleBodyDone(latest)
                        else AlertDialog.Builder(this)
                            .setTitle("确认完成")
                            .setMessage(pathTitle(latest) + "\n\n完成后可以马上撤销。")
                            .setPositiveButton("完成") { _, _ -> toggleBodyDone(latest) }
                            .setNegativeButton("取消", null)
                            .show()
                    }
                    "统计" -> openTaskStats(latest.title)
                    "删除" -> deleteBodyAsk(latest)
                }
            }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginEnd = dp(6f)
            row.addView(tv, lp)
        }
        box.addView(row)
        return row
    }

    btnRow(
        Triple("修改任务", false, false),
        Triple("加子任务", false, false),
        Triple("安排到今天", false, false),
        Triple("放到时间轴", false, false)
    )
    btnRow(
        Triple(if (doneNow) "取消完成" else "完成", true, false),
        Triple("统计", false, false),
        Triple("删除", false, true)
    )

    val dlg = AlertDialog.Builder(this)
        .setTitle(latest.title)
        .setView(box)
        .setNegativeButton("关闭", null)
        .create()
    dlgRef = dlg
    dlg.show()
}

/** 「待」：给它排一张今天的待办（有固定时间就落时间轴，否则进今日待办 / 自由待办） */
internal fun MainActivity.pushBodyToToday(t: Task, silent: Boolean = true) {
    val today = T.dayStart(System.currentTimeMillis())
    val start = if (t.bodyTime >= 0) T.at(today, t.bodyTime) else null
    if (t.bodyTime < 0 && t.cycInto == 2) {
        store.ensureInstance(t, 0L, null, 2)
    } else {
        store.ensureInstance(t, today, start, 1)
    }
    if (!silent) Toast.makeText(this, "「${t.title}」今天要做", Toast.LENGTH_SHORT).show()
    refresh()
    syncChanged()
}

internal fun MainActivity.pickTimeForBody(t: Task) {
    val today = T.dayStart(System.currentTimeMillis())
    Pickers.dateTime(this, if (t.bodyTime >= 0) T.at(today, t.bodyTime) else System.currentTimeMillis()) { ms ->
        store.ensureInstance(t, T.dayStart(ms), ms, 0)
        store.updateBody(t.id, t.title, t.note, t.prio, t.quad, t.cycle, t.cycleDays, t.cycleN, T.minutesOf(ms), t.cycInto)
        refresh()
        syncChanged()
    }
}

/** 「√」：完成变灰，再点恢复；周期任务只标本轮完成 */
internal fun MainActivity.toggleBodyDone(t: Task) {
    val today = T.dayStart(System.currentTimeMillis())
    val now = System.currentTimeMillis()
    if (t.cycle > 0) {
        val doneNow = bodyDoneInPeriod(t)
        store.writeRaw(
            "UPDATE tasks SET last_done_ms = ?, updated_ms = ? WHERE _id = ?",
            arrayOf((if (doneNow) 0L else now).toString(), now.toString(), t.id.toString())
        )
        val inst = store.instanceOfDay(t.id, today)
        if (inst != null) store.setDone(inst.id, !doneNow, inst.title, syncBody = false)
        if (doneNow) store.ensureInstance(t, today, null, t.cycInto)
        else store.recordBodyDoneOnce(t.id, t.title, today)
    } else {
        val target = !t.done
        store.setDoneCascade(t.id, target, true)
        val inst = store.instanceOfDay(t.id, today)
        if (inst != null && inst.done != target) store.setDone(inst.id, target, inst.title, syncBody = false)
        if (target) store.recordBodyDoneOnce(t.id, t.title, today)
    }
    refresh()
    Remind.scheduleAll(this, store)
    syncChanged()
    Toast.makeText(
        this,
        if (t.cycle > 0) "「${t.title}」本轮" + (if (bodyDoneInPeriod(store.getTask(t.id) ?: t)) "完成" else "恢复未完成")
        else "「${t.title}」" + (if (t.done) "恢复未完成" else "已完成"),
        Toast.LENGTH_SHORT
    ).show()
}

/** 右滑任务条：标记 / 取消标记本体（连同子任务一起），不写完成状态、不进一日时间轴 */
internal fun MainActivity.toggleBodyMarked(t: Task) {
    val latest = store.getTask(t.id) ?: t
    val target = !latest.marked
    val n = store.setMarked(latest.id, target, true)
    refresh()
    syncChanged()
    val sub = (n - 1).coerceAtLeast(0)
    val tail = if (sub > 0) "（含 $sub 个子任务）" else ""
    Toast.makeText(
        this,
        (if (target) "已标记「${latest.title}」" else "已取消标记「${latest.title}」") + tail,
        Toast.LENGTH_SHORT
    ).show()
}

internal fun MainActivity.deleteBodyAsk(t: Task) {
    val hasInst = store.instancesOf(t.id).isNotEmpty()
    if (!hasInst) {
        AlertDialog.Builder(this)
            .setTitle("删除任务")
            .setMessage("「${t.title}」将被删除，子任务一起删掉。")
            .setPositiveButton("删除") { _, _ ->
                pushUndo("已删除") { store.restoreSnapshot(t) }
                store.deleteBody(t, false)
                refresh()
                syncChanged()
            }
            .setNegativeButton("取消", null)
            .show()
        return
    }
    AlertDialog.Builder(this)
        .setTitle("删除任务")
        .setMessage("「${t.title}」下面还挂着待办，要一起删掉吗？")
        .setPositiveButton("本体和待办一起删") { _, _ ->
            pushUndo("已删除") { store.restoreSnapshot(t) }
            store.deleteBody(t, false)
            refresh()
            syncChanged()
        }
        .setNeutralButton("只删本体") { _, _ ->
            pushUndo("已删除") { store.restoreSnapshot(t) }
            store.deleteBody(t, true)
            refresh()
            syncChanged()
        }
        .setNegativeButton("取消", null)
        .show()
}

// ---------------------------------------------------------------- 长按拖动（→ 指落点）

private data class TaskRowHit(
    val id: Long, val task: Task, val view: View,
    val l: Int, val t: Int, val r: Int, val b: Int
)

private fun MainActivity.taskRowHits(): List<TaskRowHit> {
    val out = ArrayList<TaskRowHit>()
    val loc = IntArray(2)
    for ((id, v) in taskRowViews) {
        if (v.width <= 0 || v.height <= 0 || v.visibility != View.VISIBLE) continue
        v.getLocationOnScreen(loc)
        val tk = taskRowTasks[id] ?: continue
        out.add(TaskRowHit(id, tk, v, loc[0], loc[1], loc[0] + v.width, loc[1] + v.height))
    }
    return out
}

internal fun MainActivity.taskRowAt(rawX: Float, rawY: Float): Task? {
    for (h in taskRowHits()) {
        if (rawX >= h.l && rawX <= h.r && rawY >= h.t && rawY <= h.b) return h.task
    }
    return null
}

private fun MainActivity.rootOffset(): IntArray {
    val l = IntArray(2)
    findViewById<View>(R.id.root).getLocationOnScreen(l)
    return l
}

internal fun MainActivity.ensureTaskDragViews() {
    val root = findViewById<ViewGroup>(R.id.root)
    if (taskDragGhost == null) {
        val g = TextView(this).apply {
            text = "→"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Prefs.accentColor(this@ensureTaskDragViews))
            setPadding(p(10), p(2), p(10), p(4))
            background = ContextCompat.getDrawable(this@ensureTaskDragViews, R.drawable.bg_card)
            elevation = p(10).toFloat()
            visibility = View.GONE
        }
        root.addView(g, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        taskDragGhost = g
    }
    if (taskDragHint == null) {
        val h = TextView(this).apply {
            textSize = 10.5f
            setTextColor(ContextCompat.getColor(this@ensureTaskDragViews, R.color.floatText))
            setPadding(p(10), p(5), p(10), p(5))
            background = ContextCompat.getDrawable(this@ensureTaskDragViews, R.drawable.bg_float)
            elevation = p(12).toFloat()
            visibility = View.GONE
        }
        root.addView(h, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        taskDragHint = h
    }
    if (taskDragLine == null) {
        val ln = View(this).apply {
            setBackgroundColor(Prefs.accentColor(this@ensureTaskDragViews))
            elevation = p(8).toFloat()
            visibility = View.GONE
        }
        root.addView(ln, ViewGroup.LayoutParams(p(100), p(3)))
        taskDragLine = ln
    }
}

private fun MainActivity.measureOnce(v: View) {
    v.measure(
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
    )
}

private fun MainActivity.placeDragHint(x: Float, y: Float, o: IntArray) {
    val hint = taskDragHint ?: return
    measureOnce(hint)
    val hw = hint.measuredWidth
    val rootW = findViewById<View>(R.id.root).width
    val maxTx = (rootW - hw - p(6)).toFloat().coerceAtLeast(p(6).toFloat())
    hint.translationX = (x - o[0] - hw / 2f).coerceIn(p(6).toFloat(), maxTx)
    hint.translationY = y - o[1] + p(26).toFloat()
}

internal fun MainActivity.beginTaskDrag(t: Task, x: Float, y: Float) {
    taskDrag = t
    taskDragDownX = x
    taskDragDownY = y
    taskDragMoved = false
    taskDragKind = 0
    taskDragTargetId = -1L
    taskDragInsertIndex = -1
    taskDragLevel = 0
    // 一旦开始长按拖动，取消滑动勾选的候选
    taskSwipe = null
    taskSwipeView = null
    taskSwipeActive = false

    ensureTaskDragViews()
    val o = rootOffset()
    taskDragGhost?.let { g ->
        g.visibility = View.VISIBLE
        measureOnce(g)
        g.translationX = x - o[0] - g.measuredWidth / 2f
        g.translationY = y - o[1] - g.measuredHeight / 2f
    }
    taskDragHint?.let { h ->
        h.text = "拖到任务之间排序 · 拖进任务内变子任务"
        h.visibility = View.VISIBLE
        placeDragHint(x, y, o)
    }
    taskDragLine?.visibility = View.GONE
    taskDragHi?.background = null
    taskDragHi = null
    runCatching { findViewById<ViewGroup>(R.id.svTask).requestDisallowInterceptTouchEvent(true) }
}

internal fun MainActivity.moveTaskDrag(x: Float, y: Float) {
    val t = taskDrag ?: return
    if (abs(x - taskDragDownX) > p(4) || abs(y - taskDragDownY) > p(4)) taskDragMoved = true
    val o = rootOffset()
    taskDragGhost?.let { g ->
        g.translationX = x - o[0] - g.measuredWidth / 2f
        g.translationY = y - o[1] - g.measuredHeight / 2f
    }
    // 靠边自动滚
    val sv = findViewById<ScrollView>(R.id.svTask)
    if (sv != null) {
        val loc = IntArray(2)
        sv.getLocationOnScreen(loc)
        val edge = p(56)
        when {
            y < loc[1] + edge -> sv.scrollBy(0, -p(8))
            y > loc[1] + sv.height - edge -> sv.scrollBy(0, p(8))
        }
    }

    val hits = taskRowHits()
    val all = store.bodiesOrdered()
    val flat = store.flattenBodies(all)
    val subIds = subtreeIdsOf(t.id, all)
    val rest = flat.filter { it.first.id !in subIds }

    // 手指在哪一列
    val colLefts = hits.map { it.l }.distinct().sorted()
    var chosen: List<TaskRowHit> = emptyList()
    if (hits.isNotEmpty()) {
        var bestCol = colLefts.first()
        var bestD = Float.MAX_VALUE
        for (cl in colLefts) {
            val inCol = hits.filter { it.l == cl }
            val x0 = inCol.minOf { it.l }.toFloat()
            val x1 = inCol.maxOf { it.r }.toFloat()
            val d = when {
                x < x0 -> x0 - x
                x > x1 -> x - x1
                else -> 0f
            }
            if (d < bestD) {
                bestD = d
                bestCol = cl
            }
        }
        chosen = hits.filter { it.l == bestCol }.sortedBy { it.t }
    }

    var kind = 3
    var targetId = -1L
    var insertIdx = -1
    var newLevel = 0
    var hintText = "拖到任务之间排序 · 拖进任务内变子任务"
    var gapY = -1f
    var gapX0 = 0
    var gapX1 = 0
    var hiView: View? = null

    // → 落在某一行范围内 = 变成该任务的子任务（自己或自己的子孙不能放）
    val inside = chosen.firstOrNull { y >= it.t + p(1) && y <= it.b - p(1) }
    if (inside != null) {
        if (inside.id == t.id || subIds.contains(inside.id)) {
            kind = 3
            hintText = "不能放到自己或子任务里面"
        } else {
            val lv = taskRowLevels[inside.id] ?: 0
            val i = rest.indexOfFirst { it.first.id == inside.id }
            if (i >= 0) {
                var j = i + 1
                while (j < rest.size && rest[j].second > lv) j++
                kind = 2
                targetId = inside.id
                insertIdx = j
                newLevel = lv + 1
                hintText = "松手：成为「${inside.task.title}」的子任务"
                hiView = inside.view
            }
        }
    } else if (chosen.isNotEmpty()) {
        // 在两个任务之间 / 最上面 / 最下面 = 调整顺序
        var before: TaskRowHit? = null
        var aboveLast: TaskRowHit? = null
        for (h in chosen) {
            if (y < h.t) {
                before = h
                break
            }
            aboveLast = h
        }
        if (before != null) {
            val lv = taskRowLevels[before.id] ?: 0
            val i = rest.indexOfFirst { it.first.id == before.id }
            if (i >= 0) {
                kind = 1
                targetId = before.id
                insertIdx = i
                newLevel = lv
                hintText = "松手：排到「${before.task.title}」前面"
                gapY = before.t - p(2).toFloat()
                gapX0 = before.l
                gapX1 = before.r
            }
        } else if (aboveLast != null) {
            val rootId = rootOfTask(aboveLast.id)
            val lv = taskRowLevels[rootId] ?: 0
            val i = rest.indexOfFirst { it.first.id == rootId }
            if (i >= 0) {
                var j = i + 1
                while (j < rest.size && rest[j].second > lv) j++
                kind = 1
                targetId = rootId
                insertIdx = j
                newLevel = lv
                hintText = "松手：放到「${aboveLast.task.title}」后面"
                gapY = aboveLast.b + p(1).toFloat()
                gapX0 = aboveLast.l
                gapX1 = aboveLast.r
            }
        }
    }

    taskDragKind = kind
    taskDragTargetId = targetId
    taskDragInsertIndex = insertIdx
    taskDragLevel = newLevel

    // 高亮（变子任务时框住目标行）/ 插入线（调顺序时画在两行之间）
    if (taskDragHi !== hiView) {
        taskDragHi?.background = null
        taskDragHi = hiView
        hiView?.background = ContextCompat.getDrawable(this, R.drawable.bg_chip_sel)
    }
    val line = taskDragLine
    if (line != null) {
        if (kind == 1 && gapY >= 0f) {
            line.visibility = View.VISIBLE
            val lp = line.layoutParams
            lp.width = (gapX1 - gapX0).coerceAtLeast(p(40))
            lp.height = p(3)
            line.layoutParams = lp
            line.translationX = (gapX0 - o[0]).toFloat()
            line.translationY = gapY - o[1]
        } else {
            line.visibility = View.GONE
        }
    }
    taskDragHint?.text = hintText
    placeDragHint(x, y, o)
}

internal fun MainActivity.endTaskDrag(x: Float, y: Float) {
    val t = taskDrag ?: return
    if (!taskDragMoved) {
        clearTaskDrag()
        return
    }
    val kind = taskDragKind
    val idx = taskDragInsertIndex
    val lv = taskDragLevel
    clearTaskDrag()
    if ((kind == 1 || kind == 2) && idx >= 0) applyTaskMove(t, idx, lv)
}

internal fun MainActivity.cancelTaskDrag() = clearTaskDrag()

private fun MainActivity.clearTaskDrag() {
    taskDrag = null
    taskDragKind = 0
    taskDragTargetId = -1L
    taskDragInsertIndex = -1
    taskDragLevel = 0
    taskDragGhost?.visibility = View.GONE
    taskDragHint?.visibility = View.GONE
    taskDragLine?.visibility = View.GONE
    taskDragHi?.background = null
    taskDragHi = null
    taskSwipeHint?.visibility = View.GONE
    runCatching { findViewById<ViewGroup>(R.id.svTask).requestDisallowInterceptTouchEvent(false) }
}

private fun MainActivity.rootOfTask(id: Long): Long {
    var cur = id
    var guard = 0
    while (guard++ < 64) {
        val c = store.getTask(cur) ?: return cur
        if (c.parentId == 0L) return c.id
        cur = c.parentId
    }
    return cur
}

private fun subtreeIdsOf(rootId: Long, all: List<Task>): HashSet<Long> {
    val out = HashSet<Long>()
    fun rec(id: Long) {
        if (!out.add(id)) return
        all.filter { it.parentId == id }.forEach { rec(it.id) }
    }
    rec(rootId)
    return out
}

/** 把拖动的那一支插到 rest 扁平表里的 insertIndex 处，整体平移到 level 层，再整棵树写回 */
private fun MainActivity.applyTaskMove(t: Task, insertIndex: Int, level: Int) {
    val all = store.bodiesOrdered()
    val flat = store.flattenBodies(all)
    val subIds = subtreeIdsOf(t.id, all)
    val rest = flat.filter { it.first.id !in subIds }
    val moving = flat.filter { it.first.id in subIds }
    if (moving.isEmpty()) return
    val rootLevel = moving.first().second
    val shift = level - rootLevel
    val at = insertIndex.coerceIn(0, rest.size)
    val newFlat = ArrayList<Pair<Task, Int>>()
    newFlat.addAll(rest.subList(0, at))
    moving.forEach { newFlat.add(it.first to (it.second + shift).coerceAtLeast(0)) }
    newFlat.addAll(rest.subList(at, rest.size))

    // 由扁平列表反推父子关系 + 序号
    val stack = ArrayList<Pair<Int, Long>>()
    val ordCount = HashMap<Long, Int>()
    val pairs = ArrayList<Triple<Long, Long, Int>>()
    newFlat.forEach { (task, lv0) ->
        val l = if (lv0 < 0) 0 else lv0
        while (stack.isNotEmpty() && stack.last().first >= l) stack.removeAt(stack.size - 1)
        val parent = if (l == 0) 0L else stack.lastOrNull()?.second ?: 0L
        stack.add(l to task.id)
        val n = (ordCount[parent] ?: 0) + 10
        ordCount[parent] = n
        pairs.add(Triple(task.id, parent, n))
    }
    store.rewriteTree(pairs)
    // 拖成子任务后把新父任务展开，不然松手看不到它落进去了
    pairs.firstOrNull { it.first == t.id }?.second?.takeIf { it != 0L }?.let { taskExpanded.add(it) }
    refresh()
    syncChanged()
}

internal fun Store.flattenBodies(all: List<Task>): List<Pair<Task, Int>> {
    val byParent = all.groupBy { it.parentId }
    val out = ArrayList<Pair<Task, Int>>()
    fun rec(p: Long, lv: Int) {
        byParent[p]?.sortedWith(compareBy({ it.done }, { it.ord }, { it.createdMs }))?.forEach { t ->
            out.add(t to lv)
            rec(t.id, lv + 1)
        }
    }
    rec(0L, 0)
    return out
}

// ---------------------------------------------------------------- 滑动操作（右滑标记/取消标记 / 左滑待办）

private fun MainActivity.ensureTaskSwipeHint(): TextView {
    taskSwipeHint?.let { return it }
    val root = findViewById<ViewGroup>(R.id.root)
    val tv = TextView(this).apply {
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(p(12), p(6), p(12), p(6))
        background = ContextCompat.getDrawable(this@ensureTaskSwipeHint, R.drawable.bg_float)
        elevation = p(14).toFloat()
        visibility = View.GONE
    }
    root.addView(tv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    taskSwipeHint = tv
    return tv
}

internal fun MainActivity.taskSwipeStart(t: Task, x: Float, y: Float) {
    taskSwipe = t
    taskSwipeView = taskRowViews[t.id]
    taskSwipeStartX = x
    taskSwipeStartY = y
    taskSwipeDx = 0f
    taskSwipeActive = false
    taskSwipeHint?.visibility = View.GONE
}

/** 返回 true = 这一下手势归滑动操作，不再传给下面的列表/点击 */
internal fun MainActivity.taskSwipeMove(x: Float, y: Float): Boolean {
    val t = taskSwipe ?: return false
    val dx = x - taskSwipeStartX
    val dy = y - taskSwipeStartY
    if (!taskSwipeActive) {
        if (abs(dx) > p(10) && abs(dx) > abs(dy) * 1.2f) {
            taskSwipeActive = true
            pendingBody = null
            handler.removeCallbacks(bodyLp)
        } else {
            return false
        }
    }
    taskSwipeDx = dx
    val v = taskSwipeView
    val maxRight = ((v?.width ?: p(300)) * 0.42f).coerceAtLeast(p(60).toFloat())
    val maxLeft = p(26).toFloat()
    if (v != null) {
        // 右滑整条跟手；左滑只轻轻左移一点，不把右侧的 + 拖到行中间
        v.translationX = dx.coerceIn(-maxLeft, maxRight)
        v.alpha = 1f - 0.10f * (abs(v.translationX) / maxRight)
    }
    // 滑动提示气泡：跟手贴在任务条上方（贴顶时放下面），过阈值变色 → 松手即生效
    val hint = ensureTaskSwipeHint()
    val th = p(64).toFloat()
    val past = abs(dx) > th
    val latest = store.getTask(t.id) ?: t
    val markedNow = latest.marked
    val label: String
    val color: Int
    if (dx < 0f) {
        val toFree = latest.bodyTime < 0 && latest.cycInto == 2
        val dst = if (toFree) "待办" else "今日待办"
        label = if (past) "← 松手 · 移到$dst" else "← 继续左滑 · 移到$dst"
        color = if (past) 0xFF8AB4FF.toInt() else ContextCompat.getColor(this, R.color.floatText)
    } else if (markedNow) {
        label = if (past) "→ 松手 · 取消标记" else "→ 继续右滑 · 取消标记"
        color = if (past) 0xFFFFB4AB.toInt() else ContextCompat.getColor(this, R.color.floatText)
    } else {
        label = if (past) "→ 松手 · 标记" else "→ 继续右滑 · 标记"
        color = if (past) 0xFF5BD08C.toInt() else ContextCompat.getColor(this, R.color.floatText)
    }
    hint.text = label
    hint.setTextColor(color)
    hint.measure(
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
    )
    val hw = hint.measuredWidth
    val hh = hint.measuredHeight
    val loc = IntArray(2)
    if (v != null) v.getLocationOnScreen(loc)
    val o = rootOffset()
    val rootW = findViewById<View>(R.id.root).width
    val rootH = findViewById<View>(R.id.root).height
    val maxTx = (rootW - hw - p(6)).toFloat().coerceAtLeast(p(6).toFloat())
    hint.translationX = (loc[0] + (v?.width ?: 0) / 2f - hw / 2f - o[0]).coerceIn(p(6).toFloat(), maxTx)
    val above = (loc[1] - hh - p(4) - o[1]).toFloat()
    hint.translationY = if (above >= p(4).toFloat()) above
    else (loc[1] + (v?.height ?: 0) + p(4) - o[1]).toFloat().coerceAtMost((rootH - hh - p(4)).toFloat())
    hint.visibility = View.VISIBLE
    return true
}

internal fun MainActivity.taskSwipeEnd(commit: Boolean) {
    val t = taskSwipe ?: return
    val dx = taskSwipeDx
    taskSwipeView?.let {
        it.translationX = 0f
        it.alpha = 1f
    }
    taskSwipeHint?.visibility = View.GONE
    val th = p(64).toFloat()
    val complete = taskSwipeActive && commit && dx > th
    val toTodo = taskSwipeActive && commit && dx < -th
    taskSwipe = null
    taskSwipeView = null
    taskSwipeActive = false
    taskSwipeDx = 0f
    when {
        complete -> toggleBodyMarked(t)
        toTodo -> {
            val toFree = t.bodyTime < 0 && t.cycInto == 2
            pushBodyToToday(t)
            Toast.makeText(this, "「${t.title}」已移到" + (if (toFree) "待办" else "今日待办"), Toast.LENGTH_SHORT).show()
        }
    }
}

// ---------------------------------------------------------------- 新建 / 修改弹窗

internal fun MainActivity.showTaskEditor(src: Task?, parentId: Long = 0) {
    val edit = src != null
    val titleEt = EditText(this).apply {
        hint = "任务名"
        setText(src?.title ?: "")
        textSize = 15f
        setSingleLine()
    }
    val noteEt = EditText(this).apply {
        hint = "备注（可留空）"
        setText(src?.note ?: "")
        textSize = 13f
        maxLines = 3
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    }
    var prio = src?.prio ?: 1
    var cycle = src?.cycle ?: 0
    var into = if (src == null) 1 else src.cycInto
    var timeMin = src?.bodyTime ?: -1
    var timeDay = 0L
    var n = src?.cycleN ?: 2
    val days = HashSet<Int>()
    (src?.cycleDays ?: "").split(",").filter { it.isNotBlank() }.forEach { it.trim().toIntOrNull()?.let(days::add) }

    val col = LinearLayout(this)
    col.orientation = LinearLayout.VERTICAL
    col.setPadding(p(18), p(12), p(18), p(6))
    col.addView(titleEt)
    col.addView(noteEt)

    fun label(s: String): TextView = TextView(this).apply {
        text = s
        textSize = 11f
        setTextColor(ContextCompat.getColor(this@showTaskEditor, R.color.textDim))
        setPadding(0, p(10), 0, p(4))
    }

    val timeChip = TextView(this)

    fun repaintTimeChip() {
        timeChip.text = when {
            timeMin < 0 -> "没定时间"
            timeDay == 0L -> "今天 " + clockText(timeMin)
            else -> T.fmtDateOnly(timeDay) + " " + clockText(timeMin)
        }
    }
    timeChip.textSize = 12f
    timeChip.setPadding(p(12), p(6), p(12), p(6))
    timeChip.background = ContextCompat.getDrawable(this, R.drawable.bg_chip)
    timeChip.setTextColor(ContextCompat.getColor(this, R.color.primary))
    repaintTimeChip()
    timeChip.setOnClickListener {
        Pickers.dateTime(
            this,
            if (timeMin >= 0) T.at(if (timeDay == 0L) T.dayStart(System.currentTimeMillis()) else timeDay, timeMin)
            else System.currentTimeMillis()
        ) { ms ->
            timeMin = T.minutesOf(ms)
            timeDay = T.dayStart(ms)
            repaintTimeChip()
        }
    }

    col.addView(label("优先级"))
    col.addView(chips(listOf("低", "中", "高"), { prio }) { prio = it })

    col.addView(label("时间（定了时间就会出现在时间轴上）"))
    col.addView(timeChip)

    col.addView(label("重复"))
    col.addView(chips(listOf("不重复", "每天", "每周", "每 N 天", "完成后 N 天"), { cycle }) { cycle = it })

    val extra = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val nEt = EditText(this).apply {
        hint = "N"
        textSize = 13f
        setSingleLine()
        inputType = InputType.TYPE_CLASS_NUMBER
        setText(n.toString())
    }
    val weekRow = chips(listOf("一", "二", "三", "四", "五", "六", "日"), { -1 }, multi = true, selected = days)
    val intoRow = chips(listOf("今日待办", "自由待办"), { if (into == 2) 1 else 0 }) { into = if (it == 0) 1 else 2 }
    extra.addView(weekRow)
    extra.addView(nEt)
    extra.addView(label("每次出现在"))
    extra.addView(intoRow)
    col.addView(extra)

    fun syncVisibility() {
        weekRow.visibility = if (cycle == 2) View.VISIBLE else View.GONE
        nEt.visibility = if (cycle == 3 || cycle == 4) View.VISIBLE else View.GONE
        intoRow.parent?.let { (it as View).visibility = if (cycle > 0) View.VISIBLE else View.GONE }
        extra.visibility = if (cycle > 0) View.VISIBLE else View.GONE
    }
    syncVisibility()

    val scroll = ScrollView(this).apply { addView(col) }

    val dlg = AlertDialog.Builder(this)
        .setTitle(if (edit) "修改任务" else if (parentId > 0) "新建子任务" else "新建任务")
        .setView(scroll)
        .setPositiveButton("保存", null)
        .setNegativeButton("取消", null)
        .apply { if (edit) setNeutralButton("删除", null) }
        .create()
    dlg.setOnShowListener {
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val title = titleEt.text.toString().trim()
            if (title.isEmpty()) {
                Toast.makeText(this, "任务名不能空", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val nt = nEt.text.toString().trim().toIntOrNull() ?: 2
            n = nt.coerceAtLeast(1)
            val dayStr = if (cycle == 2) days.sorted().joinToString(",") else null
            if (cycle == 2 && days.isEmpty()) {
                Toast.makeText(this, "每周至少选一天", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val quad = if (cycle > 0) 2 else 1
            val note = noteEt.text.toString().trim().ifEmpty { null }
            if (edit && src != null) {
                store.updateBody(src.id, title, note, prio, quad, cycle, dayStr, n, timeMin, into)
                if (timeMin >= 0) {
                    val d = if (timeDay > 0) timeDay else T.dayStart(System.currentTimeMillis())
                    store.ensureInstance(src, d, T.at(d, timeMin), 0)
                }
            } else {
                val id = store.addTask(
                    title, note, prio, null, 60,
                    parentId = parentId, inTodo = 1, isBody = 1, quad = quad,
                    cycle = cycle, cycleDays = dayStr, cycleN = n, bodyTime = timeMin,
                    cycInto = into, ord = store.nextOrd(parentId)
                )
                val b = store.getTask(id)
                if (b != null) {
                    // 定了时间才落到时间轴；没定时间的普通任务不自动进待办（今日/自由都不放），
                    // 要进待办由用户自己右滑「待」或菜单「安排到今天」；周期任务仍按「每次出现在」自动生成
                    if (timeMin >= 0) {
                        val d = if (timeDay > 0) timeDay else T.dayStart(System.currentTimeMillis())
                        store.ensureInstance(b, d, T.at(d, timeMin), 0)
                    }
                }
                registerCreateUndo(null, id)
            }
            dlg.dismiss()
            refresh()
            Remind.scheduleAll(this, store)
            syncChanged()
        }
        if (edit && src != null) {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dlg.dismiss()
                deleteBodyAsk(src)
            }
        }
        // 每次点重复模式后刷新可见性
        col.post { syncVisibility() }
        col.setOnHierarchyChangeListener(null)
        // 监听周期 chips：简单起见每秒同步一次可见性
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        val tick = object : Runnable {
            var last = -1
            override fun run() {
                if (!dlg.isShowing) return
                if (last != cycle) {
                    last = cycle
                    syncVisibility()
                }
                h.postDelayed(this, 250)
            }
        }
        h.postDelayed(tick, 250)
    }
    dlg.show()
    if (!edit) {
        // 新建任务：标题直接选中并弹出输入法，省掉再点一下输入框
        titleEt.requestFocus()
        titleEt.setSelection(0, titleEt.text?.length ?: 0)
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        titleEt.post {
            runCatching {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.showSoftInput(titleEt, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }
}

/** 一行可选芯片；multi = true 时是多选（选中集合在 selected 里） */
internal fun MainActivity.chips(
    labels: List<String>,
    get: () -> Int,
    multi: Boolean = false,
    selected: MutableSet<Int>? = null,
    onPick: (Int) -> Unit = {}
): LinearLayout {
    val row = LinearLayout(this)
    row.orientation = LinearLayout.HORIZONTAL
    row.setPadding(0, 0, 0, 0)
    val views = ArrayList<TextView>()
    fun paint() {
        views.forEachIndexed { i, v ->
            val on = if (multi) selected?.contains(i) == true else get() == i
            v.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (on) R.color.primary else R.color.textDim
                )
            )
            v.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            v.background = ContextCompat.getDrawable(this, R.drawable.bg_chip)
            v.alpha = if (on) 1f else 0.55f
        }
    }
    labels.forEachIndexed { i, s ->
        val tv = TextView(this)
        tv.text = s
        tv.textSize = 12f
        tv.gravity = Gravity.CENTER
        tv.setPadding(p(10), p(5), p(10), p(5))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.marginEnd = p(6)
        tv.layoutParams = lp
        tv.setOnClickListener {
            if (multi && selected != null) {
                if (selected.contains(i)) selected.remove(i) else selected.add(i)
            } else {
                onPick(i)
            }
            paint()
            // 让外部（比如重复模式）有机会刷新可见性
            row.post { row.requestLayout() }
            (row.parent as? View)?.let { }
        }
        views.add(tv)
        row.addView(tv)
    }
    paint()
    row.tag = object : Any() {
        fun repaint() = paint()
    }
    return row
}

// ---------------------------------------------------------------- 周期实例生成

internal fun MainActivity.ensureCycles() {
    runCatching {
        val today = T.dayStart(System.currentTimeMillis())
        val window = 7
        store.bodies().filter { it.cycle > 0 && !it.done }.forEach { b ->
            val maxDays = if (b.cycle == 4) 1 else window
            for (i in 0 until maxDays) {
                val d = today + i * T.DAY
                if (!store.cycleDue(b, d)) continue
                if (store.instanceOfDay(b.id, d) != null) continue
                if (store.hasCycleInstanceForDay(b.id, d)) continue // 当天那张被挪去自由区了，别再补一张
                // 「完成后 N 天」：还挂着一张没做完的就别再生成
                if (b.cycle == 4 && store.instancesOf(b.id).any { !it.done }) break
                val start = if (b.bodyTime >= 0) T.at(d, b.bodyTime) else null
                val forDay = if (start == null && b.cycInto == 2) 0L else d
                val ou = store.uuidOfTask(b.id)
                store.addTask(
                    b.title, b.note, b.prio, start, b.durMin,
                    inTodo = 1, isBody = 0, originId = b.id, forDay = forDay,
                    uuid = if (ou.isNullOrBlank()) null else "$ou@$d",
                    tag = b.tag, cycInto = b.cycInto, ord = b.ord
                )
            }
        }
    }
}

/**
 * v3.17：把旧的「分组任务」搬成任务页的分级任务 —— 一组变成一个父任务，一组里的每行变成子任务。
 * 只搬一次，搬完记标记；之后旧备忘录数据留着不动，但界面不再显示。
 */
internal fun MainActivity.migrateMemosToTasks() {
    if (Prefs.memoMigrated(this)) return
    runCatching {
        val memos = store.memos()
        memos.forEach { m ->
            val title = m.title.trim().ifEmpty { "分组任务" }
            val parent = store.addTask(
                title, null, 1, null, 60,
                inTodo = 0, isBody = 1, quad = 1, ord = store.nextOrd(0)
            )
            m.items().forEach { line ->
                store.addTask(
                    line, null, 1, null, 60,
                    parentId = parent, inTodo = 0, isBody = 1, quad = 1, ord = store.nextOrd(parent)
                )
            }
        }
        Prefs.setMemoMigrated(this, true)
    }
}

/** 新建任务的撤销：记下 id，撤销时把本体和它的待办一起删 */
internal fun MainActivity.registerCreateUndo(old: Task?, newId: Long) {
    pushUndo("已新建") {
        val t = store.getTask(newId)
        if (t != null) store.deleteBody(t, false)
    }
}
