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

internal fun MainActivity.refreshReview() {
        applyReviewView()
        if (reviewWeek) {
            refreshReviewWeek()
            return
        }
        val sessions = store.sessionsOfDay(day)
        val done = store.doneTasksOfDay(day)
        val planned = store.tasksOfDay(day)
        val nowMs = System.currentTimeMillis()
        val focus = sessions.sumOf { s -> ((s.endMs ?: nowMs) - s.startMs - s.pausedMs).coerceAtLeast(0L) }

        tvDateR.text = T.fmtDate(day)
        tvSubR.text = "回看 · 计划 ${planned.size} 项 · 专注 ${T.fmtDurCn(focus)} · 完成 ${done.size} 项"

        // 左栏：今天计划要做的
        timelineR.blocks = planned.map { t ->
            val s = T.minutesOf(t.startMs ?: day)
            TimelineView.Block(
                id = t.id,
                title = pathTitle(t),
                startMin = s,
                endMin = (s + t.durMin).coerceAtMost(24 * 60),
                color = Ui.prioColor(this, t.prio),
                done = t.done,
                sub = (t.tag?.trim()?.takeIf { it.isNotEmpty() }?.let { "#$it · " } ?: "") +
                    "${T.fmtTime(t.startMs ?: day)}–${T.fmtTime((t.startMs ?: day) + t.durMin.toLong() * 60000)}" +
                    if (t.done) " · 已完成" else "",
                tag = t
            )
        }

        // 右栏：实际专注时段 + 完成时间
        timelineR.track = buildReviewTracks(day)
        timelineR.usageColumn = true
        timelineR.usage = buildTimelineUsage()
        timelineR.showNow = T.isToday(day)

        buildReviewStat(sessions, done, nowMs, focus)
        scrollR.post { if (firstReviewScroll) { firstReviewScroll = false; scrollRToNow() } }
    }

    /** 某一天的「专注时段 + 完成标记」（日视图右栏、周视图每列左半边共用） */
internal fun MainActivity.buildReviewTracks(dayMs: Long): List<TimelineView.Track> {
        val nowMs = System.currentTimeMillis()
        val sessions = store.sessionsOfDay(dayMs)
        val done = store.doneTasksOfDay(dayMs)
        val tracks = ArrayList<TimelineView.Track>()
        val timedIds = sessions.map { it.taskId }.toSet()
        sessions.forEach { s ->
            val end = s.endMs ?: nowMs
            val durMs = (end - s.startMs - s.pausedMs).coerceAtLeast(0L)
            val a = T.minutesOf(s.startMs)
            tracks.add(
                TimelineView.Track(
                    a, T.minutesOf(end).coerceAtLeast(a + 6),
                    (if (s.endMs == null) "⏱ " else "") + s.title + " · " + T.fmtDurCn(durMs),
                    Prefs.accentColor(this),
                    tag = s
                )
            )
        }
        done.filter { it.id !in timedIds }.forEach { t ->
            val at = t.doneAt ?: return@forEach
            val m = T.minutesOf(at)
            tracks.add(
                TimelineView.Track(
                    m, m + 10,
                    "✓ " + T.fmtTime(at) + " " + pathTitle(t),
                    ContextCompat.getColor(this, R.color.doneGreen),
                    marked = true,
                    tag = t
                )
            )
        }
        // 任务页里直接勾完成（没走时间轴）也要在回看里留一条 ✓
        runCatching {
            store.recordsOfDay(dayMs).filter { it.kind == "done" }.forEach { r ->
                val hit = done.any { it.id == r.taskId || it.originId == r.taskId }
                if (hit) return@forEach
                val m = T.minutesOf(r.ts)
                tracks.add(
                    TimelineView.Track(
                        m, m + 10,
                        "✓ " + T.fmtTime(r.ts) + " " + r.title,
                        ContextCompat.getColor(this, R.color.doneGreen),
                        marked = true,
                        tag = null
                    )
                )
            }
        }
        return tracks
    }

    /** 一日页时间轴：日视图 / 周视图（周视图只展示专注完成和软件使用）；标签在时间轴卡片顶部左侧 */
internal fun MainActivity.applyReviewView() {
        val accent = Prefs.accentColor(this)
        val dim = ContextCompat.getColor(this, R.color.textDim)
        findViewById<View>(R.id.scrollR).visibility = if (reviewWeek) View.GONE else View.VISIBLE
        findViewById<View>(R.id.scrollRWeek).visibility = if (reviewWeek) View.VISIBLE else View.GONE
        findViewById<View>(R.id.timelineRHeader).visibility = if (reviewWeek) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnBackfillTimer).visibility = if (reviewWeek) View.GONE else View.VISIBLE
        listOf(R.id.btnRViewDay to false, R.id.btnRViewWeek to true).forEach { (id, wk) ->
            val tv = findViewById<TextView>(id)
            tv.setTextColor(if (reviewWeek == wk) accent else dim)
            tv.background = ContextCompat.getDrawable(
                this, if (reviewWeek == wk) R.drawable.bg_chip_sel else R.drawable.bg_chip
            )
        }
        findViewById<TextView>(R.id.tvRViewHint).text =
            if (reviewWeek) "每列左 专注·完成 / 右 使用" else ""
    }

    /** 一日页周视图：周一到周日 7 天各自的「专注·完成」和「软件使用」，标题处给本周合计 */
