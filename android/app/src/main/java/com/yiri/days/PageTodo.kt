package com.yiri.days

import com.yiri.days.MainActivity.Page
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import kotlin.math.max

internal fun MainActivity.refreshTodo() {
        runCatching { titleMap = store.treeTasks().associateBy { it.id } }
        tvDate.text = T.fmtDate(day)
        val tasks = store.tasksOfDay(day)
        val st = store.statsOfDay(day)
        tvSub.text = "${T.relativeDay(day)} · 完成 ${st.second}/${st.first} · 专注 ${T.fmtDurCn(st.third)}"

        findTodayButton()

        timeline.showNow = T.isToday(day)
        timeline.blocks = buildTimelineBlocks(tasks)

        val pending = store.pendingTasks(day)
        adapter.submit(pending)
        if (selIds.isNotEmpty()) selIds.retainAll(pending.map { it.id }.toSet())
        adapter.selMode = selMode
        adapter.selIds = selIds.toSet()
        if (selMode) {
            adapter.notifyDataSetChanged()
            tvSelCount.text = "已选 ${selIds.size}"
        }
        tvTodoTitle.text = "自由 ${pending.size}"
        tvTodoEmpty.visibility = if (pending.isEmpty()) View.VISIBLE else View.GONE

        if (planScope == 1) {
            // 今日待办：安排了今天、还没定时间的活儿
            val td = store.todayTodo(day)
            rvPlan.adapter = planAdapter
            planAdapter.submit(td)
            tvPlanTitle.text = "今日待办 ${td.size}"
            findViewById<TextView>(R.id.btnPlanScope).text = "今日"
            btnPlanMode.visibility = View.GONE
            tvPlanEmpty.text = "今天没有不定时的待办"
            tvPlanEmpty.visibility = if (td.isEmpty()) View.VISIBLE else View.GONE
        } else {
            val plan = store.scheduledOfDay(day)
            val grouped = Prefs.planGrouped(this)
            findViewById<TextView>(R.id.btnPlanScope).text = "已安排"
            btnPlanMode.visibility = View.VISIBLE
            tvPlanEmpty.text = "时间轴还空着"
            btnPlanMode.text = if (grouped) "时间" else "分类"
            val want = if (grouped) groupAdapter else planAdapter
            if (rvPlan.adapter !== want) rvPlan.adapter = want
            if (grouped) {
                groupAdapter.submit(plan)
                tvPlanTitle.text = "已安排 ${plan.size}"
            } else {
                planAdapter.submit(plan)
                tvPlanTitle.text = "已安排 ${plan.size}"
            }
            tvPlanEmpty.visibility = if (plan.isEmpty()) View.VISIBLE else View.GONE
        }
        applyDayView()

        // 过去时段也能排（补记），时间轴不再限制落点
        timeline.pastLimitMin = -1
        boxBottom.post {
            val loc = IntArray(2)
            boxBottom.getLocationOnScreen(loc)
            timeline.pendingRect = android.graphics.Rect(
                loc[0], loc[1], loc[0] + boxBottom.width, loc[1] + boxBottom.height
            )
        }

        applyEditUi()
        updateDueBanner()

        if (firstLoad) {
            firstLoad = false
            scrollToNow()
        }
    }

internal fun MainActivity.findTodayButton() {
        val show = !T.isToday(day)
        findViewById<View>(R.id.btnToday).visibility = if (show) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btnTodayR).visibility = if (show) View.VISIBLE else View.GONE
    }


    // ---------------- 任务页：四象限 ----------------

internal fun MainActivity.setupQuickAdd() {
        selRow = findViewById(R.id.selRow)
        tvSelCount = findViewById(R.id.tvSelCount)

        findViewById<View>(R.id.btnSelExit).setOnClickListener { setSelMode(false) }
        findViewById<View>(R.id.btnSelAll).setOnClickListener {
            val all = store.pendingTasks(day)
            if (selIds.size == all.size) selIds.clear() else {
                selIds.clear(); all.forEach { selIds.add(it.id) }
            }
            syncSelUi()
        }
        findViewById<View>(R.id.btnSelTag).setOnClickListener { tagSelDialog() }
        findViewById<View>(R.id.btnSelDone).setOnClickListener { selComplete() }
        findViewById<View>(R.id.btnSelDel).setOnClickListener { selDelete() }
    }

    /** 待办区右上角的菜单：快速添加、批量粘贴、批量打标签、新建任务 */

