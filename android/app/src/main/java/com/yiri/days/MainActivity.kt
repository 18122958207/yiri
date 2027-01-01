package com.yiri.days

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
import android.view.View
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

class MainActivity : AppCompatActivity() {

    private enum class Page { TODO, TREE, REVIEW, SETTINGS }

    private lateinit var store: Store
    private lateinit var timeline: TimelineView
    private lateinit var scroll: ScrollView
    private lateinit var boxBottom: LinearLayout
    private lateinit var boxTimeline: View
    private lateinit var splitBox: android.widget.LinearLayout
    private lateinit var boxRTimeline: View
    private lateinit var boxRList: View
    private lateinit var gapMid: View
    private var btStatusView: TextView? = null
    private var btPending: (() -> Unit)? = null
    private lateinit var adapter: TodoAdapter
    private lateinit var rv: RecyclerView
    private lateinit var rvPlan: RecyclerView
    private lateinit var planAdapter: PlanAdapter
    private lateinit var btnEdit: TextView
    private lateinit var btnNow: TextView
    private lateinit var boxDrops: View
    private lateinit var dropDelete: TextView
    private lateinit var dropCopy: TextView
    private lateinit var dropPending: TextView
    private var btnUndo: TextView? = null
    private var undoAction: (() -> Unit)? = null
    private var undoRunnable: Runnable? = null
    private var hoverZone = DropKind.NONE
    private var editOn = false
    private lateinit var tvPlanTitle: TextView
    private lateinit var tvPlanEmpty: TextView

    private lateinit var timelineR: TimelineView
    private lateinit var scrollR: ScrollView
    private lateinit var reviewAdapter: ReviewAdapter
    private lateinit var rvRecords: RecyclerView
    private lateinit var tvEmptyR: TextView

    private lateinit var tvDate: TextView
    private lateinit var tvSub: TextView
    private lateinit var tvDateR: TextView
    private lateinit var tvSubR: TextView
    private lateinit var tvTodoTitle: TextView
    private lateinit var tvTodoEmpty: TextView
    private lateinit var layDue: View
    private lateinit var tvDue: TextView
    private lateinit var btnDueDone: TextView

    private lateinit var pageTodo: View
    private lateinit var pageReview: View
    private lateinit var pageSettings: View
    private lateinit var pageTree: View
    private lateinit var rvTree: RecyclerView
    private lateinit var treeAdapter: TreeAdapter
    private lateinit var tvTreeEmpty: TextView
    private lateinit var treeTimeline: TimelineView
    private lateinit var treeScroll: ScrollView
    private lateinit var treeDragLayer: View
    private var treeGhost: TextView? = null
    private var treeDragTask: Task? = null
    private var treeDragActive = false
    private var treeHoverMin = -1
    private var treeZoneRects: List<Pair<Int, android.graphics.Rect>> = emptyList()
    private var lastTreeZone = DropKind.NONE
    private val collapsedTree = HashSet<Long>()
    private var lastTouchX = 0f
    private var titleMap: Map<Long, Task> = emptyMap()
    private var lastTouchY = 0f
    private lateinit var settingsBox: LinearLayout
    private lateinit var navInds: List<View>
    private lateinit var navLabels: List<TextView>

    private lateinit var timer: FloatingTimer
    private lateinit var todoDrag: TodoDrag

