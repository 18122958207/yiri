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

internal fun MainActivity.quadName(q: Int): String = when (q) {
        1 -> "分级"
        2 -> "周期"
        3 -> "临时"
        else -> "紧急"
    }

internal fun MainActivity.quadColor(q: Int): Int = when (q) {
        1 -> ContextCompat.getColor(this, R.color.accent1)
        2 -> ContextCompat.getColor(this, R.color.accent2)
        3 -> ContextCompat.getColor(this, R.color.textDim)
        else -> ContextCompat.getColor(this, R.color.warn)
    }

internal fun MainActivity.refreshTree() {
        bodyRows.clear()
        buildQuads()
    }

    /** 四象限：每格自带标题、任务行、右下角 ＋ */

internal fun MainActivity.buildQuads() {
    val act: MainActivity = this
        val all = runCatching { store.bodies() }.getOrDefault(emptyList())
        val byParent = all.groupBy { it.parentId }
        val boxes = listOf(
            findViewById<LinearLayout>(R.id.quad1),
            findViewById<LinearLayout>(R.id.quad2),
            findViewById<LinearLayout>(R.id.quad3),
            findViewById<LinearLayout>(R.id.quad4)
        )
        for (q in 1..4) {
            val box = boxes[q - 1]
            box.removeAllViews()
            val roots = all.filter { it.quad == q && it.parentId == 0L }
            box.addView(quadHeader(q, roots.size))

            if (roots.isEmpty()) {
                box.addView(TextView(this).apply {
                    text = "还没有任务"
                    textSize = 11f
                    setTextColor(ContextCompat.getColor(act, R.color.textDim))
                    setPadding(dp(12), dp(2), dp(12), dp(10))
                })
            } else {
                roots.forEach { addBodyRow(box, it, 0, byParent, q) }
            }
            box.addView(quadAddButton(q))
        }

        val total = all.count { it.parentId == 0L }
        val doneN = all.count { it.parentId == 0L && it.done }
        tvTreeSub?.text = "共 $total 个任务 · 已完成 $doneN · 长按拖进待办区"
    }

internal fun MainActivity.quadHeader(q: Int, n: Int): View {
    val act: MainActivity = this
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(9), dp(10), dp(5))
        }
        row.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(3), dp(12))
            setBackgroundColor(quadColor(q))
        })
        row.addView(TextView(this).apply {
            text = quadName(q)
            textSize = 13f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(act, R.color.text))
            setPadding(dp(7), 0, 0, 0)
        })
        row.addView(TextView(this).apply {
            text = if (n > 0) " $n" else ""
            textSize = 11f
            setTextColor(quadColor(q))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        return row
    }

    /** 右下角的新建按钮：建出来的任务自动归这一格 */

internal fun MainActivity.quadAddButton(q: Int): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), dp(2))
        }
        row.addView(TextView(this).apply {
            text = "＋"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(quadColor(q))
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(26))
            setOnClickListener { newBody(q) }
        })
        return row
    }