internal fun MainActivity.refreshReviewWeek() {
        val nowMs = System.currentTimeMillis()
        val d = T.dayStartOf(T.dateOf(day))
        val dow = T.dateOf(d).dayOfWeek.value // 1 = 周一
        val mon = T.addDays(d, -(dow - 1).toLong())
        val wkView = findViewById<ReviewWeekView>(R.id.reviewWeekView)
        val focusMap = HashMap<Long, List<TimelineView.Track>>()
        val usageMap = HashMap<Long, List<TimelineView.UsageBar>>()
        val allSessions = ArrayList<Session>()
        val allDone = ArrayList<Task>()
        var usageMin = 0L
        for (i in 0..6) {
            val dd = T.addDays(mon, i.toLong())
            focusMap[dd] = buildReviewTracks(dd)
            val bars = usageBarsForDay(dd)
            usageMap[dd] = bars
            usageMin += bars.sumOf { it.durMin.toLong() }
            allSessions.addAll(store.sessionsOfDay(dd))
            allDone.addAll(store.doneTasksOfDay(dd))
        }
        wkView.focus = focusMap
        wkView.usage = usageMap
        wkView.setDay(day)
        val focus = allSessions.sumOf { ((it.endMs ?: nowMs) - it.startMs - it.pausedMs).coerceAtLeast(0L) }
        tvDateR.text = "${T.fmtDateOnly(mon)} – ${T.fmtDateOnly(T.addDays(mon, 6))}"
        tvSubR.text = "本周 · 专注 ${T.fmtDurCn(focus)} · 完成 ${allDone.size} 项 · 使用 ${T.fmtMinutes(usageMin.toInt())}"
        buildReviewStat(allSessions, allDone, nowMs, focus, "本周统计")
        // 这一周包含今天时，打开就把视图滚到当前时刻附近（只滚一次，翻周不打扰）
        val today0 = T.dayStart(nowMs)
        if (!reviewWeekScrolled && today0 in mon..T.addDays(mon, 6)) {
            reviewWeekScrolled = true
            val sv = findViewById<ScrollView>(R.id.scrollRWeek)
            sv.post {
                val y = wkView.yOfNow() - sv.height * 2 / 5
                sv.scrollTo(0, y.coerceAtLeast(0))
            }
        }
    }

    /** 一日页下半张卡：左环 + 右数字，口径与分类都能切 */

internal fun MainActivity.buildReviewStat(
        sessions: List<Session>,
        done: List<Task>,
        nowMs: Long,
        focus: Long,
        title: String = "今日统计"
    ) {
        findViewById<TextView>(R.id.btnStatMetric).text =
            if (statMetric == 0) "专注时长" else "完成任务"
        findViewById<TextView>(R.id.btnStatCat).text =
            if (statCat == 0) "按标签" else "按优先级"
        findViewById<TextView>(R.id.tvStatTitle).text = title

        val tasksById = runCatching { store.treeTasks().associateBy { it.id } }
            .getOrDefault(emptyMap())
        val value = LinkedHashMap<String, Double>()
        val colorOf = HashMap<String, Int>()
        val palette = intArrayOf(
            0xFF5B8DEF.toInt(), 0xFF52C4A0.toInt(), 0xFFF0A93B.toInt(),
            0xFFE0668C.toInt(), 0xFF8E7CE0.toInt(), 0xFF4FB6D6.toInt()
        )

        fun bucketOfTask(t: Task?): Pair<String, Int> =
            if (statCat == 0) {
                val name = t?.tag?.trim()?.takeIf { it.isNotEmpty() } ?: "未分类"
                name to palette[Math.abs(name.hashCode()) % palette.size]
            } else {
                val p = t?.prio ?: 1
                Ui.prioLabel(p) to Ui.prioColor(this, p)
            }

        if (statMetric == 0) {
            sessions.forEach { s ->
                val ms = ((s.endMs ?: nowMs) - s.startMs - s.pausedMs).coerceAtLeast(0L)
                if (ms <= 0) return@forEach
                val (k, c) = bucketOfTask(tasksById[s.taskId])
                value[k] = (value[k] ?: 0.0) + ms / 60000.0
                colorOf.putIfAbsent(k, c)
            }
        } else {
            done.forEach { t ->
                val (k, c) = bucketOfTask(t)
                value[k] = (value[k] ?: 0.0) + 1.0
                colorOf.putIfAbsent(k, c)
            }
        }

        val total = value.values.sum()
        val donut = findViewById<DonutView>(R.id.donut)
        donut.emptyTop = if (title.startsWith("本周")) "本周还没有数据" else "今天还没有数据"
        val box = findViewById<LinearLayout>(R.id.statList)
        box.removeAllViews()

        if (total <= 0.0) {
            donut.setData(emptyList(), "", "")
            box.addView(statLine("还没有" + if (statMetric == 0) "专注记录" else "完成记录", null, ""))
            return
        }
        val list = value.entries.sortedByDescending { it.value }
        donut.setData(
            list.map { DonutView.Slice(it.key, it.value.toFloat(), colorOf[it.key] ?: palette[0]) },
            if (statMetric == 0) T.fmtDurCn(focus) else "${done.size} 项",
            if (statMetric == 0) "专注" else "完成"
        )
        list.take(5).forEach { e ->
            val pct = (e.value / total * 100).toInt()
            val v = if (statMetric == 0) T.fmtDurCn((e.value * 60000L).toLong()) else "${e.value.toInt()} 项"
            box.addView(statLine(e.key, colorOf[e.key], v, pct))
        }
        if (list.size > 5) {
            box.addView(statLine("另外 ${list.size - 5} 类", null, ""))
        }
        box.addView(statLine("完成 ${done.size} 项 · 专注 ${T.fmtDurCn(focus)}", null, ""))
    }

    /** 统计右列的一行：圆点 + 名称 + 数值（· 百分比） */