internal fun MainActivity.todoMenuSheet() {
        val items = arrayOf("快速添加", "批量粘贴多行", "批量打标签（多选）", "新建任务")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("待办")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> quickAddDialog()
                    1 -> quickBatchDialog()
                    2 -> setSelMode(true)
                    3 -> TaskDialog.show(
                        this, store, null, day, ::onDataChanged,
                        onSaved = { old, newId -> registerCreateUndo(old, newId) }
                    )
                }
            }
            .show()
    }

    /** 菜单里的「快速添加」：一条输入框，回车连续录入，行首 - 为子任务 */

internal fun MainActivity.quickAddDialog() {
        val c = this
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), 0)
        }
        val et = EditText(c).apply {
            hint = "输入任务名，回车继续；行首 - 为子任务"
            textSize = 14f
            setSingleLine(true)
            setTextColor(ContextCompat.getColor(c, R.color.text))
            setHintTextColor(ContextCompat.getColor(c, R.color.textDim))
        }
        val tip = TextView(c).apply {
            text = "回车添加一条，输入框会清空，可连着敲"
            textSize = 11f
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            setPadding(0, dp(6), 0, 0)
        }
        box.addView(et, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        box.addView(tip)

        quickChain.clear()
        var n = 0
        fun commit() {
            val raw = et.text?.toString() ?: ""
            if (raw.isBlank()) return
            val child = raw.trimStart().startsWith("-") || raw.startsWith(" ")
            val msg = quickAddLine(raw)
            et.setText("")
            n++
            tip.text = "已添加 $n 条" + if (child) "（挂在上一条下面）" else ""
        }
        et.setOnEditorActionListener { _, _, ev ->
            val enter = ev != null && ev.keyCode == android.view.KeyEvent.KEYCODE_ENTER &&
                ev.action == android.view.KeyEvent.ACTION_DOWN
            if (enter) { commit(); true } else false
        }
        et.setOnKeyListener { _, keyCode, ev ->
            if (ev.action == android.view.KeyEvent.ACTION_DOWN &&
                (keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                    keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            ) {
                commit(); true
            } else false
        }

        val dlg = androidx.appcompat.app.AlertDialog.Builder(c)
            .setTitle("快速添加")
            .setView(box)
            .setPositiveButton("完成") { _, _ -> quickChain.clear(); refresh() }
            .setNegativeButton("取消", null)
            .create()
        dlg.setOnShowListener {
            et.requestFocus()
            runCatching {
                dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            }
        }
        dlg.show()
    }

    /** 行首的 - / 空格 决定层级：`- 一条` 是一级子任务，`-- ` 二级 */

internal fun MainActivity.splitLevel(line: String): Pair<Int, String> {
        var i = 0
        var dash = 0
        var space = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '-' || ch == '·' || ch == '•' || ch == '*' -> { dash++; i++ }
                ch == '\t' -> { space += 2; i++ }
                ch == ' ' || ch == '　' -> { space++; i++ }
                else -> break
            }
        }
        val lv = if (dash > 0) dash else space / 2
        return lv to line.substring(i).trim()
    }

internal fun MainActivity.quickAddLine(line: String): String {
        val (rawLv, title) = splitLevel(line)
        if (title.isBlank()) return "没有任务名"
        val lv = rawLv.coerceIn(0, quickChain.size)
        val parent = if (lv > 0) quickChain.getOrNull(lv - 1) ?: 0L else 0L
        val id = runCatching {
            store.addTask(title, null, 1, null, 60, parentId = parent)
        }.getOrNull()
        if (id == null || id <= 0) return "添加失败：$title"
        while (quickChain.size > lv) quickChain.removeAt(quickChain.size - 1)
        quickChain.add(id)
        quickAutoSeq = 0
        refresh()
        return if (parent > 0) "子任务：$title" else "已加入待办：$title"
    }