    private var day: Long = 0L
    private var page: Page = Page.TODO
    private var firstLoad = true
    private var dueTaskId: Long = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            runCatching { checkOverdue() }
            updateDueBanner()
            runCatching { NowNotify.update(this@MainActivity, store) }
            timeline.invalidate()
            timelineR.invalidate()
            handler.postDelayed(this, 30_000)
        }
    }

    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                contentResolver.openOutputStream(uri)?.use { store.exportJson(it) }
            }.onSuccess {
                Toast.makeText(this, "备份已导出", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, "导出失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }

    private val mergeLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            try {
                val text = contentResolver.openInputStream(uri)?.use {
                    it.bufferedReader(Charsets.UTF_8).readText()
                } ?: ""
                val msg = store.mergeJson(text)
                refresh(); safeBuildSettings()
                AlertDialog.Builder(this).setTitle("合并完成").setMessage(msg)
                    .setPositiveButton("好", null).show()
            } catch (e: Exception) {
                Toast.makeText(this, "合并失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                val msg = contentResolver.openInputStream(uri)!!.use { store.importJson(it) }
                refresh()
                Remind.scheduleAll(this, store)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(this, "导入失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.applyNight(this)
        super.onCreate(savedInstanceState)
        store = Store.of(this)
        T.startHour = Prefs.dayStartHour(this)
        day = T.dayStart(System.currentTimeMillis())
        setContentView(R.layout.activity_main)
        Remind.ensureChannel(this)

        bind()

        // 平板横屏时系统导航条可能盖住底部导航，按实际可见区域把内容让出来
        findViewById<View>(R.id.root).post { fixSystemBarOverlap() }

        if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            val mp = intent?.getStringExtra("merge_path")
            if (mp != null && java.io.File(mp).exists()) {
                val r = store.mergeJson(java.io.File(mp).readText())
                refresh(); safeBuildSettings()
                Toast.makeText(this, r, Toast.LENGTH_LONG).show()
            }
        }

        todoDrag = TodoDrag(
            act = this,
            root = findViewById(R.id.root),
            scroll = scroll,
            timeline = timeline,
            onDrop = { t, minute ->
                val start = T.at(day, minute)
                store.schedule(t.id, start, t.durMin, t.title)
                refresh()
                Remind.scheduleAll(this, store)
                Toast.makeText(this, "「${t.title}」已安排在 ${T.fmtTime(start)}", Toast.LENGTH_SHORT).show()
            },
            zones = { dropZones() },
            onZone = { t, kind -> handleZone(t, kind) },
            onZoneHover = { kind -> setHover(kind) },
            onDragState = { on -> showDropUi(on) }
        )

        adapter = TodoAdapter(
            onClick = { t -> TaskDialog.show(this, store, t, day, ::onDataChanged) },
            onLongClick = { t -> todoMenu(t) },
            onTimer = { t -> startTimerFor(t) },
            onDone = { t -> completeTask(t) },
            dragHandler = object : DragHandler {
                override fun onDown(v: View, t: Task, rawX: Float, rawY: Float) = todoDrag.begin(t, rawX, rawY)
                override fun onMove(rawX: Float, rawY: Float) = todoDrag.move(rawX, rawY)
                override fun onUp(rawX: Float, rawY: Float) = todoDrag.end(rawX, rawY)
                override fun onCancel() = todoDrag.cancel()
            }
        )
        adapter.titleOf = { t -> pathTitle(t) }
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        planAdapter = PlanAdapter({ t -> taskActions(t) }, { t -> locateTask(t) })
        planAdapter.titleOf = { t -> pathTitle(t) }
        rvPlan.layoutManager = LinearLayoutManager(this)
        rvPlan.adapter = planAdapter

        reviewAdapter = ReviewAdapter(::editEntry, ::deleteEntry)
        rvRecords.layoutManager = LinearLayoutManager(this)
        rvRecords.adapter = reviewAdapter

        timeline.onBlockClick = { blockActions(it) }
        timeline.onEmptyLongPress = { minute -> quickCreate(minute) }
        timeline.scrollHost = scroll
        timeline.onBlockMove = { b, startMin -> moveBlock(b, startMin) }
        timeline.onBlockResize = { b, s, e -> resizeBlock(b, s, e) }
        timeline.onBlockToPending = { b -> dropBackToPending(b) }
        timeline.dropZones = { dropZones() }
        timeline.onZoneDrop = { b, kind -> handleBlockZone(b, kind) }
        timeline.onZoneHover = { kind -> setHover(kind) }
        timeline.onDragState = { on -> showDropUi(on) }

        timelineR.editable = false
        timelineR.onBlockClick = { b ->
            val s = b.tag as? Session
            if (s != null) editSession(s)
        }

        timer = FloatingTimer(this, findViewById(R.id.root), ::refresh)

        applySplit()
        applyAccent()
        refresh()
        handler.postDelayed(ticker, 1000)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
        }

        val focus = intent.getLongExtra("focus_task", 0L)
        if (focus > 0) handler.postDelayed({ focusTask(focus) }, 300)
    }

    private fun bind() {
        tvDate = findViewById(R.id.tvDate)
        tvSub = findViewById(R.id.tvSub)
        tvDateR = findViewById(R.id.tvDateR)
        tvSubR = findViewById(R.id.tvSubR)
        tvTodoTitle = findViewById(R.id.tvTodoTitle)
        tvTodoEmpty = findViewById(R.id.tvTodoEmpty)
        tvEmptyR = findViewById(R.id.tvEmptyR)
        layDue = findViewById(R.id.layDue)
        tvDue = findViewById(R.id.tvDue)
        btnDueDone = findViewById(R.id.btnDueDone)
        scroll = findViewById(R.id.scroll)
        scrollR = findViewById(R.id.scrollR)
        timeline = findViewById(R.id.timeline)
        timelineR = findViewById(R.id.timelineR)
        boxBottom = findViewById(R.id.boxBottom)
        boxTimeline = findViewById(R.id.boxTimeline)
        splitBox = findViewById(R.id.splitBox)
        boxRTimeline = findViewById(R.id.boxRTimeline)
        gapMid = findViewById(R.id.gapMid)
        boxRList = findViewById(R.id.boxRList)
        rvPlan = findViewById(R.id.rvPlan)
        tvPlanTitle = findViewById(R.id.tvPlanTitle)
        tvPlanEmpty = findViewById(R.id.tvPlanEmpty)
        rv = findViewById(R.id.rvTodo)
        rvRecords = findViewById(R.id.rvRecords)
        pageTodo = findViewById(R.id.pageTodo)
        pageReview = findViewById(R.id.pageReview)
        pageSettings = findViewById(R.id.pageSettings)
        settingsBox = findViewById(R.id.settingsBox)

        val prev = listOf<View>(findViewById(R.id.btnPrev), findViewById(R.id.btnPrevR))
        val next = listOf<View>(findViewById(R.id.btnNext), findViewById(R.id.btnNextR))
        prev.forEach { it.setOnClickListener { goDay(-1) } }
        next.forEach { it.setOnClickListener { goDay(1) } }
        listOf<View>(findViewById(R.id.btnToday), findViewById(R.id.btnTodayR)).forEach {
            it.setOnClickListener { day = T.dayStart(System.currentTimeMillis()); refresh() }
        }
        tvDate.setOnClickListener { Pickers.date(this, day) { day = T.dayStart(it); refresh() } }
        tvDateR.setOnClickListener { Pickers.date(this, day) { day = T.dayStart(it); refresh() } }

        findViewById<View>(R.id.btnAdd).setOnClickListener {
            TaskDialog.show(
                this, store, null, day, ::onDataChanged,
                onSaved = { old, newId -> registerCreateUndo(old, newId) }
            )
        }
        findViewById<View>(R.id.btnCopy).setOnClickListener { copyToNextDay() }
        findViewById<View>(R.id.btnMore).setOnClickListener { showMore(it) }
        btnEdit = findViewById(R.id.btnEdit)
        btnEdit.setOnClickListener {
            if (!canEditDay()) {
                Toast.makeText(this, "当前不可编辑", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            editOn = !editOn
            timeline.editMode = editOn
            applyEditUi()
            Toast.makeText(
                this,
                if (editOn) "编辑模式：长按任务可拖动，点任务调时间" else "已退出编辑模式",
                Toast.LENGTH_SHORT
            ).show()
        }
        boxDrops = findViewById(R.id.boxDrops)
        dropDelete = findViewById(R.id.dropDelete)
        dropCopy = findViewById(R.id.dropCopy)
        dropPending = findViewById(R.id.dropPending)
        // 撤销按钮改为浮动生成，见 ensureUndo()
        btnNow = findViewById(R.id.btnNow)
        btnNow.setOnClickListener { backToNow() }
        btnDueDone.setOnClickListener { finishDue() }

        pageTree = findViewById(R.id.pageTree)
        rvTree = findViewById(R.id.rvTree)
        tvTreeEmpty = findViewById(R.id.tvTreeEmpty)
        treeTimeline = findViewById(R.id.treeTimeline)
        treeScroll = findViewById(R.id.treeScroll)
        treeDragLayer = findViewById(R.id.treeDragLayer)

        treeAdapter = TreeAdapter(
            onRowClick = { r -> showTreeRow(r) },
            onRowLong = { r, _ -> startTreeDrag(r) },
            onArrow = { r ->
                if (collapsedTree.contains(r.task.id)) collapsedTree.remove(r.task.id)
                else collapsedTree.add(r.task.id)
                refreshTree()
            },
            onCheck = { r -> toggleTreeDone(r.task) },
            onAddChild = { r -> addChild(r.task) },
            onMore = { r, v -> showTreeMore(r, v) }
        )
        rvTree.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        rvTree.adapter = treeAdapter
        findViewById<View>(R.id.btnTreeAdd).setOnClickListener {
            TaskDialog.show(
                this, store, null, day, ::onDataChanged,
                parentId = 0, treeRoot = 1, inTodo = 0,
                onSaved = { old, newId -> registerCreateUndo(old, newId) }
            )
        }

        navInds = listOf(
            findViewById(R.id.indTodo), findViewById(R.id.indTree),
            findViewById(R.id.indReview), findViewById(R.id.indSettings)
        )
        navLabels = listOf(
            findViewById(R.id.tvNavTodo), findViewById(R.id.tvNavTree),
            findViewById(R.id.tvNavReview), findViewById(R.id.tvNavSettings)
        )
        findViewById<View>(R.id.navTodo).setOnClickListener { switchPage(Page.TODO) }
        findViewById<View>(R.id.navTree).setOnClickListener { switchPage(Page.TREE) }
        findViewById<View>(R.id.navReview).setOnClickListener { switchPage(Page.REVIEW) }
        findViewById<View>(R.id.navSettings).setOnClickListener { switchPage(Page.SETTINGS) }
    }

    // ---------------- 页面 ----------------

    private fun switchPage(p: Page) {
        if (page != p) hideUndo()
        page = p
        pageTodo.visibility = if (p == Page.TODO) View.VISIBLE else View.GONE
        pageReview.visibility = if (p == Page.REVIEW) View.VISIBLE else View.GONE
        pageSettings.visibility = if (p == Page.SETTINGS) View.VISIBLE else View.GONE
        pageTree.visibility = if (p == Page.TREE) View.VISIBLE else View.GONE
        navInds.forEachIndexed { i, v ->
            v.visibility = if (i == p.ordinal) View.VISIBLE else View.INVISIBLE
        }
        val accent = Prefs.accentColor(this)
        navLabels.forEachIndexed { i, tv ->
            tv.setTextColor(if (i == p.ordinal) accent else ContextCompat.getColor(this, R.color.textDim))
            tv.typeface = if (i == p.ordinal) android.graphics.Typeface.DEFAULT_BOLD else null
        }
        if (p == Page.SETTINGS) safeBuildSettings()
        if (p == Page.REVIEW) refreshReview()
        if (p == Page.TREE) refreshTree()
    }

    private fun applyAccent() {
        val accent = Prefs.accentColor(this)
        timeline.accentColor = accent
        timelineR.accentColor = accent
        findViewById<TextView>(R.id.btnCopy).setTextColor(accent)
        findViewById<TextView>(R.id.btnAdd).setTextColor(accent)
        findViewById<TextView>(R.id.btnToday).setTextColor(accent)
        findViewById<TextView>(R.id.btnTodayR).setTextColor(accent)
        navInds.forEach { it.setBackgroundColor(accent) }
        switchPage(page)
    }

    // ---------------- 布局比例 ----------------

    private fun fixSystemBarOverlap() {
        val root = findViewById<View>(R.id.root)
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        val rootBottom = loc[1] + root.height
        val frame = android.graphics.Rect()
        root.getWindowVisibleDisplayFrame(frame)
        val overlap = (rootBottom - frame.bottom).coerceIn(0, dp(60))
        root.setPadding(0, 0, 0, overlap)
    }

    /** 平板/横屏宽屏：时间轴与待办左右并排，竖屏手机保持上下 */
    private fun isWide(): Boolean {
        val c = resources.configuration
        return c.screenWidthDp >= 720 || (c.screenWidthDp >= 600 && c.screenWidthDp > c.screenHeightDp)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applySplit()
        refresh()
    }

    private fun applySplit() {
        val lp = Prefs.ratioWeights(this)
        val reverse = Prefs.bottomOnTop(this)
        val gap = dp(6)
        val horizontal = isWide()

        splitBox.orientation =
            if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        boxBottom.orientation =
            if (horizontal) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL

        // 换方向时宽高约束也要换，否则纵向的 0dp 高度到横向上会变成看不见
        listOf(boxTimeline, boxBottom).forEach { v ->
            (v.layoutParams as LinearLayout.LayoutParams).apply {
                if (horizontal) {
                    width = 0
                    height = LinearLayout.LayoutParams.MATCH_PARENT
                } else {
                    width = LinearLayout.LayoutParams.MATCH_PARENT
                    height = 0
                }
            }
        }
        listOf<View>(findViewById(R.id.cardPlan), findViewById(R.id.cardFree)).forEach { v ->
            (v.layoutParams as LinearLayout.LayoutParams).apply {
                if (horizontal) {
                    width = LinearLayout.LayoutParams.MATCH_PARENT
                    height = 0
                } else {
                    width = 0
                    height = LinearLayout.LayoutParams.MATCH_PARENT
                }
            }
        }

        // 中间的分隔条跟着换方向
        (gapMid.layoutParams as LinearLayout.LayoutParams).apply {
            if (horizontal) {
                width = LinearLayout.LayoutParams.MATCH_PARENT
                height = gap
            } else {
                width = gap
                height = LinearLayout.LayoutParams.MATCH_PARENT
            }
        }
        gapMid.requestLayout()
        if (reverse) {
            if (splitBox.indexOfChild(boxBottom) != 0) {
                (boxTimeline.layoutParams as LinearLayout.LayoutParams).bottomMargin = 0
                (boxTimeline.layoutParams as LinearLayout.LayoutParams).marginEnd = 0
                (boxBottom.layoutParams as LinearLayout.LayoutParams).bottomMargin = 0
                splitBox.removeView(boxBottom)
                splitBox.addView(boxBottom, 0)
            }
            if (horizontal) {
                (boxBottom.layoutParams as LinearLayout.LayoutParams).marginEnd = gap
                (boxBottom.layoutParams as LinearLayout.LayoutParams).bottomMargin = 0
            } else {
                (boxBottom.layoutParams as LinearLayout.LayoutParams).bottomMargin = gap
                (boxBottom.layoutParams as LinearLayout.LayoutParams).marginEnd = 0
            }
            (boxTimeline.layoutParams as LinearLayout.LayoutParams).bottomMargin = 0
            (boxTimeline.layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        } else {
            if (splitBox.indexOfChild(boxTimeline) != 0) {
                (boxBottom.layoutParams as LinearLayout.LayoutParams).bottomMargin = 0
                (boxBottom.layoutParams as LinearLayout.LayoutParams).marginEnd = 0
                splitBox.removeView(boxTimeline)
                splitBox.addView(boxTimeline, 0)
            }
            if (horizontal) {
                (boxTimeline.layoutParams as LinearLayout.LayoutParams).marginEnd = gap
                (boxTimeline.layoutParams as LinearLayout.LayoutParams).bottomMargin = 0
            } else {
                (boxTimeline.layoutParams as LinearLayout.LayoutParams).bottomMargin = gap
                (boxTimeline.layoutParams as LinearLayout.LayoutParams).marginEnd = 0
            }
            (boxBottom.layoutParams as LinearLayout.LayoutParams).bottomMargin = 0
            (boxBottom.layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        }
        (boxTimeline.layoutParams as android.widget.LinearLayout.LayoutParams).weight = lp.first
        (boxBottom.layoutParams as android.widget.LinearLayout.LayoutParams).weight = lp.second
        (boxRTimeline.layoutParams as android.widget.LinearLayout.LayoutParams).weight = lp.first
        (boxRList.layoutParams as android.widget.LinearLayout.LayoutParams).weight = lp.second
        splitBox.requestLayout()
        findViewById<View>(R.id.splitBoxR).requestLayout()
    }

    // ---------------- 待办快捷操作 ----------------

    private fun startTimerFor(t: Task) {
        TimerMan.start(this, t.id, t.title)
        timer.show()
        Toast.makeText(this, "开始计时：${t.title}", Toast.LENGTH_SHORT).show()
    }

    private fun completeTask(t: Task) {
        // 正在计时这一项时，点完成要先把计时收尾，别让秒表在后台继续跑
        if (TimerMan.isActive(this) && TimerMan.taskId(this) == t.id) {
            TimerMan.stop(this)
            timer.hide()
        }
        val old = t
        pushUndo("已标记完成") { store.restoreSnapshot(old) }
        store.setDone(t.id, true, t.title)
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(this, "已完成：${t.title}", Toast.LENGTH_SHORT).show()
    }

    /** 左侧「已安排」列表点一行 */
    private fun taskActions(t: Task) {
        val s = t.startMs
        if (s == null) {
            AlertDialog.Builder(this)
                .setTitle(t.title)
                .setItems(arrayOf("计时", "完成", "修改", "删除")) { _, which ->
                    when (which) {
                        0 -> startTimerFor(t)
                        1 -> completeTask(t)
                        2 -> TaskDialog.show(this, store, t, day, ::onDataChanged)
                        3 -> confirmDelete(t)
                    }
                }
                .show()
        } else {
            blockActions(TimelineView.Block(t.id, t.title, T.minutesOf(s), 0, 0))
        }
    }

    // ---------------- 刷新 ----------------

    private fun onDataChanged() {
        refresh()
        Remind.scheduleAll(this, store)
        BtSync.nudge()
    }

    private fun refresh() {
        refreshTodo()
        if (page == Page.REVIEW) refreshReview()
        if (page == Page.SETTINGS) safeBuildSettings()
        if (page == Page.TREE) refreshTree()
        runCatching { NowNotify.update(this, store) }
    }

    /** 分级任务显示成「总任务-子任务-…」，普通任务原样 */
    private fun pathTitle(t: Task): String {
        if (t.parentId == 0L) return t.title
        val names = ArrayList<String>()
        var cur: Task? = t
        var guard = 0
        while (cur != null && guard < 10) {
            names.add(0, cur.title)
            val p: Long = cur.parentId
            cur = if (p == 0L) null else titleMap[p]
            guard++
        }
        return if (names.isEmpty()) t.title else names.joinToString("-")
    }

    private fun refreshTodo() {
        runCatching { titleMap = store.treeTasks().associateBy { it.id } }
        tvDate.text = T.fmtDate(day)
        val tasks = store.tasksOfDay(day)
        val st = store.statsOfDay(day)
        tvSub.text = "${T.relativeDay(day)} · 完成 ${st.second}/${st.first} · 专注 ${st.third / 60000} 分"

        findTodayButton()

        timeline.showNow = T.isToday(day)
        timeline.blocks = tasks.map { t ->
            val s = T.minutesOf(t.startMs!!)
            TimelineView.Block(
                id = t.id,
                title = pathTitle(t),
                startMin = s,
                endMin = (s + t.durMin).coerceAtMost(24 * 60),
                color = Ui.prioColor(this, t.prio),
                done = t.done,
                sub = "${T.fmtTime(t.startMs)}–${T.fmtTime(t.startMs + t.durMin.toLong() * 60000)}" +
                    when {
                        t.done -> " · 已完成"
                        t.resched == 1 -> " · 逾期·已重排"
                        else -> ""
                    },
                tag = t
            )
        }

        val pending = store.pendingTasks()
        adapter.submit(pending)
        tvTodoTitle.text = "自由 ${pending.size}"
        tvTodoEmpty.visibility = if (pending.isEmpty()) View.VISIBLE else View.GONE

        val plan = store.scheduledOfDay(day)
        planAdapter.submit(plan)
        tvPlanTitle.text = "已安排 ${plan.size}"
        tvPlanEmpty.visibility = if (plan.isEmpty()) View.VISIBLE else View.GONE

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

    private fun findTodayButton() {
        val show = !T.isToday(day)
        findViewById<View>(R.id.btnToday).visibility = if (show) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btnTodayR).visibility = if (show) View.VISIBLE else View.GONE
    }


    // ---------------- 分级任务 ----------------

    private fun refreshTree() {
        val all = store.treeTasks()
        val byParent = all.groupBy { it.parentId }
        val rows = ArrayList<TreeRow>()

        fun leavesOf(t: Task): List<Task> {
            val kids = byParent[t.id] ?: emptyList()
            return if (kids.isEmpty()) listOf(t) else kids.flatMap { leavesOf(it) }
        }

        fun walk(parent: Long, level: Int) {
            (byParent[parent] ?: emptyList()).forEach { t ->
                val kids = byParent[t.id] ?: emptyList()
                val lf = leavesOf(t)
                val doneN = lf.count { it.done }
                val progress = if (lf.isEmpty()) 0 else doneN * 100 / lf.size
                val st = when {
                    t.done -> 3
                    t.startMs != null -> 1
                    t.inTodo == 1 -> 2
                    else -> 0
                }
                val stText = when (st) {
                    3 -> "已完成"
                    1 -> "已安排 " + T.fmtTime(t.startMs!!)
                    2 -> "在待办区"
                    else -> "未安排"
                }
                rows.add(
                    TreeRow(
                        task = t,
                        level = level,
                        hasChild = kids.isNotEmpty(),
                        expanded = !collapsedTree.contains(t.id),
                        progText = "",
                        progress = progress,
                        doneLeaves = doneN,
                        allLeaves = lf.size,
                        stateText = stText,
                        stateKind = st
                    )
                )
                if (kids.isNotEmpty() && !collapsedTree.contains(t.id)) walk(t.id, level + 1)
            }
        }

        // 只把「分级页创建的大任务」当根，普通待办/时间轴任务不进这一页
        (byParent[0L] ?: emptyList()).filter { it.treeRoot == 1 }.forEach { t ->
            val kids = byParent[t.id] ?: emptyList()
            val lf = leavesOf(t)
            val doneN = lf.count { it.done }
            val progress = if (lf.isEmpty()) 0 else doneN * 100 / lf.size
            val st = when {
                t.done -> 3
                t.startMs != null -> 1
                t.inTodo == 1 -> 2
                else -> 0
            }
            rows.add(
                TreeRow(
                    task = t,
                    level = 0,
                    hasChild = kids.isNotEmpty(),
                    expanded = !collapsedTree.contains(t.id),
                    progText = "",
                    progress = progress,
                    doneLeaves = doneN,
                    allLeaves = lf.size,
                    stateText = when (st) {
                        3 -> "已完成"
                        1 -> "已安排 " + T.fmtTime(t.startMs!!)
                        2 -> "在待办区"
                        else -> "未安排"
                    },
                    stateKind = st
                )
            )
            if (kids.isNotEmpty() && !collapsedTree.contains(t.id)) walk(t.id, 1)
        }

        treeAdapter.rows = rows
        tvTreeEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        val roots = rows.count { it.level == 0 }
        val doneRoots = rows.count { it.level == 0 && it.task.done }
        findViewById<TextView>(R.id.tvTreeSub).text =
            if (rows.isEmpty()) "大任务拆成小任务，按完成度自动汇总"
            else "$roots 个大任务 · 已完成 $doneRoots · 共 ${rows.size} 条"
    }

    private fun toggleTreeDone(t: Task) {
        val old = store.getTask(t.id) ?: return
        val target = !t.done
        store.setDoneCascade(t.id, target, true)
        pushUndo(if (target) "已完成" else "已取消完成") { store.restoreSnapshot(old) }
        refreshTree()
        refreshTodo()
        Remind.scheduleAll(this, store)
        BtSync.nudge()
    }

    private fun addChild(parent: Task) {
        TaskDialog.show(
            this, store, null, day, ::onDataChanged,
            parentId = parent.id, treeRoot = 0, inTodo = 0,
            onSaved = { old, newId -> registerCreateUndo(old, newId) }
        )
    }

    private fun showTreeRow(r: TreeRow) {
        val t = r.task
        val items = arrayListOf("完成 / 取消完成", "计时", "修改", "再把时间轴排上")
        val actions = arrayListOf<() -> Unit>(
            { toggleTreeDone(t) },
            { if (!t.done) startTimerFor(t) },
            {
                TaskDialog.show(
                    this, store, t, day, ::onDataChanged,
                    onSaved = { old, _ -> old?.let { o -> pushUndo("已修改") { store.restoreSnapshot(o) } } }
                )
            },
            { startTreeDrag(r) }
        )
        if (t.startMs != null) {
            items.add("跳到时间轴")
            actions.add { locateTreeTask(t) }
        } else if (t.inTodo == 1) {
            items.add("跳到待办区")
            actions.add { locateTreeTask(t) }
        }
        AlertDialog.Builder(this)
            .setTitle(t.title)
            .setItems(items.toTypedArray()) { _, i -> actions[i]() }
            .show()
    }

    private fun showTreeMore(r: TreeRow, anchor: View) {
        val t = r.task
        AlertDialog.Builder(this)
            .setItems(arrayOf("改名 / 备注", "加子任务", "定位", "删除（含全部子任务）")) { _, i ->
                when (i) {
                    0 -> TaskDialog.show(
                        this, store, t, day, ::onDataChanged,
                        onSaved = { old, _ -> old?.let { o -> pushUndo("已修改") { store.restoreSnapshot(o) } } }
                    )
                    1 -> addChild(t)
                    2 -> locateTreeTask(t)
                    3 -> AlertDialog.Builder(this)
                        .setMessage("删除「${t.title}」及其所有子任务？")
                        .setPositiveButton("删除") { _, _ ->
                            val snap = store.getTask(t.id)
                            store.deleteTaskTree(t)
                            if (snap != null) pushUndo("已删除") { store.insertSnapshot(snap) }
                            refreshTree(); refreshTodo(); BtSync.nudge()
                        }
                        .setNegativeButton("取消", null).show()
                }
            }.show()
    }

    /** 从分级页跳到时间轴 / 待办区 */
    private fun locateTreeTask(t: Task) {
        val s = t.startMs
        if (s != null) {
            switchPage(Page.TODO)
            day = T.dayStart(s)
            refresh()
            locateTask(t)
        } else {
            switchPage(Page.TODO)
            refresh()
            Toast.makeText(this, "「${t.title}」现在在待办区", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- 分级任务拖动 ----------

    private fun startTreeDrag(r: TreeRow) {
        val t = r.task
        if (t.done) {
            Toast.makeText(this, "已完成的任务不用排时间", Toast.LENGTH_SHORT).show()
            return
        }
        treeDragTask = t

        // 时间轴铺在下面，定位到当前时刻附近
        treeTimeline.blocks = store.tasksOfDay(day).map { x ->
            TimelineView.Block(
                id = x.id,
                title = x.title,
                startMin = T.minutesOf(x.startMs!!),
                endMin = T.minutesOf(x.startMs) + x.durMin,
                color = Prefs.accentColor(this),
                sub = T.fmtTime(x.startMs) + " · " + x.durMin + " 分",
                tag = x
            )
        }
        treeTimeline.editable = false
        treeTimeline.showNow = true
        treeTimeline.accentColor = Prefs.accentColor(this)
        treeDragLayer.visibility = View.VISIBLE

        val nowMin = T.minutesOf(System.currentTimeMillis())
        treeScroll.post {
            val y = ((nowMin - 120).coerceAtLeast(0)) / 60f * treeTimeline.hourHeightPx
            treeScroll.scrollTo(0, y.toInt())
        }

        // 三框：删除框临时变「取消」
        dropDelete.text = "取消"
        dropDelete.setBackgroundResource(R.drawable.bg_copy_zone)
        dropDelete.setTextColor(ContextCompat.getColor(this, R.color.primary))
        showDropUi(true)
        // 三框要浮在时间轴之上，并整体上移，避免被时间轴卡片压住
        boxDrops.bringToFront()
        boxDrops.translationY = -Ui.dp(this, 62f)

        val g = ensureTreeGhost()
        g.text = "松手安排到时间轴"
        g.visibility = View.VISIBLE
        g.translationX = lastTouchX - g.width / 2f
        g.translationY = lastTouchY - g.height / 2f

        treeDragActive = true
        treeHoverMin = -1
        treeZoneRects = emptyList()
        boxDrops.postDelayed({ treeZoneRects = dropZones().map { it.kind to it.rect } }, 320)
    }

    private fun ensureTreeGhost(): TextView {
        treeGhost?.let { return it }
        val v = TextView(this)
        v.textSize = 12f
        v.typeface = android.graphics.Typeface.DEFAULT_BOLD
        v.setTextColor(ContextCompat.getColor(this, R.color.text))
        v.setBackgroundResource(R.drawable.bg_float)
        v.setPadding(26, 14, 26, 14)
        v.elevation = 14f
        v.setTextColor(ContextCompat.getColor(this, R.color.primary))
        val lp = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
        )
        lp.gravity = android.view.Gravity.TOP or android.view.Gravity.START
        findViewById<android.widget.FrameLayout>(R.id.root).addView(v, lp)
        treeGhost = v
        return v
    }

    private fun treeMove(rawX: Float, rawY: Float) {
        val g = treeGhost ?: return
        g.translationX = rawX - g.width / 2f
        g.translationY = rawY - g.height / 2f

        // 先看右侧投放框
        val z = dropZoneAt(rawX, rawY)
        setHover(z)
        if (z != DropKind.NONE) {
            g.text = when (z) {
                DropKind.CANCEL -> "松手取消，不安排"
                DropKind.COPY -> "松手复制一份"
                DropKind.PENDING -> "松手放进待办区"
                else -> "松手"
            }
            treeHoverMin = -1
            return
        }
        // 再看时间轴
        val loc = IntArray(2)
        treeScroll.getLocationOnScreen(loc)
        if (rawY >= loc[1] && rawY <= loc[1] + treeScroll.height) {
            val m = treeTimeline.minuteAtScreen(rawY)
            treeHoverMin = m
            g.text = "松手安排 " + T.fmtTime(T.at(day, m))
        } else {
            treeHoverMin = -1
            g.text = "松手安排到时间轴"
        }
    }

    private fun dropZoneAt(rawX: Float, rawY: Float): Int {
        if (boxDrops.visibility != View.VISIBLE) return DropKind.NONE
        val src = if (treeDragActive && treeZoneRects.isNotEmpty()) treeZoneRects
        else dropZones().map { it.kind to it.rect }
        src.forEach { (k, r) -> if (r.contains(rawX.toInt(), rawY.toInt())) return k }
        // 兜底：分级拖动时按容器范围三等分判定，避免逐框坐标略微偏移就落空
        if (boxDrops.visibility != View.VISIBLE) return DropKind.NONE
        val loc = IntArray(2)
        boxDrops.getLocationOnScreen(loc)
        val bh = if (boxDrops.height > 0) boxDrops.height else Ui.dp(this, 134f).toInt()
        val top = if (boxDrops.height > 0) loc[1]
        else (resources.displayMetrics.heightPixels - bh) / 2 + boxDrops.translationY.toInt()
        if (rawX < resources.displayMetrics.widthPixels * 0.66f) return DropKind.NONE
        if (rawY < top - Ui.dp(this, 8f) || rawY > top + bh + Ui.dp(this, 8f)) return DropKind.NONE
        val h = bh / 3f
        return when (((rawY - top) / h).toInt().coerceIn(0, 2)) {
            0 -> if (treeDragActive) DropKind.CANCEL else DropKind.DELETE
            1 -> DropKind.COPY
            else -> DropKind.PENDING
        }
    }

    private fun treeDrop(rawX: Float, rawY: Float) {
        android.util.Log.d("YIRI", "treeDrop at $rawX,$rawY zones=" + dropZones().joinToString { it.kind.toString() + ":" + it.rect.toShortString() })
        val t = treeDragTask
        endTreeDrag()
        if (t == null) return
        val z = lastTreeZone
        when (z) {
            DropKind.CANCEL -> Toast.makeText(this, "已取消", Toast.LENGTH_SHORT).show()
            DropKind.COPY -> {
                val nid = store.addTask(
                    if (Prefs.copySuffix(this)) t.title + "（副本）" else t.title,
                    t.note, t.prio, null, t.durMin,
                    parentId = t.parentId, inTodo = 1, treeRoot = t.treeRoot
                )
                pushUndo("已复制") { store.deleteTask(nid, t.title) }
                refreshTree(); refreshTodo(); BtSync.nudge()
                Toast.makeText(this, "已复制到待办区", Toast.LENGTH_SHORT).show()
            }
            DropKind.PENDING -> {
                val old = store.getTask(t.id) ?: return
                store.updateTask(old.copy(startMs = null))
                store.setTodoFlag(old.id, 1)
                pushUndo("已放进待办") { store.restoreSnapshot(old) }
                refreshTree(); refreshTodo(); BtSync.nudge()
                Toast.makeText(this, "已放进待办区", Toast.LENGTH_SHORT).show()
            }
            DropKind.DELETE -> {}
            else -> {
                val m = currentDropMinute(rawY)
                if (m >= 0) {
                    val old = store.getTask(t.id) ?: return
                    val start = T.at(day, m)
                    store.updateTask(old.copy(startMs = start))
                    store.setTodoFlag(old.id, 1)
                    pushUndo("已安排 " + T.fmtTime(start)) { store.restoreSnapshot(old) }
                    refreshTree(); refreshTodo(); BtSync.nudge()
                    Toast.makeText(this, "已安排在 " + T.fmtTime(start), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "已取消", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun currentDropMinute(rawY: Float): Int {
        val loc = IntArray(2)
        treeScroll.getLocationOnScreen(loc)
        if (rawY < loc[1] || rawY > loc[1] + treeScroll.height) return -1
        return treeTimeline.minuteAtScreen(rawY)
    }

    private fun endTreeDrag() {
        treeDragActive = false
        treeZoneRects = emptyList()
        lastTreeZone = DropKind.NONE
        treeHoverMin = -1
        treeDragTask = null
        treeGhost?.visibility = View.GONE
        treeDragLayer.visibility = View.GONE
        showDropUi(false)
        boxDrops.translationY = 0f
        dropDelete.text = "删除"
        dropDelete.setBackgroundResource(R.drawable.bg_drop_del)
        dropDelete.setTextColor(ContextCompat.getColor(this, R.color.warn))
        setHover(DropKind.NONE)
    }

    private fun registerCreateUndo(old: Task?, newId: Long) {
        if (old == null && newId > 0) {
            val t = store.getTask(newId)
            pushUndo("已新建") { if (t != null) store.deleteTask(t.id, t.title) }
        }
    }

    private fun refreshReview() {
        val sessions = store.sessionsOfDay(day)
        val records = store.recordsOfDay(day)
        val done = store.doneTasksOfDay(day)

        tvDateR.text = T.fmtDate(day)
        val focus = sessions.sumOf { s -> ((s.endMs ?: s.startMs) - s.startMs).coerceAtLeast(0L) }
        tvSubR.text = "记录回看 · 计时 ${focus / 60000} 分 · 完成 ${done.size} 项"

        val blocks = ArrayList<TimelineView.Block>()
        sessions.forEach { s ->
            val end = s.endMs ?: (s.startMs + 60_000L)
            val sMin = T.minutesOf(s.startMs)
            val eMin = T.minutesOf(end).coerceAtLeast(sMin + 8)
            blocks.add(
                TimelineView.Block(
                    id = s.id,
                    title = "计时 ${T.fmtMinutes(((end - s.startMs) / 60000).toInt())} · ${s.title}",
                    startMin = sMin,
                    endMin = eMin,
                    color = Prefs.accentColor(this),
                    sub = "${T.fmtTime(s.startMs)}–${T.fmtTime(end)}",
                    tag = s
                )
            )
        }
        done.forEach { t ->
            val at = t.doneAt ?: return@forEach
            val m = T.minutesOf(at)
            blocks.add(
                TimelineView.Block(
                    id = 900000 + t.id,
                    title = "✓ 完成 · " + pathTitle(t),
                    startMin = m,
                    endMin = m + 12,
                    color = ContextCompat.getColor(this, R.color.doneGreen),
                    sub = "完成于 ${T.fmtTime(at)}",
                    tag = t
                )
            )
        }
        timelineR.blocks = blocks
        timelineR.showNow = T.isToday(day)

        val entries = ArrayList<ReviewEntry>()
        sessions.forEach { s ->
            val end = s.endMs ?: (s.startMs + 60_000L)
            entries.add(
                ReviewEntry(
                    "timer", s.id, s.title, s.startMs, s.endMs,
                    "计时 · 专注 ${T.fmtMinutes(((end - s.startMs) / 60000).toInt())}（可修改时间）"
                )
            )
        }
        records.forEach { r ->
            entries.add(
                ReviewEntry(
                    r.kind, r.id, r.title, r.ts, null,
                    ReviewAdapter.kindLabel(r.kind) +
                        (r.detail?.takeIf { it != ReviewAdapter.kindLabel(r.kind) }?.let { " · $it" } ?: "")
                )
            )
        }
        entries.sortBy { it.startMs }
        reviewAdapter.submit(entries)

        val empty = blocks.isEmpty() && entries.isEmpty()
        tvEmptyR.visibility = if (empty) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.tvListTitle).text =
            if (empty) "今日记录" else "今日记录 · ${entries.size} 条"
        scrollR.post { if (firstReviewScroll) { firstReviewScroll = false; scrollRToNow() } }
    }

    private var firstReviewScroll = true

    private fun scrollRToNow() {
        val y = (T.minutesOf(System.currentTimeMillis()) / 60f * timelineR.hourHeightPx).toInt() -
            Ui.dp(this, 100f).toInt()
        scrollR.scrollTo(0, max(0, y))
    }

    /** 首屏滚到当前时刻附近。布局未完成时 scrollTo 会被钳到 0，所以多补几次。 */
    private fun scrollToNow() {
        val y = (T.minutesOf(System.currentTimeMillis()) / 60f * timeline.hourHeightPx).toInt() -
            Ui.dp(this, 100f).toInt()
        val apply = Runnable { scroll.scrollTo(0, max(0, y)) }
        scroll.post(apply)
        scroll.postDelayed(apply, 250)
        scroll.postDelayed(apply, 800)
    }

    // ---------------- 提醒 ----------------

    private fun currentDueTask(): Task? {
        if (!T.isToday(day)) return null
        val now = System.currentTimeMillis()
        return store.tasksOfDay(day).firstOrNull { t ->
            val s = t.startMs ?: return@firstOrNull false
            !t.done && now >= s && now < s + t.durMin.toLong() * 60_000L
        }
    }

    private fun updateDueBanner() {
        val due = currentDueTask()
        val overdue = store.overduePending().size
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

    private fun finishDue() {
        val id = dueTaskId
        if (id == 0L) return
        val t = store.getTask(id) ?: return
        completeTask(t)
    }

    private fun checkOverdue() {
        if (!Prefs.overdueAuto(this)) return
        val n = store.ensureOverdue()
        if (n > 0) refresh()
    }

    private fun focusTask(id: Long) {
        val t = store.getTask(id) ?: return
        val s = t.startMs
        if (s != null) {
            day = T.dayStart(s)
            refresh()
            switchPage(Page.TODO)
            blockActions(TimelineView.Block(t.id, t.title, T.minutesOf(s), 0, 0))
        } else {
            TaskDialog.show(this, store, t, day, ::onDataChanged)
        }
    }

    // ---------------- 时间轴块操作 ----------------

    private fun moveBlock(b: TimelineView.Block, startMin: Int) {
        val t = store.getTask(b.id) ?: return
        val old = t
        val s = T.at(day, startMin.coerceIn(0, 1439))
        pushUndo("已改时间") { store.restoreSnapshot(old) }
        store.schedule(t.id, s, t.durMin, t.title)
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(this, "「${t.title}」改到 ${T.fmtTime(s)}", Toast.LENGTH_SHORT).show()
    }

    private fun resizeBlock(b: TimelineView.Block, startMin: Int, endMin: Int) {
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

    private fun screenRect(v: View, pad: Int): android.graphics.Rect {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return android.graphics.Rect(loc[0] - pad, loc[1] - pad,
            loc[0] + v.width + pad, loc[1] + v.height + pad)
    }

    private fun dropZones(): List<DropZone> {
        if (boxDrops.visibility != View.VISIBLE) return emptyList()
        val pad = Ui.dp(this, 10f).toInt()
        if (dropDelete.width > 0 && dropDelete.height > 0) {
            // 三个框同一列：用容器的 x / 宽，避免个别框刚出现时坐标还没落定
            val base = IntArray(2)
            boxDrops.getLocationOnScreen(base)
            val bx = base[0]
            val bw = boxDrops.width
            val by = base[1]
            return listOf(
                (if (treeDragActive) DropKind.CANCEL else DropKind.DELETE) to dropDelete,
                DropKind.COPY to dropCopy,
                DropKind.PENDING to dropPending
            ).map { (kind, v) ->
                val top = by + v.top
                DropZone(kind, android.graphics.Rect(bx - pad, top - pad, bx + bw + pad, top + v.height + pad))
            }
        }
        // 刚显示还没走完 layout：按时间轴右边缘估算，保证第一次拖动也能落进框
        val base = IntArray(2)
        boxTimeline.getLocationOnScreen(base)
        val w = Ui.dp(this, 64f).toInt()
        val h = Ui.dp(this, 40f).toInt()
        val gap = Ui.dp(this, 7f).toInt()
        val x = base[0] + boxTimeline.width - Ui.dp(this, 10f).toInt() - w
        val total = h * 3 + gap * 2
        var y = base[1] + boxTimeline.height / 2 - total / 2
        val out = ArrayList<DropZone>(3)
        listOf(if (treeDragActive) DropKind.CANCEL else DropKind.DELETE, DropKind.COPY, DropKind.PENDING).forEach { k ->
            out.add(DropZone(k, android.graphics.Rect(x - pad, y - pad, x + w + pad, y + h + pad)))
            y += h + gap
        }
        return out
    }

    /** 拖动开始：三框浮出、待办区收起，时间轴占满整块 */
    private fun showDropUi(on: Boolean) {
        if (on) {
            boxDrops.visibility = View.VISIBLE
            boxDrops.alpha = 0f
            boxDrops.animate().alpha(1f).setDuration(120).start()
            if (boxBottom.visibility != View.GONE) {
                boxBottom.visibility = View.GONE
                (boxTimeline.layoutParams as LinearLayout.LayoutParams).weight = 1f
                splitBox.requestLayout()
            }
            setHover(DropKind.NONE)
        } else {
            boxDrops.animate().cancel()
            boxDrops.visibility = View.GONE
            setHover(DropKind.NONE)
            if (boxBottom.visibility == View.GONE) {
                boxBottom.visibility = View.VISIBLE
                applySplit()
            }
        }
    }

    /** 手指悬停在哪个框上，就把哪个框点亮 */
    private fun setHover(kind: Int) {
        if (kind == hoverZone) return
        hoverZone = kind
        val delOn = kind == DropKind.DELETE || kind == DropKind.CANCEL
        dropDelete.setBackgroundResource(
            if (delOn) {
                if (treeDragActive) R.drawable.bg_drop_on else R.drawable.bg_drop_del_on
            } else {
                if (treeDragActive) R.drawable.bg_copy_zone else R.drawable.bg_drop_del
            }
        )
        dropCopy.setBackgroundResource(if (kind == DropKind.COPY) R.drawable.bg_drop_on else R.drawable.bg_copy_zone)
        dropPending.setBackgroundResource(if (kind == DropKind.PENDING) R.drawable.bg_drop_on else R.drawable.bg_copy_zone)
        val big = Ui.dp(this, 1.06f)
        listOf(dropDelete, dropCopy, dropPending).forEach { it.scaleX = 1f; it.scaleY = 1f }
        when (kind) {
            DropKind.DELETE, DropKind.CANCEL -> { dropDelete.scaleX = big; dropDelete.scaleY = big }
            DropKind.COPY -> { dropCopy.scaleX = big; dropCopy.scaleY = big }
            DropKind.PENDING -> { dropPending.scaleX = big; dropPending.scaleY = big }
        }
    }

    // ---------------- 撤销 ----------------

    /** 每次操作后左上角冒出一个「撤销」，几秒后自动消失 */
    private fun pushUndo(tip: String, action: () -> Unit) {
        undoAction = action
        val b = ensureUndo()
        b.animate().cancel()
        b.text = "↶ 撤销"
        b.alpha = 1f
        b.visibility = View.VISIBLE
        b.bringToFront()
        undoRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable { hideUndo() }
        undoRunnable = r
        handler.postDelayed(r, 7000)
    }

    private fun ensureUndo(): TextView {
        btnUndo?.let { return it }
        val v = TextView(this)
        v.textSize = 12f
        v.typeface = android.graphics.Typeface.DEFAULT_BOLD
        v.setTextColor(ContextCompat.getColor(this, R.color.primary))
        v.setBackgroundResource(R.drawable.bg_chip_sel)
        v.setPadding(30, 12, 30, 12)
        v.elevation = 12f
        v.setOnClickListener { runUndo() }
        val lp = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
        )
        lp.gravity = android.view.Gravity.TOP or android.view.Gravity.START
        lp.leftMargin = 24
        lp.topMargin = 150
        findViewById<android.widget.FrameLayout>(R.id.root).addView(v, lp)
        btnUndo = v
        return v
    }

    private fun hideUndo() {
        undoRunnable?.let { handler.removeCallbacks(it) }
        undoRunnable = null
        undoAction = null
        btnUndo?.animate()?.cancel()
        btnUndo?.visibility = View.GONE
    }

    private fun runUndo() {
        android.util.Log.d("YIRI", "runUndo has=${undoAction != null}")
        val a = undoAction ?: return
        hideUndo()
        a()
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(this, "已撤销", Toast.LENGTH_SHORT).show()
    }

    /** 删除（带撤销） */
    private fun deleteTaskUndo(t: Task) {
        val snap = t
        pushUndo("已删除") { store.insertSnapshot(snap) }
        store.deleteTask(t.id, t.title)
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(this, "已删除「${t.title}」", Toast.LENGTH_SHORT).show()
    }

    /** 待办行掉进某个框 */
    private fun handleZone(t: Task, kind: Int) {
        when (kind) {
            DropKind.DELETE -> deleteTaskUndo(t)
            DropKind.COPY -> copyTask(t)
            DropKind.PENDING -> toPendingUndo(t)
        }
    }

    private fun handleBlockZone(b: TimelineView.Block, kind: Int) {
        val t = store.getTask(b.id) ?: return
        handleZone(t, kind)
    }

    /** 复制一条同样的任务进「自由」区 */
    private fun copyTask(t: Task) {
        val title = if (Prefs.copySuffix(this) && !t.title.endsWith("（副本）")) t.title + "（副本）" else t.title
        val newId = store.addTask(title, t.note, t.prio, null, t.durMin)
        pushUndo("已复制一条") { store.deleteTask(newId, title) }
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(this, "已复制「${t.title}」到自由区", Toast.LENGTH_SHORT).show()
    }

    // ---------------- 定位到时间轴 ----------------

    private fun locateTask(t: Task) {
        val s = t.startMs ?: return
        val targetDay = T.dayStart(s)
        if (targetDay != day) {
            day = targetDay
            refresh()
        }
        switchPage(Page.TODO)
        val y = (T.minutesOf(s) / 60f * timeline.hourHeightPx).toInt() - Ui.dp(this, 90f).toInt()
        val go = Runnable { scroll.scrollTo(0, max(0, y)) }
        scroll.post(go)
        scroll.postDelayed(go, 220)
        // 闪一下描边，指明是哪一块
        timeline.flashId = t.id
        handler.postDelayed({ if (timeline.flashId == t.id) timeline.flashId = 0 }, 3200)
        timeline.postDelayed({ timeline.invalidate() }, 60)
        Toast.makeText(this, "已定位到 ${T.fmtTime(s)}", Toast.LENGTH_SHORT).show()
    }

    private fun dropBackToPending(b: TimelineView.Block) {
        val t = store.getTask(b.id) ?: return
        toPendingUndo(t)
    }

    /** 挪回待办区（带撤销） */
    private fun toPendingUndo(t: Task) {
        if (t.startMs == null) {
            Toast.makeText(this, "「${t.title}」本来就在待办区", Toast.LENGTH_SHORT).show()
            return
        }
        val old = t
        pushUndo("已放回待办区") { store.restoreSnapshot(old) }
        store.moveToPending(t.id, t.title)
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(this, "「${t.title}」已放回待办区", Toast.LENGTH_SHORT).show()
    }

    private fun goDay(delta: Long) {
        day = T.addDays(day, delta)
        refresh()
    }

    /** 页面左右滑动切昨天 / 明天（拖块过程中不触发） */
    private var swDownX = 0f
    private var swDownY = 0f
    private var swDownT = 0L

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        lastTouchX = ev.rawX
        lastTouchY = ev.rawY
        if (treeDragActive) {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    treeMove(ev.rawX, ev.rawY)
                    lastTreeZone = dropZoneAt(ev.rawX, ev.rawY)
                }
                android.view.MotionEvent.ACTION_UP -> {
                    lastTreeZone = dropZoneAt(ev.rawX, ev.rawY)
                    treeDrop(ev.rawX, ev.rawY)
                }
                android.view.MotionEvent.ACTION_CANCEL -> endTreeDrag()
            }
            return true
        }
        // 拖动一旦开始就由这里接管：拖动中待办区会被收起，行 view 会被摘掉，
        // 不接管的话手势当场断掉（CANCEL），拖到框里也落不下去
        if (todoDrag.isActive()) {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> todoDrag.move(ev.rawX, ev.rawY)
                android.view.MotionEvent.ACTION_UP -> todoDrag.end(ev.rawX, ev.rawY)
                android.view.MotionEvent.ACTION_CANCEL -> todoDrag.cancel()
            }
            return true
        }
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                swDownX = ev.x
                swDownY = ev.y
                swDownT = System.currentTimeMillis()
            }
            android.view.MotionEvent.ACTION_UP -> {
                val dx = ev.x - swDownX
                val dy = ev.y - swDownY
                if (!timeline.isDragging() &&
                    System.currentTimeMillis() - swDownT < 700 &&
                    Math.abs(dx) > dp(60) && Math.abs(dx) > Math.abs(dy) * 1.8
                ) {
                    goDay(if (dx > 0) -1 else 1)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /** 任何日期都能安排/修改（取消了过去日期只读的限制） */
    private fun canEditDay(): Boolean = true

    private fun applyEditUi() {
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
    private fun backToNow() {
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
    private fun blockInfo(b: TimelineView.Block) {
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
        AlertDialog.Builder(this)
            .setTitle(task.title)
            .setMessage(msg.toString())
            .setPositiveButton("计时") { _, _ -> startTimerFor(task) }
            .setNeutralButton(if (task.done) "取消完成" else "完成") { _, _ ->
                if (task.done) {
                    store.setDone(task.id, false, task.title)
                    refresh()
                } else {
                    completeTask(task)
                }
            }
            .setNegativeButton("修改") { _, _ ->
                TaskDialog.show(this, store, task, day, ::onDataChanged)
            }
            .show()
    }

    private fun blockActions(b: TimelineView.Block) {
        if (!editOn) {
            blockInfo(b)
            return
        }
        val task = store.getTask(b.id) ?: return
        val startMs = task.startMs ?: return
        TaskDialog.show(this, store, task, day, ::onDataChanged)
    }

    private fun blockActionsOld(b: TimelineView.Block) {
        val task = store.getTask(b.id) ?: return
        val startMs = task.startMs ?: return
        val labels = arrayOf("计时", if (task.done) "取消完成" else "完成", "修改", "删除")
        AlertDialog.Builder(this)
            .setTitle("${T.fmtTime(startMs)} · ${task.title}")
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> {
                        TimerMan.start(this, task.id, task.title)
                        timer.show()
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
                    2 -> TaskDialog.show(this, store, task, day, ::onDataChanged)
                    3 -> confirmDelete(task)
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun quickCreate(minute: Int) {
        val start = T.at(day, minute)
        AlertDialog.Builder(this)
            .setTitle("在 ${T.fmtTime(start)} 新建任务？")
            .setPositiveButton("新建") { _, _ ->
                TaskDialog.show(this, store, null, day, ::onDataChanged, start)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(t: Task) {
        AlertDialog.Builder(this)
            .setMessage("删除「${t.title}」？")
            .setPositiveButton("删除") { _, _ ->
                deleteTaskUndo(t)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun todoMenu(t: Task) {
        AlertDialog.Builder(this)
            .setTitle(t.title)
            .setItems(arrayOf("修改", "删除")) { _, which ->
                when (which) {
                    0 -> TaskDialog.show(this, store, t, day, ::onDataChanged)
                    1 -> confirmDelete(t)
                }
            }
            .show()
    }

    // ---------------- 一日回看 ----------------

    private fun editEntry(e: ReviewEntry) {
        if (e.kind == "timer") {
            val s = store.sessionsOfDay(day).firstOrNull { it.id == e.refId }
            if (s != null) editSession(s) else refreshReview()
        } else {
            editRecordTime(e)
        }
    }

    private fun editSession(s: Session) {
        var start = s.startMs
        var end = s.endMs ?: (s.startMs + 60_000L)
        val ll = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(2))
        }
        lateinit var render: () -> Unit
        val tvStart = chipText().apply {
            setOnClickListener { Pickers.dateTime(this@MainActivity, start) { start = it; render() } }
        }
        val tvEnd = chipText().apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            setOnClickListener { Pickers.dateTime(this@MainActivity, end) { end = it; render() } }
        }
        render = {
            tvStart.text = "开始：${T.fmtDate(start)} ${T.fmtTime(start)}"
            tvEnd.text = "结束：${T.fmtDate(end)} ${T.fmtTime(end)}"
        }
        render()
        ll.addView(tvStart)
        ll.addView(tvEnd)
        AlertDialog.Builder(this)
            .setTitle("调整计时 · ${s.title}")
            .setView(ll)
            .setPositiveButton("保存") { _, _ ->
                if (end <= start) {
                    Toast.makeText(this, "结束时间必须晚于开始时间", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                store.updateSession(s.id, start, end)
                refreshReview()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun chipText(): TextView = TextView(this).apply {
        textSize = 13f
        setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text))
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setBackgroundResource(R.drawable.bg_chip)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    private fun editRecordTime(e: ReviewEntry) {
        var ts = e.startMs
        val tv = TextView(this).apply {
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text))
            text = "时间：${T.fmtDate(ts)} ${T.fmtTime(ts)}"
            setPadding(dp(20), dp(20), dp(20), dp(20))
            setOnClickListener {
                Pickers.dateTime(this@MainActivity, ts) { picked ->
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

    private fun deleteEntry(e: ReviewEntry) {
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

    private fun showMore(anchor: View) {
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

    private fun copyToNextDay() {
        val target = T.addDays(day, 1)
        val n = store.copyDay(day, target)
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(
            this,
            if (n == 0) "这一天还没有日程可复制" else "已把 $n 项日程复制到 ${T.fmtDate(target)}",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun copyFromPast() {
        val days = store.daysWithSchedule(day, 30)
        if (days.isEmpty()) {
            Toast.makeText(this, "还没有可复制的历史日程", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = days.map { "${T.fmtDate(it.first)}（${it.second} 项）" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("把哪一天的日程复制到 ${T.fmtDate(day)}？")
            .setItems(labels) { _, which ->
                val n = store.copyDay(days[which].first, day)
                refresh()
                Remind.scheduleAll(this, store)
                Toast.makeText(this, "已复制 $n 项", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmImport() {
        AlertDialog.Builder(this)
            .setTitle("导入备份")
            .setMessage("导入会用备份内容覆盖当前全部任务、日程和计时记录，确定继续？")
            .setPositiveButton("选择文件") { _, _ -> importLauncher.launch(arrayOf("*/*")) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmMerge() {
        AlertDialog.Builder(this)
            .setTitle("合并另一台的数据")
            .setMessage("会按每条记录的编号合并：两边都有的取较新的，只有一边的补进来。现有数据不会被覆盖掉。")
            .setPositiveButton("选择文件") { _, _ -> mergeLauncher.launch(arrayOf("*/*")) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun about() {
        AlertDialog.Builder(this)
            .setTitle("一日 · 使用说明")
            .setMessage(
                "上：时间轴（整天 24 小时）；下：待办区。\n\n" +
                    "· 按住待办行拖到时间轴即排程，松手处就是开始时间\n" +
                    "· 时间轴右下角「编辑」：进入编辑模式后可长按拖动、拉上下边缘改时长，拖回待办区\n" +
                    "· 时间轴右下角「回到现在」：不管在哪一天，一下就跳回今天并定位到当前时刻\n" +
                    "· 平时点块：看时间段 / 时长 / 状态，并可计时、完成、修改\n" +
                    "· 页面左右滑动可切到昨天 / 明天\n" +
                    "· 到计划时间会提醒；过点还没完成会在待办区自动生成红色同名项\n" +
                    "· 底部「一日」看当天做了什么（计时段与完成项都在时间轴上），记录可改可删\n" +
                    "· 底部「设置」换主题色、深浅色、提醒开关、导出导入\n" +
                    "· 设置里可开「通知栏常驻」，通知栏会一直显示现在该做的任务\n" +
                    "· 两台手机把配对码设成一样，靠近就会自动同步，不用点按钮\n\n" +
                    "数据在 yiri.db，退出时自动备份；换机用导出 JSON 再导入即可。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    // ---------------- 设置页 ----------------

    private fun dp(v: Int): Int = Ui.dp(this, v.toFloat()).toInt()

    /** 兜底：设置页哪怕某一项出错，也只提示，不让整个 App 闪退 */
    private fun safeBuildSettings() {
        try {
            buildSettings()
        } catch (e: Throwable) {
            runCatching {
                settingsBox.addView(TextView(this).apply {
                    text = "设置页加载出错：" + (e.message ?: e.javaClass.simpleName)
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.warn))
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                })
            }
            Toast.makeText(this, "设置页出错：" + (e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    private fun buildSettings() {
        // 重建后要把滚动位置放回去，否则点完开关页面会跳回顶部，看着像“没反应”
        val keepY = (pageSettings as? ScrollView)?.scrollY ?: 0
        settingsBox.removeAllViews()
        val accent = Prefs.accentColor(this)

        addSection("主题色")
        val card = addCard()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        row.addView(TextView(this).apply {
            text = "主色"
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        for (i in 0..3) {
            val c = Prefs.accentColor(this, i)
            val dot = TextView(this).apply {
                text = "●"
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(c)
                setPadding(dp(4), dp(2), dp(4), dp(2))
                background = if (i == Prefs.accentIndex(this@MainActivity)) ringDrawable(c) else null
                setOnClickListener {
                    Prefs.setAccent(this@MainActivity, i)
                    applyAccent()
                }
            }
            row.addView(dot)
        }
        card.addView(row)
        settingsBox.addView(card)

        addSection("同步（蓝牙，不需要联网）")
        addCard().also { c ->
            addRow(c, "蓝牙状态", BtSync.stateText(this), "bt") { askEnableBt() }
            addRow(c, "本机配对码", Prefs.pairCode(this), "code") { editPairCode() }
            addRow(c, "自动同步", if (Prefs.autoSync(this)) "开" else "关", "auto") {
                val on = !Prefs.autoSync(this)
                Prefs.setAutoSync(this, on)
                if (on) startAutoSync() else BtSync.stopAuto()
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (on) "自动同步已开：两台配对码一致就会自动同步" else "自动同步已关",
                    Toast.LENGTH_SHORT
                ).show()
            }
            val last = Prefs.lastSyncAt(this)
            addRow(c, "上次同步", if (last == 0L) "还没同步过" else T.fmtTime(last) + " · " + T.dateOf(last).toString(), "last") {}
            addRow(c, "首次配对：等待另一台来连", "", "srv") { startBtServer() }
            addRow(c, "首次配对：搜索附近的设备", "", "cli") { startBtScan() }
            if (Prefs.peerAddr(this).isNotEmpty()) {
                addRow(c, "忘记已记住的设备", "", "forget") {
                    Prefs.setPeerAddr(this, "")
                    BtSync.stop()
                    safeBuildSettings()
                    Toast.makeText(this, "已忘记，重新配对一次即可", Toast.LENGTH_SHORT).show()
                }
            }
            c.addView(TextView(this).apply {
                text = "两台都装了这个 App，把「本机配对码」改成一样的 4 位数字，再配对一次。" +
                    "之后只要两台都开着蓝牙、靠近，改动会自动同步过去，不用点任何按钮。" +
                    "配对码不同的设备就算在附近也连不上，不会误合并。"
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.textDim))
                setPadding(dp(14), 0, dp(14), dp(10))
            })
        }.let { settingsBox.addView(it) }

        val st = TextView(this).apply {
            text = "还没有同步过"
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.textDim))
            setPadding(dp(16), dp(2), dp(16), dp(8))
        }
        btStatusView = st
        settingsBox.addView(st)

        addSection("布局")
        addCard().also { c ->
            addRow(c, "两区比例", Prefs.ratioLabel(this), "ratio") { pickRatio() }
            addRow(c, "两区位置", Prefs.positionLabel(this), "pos") { pickPosition() }
        }.let { settingsBox.addView(it) }

        addSection("外观")
        addCard().also { c ->
            addRow(c, "深浅色", Prefs.nightLabel(this), R.id.btnAdd.hashCode()) { pickNight() }
            addRow(
                c, "复制时加「（副本）」",
                if (Prefs.copySuffix(this)) "开" else "关",
                "copy_suffix"
            ) {
                val on = !Prefs.copySuffix(this)
                Prefs.setCopySuffix(this, on)
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (on) "复制会加「（副本）」" else "复制保持原名称",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }.let { settingsBox.addView(it) }

        addSection("提醒")
        addCard().also { c ->
            addRow(
                c, "任务到点提醒",
                if (Prefs.remindOn(this)) "开" else "关",
                "remind"
            ) {
                val on = !Prefs.remindOn(this)
                Prefs.setRemindOn(this, on)
                if (on) Remind.scheduleAll(this, store) else Remind.cancelAll(this)
                if (on && Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
                }
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (on) "任务到点提醒：已开（到点会发通知）" else "任务到点提醒：已关（不会再提醒）",
                    Toast.LENGTH_SHORT
                ).show()
            }
            addRow(
                c, "逾期自动进待办",
                if (Prefs.overdueAuto(this)) "开" else "关",
                "overdue"
            ) {
                val on = !Prefs.overdueAuto(this)
                Prefs.setOverdueAuto(this, on)
                if (on) checkOverdue()
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (on) "逾期自动进待办：已开" else "逾期自动进待办：已关",
                    Toast.LENGTH_SHORT
                ).show()
            }
            addRow(
                c, "通知栏常驻「现在该做什么」",
                if (Prefs.nowBar(this)) "开" else "关",
                "nowbar"
            ) {
                val on = !Prefs.nowBar(this)
                Prefs.setNowBar(this, on)
                if (on) {
                    if (Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
                    }
                    NowNotify.update(this, store)
                } else {
                    NowNotify.cancel(this)
                }
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (on) "通知栏会一直显示当前该做的任务" else "已关闭通知栏常驻",
                    Toast.LENGTH_SHORT
                ).show()
            }
            addRow(c, "一天的起始时间", Prefs.dayStartLabel(this), "day_start") {
                val labels = (0..12).map { String.format(java.util.Locale.US, "%02d:00", it) }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("一天从几点开始")
                    .setItems(labels) { _, which ->
                        Prefs.setDayStartHour(this, which)
                        T.startHour = which
                        refresh()
                        safeBuildSettings()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }.let { settingsBox.addView(it) }

        addSection("数据")
        addCard().also { c ->
            addRow(c, "导出备份（JSON）", "", "export") {
                exportLauncher.launch("yiri-backup-${T.dateOf(System.currentTimeMillis())}.json")
            }
            addRow(c, "导入备份（JSON）", "", "import") { confirmImport() }
            addRow(c, "合并另一台的数据（JSON）", "", "merge") { confirmMerge() }
            addRow(c, "数据在哪里", "", "where") { whereData() }
        }.let { settingsBox.addView(it) }

        addSection("关于")
        addCard().also { c ->
            addRow(c, "版本", "1.9", "ver") { about() }
            addRow(c, "使用说明", "", "help") { about() }
        }.let { settingsBox.addView(it) }

        navInds.forEach { it.setBackgroundColor(accent) }

        if (keepY > 0) {
            (pageSettings as? ScrollView)?.post { (pageSettings as ScrollView).scrollTo(0, keepY) }
        }
    }

    private fun ringDrawable(c: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.TRANSPARENT)
        setStroke(dp(2), c)
    }

    private fun addSection(title: String) {
        settingsBox.addView(TextView(this).apply {
            text = title
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.textDim))
            setPadding(dp(6), dp(10), dp(6), dp(6))
        })
    }

    private fun addCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_card)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    private fun addRow(
        parent: LinearLayout,
        label: String,
        value: String,
        key: Any,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(13), dp(14), dp(13))
            isClickable = true
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = if (value.isEmpty()) "›" else value
            textSize = 13f
            setTextColor(
                if (value.isEmpty()) ContextCompat.getColor(this@MainActivity, R.color.textDim)
                else Prefs.accentColor(this@MainActivity)
            )
        })
        parent.addView(row)
    }

    override fun onDestroy() {
        BtSync.stopAuto()
        btReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        btReceiver = null
        super.onDestroy()
    }

    private fun setBtStatus(msg: String) {
        btStatusView?.text = msg
    }

    private fun askEnableBt() {
        val a = BtSync.adapter()
        if (a == null) {
            Toast.makeText(this, "本机没有蓝牙", Toast.LENGTH_SHORT).show()
            return
        }
        if (!BtSync.safeEnabled(a)) {
            try {
                startActivity(android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (e: Exception) {
                Toast.makeText(this, "请到系统设置里打开蓝牙", Toast.LENGTH_SHORT).show()
            }
        } else {
            setBtStatus("蓝牙已开启：" + (BtSync.safeName(a) ?: ""))
        }
    }

    private fun ensureBt(action: () -> Unit): Boolean {
        if (BtSync.adapter() == null) {
            Toast.makeText(this, "本机没有蓝牙，无法同步", Toast.LENGTH_SHORT).show()
            return false
        }
        if (!BtSync.hasPermissions(this)) {
            btPending = action
            requestPermissions(BtSync.permissions(), 77)
            return false
        }
        return true
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 77) {
            val ok = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            val p = btPending
            btPending = null
            if (ok && p != null) p()
            else Toast.makeText(this, "没有蓝牙权限，无法同步", Toast.LENGTH_SHORT).show()
        }
    }

    private fun editPairCode() {
        val et = android.widget.EditText(this).apply {
            setText(Prefs.pairCode(this@MainActivity))
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(4))
            setSelection(text.length)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        AlertDialog.Builder(this)
            .setTitle("本机配对码（4 位数字）")
            .setMessage("另一台设成同样的 4 位数字才会互相同步。")
            .setView(et)
            .setPositiveButton("保存") { _, _ ->
                val v = et.text.toString().trim()
                if (v.length != 4 || v.any { !it.isDigit() }) {
                    Toast.makeText(this, "请输入 4 位数字", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Prefs.setPairCode(this, v)
                // 换了码就等于换了配对关系，清掉记住的设备重新配
                Prefs.setPeerAddr(this, "")
                BtSync.stop()
                safeBuildSettings()
                Toast.makeText(this, "配对码已存为 $v", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("随机换一个") { _, _ ->
                Prefs.setPairCode(this, String.format(java.util.Locale.US, "%04d", (1000..9999).random()))
                Prefs.setPeerAddr(this, "")
                BtSync.stop()
                safeBuildSettings()
                Toast.makeText(this, "新配对码：" + Prefs.pairCode(this), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun startAutoSync() {
        if (!Prefs.autoSync(this)) return
        if (BtSync.adapter() == null) return
        if (!BtSync.hasPermissions(this)) {
            btPending = { startAutoSync() }
            requestPermissions(BtSync.permissions(), 77)
            return
        }
        BtSync.startAuto(this, store,
            onStatus = { msg -> setBtStatus(msg) },
            onDone = { msg ->
                setBtStatus(msg)
                refresh()
                if (page == Page.SETTINGS) safeBuildSettings()
            })
    }

    private fun startBtServer() {
        if (!ensureBt { startBtServer() }) return
        val a = BtSync.adapter() ?: return
        if (!BtSync.safeEnabled(a)) {
            askEnableBt()
            return
        }
        BtSync.listen(store,
            onStatus = { setBtStatus(it) },
            onDone = { msg, _ ->
                setBtStatus(msg)
                refresh()
                safeBuildSettings()
                AlertDialog.Builder(this).setTitle("蓝牙同步").setMessage(msg)
                    .setPositiveButton("好", null).show()
            })
    }

    private var btReceiver: android.content.BroadcastReceiver? = null
    private val btFound = LinkedHashMap<String, android.bluetooth.BluetoothDevice>()

    private fun startBtScan() {
        if (!ensureBt { startBtScan() }) return
        val a = BtSync.adapter() ?: return
        if (!BtSync.safeEnabled(a)) {
            askEnableBt()
            return
        }
        btFound.clear()
        try { a.bondedDevices?.forEach { btFound[it.address] = it } } catch (_: Exception) {}
        if (btReceiver == null) {
            btReceiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: android.content.Context, intent: android.content.Intent) {
                    if (intent.action == android.bluetooth.BluetoothDevice.ACTION_FOUND) {
                        @Suppress("DEPRECATION")
                        val d = intent.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
                            as? android.bluetooth.BluetoothDevice
                        if (d != null) btFound[d.address] = d
                    }
                }
            }
            registerReceiver(btReceiver, android.content.IntentFilter(android.bluetooth.BluetoothDevice.ACTION_FOUND))
        }
        try { a.startDiscovery() } catch (_: Exception) {}
        setBtStatus("正在搜索附近设备…")
        val dlg = android.app.ProgressDialog.show(this, "", "正在搜索附近设备（约 10 秒）…", true, false)
        handler.postDelayed({
            try { a.cancelDiscovery() } catch (_: Exception) {}
            dlg.dismiss()
            showBtDevices()
        }, 10_000)
    }

    private fun showBtDevices() {
        val list = btFound.values.toList()
        if (list.isEmpty()) {
            setBtStatus("没发现设备。让对方先点「等待另一台来连」，再点这里重试。")
            return
        }
        val names = list.map { d ->
            val n = try { d.name } catch (e: Exception) { null }
            (n ?: "未知设备") + " · " + d.address
        }
        AlertDialog.Builder(this)
            .setTitle("选择对方设备")
            .setItems(names.toTypedArray()) { _, i -> connectBt(list[i]) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun connectBt(d: android.bluetooth.BluetoothDevice) {
        BtSync.connect(store, d,
            onStatus = { setBtStatus(it) },
            onDone = { msg, _ ->
                setBtStatus(msg)
                refresh()
                safeBuildSettings()
                AlertDialog.Builder(this).setTitle("蓝牙同步").setMessage(msg)
                    .setPositiveButton("好", null).show()
            })
    }

    private fun pickRatio() {
        val labels = arrayOf("时间轴 1 : 待办 1（默认）", "时间轴 2 : 待办 1", "时间轴 1 : 待办 2")
        AlertDialog.Builder(this)
            .setTitle("两区比例")
            .setItems(labels) { _, which ->
                Prefs.setRatioIndex(this, which)
                applySplit()
                safeBuildSettings()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun pickPosition() {
        val labels = arrayOf("时间轴在前（上／左）", "待办区在前（上／左）")
        AlertDialog.Builder(this)
            .setTitle("两区位置")
            .setItems(labels) { _, which ->
                Prefs.setBottomOnTop(this, which == 1)
                applySplit()
                safeBuildSettings()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun pickNight() {
        val labels = arrayOf("跟随系统", "浅色", "深色")
        AlertDialog.Builder(this)
            .setTitle("深浅色")
            .setItems(labels) { _, which ->
                Prefs.setNightMode(this, which)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun whereData() {
        AlertDialog.Builder(this)
            .setTitle("数据位置")
            .setMessage(
                "任务/日程/计时/记录都在本机 SQLite：\n" +
                    "/data/data/com.yiri.days/databases/yiri.db\n\n" +
                    "每次退出应用会自动备份一份 JSON 到：\n" +
                    "/data/data/com.yiri.days/files/auto_backup.json\n\n" +
                    "换机或大版本升级前，用「导出备份」拿到 JSON，到新机器「导入备份」即可完整同步。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    // ---------------- 生命周期 ----------------

    override fun onResume() {
        super.onResume()
        findViewById<View>(R.id.root).post { fixSystemBarOverlap() }
        TimerMan.reconcile(this)
        timer.sync()
        runCatching { checkOverdue() }
        Remind.scheduleAll(this, store)
        if (!firstLoad) refresh()
        runCatching { NowNotify.update(this, store) }
        runCatching { startAutoSync() }
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        runCatching {
            val f = File(filesDir, "auto_backup.json")
            f.outputStream().use { store.exportJson(it) }
        }
    }
}