internal fun MainActivity.statLine(name: String, color: Int?, right: String, pct: Int = -1): LinearLayout {
        val c = this
        return LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, dp(3))
            addView(View(c).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color ?: ContextCompat.getColor(c, R.color.textDim))
                }
            }, LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(5) })
            addView(TextView(c).apply {
                text = name
                textSize = 10.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(ContextCompat.getColor(c, R.color.text))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(c).apply {
                text = if (pct >= 0) "$right · $pct%" else right
                textSize = 9.5f
                isSingleLine = true
                setTextColor(ContextCompat.getColor(c, R.color.textDim))
            })
        }
    }

    /** 一日页右下角「补录计时」：挑今天已排的任务，填开始时间与时长，手工记一条 */
    /** 一日页「补录 / 添加记录」：左边今天已排任务一点就填，右边正常填任务名、开始时间、时长 */

internal fun MainActivity.backfillTimerDialog(defaultStartMin: Int? = null) {
        val c = this
        val planned = runCatching { store.tasksOfDay(day) }.getOrDefault(emptyList())

        var picked: Task? = planned.firstOrNull()
        var startMin = defaultStartMin?.coerceIn(0, 1439)
            ?: picked?.startMs?.let { T.minutesOf(it) }
            ?: T.minutesOf(System.currentTimeMillis())
        var durMin = picked?.durMin?.coerceAtLeast(5) ?: 30

        fun clock(m: Int): String {
            val cm = T.clockOfMin(m)
            return String.format(java.util.Locale.US, "%02d:%02d", cm / 60, cm % 60)
        }

        fun small(txt: String): TextView = TextView(c).apply {
            text = txt
            textSize = 10f
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            setPadding(0, dp(6), 0, dp(2))
        }

        // ---------- 右半边：任务名 / 开始时间 / 时长 ----------
        val rightBox = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        val etTitle = EditText(c).apply {
            hint = "任务名（可手填）"
            textSize = 13f
            setSingleLine(true)
            setTextColor(ContextCompat.getColor(c, R.color.text))
            setHintTextColor(ContextCompat.getColor(c, R.color.textDim))
        }
        val tvStart = chipText().apply { textSize = 12.5f }
        val etDur = EditText(c).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            textSize = 13f
            setSingleLine(true)
            setTextColor(ContextCompat.getColor(c, R.color.text))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val durRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        durRow.addView(etDur)
        durRow.addView(TextView(c).apply {
            text = " 分钟"
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
        })

        rightBox.addView(small("任务"))
        rightBox.addView(etTitle)
        rightBox.addView(small("开始时间"))
        rightBox.addView(tvStart)
        rightBox.addView(small("时长"))
        rightBox.addView(durRow)
        val tvHint = small("点左边已排的任务会直接填进来；也能自己起个名字，记一条独立记录").apply {
            setPadding(0, dp(10), 0, 0)
        }
        rightBox.addView(tvHint)

        // ---------- 左半边：今天已排，点一下填到右边 ----------
        val leftList = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val leftScroll = ScrollView(c).apply { addView(leftList) }

        lateinit var render: () -> Unit
        lateinit var rebuildLeft: () -> Unit

        render = {
            val cur = etTitle.text?.toString()?.trim().orEmpty()
            if (cur.isEmpty() && picked != null) etTitle.setText(picked!!.title)
            tvStart.text = "开始  " + clock(startMin)
            etDur.setText(durMin.toString())
        }

        rebuildLeft = {
            leftList.removeAllViews()
            if (planned.isEmpty()) {
                leftList.addView(small("今天还没有排任务").apply { setPadding(dp(2), dp(4), dp(2), dp(4)) })
            }
            planned.forEach { t ->
                val on = picked?.id == t.id
                leftList.addView(TextView(c).apply {
                    text = (t.startMs?.let { T.fmtTime(it) } ?: "--:--") + " " + pathTitle(t)
                    textSize = 10.5f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(ContextCompat.getColor(c, if (on) R.color.primary else R.color.text))
                    setPadding(dp(8), dp(7), dp(8), dp(7))
                    setBackgroundResource(if (on) R.drawable.bg_chip_sel else R.drawable.bg_chip)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4) }
                    setOnClickListener {
                        picked = t
                        etTitle.setText(t.title)
                        t.startMs?.let { startMin = T.minutesOf(it) }
                        durMin = t.durMin.coerceAtLeast(5)
                        render()
                        rebuildLeft()
                    }
                })
            }
        }

        tvStart.setOnClickListener {
            val cm = T.clockOfMin(startMin)
            android.app.TimePickerDialog(c, { _, h, m ->
                startMin = T.minOfClock(h, m)
                tvStart.text = "开始  " + clock(startMin)
            }, cm / 60, cm % 60, true).show()
        }

        render()
        rebuildLeft()

        val rowWrap = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(4), dp(16), 0)
        }
        rowWrap.addView(leftScroll, LinearLayout.LayoutParams(0, dp(212), 0.46f))
        rowWrap.addView(rightBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.54f))

        val dlg = androidx.appcompat.app.AlertDialog.Builder(c)
            .setTitle("补录 / 添加记录")
            .setView(rowWrap)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = etTitle.text?.toString()?.trim().orEmpty()
                if (title.isEmpty()) {
                    Toast.makeText(c, "先写个任务名", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val d = etDur.text?.toString()?.toIntOrNull()?.coerceIn(1, 1440) ?: 30
                val st = T.at(day, startMin)
                val en = st + d * 60000L
                // 名字没被改过才算挂在那个任务上，否则记一条独立记录
                val taskId = picked?.takeIf { it.title == title }?.id ?: 0L
                val id = store.addManualSession(taskId, title, st, en)
                if (id > 0) {
                    Toast.makeText(c, "已记一条：" + title + " " + T.fmtDurCn(en - st), Toast.LENGTH_SHORT).show()
                    dlg.dismiss()
                    onDataChanged()
                } else {
                    Toast.makeText(c, "保存失败", Toast.LENGTH_SHORT).show()
                }
            }
            runCatching {
                dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
            }
        }
        dlg.show()
    }

    /** 一日页时间轴点计划块：直接编辑 / 改完成 / 删除 */