internal fun MainActivity.addBatchLines(text: String): Int {
        val stack = ArrayList<Long>()
        var n = 0
        text.split('\n').forEach { line ->
            val (rawLv, title) = splitLevel(line)
            if (title.isBlank()) return@forEach
            val lv = rawLv.coerceAtMost(stack.size)
            val parent = if (lv > 0) stack.getOrNull(lv - 1) ?: 0L else 0L
            val id = runCatching { store.addTask(title, null, 1, null, 60, parentId = parent) }
                .getOrDefault(0L)
            if (id > 0) {
                while (stack.size > lv) stack.removeAt(stack.size - 1)
                stack.add(id)
                n++
            }
        }
        return n
    }

internal fun MainActivity.quickBatchDialog() {
        val c = this
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), 0)
        }
        val et = EditText(c).apply {
            hint = "每行一条任务，回车换行；行首加 - 变成子任务（-- 为二级）"
            minLines = 6
            maxLines = 12
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            textSize = 13f
        }
        box.addView(et, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(150)
        ))
        val sv = ScrollView(c).apply { addView(box) }
        val dlg = androidx.appcompat.app.AlertDialog.Builder(c)
            .setTitle("批量添加任务")
            .setView(sv)
            .setPositiveButton("加入待办", null)
            .setNegativeButton("取消", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = addBatchLines(et.text?.toString() ?: "")
                if (n == 0) {
                    Toast.makeText(c, "没有可添加的内容", Toast.LENGTH_SHORT).show()
                } else {
                    quickChain.clear()
                    refresh()
                    dlg.dismiss()
                    Toast.makeText(c, "已添加 $n 条任务", Toast.LENGTH_SHORT).show()
                }
            }
        }
        dlg.show()
    }

