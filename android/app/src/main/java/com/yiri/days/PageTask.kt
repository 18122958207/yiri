package com.yiri.days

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

internal val taskCollapsed = HashSet<Long>()
internal val taskRowViews = LinkedHashMap<Long, View>()
internal val taskRowTasks = HashMap<Long, Task>()
internal val taskRowLevels = HashMap<Long, Int>()

internal var taskDrag: Task? = null
internal var taskDragStartLevel = 0
internal var taskDragLevel = 0
internal var taskDragPrevId: Long = -1
internal var taskDragDownX = 0f
internal var taskDragDownY = 0f
internal var taskDragStartColLeft = Float.NaN
internal var taskDragGhost: TextView? = null
internal var taskDragHi: View? = null
internal var taskDragMoved = false

// ---------------------------------------------------------------- 列表

internal fun MainActivity.refreshTaskPage() {
    val box = findViewById<LinearLayout>(R.id.taskList) ?: return
    box.removeAllViews()
    taskRowViews.clear()
    taskRowTasks.clear()
    taskRowLevels.clear()

    val bodies = store.bodiesOrdered()
    val byParent = bodies.groupBy { it.parentId }
    val order = compareBy<Task>({ it.done }, { it.ord }, { it.createdMs })

    // 两列：按每支子树的可见行数尽量分得一样高
    val cols = Array(2) { LinearLayout(this).apply { orientation = LinearLayout.VERTICAL } }
    val wrap = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    wrap.addView(cols[0], LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = p(4) })
    wrap.addView(cols[1], LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = p(4) })
    box.addView(wrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    fun countRows(id: Long): Int {
        if (taskCollapsed.contains(id)) return 1
        return 1 + (byParent[id] ?: emptyList()).sumOf { countRows(it.id) }
    }

    fun addRows(t: Task, level: Int, target: LinearLayout) {
        val kids = byParent[t.id] ?: emptyList()
        val row = taskRow(t, level, kids.isNotEmpty())
        target.addView(row)
        taskRowViews[t.id] = row
        taskRowTasks[t.id] = t
        taskRowLevels[t.id] = level
        if (kids.isNotEmpty() && !taskCollapsed.contains(t.id)) {
            kids.sortedWith(order).forEach { addRows(it, level + 1, target) }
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
        val restCount = totalRows - prefix
        val m = maxOf(prefix, restCount)
        if (m < bestMax) {
            bestMax = m
            split = i + 1
        }
    }
    roots.forEachIndexed { i, root ->
        addRows(root, 0, cols[if (i < split) 0 else 1])
    }

    findViewById<TextView>(R.id.tvTaskEmpty).visibility =
        if (bodies.isEmpty()) View.VISIBLE else View.GONE
    findViewById<TextView>(R.id.tvTreeSub).text =
        if (bodies.isEmpty()) "点右下角 ＋ 新建；任务卡右侧 ＋ 加子任务"
        else "${bodies.count { !it.done }} 项未完成 · 共 ${bodies.size} 项 · 长按可拖动"
}

private fun MainActivity.taskRow(t: Task, level: Int, hasKids: Boolean): View {
    val accent = Prefs.accentColor(this)
    val dim = ContextCompat.getColor(this, R.color.textDim)
    val text = ContextCompat.getColor(this, R.color.text)

    val row = LinearLayout(this)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    // 两列布局每列只有半屏宽，缩进收紧一点
    row.setPadding(p(4) + p(6) * level.coerceAtMost(4), p(6), p(4), p(6))
    row.background = ContextCompat.getDrawable(this, R.drawable.bg_card)
    val lp = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )
    lp.topMargin = p(3)
    lp.bottomMargin = p(3)
    row.layoutParams = lp

    // 折叠箭头（没有子任务也占位，标题对齐）
    val arrow = TextView(this)
    arrow.textSize = 10f
    arrow.gravity = Gravity.CENTER
    arrow.setTextColor(dim)
    arrow.text = if (!hasKids) "" else if (taskCollapsed.contains(t.id)) "▸" else "▾"
    arrow.layoutParams = LinearLayout.LayoutParams(p(12), p(20))
    if (hasKids) arrow.setOnClickListener {
        if (taskCollapsed.contains(t.id)) taskCollapsed.remove(t.id) else taskCollapsed.add(t.id)
        refreshTaskPage()
    }
    row.addView(arrow)

    // 左侧色条：优先级
    val bar = View(this)
    val blp = LinearLayout.LayoutParams(p(3), p(18))
    blp.marginEnd = p(4)
    bar.layoutParams = blp
    bar.setBackgroundColor(if (t.done) dim else Ui.prioColor(this, t.prio))
    row.addView(bar)

    // 标题 + 说明
    val col = LinearLayout(this)
    col.orientation = LinearLayout.VERTICAL
    col.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    val title = TextView(this)
    title.text = t.title
    title.textSize = 12.5f
    title.setTextColor(if (t.done) dim else text)
    title.typeface = Typeface.DEFAULT_BOLD
    if (t.done) title.paintFlags = title.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
    title.maxLines = 2
    title.ellipsize = android.text.TextUtils.TruncateAt.END
    col.addView(title)
    val sub = TextView(this)
    sub.text = bodySubText(t)
    sub.textSize = 9.5f
    sub.setTextColor(if (t.done) dim else accent)
    sub.isSingleLine = true
    sub.ellipsize = android.text.TextUtils.TruncateAt.END
    col.addView(sub)
    row.addView(col)

    fun sideBtn(label: String, size: Float, color: Int): TextView {
        val tv = TextView(this)
        tv.text = label
        tv.textSize = size
        tv.gravity = Gravity.CENTER
        tv.setTextColor(color)
        tv.background = ContextCompat.getDrawable(this, R.drawable.bg_chip)
        val blp2 = LinearLayout.LayoutParams(p(18), p(21))
        blp2.marginStart = p(1)
        tv.layoutParams = blp2
        return tv
    }

    // ＋：给这条任务加子任务
    val btnAddSub = sideBtn("+", 12.5f, accent)
    btnAddSub.typeface = Typeface.DEFAULT_BOLD
    btnAddSub.setOnClickListener {
        taskCollapsed.remove(t.id)
        showTaskEditor(null, t.id)
    }
    row.addView(btnAddSub)

    // 待
    val btnTodo = sideBtn("待", 10f, ContextCompat.getColor(this, R.color.primary))
    btnTodo.setOnClickListener { pushBodyToToday(t) }
    row.addView(btnTodo)

    // ✓
    val btnDone = sideBtn(
        "✓", 11f,
        if (t.done) Color.WHITE else ContextCompat.getColor(this, R.color.doneGreen)
    )
    btnDone.background = ContextCompat.getDrawable(
        this, if (t.done) R.drawable.bg_chip_sel else R.drawable.bg_chip
    )
    btnDone.setOnClickListener { toggleBodyDone(t) }
    row.addView(btnDone)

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

internal fun MainActivity.taskRowMenu(t: Task) {
    val items = arrayListOf("修改任务", "加子任务", "安排到今天", "放到时间轴", "删除")
    AlertDialog.Builder(this)
        .setTitle(t.title)
        .setItems(items.toTypedArray()) { _, i ->
            when (i) {
                0 -> showTaskEditor(t)
                1 -> showTaskEditor(null, t.id)
                2 -> pushBodyToToday(t, silent = false)
                3 -> pickTimeForBody(t)
                4 -> deleteBodyAsk(t)
            }
        }
        .show()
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
        if (inst != null) store.setDone(inst.id, !doneNow, inst.title)
        if (doneNow) store.ensureInstance(t, today, null, t.cycInto)
        else store.recordBodyDoneOnce(t.id, t.title, today)
    } else {
        val target = !t.done
        store.setDoneCascade(t.id, target, true)
        val inst = store.instanceOfDay(t.id, today)
        if (inst != null && inst.done != target) store.setDone(inst.id, target, inst.title)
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

// ---------------------------------------------------------------- 拖动排序 / 改层级

internal fun MainActivity.taskRowAt(rawX: Float, rawY: Float): Task? {
    val loc = IntArray(2)
    for ((id, v) in taskRowViews) {
        if (v.width <= 0 || v.height <= 0 || v.visibility != View.VISIBLE) continue
        v.getLocationOnScreen(loc)
        if (rawX >= loc[0] && rawX <= loc[0] + v.width && rawY >= loc[1] && rawY <= loc[1] + v.height) {
            return taskRowTasks[id]
        }
    }
    return null
}

internal fun MainActivity.beginTaskDrag(t: Task, x: Float, y: Float) {
    taskDrag = t
    taskDragStartLevel = taskRowLevels[t.id] ?: 0
    taskDragLevel = taskDragStartLevel
    taskDragDownX = x
    taskDragDownY = y
    taskDragPrevId = -1
    taskDragMoved = false
    taskDragStartColLeft = Float.NaN
    taskRowViews[t.id]?.let { v ->
        val l = IntArray(2)
        v.getLocationOnScreen(l)
        taskDragStartColLeft = l[0].toFloat()
    }
    val g = ensureTaskGhost()
    g.visibility = View.VISIBLE
    g.text = t.title
    g.translationX = x - g.width / 2f
    g.translationY = y - g.height / 2f
    runCatching { findViewById<ViewGroup>(R.id.svTask).requestDisallowInterceptTouchEvent(true) }
}

internal fun MainActivity.ensureTaskGhost(): TextView {
    taskDragGhost?.let { return it }
    val v = TextView(this)
    v.textSize = 12f
    v.typeface = Typeface.DEFAULT_BOLD
    v.setTextColor(ContextCompat.getColor(this, R.color.primary))
    v.setBackgroundResource(R.drawable.bg_float)
    v.setPadding(p(14), p(8), p(14), p(8))
    v.elevation = p(8).toFloat()
    findViewById<ViewGroup>(R.id.root).addView(
        v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    )
    taskDragGhost = v
    return v
}

internal fun MainActivity.moveTaskDrag(x: Float, y: Float) {
    val t = taskDrag ?: return
    if (abs(x - taskDragDownX) > p(6) || abs(y - taskDragDownY) > p(6)) taskDragMoved = true
    taskDragGhost?.let {
        it.translationX = x - it.width / 2f
        it.translationY = y - it.height / 2f
    }
    // 靠边自动滚
    val sv = findViewById<ScrollView>(R.id.svTask) ?: return
    val loc = IntArray(2)
    sv.getLocationOnScreen(loc)
    val edge = p(56)
    when {
        y < loc[1] + edge -> sv.scrollBy(0, -p(8))
        y > loc[1] + sv.height - edge -> sv.scrollBy(0, p(8))
    }

    // 目标位置：两列布局，先看手指落在哪一列，再在这一列里找「第一行中心在手指下方的那一行」
    // 用扁平顺序里的前一棵根任务来落位（插入到那一支后面）
    val rowsNow = ArrayList<Pair<Long, View>>()
    for ((id, v) in taskRowViews) {
        if (v.width <= 0 || v.height <= 0 || v.visibility != View.VISIBLE) continue
        rowsNow.add(id to v)
    }
    // 指针所在列：离手指水平距离最近的那一行的左边界
    var colLeft = 0f
    var bestDx = Float.MAX_VALUE
    for ((_, v) in rowsNow) {
        val l = IntArray(2)
        v.getLocationOnScreen(l)
        val dx = abs(x - (l[0] + v.width / 2f))
        if (dx < bestDx) {
            bestDx = dx
            colLeft = l[0].toFloat()
        }
    }
    // 目标层级：同一列里左右拖动改层级（每 24dp 一级）；拖到另一列时跟随落点那一行所在层级
    val step = p(12).toFloat().coerceAtLeast(1f) * 2f
    val sameCol = taskDragStartColLeft.isNaN() || abs(colLeft - taskDragStartColLeft) <= p(8)
    var crossColLevel = taskDragStartLevel
    // 这一列里的行，按从上到下排
    val colRows = rowsNow.map { (id, v) ->
        val l = IntArray(2)
        v.getLocationOnScreen(l)
        Triple(id, v, l)
    }.filter { abs(it.third[0] - colLeft) < p(4) }
        .sortedBy { it.third[1] }

    // 扁平顺序（去掉被拖动的那一支）
    val flatIds = store.flattenBodies(store.bodiesOrdered()).map { it.first.id }
        .filter { it != t.id && !isInSubtree(t.id, it) }
    // 某一行的最上层祖先（根任务）
    fun rootOf(id: Long): Long {
        var cur = id
        var guard = 0
        while (guard++ < 64) {
            val c = store.getTask(cur) ?: return cur
            if (c.parentId == 0L) return c.id
            cur = c.parentId
        }
        return cur
    }

    var hi: View? = null
    var beforeRoot: Long = -1
    var lastRoot: Long = -1
    var hitId: Long = -1
    for ((id, v, l) in colRows) {
        if (id == t.id || isInSubtree(t.id, id)) continue
        if (y < l[1] + v.height / 2) {
            hi = v
            hitId = id
            beforeRoot = rootOf(id)
            break
        }
        lastRoot = rootOf(id)
    }
    var prev: Long = -1
    if (hi != null) {
        val i = flatIds.indexOf(beforeRoot)
        prev = if (i > 0) flatIds[i - 1] else -1L
    } else {
        prev = lastRoot
    }
    if (!sameCol) {
        crossColLevel = if (hitId > 0) (taskRowLevels[hitId] ?: 0) else 0
    }
    taskDragLevel = if (sameCol) {
        (taskDragStartLevel + ((x - taskDragDownX) / step)).toInt().coerceIn(0, taskDragStartLevel + 3)
    } else {
        crossColLevel.coerceIn(0, 6)
    }
    taskDragPrevId = prev
    if (taskDragHi !== hi) {
        taskDragHi?.setBackgroundResource(R.drawable.bg_card)
        hi?.setBackgroundColor(0x33FFFFFF or (Prefs.accentColor(this) and 0x00FFFFFF))
        taskDragHi = hi
    }
}

internal fun MainActivity.endTaskDrag(x: Float, y: Float) {
    val t = taskDrag ?: return
    if (!taskDragMoved) {
        clearTaskDrag()
        return
    }
    val prevId = taskDragPrevId
    val level = taskDragLevel
    clearTaskDrag()
    applyTaskDrop(t, prevId, level)
}

internal fun MainActivity.cancelTaskDrag() = clearTaskDrag()

private fun MainActivity.clearTaskDrag() {
    taskDrag = null
    taskDragGhost?.visibility = View.GONE
    taskDragHi?.setBackgroundResource(R.drawable.bg_card)
    taskDragHi = null
    runCatching { findViewById<ViewGroup>(R.id.svTask).requestDisallowInterceptTouchEvent(false) }
}

private fun MainActivity.isInSubtree(rootId: Long, id: Long): Boolean {
    var cur = id
    var guard = 0
    while (cur > 0 && guard++ < 64) {
        val c = store.getTask(cur) ?: return false
        if (c.parentId == rootId) return true
        cur = c.parentId
    }
    return false
}

/** 落点：把拖动的那一支插到 prevId 那一支后面，层级按 level 算 */
private fun MainActivity.applyTaskDrop(t: Task, prevId: Long, level: Int) {
    val all = store.bodiesOrdered()
    val flat = store.flattenBodies(all)
    val subtreeIds = HashSet<Long>()
    fun collect(id: Long) {
        subtreeIds.add(id)
        all.filter { it.parentId == id }.forEach { collect(it.id) }
    }
    collect(t.id)
    val rest = flat.filter { it.first.id !in subtreeIds }
    val moving = flat.filter { it.first.id in subtreeIds }
    if (moving.isEmpty()) return
    val rootLevel = moving.first().second
    val shift = level - rootLevel

    var insertAt = 0
    if (prevId > 0) {
        val i = rest.indexOfFirst { it.first.id == prevId }
        if (i >= 0) {
            val lv = rest[i].second
            var j = i + 1
            while (j < rest.size && rest[j].second > lv) j++
            insertAt = j
        }
    }
    val at = insertAt.coerceIn(0, rest.size)
    val newFlat = ArrayList<Pair<Task, Int>>()
    newFlat.addAll(rest.subList(0, at))
    moving.forEach { newFlat.add(it.first to (it.second + shift).coerceAtLeast(0)) }
    newFlat.addAll(rest.subList(at, rest.size))

    // 由扁平列表反推父子关系 + 序号
    val stack = ArrayList<Pair<Int, Long>>()
    val ordCount = HashMap<Long, Int>()
    val pairs = ArrayList<Triple<Long, Long, Int>>()
    newFlat.forEach { (task, lv) ->
        val l = if (lv < 0) 0 else lv
        while (stack.isNotEmpty() && stack.last().first >= l) stack.removeAt(stack.size - 1)
        val parent = if (l == 0) 0L else stack.lastOrNull()?.second ?: 0L
        stack.add(l to task.id)
        val n = (ordCount[parent] ?: 0) + 10
        ordCount[parent] = n
        pairs.add(Triple(task.id, parent, n))
    }
    store.rewriteTree(pairs)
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
                    if (timeMin >= 0) {
                        val d = if (timeDay > 0) timeDay else T.dayStart(System.currentTimeMillis())
                        store.ensureInstance(b, d, T.at(d, timeMin), 0)
                    } else if (cycle == 0) {
                        store.ensureInstance(b, T.dayStart(System.currentTimeMillis()), null, into)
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