internal fun MainActivity.reviewBlockMenu(t: Task) {
        val items = arrayOf("编辑任务", if (t.done) "标记未完成" else "标记完成", "统计", "删除")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(pathTitle(t))
            .setItems(items) { _, w ->
                when (w) {
                    0 -> TaskDialog.show(this, store, t, day, ::onDataChanged, onLocateMemo = ::locateMemo)
                    1 -> {
                        if (t.done) {
                            val old = t
                            store.setDone(t.id, false, t.title)
                            pushUndo("已取消完成") { store.restoreSnapshot(old) }
                            onDataChanged()
                        } else {
                            completeTask(t)
                        }
                    }
                    2 -> openTaskStats(t.title)
                    3 -> {
                        val snap = t
                        store.deleteTask(t.id, t.title)
                        pushUndo("已删除") { store.insertSnapshot(snap) }
                        onDataChanged()
                        Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

internal fun MainActivity.scrollRToNow() {
        val y = (T.minutesOf(System.currentTimeMillis()) / 60f * timelineR.hourHeightPx).toInt() -
            Ui.dp(this, 100f).toInt()
        scrollR.scrollTo(0, max(0, y))
    }

    /** 首屏滚到当前时刻附近。布局未完成时 scrollTo 会被钳到 0，所以多补几次。 */

internal fun MainActivity.scrollToNow() {
        val y = (T.minutesOf(System.currentTimeMillis()) / 60f * timeline.hourHeightPx).toInt() -
            Ui.dp(this, 100f).toInt()
        val apply = Runnable { scroll.scrollTo(0, max(0, y)) }
        scroll.post(apply)
        scroll.postDelayed(apply, 250)
        scroll.postDelayed(apply, 800)
    }

    // ---------------- 提醒 ----------------

internal fun MainActivity.currentDueTask(): Task? {
        if (!T.isToday(day)) return null
        val now = System.currentTimeMillis()
        return store.tasksOfDay(day).firstOrNull { t ->
            val s = t.startMs ?: return@firstOrNull false
            !t.done && now >= s && now < s + t.durMin.toLong() * 60_000L
        }
    }

internal fun MainActivity.updateDueBanner() {
        val due = currentDueTask()
        val overdue = store.overduePending(day).size
        when {
            due != null -> {
                dueTaskId = due.id
                layDue.visibility = View.VISIBLE
                tvDue.text = "到点了：${T.fmtTime(due.startMs!!)} · ${due.title}"
                btnDueDone.visibility = View.VISIBLE
            }
            overdue > 0 -> {
                dueTaskId = 0
                layDue.visibility = View.VISIBLE
                tvDue.text = "有 $overdue 项已过期未完成，已在待办区标红"
                btnDueDone.visibility = View.GONE
            }
            else -> {
                dueTaskId = 0
                layDue.visibility = View.GONE
            }
        }
    }

internal fun MainActivity.finishDue() {
        val id = dueTaskId
        if (id == 0L) return
        val t = store.getTask(id) ?: return
        completeTask(t)
    }

internal fun MainActivity.checkOverdue() {
        if (!Prefs.overdueAuto(this)) return
        val n = store.ensureOverdue()
        if (n > 0) refresh()
    }

internal fun MainActivity.focusTask(id: Long) {
        val t = store.getTask(id) ?: return
        val s = t.startMs
        if (s != null) {
            day = T.dayStart(s)
            refresh()
            switchPage(Page.TODO)
            blockActions(TimelineView.Block(t.id, t.title, T.minutesOf(s), 0, 0))
        } else {
            TaskDialog.show(this, store, t, day, ::onDataChanged, onLocateMemo = ::locateMemo)
        }
    }

    // ---------------- 时间轴块操作 ----------------

internal fun MainActivity.moveBlock(b: TimelineView.Block, startMin: Int) {
        val t = store.getTask(b.id) ?: return
        val old = t
        val s = T.at(day, startMin.coerceIn(0, 1439))
        pushUndo("已改时间") { store.restoreSnapshot(old) }
        store.schedule(t.id, s, t.durMin, t.title)
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(this, "「${t.title}」改到 ${T.fmtTime(s)}", Toast.LENGTH_SHORT).show()
    }

internal fun MainActivity.resizeBlock(b: TimelineView.Block, startMin: Int, endMin: Int) {
        val t = store.getTask(b.id) ?: return
        val old = t
        val st = startMin.coerceIn(0, 1439)
        pushUndo("已改时长") { store.restoreSnapshot(old) }
        val dur = (endMin - st).coerceIn(5, 1440)
        val s = T.at(day, st)
        store.schedule(t.id, s, dur, t.title)
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(
            this,
            "「${t.title}」${T.fmtTime(s)}–${T.fmtTime(s + dur.toLong() * 60000)}",
            Toast.LENGTH_SHORT
        ).show()
    }

    // ---------------- 拖动投放框：删除 / 复制 / 待办 ----------------

internal fun MainActivity.goDay(delta: Long) {
        // 一次滑动只翻一天：注入的滑动事件很密，不节流会一下跳好几天
        val now = System.currentTimeMillis()
        if (now - lastGoDayAt < 450) return
        lastGoDayAt = now
        day = when {
            // 一日页：周视图一次翻一周，日视图翻一天
            page == Page.REVIEW && reviewWeek -> T.addDays(day, delta * 7)
            page == Page.REVIEW -> T.addDays(day, delta)
            // 待办页时间轴：日 / 三日 / 周 / 月
            dayView == 1 -> T.addDays(day, delta * 3)
            dayView == 2 -> T.addDays(day, delta * 7)
            dayView == 3 -> {
                val d = T.dateOf(day)
                T.dayStartOf(d.plusMonths(delta))
            }
            else -> T.addDays(day, delta)
        }
        refresh()
    }

    /** 页面左右滑动切昨天 / 明天（拖块过程中不触发） */

internal fun MainActivity.canEditDay(): Boolean = true

internal fun MainActivity.applyEditUi() {
        btnEdit.text = if (editOn) "完成" else "编辑"
        btnEdit.setTextColor(if (editOn) Color.WHITE else Prefs.accentColor(this))
        btnEdit.setBackgroundResource(if (editOn) R.drawable.bg_chip_sel else R.drawable.bg_chip)
        val show = canEditDay()
        btnEdit.visibility = if (show) View.VISIBLE else View.GONE
        btnNow.visibility = View.VISIBLE
        timeline.editMode = editOn && show
        if (!show) editOn = false
    }

    /** 右下角「回到现在」：不是今天就先跳回今天，再滚到当前时刻 */

internal fun MainActivity.backToNow() {
        val today = T.dayStart(System.currentTimeMillis())
        val wasOther = day != today
        if (wasOther) {
            day = today
            editOn = false
            refresh()
        }
        switchPage(Page.TODO)
        scrollToNow()
        val h = T.fmtTime(System.currentTimeMillis())
        Toast.makeText(
            this,
            if (wasOther) "已回到今天 · 现在 $h" else "已定位到 $h",
            Toast.LENGTH_SHORT
        ).show()
    }

    /** 正常模式点任务：先看它几点到几点、多久、什么状态 */

internal fun MainActivity.blockInfo(b: TimelineView.Block) {
        val task = store.getTask(b.id) ?: return
        val startMs = task.startMs ?: return
        val endMs = startMs + task.durMin.toLong() * 60000
        val mins = (endMs - startMs) / 60000
        val state = when {
            task.done -> "已完成"
            task.resched == 1 -> "逾期后已重排"
            task.flag == 1 -> "逾期未完成"
            endMs < System.currentTimeMillis() -> "已过时间，未完成"
            startMs <= System.currentTimeMillis() -> "正在进行"
            else -> "待开始"
        }
        val msg = StringBuilder()
            .append("时间：").append(T.fmtTime(startMs)).append("–").append(T.fmtTime(endMs)).append("\n")
            .append("时长：").append(mins).append(" 分钟\n")
            .append("状态：").append(state).append("\n")
            .append("优先级：").append(Ui.prioLabel(task.prio))
        if (!task.note.isNullOrBlank()) msg.append("\n备注：").append(task.note)
        val fromMemo = if (task.memoId > 0) store.memoById(task.memoId) else null
        if (fromMemo != null) {
            msg.append("\n📝 来自分组任务：").append(fromMemo.title.ifBlank { "（无标题）" })
            msg.append("\n（点这段文字可以跳回分组任务）")
        }
        val dp = { v: Float -> Ui.dp(this, v).toInt() }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(4f), dp(20f), 0)
        }
        val tvMsg = TextView(this).apply {
            text = msg.toString()
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@blockInfo, R.color.textDim))
            setLineSpacing(dp(4f).toFloat(), 1f)
        }
        box.addView(tvMsg)
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10f), 0, dp(2f))
        }
        var dlgRef: AlertDialog? = null
        fun action(label: String, primary: Boolean, onClick: () -> Unit) {
            btnRow.addView(TextView(this).apply {
                text = label
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                setPadding(0, dp(9f), 0, dp(9f))
                setTextColor(if (primary) 0xFFFFFFFF.toInt() else ContextCompat.getColor(this@blockInfo, R.color.primary))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(10f).toFloat()
                    setColor(if (primary) ContextCompat.getColor(this@blockInfo, R.color.primary)
                    else ContextCompat.getColor(this@blockInfo, R.color.primarySoft))
                }
                setOnClickListener {
                    dlgRef?.dismiss()
                    onClick()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6f)
            })
        }
        action("计时", false) { startTimerFor(task) }
        action(if (task.done) "取消完成" else "完成", false) {
            if (task.done) {
                store.setDone(task.id, false, task.title)
                refresh()
            } else {
                completeTask(task)
            }
        }
        action("修改", false) {
            TaskDialog.show(this, store, task, day, ::onDataChanged, onLocateMemo = ::locateMemo)
        }
        action("统计", true) {
            // 同名任务（周期任务、复制出来的那些）都算在一起
            openTaskStats(task.title)
        }
        box.addView(btnRow)
        val dlg = AlertDialog.Builder(this)
            .setTitle(task.title)
            .setView(box)
            .setNegativeButton("关闭", null)
            .create()
        dlgRef = dlg
        dlg.show()
        if (fromMemo != null) {
            runCatching {
                tvMsg.setOnClickListener {
                    dlg.dismiss()
                    locateMemo(fromMemo.id)
                }
            }
        }
    }