internal fun MainActivity.setSelMode(on: Boolean) {
        selMode = on
        if (!on) selIds.clear()
        selRow.visibility = if (on) View.VISIBLE else View.GONE
        adapter.selMode = on
        adapter.selIds = selIds.toSet()
        adapter.notifyDataSetChanged()
        tvSelCount.text = "已选 ${selIds.size}"
        if (on) runCatching {
            (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(currentFocus?.windowToken, 0)
        }
    }

internal fun MainActivity.toggleSel(t: Task) {
        if (!selIds.add(t.id)) selIds.remove(t.id)
        syncSelUi()
    }

internal fun MainActivity.syncSelUi() {
        adapter.selMode = selMode
        adapter.selIds = selIds.toSet()
        adapter.notifyDataSetChanged()
        tvSelCount.text = "已选 ${selIds.size}"
    }

internal fun MainActivity.selComplete() {
        if (selIds.isEmpty()) {
            Toast.makeText(this, "先选任务", Toast.LENGTH_SHORT).show(); return
        }
        val targets = store.pendingTasks(day).filter { selIds.contains(it.id) }
        if (targets.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("确认完成 ${targets.size} 项")
            .setMessage(targets.take(5).joinToString("\n") { "· " + it.title } +
                if (targets.size > 5) "\n…等 ${targets.size} 项" else "")
            .setPositiveButton("全部完成") { _, _ ->
                var n = 0
                targets.forEach {
                    runCatching { store.setDone(it.id, true, it.title) }.onSuccess { n++ }
                }
                Toast.makeText(this, "已完成 $n 条", Toast.LENGTH_SHORT).show()
                setSelMode(false)
                onDataChanged()
            }
            .setNegativeButton("取消", null)
            .show()
    }

internal fun MainActivity.selDelete() {
        if (selIds.isEmpty()) {
            Toast.makeText(this, "先选任务", Toast.LENGTH_SHORT).show(); return
        }
        val n = selIds.size
        store.pendingTasks(day).filter { selIds.contains(it.id) }.forEach {
            runCatching { store.deleteTask(it.id, it.title) }
        }
        Toast.makeText(this, "已删除 $n 条", Toast.LENGTH_SHORT).show()
        setSelMode(false)
        onDataChanged()
    }

internal fun MainActivity.tagSelDialog() {
        if (selIds.isEmpty()) {
            Toast.makeText(this, "先选任务", Toast.LENGTH_SHORT).show(); return
        }
        val c = this
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        val et = EditText(c).apply {
            hint = "标签名，比如 数学"
            setSingleLine(true)
        }
        box.addView(et)
        val chips = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        val hs = android.widget.HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        }
        runCatching { store.tagStats() }.getOrDefault(emptyList()).take(12).forEach { (name, count) ->
            val tv = TextView(c).apply {
                text = "#$name"
                textSize = 11f
                setPadding(dp(9), dp(5), dp(9), dp(5))
                setTextColor(ContextCompat.getColor(c, R.color.primary))
                setBackgroundResource(R.drawable.bg_chip)
                setOnClickListener { et.setText(name) }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = dp(6)
            chips.addView(tv, lp)
        }
        if (chips.childCount > 0) {
            box.addView(hs, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
        }
        val dlg = androidx.appcompat.app.AlertDialog.Builder(c)
            .setTitle("给 ${selIds.size} 条任务打标签")
            .setView(box)
            .setPositiveButton("标记", null)
            .setNeutralButton("清除标签", null)
            .setNegativeButton("取消", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                applyTagToSel(et.text?.toString() ?: "")
                dlg.dismiss()
            }
            dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                applyTagToSel("")
                dlg.dismiss()
            }
        }
        dlg.show()
    }

internal fun MainActivity.applyTagToSel(tag: String) {
        val name = tag.trim()
        runCatching { store.tagTasks(selIds.toList(), name) }
        Toast.makeText(
            this,
            if (name.isEmpty()) "已清除标签" else "已标记 #$name",
            Toast.LENGTH_SHORT
        ).show()
        setSelMode(false)
        onDataChanged()
    }


    // ---------------- 页面 ----------------

internal fun MainActivity.todoMenu(t: Task) {
        val items = ArrayList(listOf("修改", "删除"))
        if (t.memoId > 0) items.add("定位到分组任务")
        AlertDialog.Builder(this)
            .setTitle(t.title)
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    0 -> TaskDialog.show(this, store, t, day, ::onDataChanged, onLocateMemo = ::locateMemo)
                    1 -> confirmDelete(t)
                    2 -> locateMemo(t.memoId)
                }
            }
            .show()
    }

    // ---------------- 一日回看 ----------------

/** 待办页时间轴：日 / 周 / 月 三视图切换（标题行固定在三栏顶部，不随内容走） */
internal fun MainActivity.applyDayView() {
    val dim = ContextCompat.getColor(this, R.color.textDim)
    val accent = Prefs.accentColor(this)
    findViewById<View>(R.id.scroll).visibility = if (dayView == 0) View.VISIBLE else View.GONE
    findViewById<View>(R.id.scrollWeek).visibility = if (dayView == 1) View.VISIBLE else View.GONE
    findViewById<View>(R.id.monthView).visibility = if (dayView == 2) View.VISIBLE else View.GONE
    listOf(R.id.btnCopy, R.id.btnNow, R.id.btnEdit).forEach {
        findViewById<View>(it).visibility = if (dayView == 0) View.VISIBLE else View.GONE
    }
    listOf(
        R.id.btnViewDay to 0, R.id.btnViewWeek to 1, R.id.btnViewMonth to 2
    ).forEach { (id, i) ->
        findViewById<TextView>(id).setTextColor(if (dayView == i) accent else dim)
    }
    if (dayView == 1) {
        val wv = findViewById<WeekView>(R.id.weekView)
        wv.dataOf = { d -> store.tasksOfDay(d) }
        wv.setDay(day)
    } else if (dayView == 2) {
        val mv = findViewById<MonthView>(R.id.monthView)
        mv.dataOf = { d -> store.tasksOfDay(d) }
        mv.setDay(day)
    }
}