internal fun MainActivity.addBodyRow(
        box: LinearLayout,
        t: Task,
        level: Int,
        byParent: Map<Long, List<Task>>,
        quad: Int
    ) {
        val row = layoutInflater.inflate(R.layout.item_tree, box, false)
        val arrow = row.findViewById<TextView>(R.id.tvArrow)
        val check = row.findViewById<TextView>(R.id.tvCheck)
        val name = row.findViewById<TextView>(R.id.tvTreeName)
        val prog = row.findViewById<TextView>(R.id.tvTreeProg)
        val state = row.findViewById<TextView>(R.id.tvTreeState)
        val addChild = row.findViewById<TextView>(R.id.btnTreeChild)
        val more = row.findViewById<TextView>(R.id.btnTreeMore)

        val kids = byParent[t.id] ?: emptyList()
        val accent = ContextCompat.getColor(this, R.color.primary)
        val dim = ContextCompat.getColor(this, R.color.textDim)

        row.setPadding(dp(6 + level * 14), row.paddingTop, row.paddingEnd, row.paddingBottom)

        if (quad == 1) {
            arrow.visibility = if (kids.isEmpty()) View.INVISIBLE else View.VISIBLE
            arrow.text = if (collapsedTree.contains(t.id)) "▸" else "▾"
            arrow.setOnClickListener {
                if (collapsedTree.contains(t.id)) collapsedTree.remove(t.id) else collapsedTree.add(t.id)
                refreshTree()
            }
        } else {
            arrow.visibility = View.GONE
        }

        check.setOnClickListener { toggleBodyDone(t) }

        name.text = t.title
        name.setTypeface(null, if (level == 0) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        name.setTextColor(if (t.done) dim else ContextCompat.getColor(this, R.color.text))

        // 分级象限按叶子算进度
        if (quad == 1 && kids.isNotEmpty()) {
            fun leaves(x: Task): List<Task> {
                val ks = byParent[x.id] ?: emptyList()
                return if (ks.isEmpty()) listOf(x) else ks.flatMap { leaves(it) }
            }
            val lf = leaves(t)
            val dn = lf.count { it.done }
            prog.visibility = View.VISIBLE
            prog.text = "$dn/${lf.size} · ${if (lf.isEmpty()) 0 else dn * 100 / lf.size}%"
            prog.setTextColor(if (dn == lf.size) accent else dim)
        } else {
            prog.visibility = View.GONE
        }

        // 状态：周期显示周期描述，其余显示对待办/时间轴的联动状态
        val today = T.dayStart(System.currentTimeMillis())
        val inst = runCatching { store.instanceOfDay(t.id, today) }.getOrNull()
        val cycDone = t.cycle > 0 && inst != null && inst.done
        check.text = if (t.done || cycDone) "●" else "○"
        check.setTextColor(if (t.done || cycDone) accent else dim)
        when {
            t.done -> { state.text = "已完成"; state.setTextColor(dim) }
            cycDone -> {
                state.text = cycleLabel(t) + " · 本轮已完成"
                state.setTextColor(dim)
            }
            t.cycle > 0 -> { state.text = cycleLabel(t); state.setTextColor(ContextCompat.getColor(this, R.color.accent2)) }
            inst != null && inst.startMs != null -> { state.text = "已安排 " + T.fmtTime(inst.startMs); state.setTextColor(accent) }
            inst != null -> { state.text = "在待办区"; state.setTextColor(dim) }
            else -> { state.text = "未安排"; state.setTextColor(ContextCompat.getColor(this, R.color.warn)) }
        }

        addChild.visibility = if (quad == 1) View.VISIBLE else View.GONE
        addChild.setOnClickListener { newBody(quad, t.id) }
        more.setOnClickListener { bodyMore(t) }

        row.setOnClickListener { bodyActions(t) }
        row.setOnLongClickListener {
            startBodyDrag(t)
            true
        }

        box.addView(row)
        bodyRows[row] = t

        if (quad == 1 && kids.isNotEmpty() && !collapsedTree.contains(t.id)) {
            kids.forEach { addBodyRow(box, it, level + 1, byParent, quad) }
        }
    }

internal fun MainActivity.cycleLabel(t: Task): String = when (t.cycle) {
        1 -> "每天"
        2 -> "每周 " + (t.cycleDays ?: "").split(",").filter { it.isNotBlank() }
            .mapNotNull { it.trim().toIntOrNull() }
            .joinToString("") { "周" + "一二三四五六日".getOrNull(it - 1).toString() }
        3 -> "每 ${t.cycleN} 天"
        else -> "无周期"
    }

    // ---------- 新建 / 编辑本体 ----------

internal fun MainActivity.newBody(quad: Int, parentId: Long = 0) {
        BodyDialog.show(
            this, store, null, quad, parentId,
            onSaved = { old, id ->
                if (old == null && id > 0) {
                    val t = store.getTask(id)
                    pushUndo("已新建") { if (t != null) store.deleteBody(t) }
                } else if (old != null) {
                    pushUndo("已修改") { store.updateTask(old) }
                }
                refreshTree()
            }
        )
    }

internal fun MainActivity.toggleBodyDone(t: Task) {
        if (t.cycle > 0) {
            // 周期任务不封存：勾完成 = 这一轮做完了，本体留着继续排下一轮
            val today = T.dayStart(System.currentTimeMillis())
            val inst = runCatching { store.instanceOfDay(t.id, today) }.getOrNull()
            if (inst != null && !inst.done) {
                completeTask(inst)
            } else {
                AlertDialog.Builder(this)
                    .setTitle("确认完成这一轮")
                    .setMessage(pathTitle(t) + "\n\n周期不会断，下一轮照常生成。")
                    .setPositiveButton("完成") { _, _ ->
                        store.writeRaw(
                            "UPDATE tasks SET last_done_ms = ?, updated_ms = ? WHERE _id = ?",
                            arrayOf(
                                System.currentTimeMillis().toString(),
                                System.currentTimeMillis().toString(),
                                t.id.toString()
                            )
                        )
                        refreshTree()
                        Toast.makeText(this, "这一轮记下了，下一轮照常来", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            return
        }
        val old = store.getTask(t.id) ?: return
        val target = !t.done
        if (target) {
            AlertDialog.Builder(this)
                .setTitle("确认完成")
                .setMessage(pathTitle(t) + "\n\n子任务会一起标记完成。")
                .setPositiveButton("完成") { _, _ -> applyBodyDone(t, old, true) }
                .setNegativeButton("取消", null)
                .show()
        } else {
            applyBodyDone(t, old, false)
        }
    }

internal fun MainActivity.applyBodyDone(t: Task, old: Task, target: Boolean) {
        store.setDoneCascade(t.id, target, true)
        pushUndo(if (target) "已完成" else "已取消完成") { store.restoreSnapshot(old) }
        refreshTree()
        refreshTodo()
        Remind.scheduleAll(this, store)
        syncChanged()
    }

internal fun MainActivity.bodyActions(t: Task) {
        val items = arrayListOf("完成 / 取消完成", "编辑", "放进待办区")
        val acts = arrayListOf<() -> Unit>(
            { toggleBodyDone(t) },
            { newBody(t.quad, t.parentId) },
            { pushBodyToTodo(t) }
        )
        val today = T.dayStart(System.currentTimeMillis())
        val inst = runCatching { store.instanceOfDay(t.id, today) }.getOrNull()
        if (inst != null) {
            items.add("跳到它今天的待办")
            acts.add { locateInstance(inst) }
        }
        AlertDialog.Builder(this)
            .setTitle(t.title)
            .setItems(items.toTypedArray()) { _, i -> acts[i]() }
            .show()
    }

internal fun MainActivity.bodyMore(t: Task) {
        AlertDialog.Builder(this)
            .setItems(arrayOf("编辑（含周期）", "放进待办区", "删除（连同待办）")) { _, i ->
                when (i) {
                    0 -> newBody(t.quad, t.parentId)
                    1 -> pushBodyToTodo(t)
                    2 -> AlertDialog.Builder(this)
                        .setMessage("删除「${t.title}」？它已经生成的待办任务会一起删掉。")
                        .setPositiveButton("删除") { _, _ ->
                            val snap = store.getTask(t.id)
                            val kids = runCatching { store.instancesOf(t.id) }.getOrDefault(emptyList())
                            store.deleteBody(t)
                            if (snap != null) pushUndo("已删除") {
                                store.insertSnapshot(snap)
                                kids.forEach { store.insertSnapshot(it) }
                            }
                            refreshTree(); refreshTodo(); syncChanged()
                        }
                        .setNegativeButton("取消", null).show()
                }
            }.show()
    }

    /** 本体 → 待办任务（有固定时间点就直接落到时间轴） */

internal fun MainActivity.pushBodyToTodo(b: Task): Long {
        val today = T.dayStart(System.currentTimeMillis())
        val exist = runCatching { store.instanceOfDay(b.id, today) }.getOrNull()
        if (exist != null) {
            Toast.makeText(this, "今天这条已经在待办/时间轴里了", Toast.LENGTH_SHORT).show()
            locateInstance(exist)
            return exist.id
        }
        val start = if (b.bodyTime >= 0) T.at(today, b.bodyTime) else null
        val id = store.addTask(
            b.title, b.note, b.prio, start, b.durMin,
            inTodo = 1, isBody = 0, originId = b.id, forDay = today,
            tag = b.tag
        )
        pushUndo("已放进待办") { store.deleteTask(id, b.title) }
        refreshTree(); refreshTodo(); Remind.scheduleAll(this, store); syncChanged()
        Toast.makeText(
            this,
            if (start != null) "已排到 ${T.fmtTime(start)}" else "已放进待办区",
            Toast.LENGTH_SHORT
        ).show()
        return id
    }

internal fun MainActivity.locateInstance(t: Task) {
        switchPage(Page.TODO)
        day = if (t.startMs != null) T.dayStart(t.startMs) else T.dayStart(System.currentTimeMillis())
        refresh()
        if (t.startMs != null) locateTask(t) else Toast.makeText(this, "它现在在待办区", Toast.LENGTH_SHORT).show()
    }

    /** 周期任务：到日子就生成当天的待办（有固定时间点直接进时间轴） */
    /**
     * 周期任务预排：每天刷新时把「今天起 7 天内」该做的日子都生成待办任务，
     * 已有实例的日子跳过，所以不会重复；过了今天这页就自动往后补一天，窗口始终往前滚 7 天。
     */

internal fun MainActivity.ensureCycles() {
        runCatching {
            val today = T.dayStart(System.currentTimeMillis())
            val window = 7
            store.bodies().filter { it.cycle > 0 && !it.done }.forEach { b ->
                for (i in 0 until window) {
                    val d = today + i * T.DAY
                    if (!store.cycleDue(b, d)) continue
                    if (store.instanceOfDay(b.id, d) != null) continue
                    val start = if (b.bodyTime >= 0) T.at(d, b.bodyTime) else null
                    // 实例 uuid = 本体 uuid + 日期，另一台生成的同一天实例会合并而不是重复
                    val ou = store.uuidOfTask(b.id)
                    store.addTask(
                        b.title, b.note, b.prio, start, b.durMin,
                        inTodo = 1, isBody = 0, originId = b.id, forDay = d,
                        uuid = if (ou.isNullOrBlank()) null else "$ou@$d",
                        tag = b.tag
                    )
                }
            }
        }
    }

    // ---------- 拖动本体：右侧 删除 / 待办 / 取消 ----------

    /** 屏幕坐标命中了哪一行本体任务 */

internal fun MainActivity.bodyRowAt(rawX: Float, rawY: Float): Task? {
        val loc = IntArray(2)
        for ((v, t) in bodyRows) {
            if (v.width <= 0 || v.height <= 0 || v.visibility != View.VISIBLE) continue
            v.getLocationOnScreen(loc)
            if (rawX >= loc[0] && rawX <= loc[0] + v.width &&
                rawY >= loc[1] && rawY <= loc[1] + v.height
            ) return t
        }
        return null
    }

internal fun MainActivity.startBodyDrag(t: Task) {
        dragBody = t
        zoneMode = 1
        applyZoneLabels()
        showDropUi(true)
        showRing(lastTouchX, lastTouchY)
        val g = ensureTreeGhost()
        g.visibility = View.VISIBLE
        g.text = "拖到「待办」放进待办区"
        g.translationX = lastTouchX - g.width / 2f
        g.translationY = lastTouchY - g.height / 2f
        bodyDragActive = true
    }

internal fun MainActivity.ensureTreeGhost(): TextView {
        treeGhost?.let { return it }
        val v = TextView(this)
        v.textSize = 12f
        v.typeface = android.graphics.Typeface.DEFAULT_BOLD
        v.setTextColor(ContextCompat.getColor(this, R.color.primary))
        v.setBackgroundResource(R.drawable.bg_float)
        v.setPadding(26, 14, 26, 14)
        v.elevation = 14f
        val lp = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        findViewById<android.widget.FrameLayout>(R.id.root).addView(v, lp)
        treeGhost = v
        return v
    }

internal fun MainActivity.bodyMove(rawX: Float, rawY: Float) {
        val g = treeGhost ?: return
        g.translationX = rawX - g.width / 2f
        g.translationY = rawY - g.height / 2f
        val z = dropZoneAt(rawX, rawY)
        setHover(z)
        g.text = when (z) {
            DropKind.PENDING -> "松手放进待办区"
            DropKind.DELETE -> "松手删除这个任务"
            DropKind.CANCEL -> "松手取消"
            else -> "拖到「待办」放进待办区"
        }
    }

internal fun MainActivity.bodyDrop() {
        val t = dragBody
        val z = lastZone
        endBodyDrag()
        if (t == null) return
        when (z) {
            DropKind.PENDING -> pushBodyToTodo(t)
            DropKind.DELETE -> AlertDialog.Builder(this)
                .setMessage("删除「${t.title}」？它已经生成的待办任务会一起删掉。")
                .setPositiveButton("删除") { _, _ ->
                    val snap = store.getTask(t.id)
                    val kids = runCatching { store.instancesOf(t.id) }.getOrDefault(emptyList())
                    store.deleteBody(t)
                    if (snap != null) pushUndo("已删除") {
                        store.insertSnapshot(snap)
                        kids.forEach { store.insertSnapshot(it) }
                    }
                    refreshTree(); refreshTodo(); syncChanged()
                }
                .setNegativeButton("取消", null).show()
            DropKind.CANCEL -> Toast.makeText(this, "已取消", Toast.LENGTH_SHORT).show()
            else -> Toast.makeText(this, "松手位置没在框里，已取消", Toast.LENGTH_SHORT).show()
        }
    }

internal fun MainActivity.endBodyDrag() {
        bodyDragActive = false
        lastZone = DropKind.NONE
        dragBody = null
        treeGhost?.visibility = View.GONE
        showDropUi(false)
        zoneMode = 0
        applyZoneLabels()
        setHover(DropKind.NONE)
    }

internal fun MainActivity.registerCreateUndo(old: Task?, newId: Long) {
        if (old == null && newId > 0) {
            val t = store.getTask(newId)
            pushUndo("已新建") { if (t != null) store.deleteTask(t.id, t.title) }
        }
    }