internal fun MainActivity.blockActions(b: TimelineView.Block) {
        if (!editOn) {
            blockInfo(b)
            return
        }
        val task = store.getTask(b.id) ?: return
        val startMs = task.startMs ?: return
        TaskDialog.show(this, store, task, day, ::onDataChanged, onLocateMemo = ::locateMemo)
    }

internal fun MainActivity.blockActionsOld(b: TimelineView.Block) {
        val task = store.getTask(b.id) ?: return
        val startMs = task.startMs ?: return
        val labels = arrayOf("计时", if (task.done) "取消完成" else "完成", "修改", "删除")
        AlertDialog.Builder(this)
            .setTitle("${T.fmtTime(startMs)} · ${task.title}")
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> {
                        TimerMan.start(this, task.id, task.title)
                        syncTimerFloat()
                        Toast.makeText(this, "开始计时：${task.title}", Toast.LENGTH_SHORT).show()
                    }
                    1 -> {
                        if (!task.done) {
                            completeTask(task)
                        } else {
                            store.setDone(task.id, false, task.title)
                        }
                        refresh()
                        Remind.scheduleAll(this, store)
                    }
                    2 -> TaskDialog.show(this, store, task, day, ::onDataChanged, onLocateMemo = ::locateMemo)
                    3 -> confirmDelete(task)
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

internal fun MainActivity.quickCreate(minute: Int) {
        val start = T.at(day, minute)
        AlertDialog.Builder(this)
            .setTitle("在 ${T.fmtTime(start)} 新建任务？")
            .setPositiveButton("新建") { _, _ ->
                TaskDialog.show(this, store, null, day, ::onDataChanged, presetStart = start, onLocateMemo = ::locateMemo)
            }
            .setNegativeButton("取消", null)
            .show()
    }

internal fun MainActivity.editEntry(e: ReviewEntry) {
        if (e.kind == "timer") {
            val s = store.sessionsOfDay(day).firstOrNull { it.id == e.refId }
            if (s != null) editSession(s) else refreshReview()
        } else {
            editRecordTime(e)
        }
    }

    /** 一日页右栏点一条记录：调整 / 删除 / 在这一点再加一条 */

internal fun MainActivity.sessionMenu(s: Session) {
        val c = this
        val end = s.endMs ?: System.currentTimeMillis()
        val durMs = (end - s.startMs - s.pausedMs).coerceAtLeast(0L)
        val head = s.title + "  " + T.fmtTime(s.startMs) + "–" +
            (if (s.endMs == null) "进行中" else T.fmtTime(end)) + "  ·  " + T.fmtDurCn(durMs)
        val items = arrayOf("调整这条记录", "在同一点再加一条", "同名统计", "删除这条记录")
        AlertDialog.Builder(c)
            .setTitle(head)
            .setItems(items) { _, w ->
                when (w) {
                    0 -> editSession(s)
                    1 -> backfillTimerDialog(T.minutesOf(s.startMs))
                    2 -> {
                        // 同名统计：这条专注记录的名字下，所有专注时段和完成记录一起看
                        openTaskStats(s.title)
                    }
                    3 -> AlertDialog.Builder(c)
                        .setTitle("删除这条记录？")
                        .setMessage(s.title + " · " + T.fmtDurCn(durMs) + "\n删掉后专注时长与统计会一起减掉，可以马上撤销。")
                        .setPositiveButton("删除") { _, _ ->
                            store.deleteSession(s.id)
                            pushUndo("已删除记录") { store.restoreSession(s) }
                            onDataChanged()
                            Toast.makeText(c, "已删除记录", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            .show()
    }

    /** 调整一条记录：改名字、改开始时间、改时长（分钟） */

internal fun MainActivity.editSession(s: Session) {
        val c = this
        var start = s.startMs
        var durMin = (((s.endMs ?: System.currentTimeMillis()) - s.startMs - s.pausedMs) / 60000)
            .toInt().coerceIn(1, 1440)

        fun clock(ms: Long): String = T.fmtDate(ms) + " " + T.fmtTime(ms)

        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), 0)
        }
        fun label(txt: String): TextView = TextView(c).apply {
            text = txt
            textSize = 10f
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
            setPadding(0, dp(8), 0, dp(2))
        }

        val etTitle = EditText(c).apply {
            setText(s.title)
            textSize = 13f
            setSingleLine(true)
            setTextColor(ContextCompat.getColor(c, R.color.text))
        }
        val tvStart = chipText().apply { textSize = 12.5f }
        val etDur = EditText(c).apply {
            setText(durMin.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            textSize = 13f
            setSingleLine(true)
            setTextColor(ContextCompat.getColor(c, R.color.text))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val durRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        durRow.addView(etDur)
        durRow.addView(TextView(c).apply {
            text = " 分钟"
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(c, R.color.textDim))
        })

        fun renderStart() {
            tvStart.text = "开始  " + clock(start)
        }
        renderStart()

        tvStart.setOnClickListener {
            Pickers.dateTime(c, start) { start = it; renderStart() }
        }

        box.addView(label("任务"))
        box.addView(etTitle)
        box.addView(label("开始时间"))
        box.addView(tvStart)
        box.addView(label("时长"))
        box.addView(durRow)

        val dlg = AlertDialog.Builder(c)
            .setTitle("调整记录")
            .setView(box)
            .setPositiveButton("保存", null)
            .setNeutralButton("删除", null)
            .setNegativeButton("取消", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = etTitle.text?.toString()?.trim().orEmpty()
                if (title.isEmpty()) {
                    Toast.makeText(c, "先写个任务名", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val d = etDur.text?.toString()?.toIntOrNull()?.coerceIn(1, 1440) ?: durMin
                store.updateSessionFull(s.id, title, start, start + d * 60000L)
                dlg.dismiss()
                refreshReview()
                Toast.makeText(c, "已保存", Toast.LENGTH_SHORT).show()
            }
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dlg.dismiss()
                store.deleteSession(s.id)
                pushUndo("已删除记录") { store.restoreSession(s) }
                onDataChanged()
                Toast.makeText(c, "已删除记录", Toast.LENGTH_SHORT).show()
            }
        }
        dlg.show()
    }

internal fun MainActivity.chipText(): TextView {
    val act: MainActivity = this
    return TextView(act).apply {
        textSize = 13f
        setTextColor(ContextCompat.getColor(act, R.color.text))
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setBackgroundResource(R.drawable.bg_chip)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }
}

internal fun MainActivity.editRecordTime(e: ReviewEntry) {
    val act: MainActivity = this
        var ts = e.startMs
        val tv = TextView(this).apply {
            textSize = 13f
            setTextColor(ContextCompat.getColor(act, R.color.text))
            text = "时间：${T.fmtDate(ts)} ${T.fmtTime(ts)}"
            setPadding(dp(20), dp(20), dp(20), dp(20))
            setOnClickListener {
                Pickers.dateTime(act, ts) { picked ->
                    ts = picked
                    text = "时间：${T.fmtDate(ts)} ${T.fmtTime(ts)}"
                }
            }
        }
        AlertDialog.Builder(this)
            .setTitle("调整记录时间")
            .setView(tv)
            .setPositiveButton("保存") { _, _ ->
                store.updateRecordTime(e.refId, ts)
                refreshReview()
            }
            .setNegativeButton("取消", null)
            .show()
    }

internal fun MainActivity.deleteEntry(e: ReviewEntry) {
        val what = if (e.kind == "timer") "这段计时" else "这条记录"
        AlertDialog.Builder(this)
            .setMessage("删除${what}？只影响回看记录，不影响任务本身。")
            .setPositiveButton("删除") { _, _ ->
                if (e.kind == "timer") store.deleteSession(e.refId) else store.deleteRecord(e.refId)
                refreshReview()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------- 更多 ----------------

internal fun MainActivity.showMore(anchor: View) {
        val pop = PopupMenu(this, anchor)
        pop.menu.add(0, 1, 0, "复制本日日程到明天")
        pop.menu.add(0, 2, 1, "从往日复制日程")
        pop.menu.add(0, 3, 2, "导出备份（JSON）")
        pop.menu.add(0, 4, 3, "导入备份（JSON）")
        pop.menu.add(0, 5, 4, "功能说明与数据位置")
        pop.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> copyToNextDay()
                2 -> copyFromPast()
                3 -> exportLauncher.launch("yiri-backup-${T.dateOf(System.currentTimeMillis())}.json")
                4 -> confirmImport()
                5 -> about()
            }
            true
        }
        pop.show()
    }

internal fun MainActivity.copyToNextDay() {
        copyDayWithPicker(day, T.addDays(day, 1))
    }

internal fun MainActivity.copyFromPast() {
        val days = store.daysWithSchedule(day, 30)
        if (days.isEmpty()) {
            Toast.makeText(this, "还没有可复制的历史日程", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = days.map { "${T.fmtDate(it.first)}（${it.second} 项）" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("把哪一天的日程复制到 ${T.fmtDate(day)}？")
            .setItems(labels) { _, which ->
                copyDayWithPicker(days[which].first, day)
            }
            .setNegativeButton("取消", null)
            .show()
    }

/** 复制日程前先挑：把来源那天排了时间的任务列出来，默认全选，可逐条勾掉（v3.17.1） */
internal fun MainActivity.copyDayWithPicker(fromDay: Long, toDay: Long) {
        val src = store.tasksOfDay(fromDay).filter { it.startMs != null }
        if (src.isEmpty()) {
            Toast.makeText(this, "这一天还没有日程可复制", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = src.map {
            T.fmtTime(it.startMs ?: 0L) + "  " + it.title + (if (it.done) "（已完成）" else "")
        }.toTypedArray()
        val checked = BooleanArray(src.size) { true }
        AlertDialog.Builder(this)
            .setTitle("选择要复制到 ${T.fmtDate(toDay)} 的日程")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("复制") { _, _ ->
                val ids = src.indices.filter { checked[it] }.map { src[it].id }.toSet()
                if (ids.isEmpty()) {
                    Toast.makeText(this, "没有勾选日程", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val n = store.copyDaySelected(fromDay, toDay, ids)
                refresh()
                Remind.scheduleAll(this, store)
                Toast.makeText(this, "已复制 $n 项到 ${T.fmtDate(toDay)}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }
