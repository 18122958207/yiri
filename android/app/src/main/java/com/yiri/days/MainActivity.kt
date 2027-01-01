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

class MainActivity : AppCompatActivity() {

    companion object {
        /** 从悬浮窗点进来时带上：进门就定位到「现在该做什么」 */
        const val EXTRA_FOCUS_NOW = "focus_now"
    }

    private enum class Page { TODO, TREE, MEMO, REVIEW, SETTINGS }

    private lateinit var store: Store
    private lateinit var timeline: TimelineView
    private lateinit var scroll: ScrollView
    private lateinit var boxBottom: LinearLayout
    private lateinit var boxTimeline: View
    private lateinit var splitBox: android.widget.LinearLayout
    private lateinit var boxRTimeline: View
    private lateinit var boxRList: View   // 一日页下半：统计卡
    private lateinit var gapMid: View
    private var btStatusView: TextView? = null
    private var lanStatusView: TextView? = null
    private var btPending: (() -> Unit)? = null
    private lateinit var adapter: TodoAdapter
    private lateinit var rv: RecyclerView
    private lateinit var rvPlan: RecyclerView
    private lateinit var planAdapter: PlanAdapter
    private lateinit var groupAdapter: PlanGroupAdapter
    private lateinit var btnPlanMode: TextView
    private var planModeApplied: Boolean? = null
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
    /** 一日页统计：口径 0=专注时长 1=完成任务数；分类 0=按标签 1=按优先级 */
    private var statMetric = 0
    private var statCat = 0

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
    private lateinit var pageMemo: View
    private lateinit var memoBox: LinearLayout
    private lateinit var tvMemoSub: TextView
    private lateinit var tvMemoEmpty: TextView
    private lateinit var etMemoSearch: EditText
    private var memoQuery = ""
    private lateinit var memoDrag: MemoDrag
    private val memoCards = HashMap<Long, View>()
    private var tvTreeSub: TextView? = null
    private var treeGhost: TextView? = null
    private var dragBody: Task? = null
    private var bodyDragActive = false
    private var zoneMode = 0
    private var lastZone = DropKind.NONE
    private lateinit var boxCopyLeft: View
    private val collapsedTree = HashSet<Long>()

    // 快速添加 / 批量选择（v3.4）
    private lateinit var selRow: View
    private lateinit var tvSelCount: TextView
    private var selMode = false
    private val selIds = LinkedHashSet<Long>()
    private val quickChain = ArrayList<Long>()
    private var quickAutoSeq = 0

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

    private lateinit var rootView: android.view.ViewGroup

    // 拖动时按住位置的一圈菜单
    private var ring: RingMenu? = null
    private var ringCx = 0f
    private var ringCy = 0f

    // 任务页：自己判长按（View 的长按会被 ScrollView 抢走手势，模拟器和真机都不稳）
    private val bodyRows = HashMap<View, Task>()
    private var pendingBody: Task? = null
    private var bodyDownX = 0f
    private var bodyDownY = 0f
    private val bodyLp = Runnable { 
        val t = pendingBody
        if (t != null && !bodyDragActive) startBodyDrag(t)
    }
    private var stampSeen = -1L
    /** 每 2 秒看一眼库有没有变：变过就补推一次（完成/删除/撤销/计时这类入口都不必各自挂同步） */
    private val dirtyWatcher = object : Runnable {
        override fun run() {
            runCatching {
                val st = store.dataStamp()
                if (stampSeen < 0L) {
                    stampSeen = st
                } else if (st != stampSeen) {
                    stampSeen = st
                    syncChanged()
                }
            }
            handler.postDelayed(this, 2000)
        }
    }

    /** 每秒只重建时间轴块，保证 ⏱ 实时刷新（不触发整页刷新） */
    private val fastTick = object : Runnable {
        override fun run() {
            runCatching {
                if (page == Page.TODO && TimerMan.isAnyRunning(this@MainActivity)) {
                    timeline.blocks = buildTimelineBlocks()
                }
            }
            handler.postDelayed(this, 1000)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            runCatching { checkOverdue() }
            updateDueBanner()
            runCatching { NowNotify.update(this@MainActivity, store) }
            timeline.invalidate()
            timelineR.invalidate()
            runCatching { FloatNow.refresh() }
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
        // 手表（窄屏）走精简界面：看现在 / 勾完成 / 计时
        if (WatchActivity.isWatch(this)) {
            startActivity(android.content.Intent(this, WatchActivity::class.java))
            finish()
            return
        }
        store = Store.of(this)
        T.startHour = Prefs.dayStartHour(this)
        day = T.dayStart(System.currentTimeMillis())
        // 每天第一次打开先留一份本机备份（留 7 天），同步出错时不至于没得救
        Thread {
            runCatching { store.autoBackup() }
        }.start()
        maybeGuide()
        setContentView(R.layout.activity_main)
        Remind.ensureChannel(this)

        bind()

        // 平板横屏时系统导航条可能盖住底部导航，按实际可见区域把内容让出来
        findViewById<View>(R.id.root).post { fixSystemBarOverlap() }

        if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            intent?.getStringExtra("lan_peer")?.let { Prefs.setLanPeer(this, it) }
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
            onDragState = { on -> showDropUi(on) },
            zoneAtFn = { x, y -> dropZoneAt(x, y) }
        )

        // 跟手浮层、环菜单提前建好（拖动只改可见性与位置），避免触摸回调里改视图树
        runCatching { todoDrag.prepare() }
        runCatching { ensureRing() }

        adapter = TodoAdapter(
            onClick = { t ->
                if (selMode) toggleSel(t)
                else TaskDialog.show(this, store, t, day, ::onDataChanged, onLocateMemo = ::locateMemo)
            },
            onLongClick = { t -> todoMenu(t) },
            onTimer = { t -> startTimerFor(t) },
            onDone = { t -> completeTask(t) },
            dragHandler = object : DragHandler {
                override fun onDown(v: View, t: Task, rawX: Float, rawY: Float) {
                    showDropUi(true)
                    showRing(rawX, rawY)
                    todoDrag.begin(t, rawX, rawY)
                }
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
        groupAdapter = PlanGroupAdapter({ t -> taskActions(t) }, { t -> locateTask(t) })
        groupAdapter.titleOf = { t -> pathTitle(t) }
        rvPlan.layoutManager = LinearLayoutManager(this)
        rvPlan.adapter = planAdapter

        timeline.onBlockClick = { blockActions(it) }
        timeline.onEmptyLongPress = { minute -> quickCreate(minute) }
        timeline.scrollHost = scroll
        timeline.onDragBegin = { x, y, copyOnly -> showRing(x, y, copyOnly) }
        timeline.copyDoneEnabled = true
        timeline.onDoneCopy = { b -> copyDoneBlockTo(b) }
        timeline.zoneAtFn = { x, y -> dropZoneAt(x, y) }
        timeline.onBlockMove = { b, startMin -> moveBlock(b, startMin) }
        timeline.onBlockResize = { b, s, e -> resizeBlock(b, s, e) }
        timeline.onBlockToPending = { b -> dropBackToPending(b) }
        timeline.dropZones = { dropZones() }
        timeline.onZoneDrop = { b, kind -> handleBlockZone(b, kind) }
        timeline.onZoneHover = { kind -> setHover(kind) }
        timeline.onDragState = { on -> showDropUi(on) }

        timelineR.editable = false
        timelineR.splitTracks = true
        timelineR.onBlockClick = { b ->
            when (val tag = b.tag) {
                is Session -> sessionMenu(tag)
                is Task -> reviewBlockMenu(tag)
            }
        }
        // 右栏：点记录条 → 调整 / 删除；点空白 → 在这一点加一条
        timelineR.onTrackClick = { tr ->
            when (val tag = tr.tag) {
                is Session -> sessionMenu(tag)
                is Task -> reviewBlockMenu(tag)
            }
        }
        timelineR.onTrackEmptyClick = { min -> backfillTimerDialog(min) }
        findViewById<View>(R.id.btnBackfillTimer).setOnClickListener { backfillTimerDialog() }
        findViewById<View>(R.id.btnStatMetric).setOnClickListener {
            statMetric = if (statMetric == 0) 1 else 0
            refreshReview()
        }
        findViewById<View>(R.id.btnStatCat).setOnClickListener {
            statCat = if (statCat == 0) 1 else 0
            refreshReview()
        }

        timer = FloatingTimer(this, findViewById(R.id.root), ::refresh)

        memoDrag = MemoDrag(this, findViewById(R.id.root))
        memoDrag.onDrop = { m, text -> addTaskFromMemo(m, text) }
        runCatching { memoDrag.prepare() }
        findViewById<View>(R.id.btnMemoAdd).setOnClickListener { memoDialog(null) }

        applySplit()
        applyAccent()
        refresh()
        handler.postDelayed(ticker, 1000)
        handler.postDelayed(dirtyWatcher, 2500)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
        }

        val focus = intent.getLongExtra("focus_task", 0L)
        if (focus > 0) handler.postDelayed({ focusTask(focus) }, 300)
        if (intent?.getBooleanExtra(EXTRA_FOCUS_NOW, false) == true) {
            handler.postDelayed({ jumpToNow() }, 450)
        }
    }

    override fun onNewIntent(intent: android.content.Intent?) {
        super.onNewIntent(intent)
        if (intent == null) return
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_FOCUS_NOW, false)) {
            handler.postDelayed({ jumpToNow() }, 160)
        }
    }

    /** 从悬浮窗点进来：回到今天、切到待办页，并对准「现在应该做什么」 */
    private fun jumpToNow() {
        runCatching {
            val now = System.currentTimeMillis()
            val todayStart = T.dayStart(now)
            if (day != todayStart) {
                day = todayStart
                refresh()
            }
            switchPage(Page.TODO)
            val today = runCatching { store.tasksOfDay(day) }.getOrDefault(emptyList())
            val cur = today.firstOrNull { t ->
                val s = t.startMs
                s != null && !t.done && now >= s && now < s + t.durMin * 60000L
            }
            val nxt = today.asSequence()
                .filter { !it.done }
                .filter { (it.startMs ?: 0L) > now }
                .minByOrNull { it.startMs ?: Long.MAX_VALUE }
            val target = cur ?: nxt
            if (target?.startMs != null) {
                locateTask(target)
            } else {
                scrollToNow()
                Toast.makeText(this, "这一会儿没有安排，先跳到此刻", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun bind() {
        tvDate = findViewById(R.id.tvDate)
        tvSub = findViewById(R.id.tvSub)
        tvDateR = findViewById(R.id.tvDateR)
        tvSubR = findViewById(R.id.tvSubR)
        tvTodoTitle = findViewById(R.id.tvTodoTitle)
        tvTodoEmpty = findViewById(R.id.tvTodoEmpty)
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
        boxRList = findViewById(R.id.boxRStat)
        rvPlan = findViewById(R.id.rvPlan)
        tvPlanTitle = findViewById(R.id.tvPlanTitle)
        tvPlanEmpty = findViewById(R.id.tvPlanEmpty)
        btnPlanMode = findViewById(R.id.btnPlanMode)
        btnPlanMode.setOnClickListener {
            val toGrouped = !Prefs.planGrouped(this)
            Prefs.setPlanGrouped(this, toGrouped)
            planModeApplied = null
            refresh()
            Toast.makeText(
                this,
                if (toGrouped) "已安排区按标签分类" else "已安排区按时间排序",
                Toast.LENGTH_SHORT
            ).show()
        }
        rv = findViewById(R.id.rvTodo)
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

        findViewById<View>(R.id.btnAdd).setOnClickListener { todoMenuSheet() }
        findViewById<View>(R.id.btnFab).setOnClickListener {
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
        pageMemo = findViewById(R.id.pageMemo)
        memoBox = findViewById(R.id.memoBox)
        tvMemoSub = findViewById(R.id.tvMemoSub)
        tvMemoEmpty = findViewById(R.id.tvMemoEmpty)
        etMemoSearch = findViewById(R.id.etMemoSearch)
        etMemoSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s?.toString()?.trim() ?: ""
                if (q != memoQuery) {
                    memoQuery = q
                    refreshMemo()
                }
            }
        })
        findViewById<View>(R.id.btnMemoClear).setOnClickListener {
            etMemoSearch.setText("")
            memoQuery = ""
            refreshMemo()
        }
        tvTreeSub = findViewById(R.id.tvTreeSub)

        boxCopyLeft = findViewById(R.id.boxCopyLeft)

        navInds = listOf(
            findViewById(R.id.indTodo), findViewById(R.id.indTree), findViewById(R.id.indMemo),
            findViewById(R.id.indReview), findViewById(R.id.indSettings)
        )
        navLabels = listOf(
            findViewById(R.id.tvNavTodo), findViewById(R.id.tvNavTree), findViewById(R.id.tvNavMemo),
            findViewById(R.id.tvNavReview), findViewById(R.id.tvNavSettings)
        )
        findViewById<View>(R.id.navTodo).setOnClickListener { switchPage(Page.TODO) }
        findViewById<View>(R.id.navTree).setOnClickListener { switchPage(Page.TREE) }
        findViewById<View>(R.id.navMemo).setOnClickListener { switchPage(Page.MEMO) }
        findViewById<View>(R.id.navReview).setOnClickListener { switchPage(Page.REVIEW) }
        findViewById<View>(R.id.navSettings).setOnClickListener { switchPage(Page.SETTINGS) }

        setupQuickAdd()
    }

    // ---------------- 快速添加 / 批量选择（v3.4） ----------------

    private fun setupQuickAdd() {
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
    private fun todoMenuSheet() {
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
    private fun quickAddDialog() {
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
    private fun splitLevel(line: String): Pair<Int, String> {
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

    private fun quickAddLine(line: String): String {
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

    private fun addBatchLines(text: String): Int {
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

    private fun quickBatchDialog() {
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

    private fun setSelMode(on: Boolean) {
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

    private fun toggleSel(t: Task) {
        if (!selIds.add(t.id)) selIds.remove(t.id)
        syncSelUi()
    }

    private fun syncSelUi() {
        adapter.selMode = selMode
        adapter.selIds = selIds.toSet()
        adapter.notifyDataSetChanged()
        tvSelCount.text = "已选 ${selIds.size}"
    }

    private fun selComplete() {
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

    private fun selDelete() {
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

    private fun tagSelDialog() {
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

    private fun applyTagToSel(tag: String) {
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

    private fun switchPage(p: Page) {
        if (page != p) hideUndo()
        page = p
        pageTodo.visibility = if (p == Page.TODO) View.VISIBLE else View.GONE
        pageReview.visibility = if (p == Page.REVIEW) View.VISIBLE else View.GONE
        pageSettings.visibility = if (p == Page.SETTINGS) View.VISIBLE else View.GONE
        pageTree.visibility = if (p == Page.TREE) View.VISIBLE else View.GONE
        pageMemo.visibility = if (p == Page.MEMO) View.VISIBLE else View.GONE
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
        if (p == Page.MEMO) refreshMemo()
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
        val root = findViewById<android.widget.FrameLayout>(R.id.root)
        rootView = root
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

    /** 悬浮窗只有一个：跨应用那个面板开着就带上计时，不再另起一个小方块 */
    private fun syncTimerFloat() {
        runCatching {
            if (FloatNow.isShown()) {
                timer.hide()
                FloatNow.refresh()
            } else {
                timer.sync()
            }
        }
    }

    private fun startTimerFor(t: Task) {
        TimerMan.start(this, t.id, t.title)
        syncTimerFloat()
        Toast.makeText(this, "开始计时：${t.title}", Toast.LENGTH_SHORT).show()
    }

    /** 所有「完成」都先过这一层确认 */
    private fun completeTask(t: Task) {
        if (t.done) {
            doCompleteTask(t)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("确认完成")
            .setMessage(pathTitle(t) + "\n\n完成后可以马上撤销。")
            .setPositiveButton("完成") { _, _ -> doCompleteTask(t) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doCompleteTask(t: Task) {
        // 正在计时这一项时，点完成要先把计时收尾，别让秒表在后台继续跑
        if (TimerMan.isRunning(this, t.id)) {
            TimerMan.stop(this, t.id)
            timer.hide()
            runCatching { FloatNow.refresh() }
        }
        val old = t
        pushUndo("已标记完成") { store.restoreSnapshot(old) }
        store.setDone(t.id, true, t.title)
        syncBodyDone(t, true)
        refresh()
        Remind.scheduleAll(this, store)
        syncChanged()
        Toast.makeText(this, "已完成：${t.title}", Toast.LENGTH_SHORT).show()
    }

    /** 待办任务完成后，把它对应的本体也标成完成（周期本体记「本周期已完成」） */
    private fun syncBodyDone(inst: Task, done: Boolean) {
        if (inst.originId <= 0) return
        val b = store.getTask(inst.originId) ?: return
        if (b.cycle > 0) {
            // 周期任务：记最近完成时刻，下一周期到点再生成
            store.writeRaw(
                "UPDATE tasks SET last_done_ms = ?, updated_ms = ? WHERE _id = ?",
                arrayOf(
                    (if (done) System.currentTimeMillis() else 0L).toString(),
                    System.currentTimeMillis().toString(), b.id.toString()
                )
            )
        } else {
            store.setDoneCascade(b.id, done, false)
        }
    }

    /** 左侧「已安排」列表点一行 */
    private fun taskActions(t: Task) {
        val s = t.startMs
        if (s == null) {
            val memo = if (t.memoId > 0) store.memoById(t.memoId) else null
            val items = ArrayList(listOf("计时", "完成", "修改", "删除"))
            if (memo != null) items.add("定位到备忘")
            AlertDialog.Builder(this)
                .setTitle(t.title)
                .setItems(items.toTypedArray()) { _, which ->
                    when (which) {
                        0 -> startTimerFor(t)
                        1 -> completeTask(t)
                        2 -> TaskDialog.show(this, store, t, day, ::onDataChanged, onLocateMemo = ::locateMemo)
                        3 -> confirmDelete(t)
                        4 -> locateMemo(t.memoId)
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
        syncChanged()
    }

    /** 任何改动之后都往两个通道推一次：蓝牙（近距离）+ 同一 WiFi（局域网） */
    private fun syncChanged() {
        runCatching { BtSync.nudge() }
        if (Prefs.lanSync(this)) runCatching { WifiSync.nudge() }
    }

    private fun startLanSync() {
        if (!Prefs.lanSync(this)) return
        WifiSync.onStatus = { msg -> runOnUiThread { setLanStatus(msg) } }
        WifiSync.onMerged = { msg ->
            runOnUiThread {
                setLanStatus(msg)
                refresh()
                // 另一台设备的计时状态（开始/暂停/停止）跟着刷新到本机浮窗与时间轴
                syncTimerFloat()
                // 对方新排的任务也要在本机排上到点提醒，不然「同步过来了但不响」
                runCatching { Remind.scheduleAll(this, store) }
            }
        }
        WifiSync.start(this, store)
    }

    private fun setLanStatus(msg: String) {
        runCatching { lanStatusView?.text = msg }
    }

    private fun refresh() {
        // 起始时间被改过、或 day 是旧起点算出来的，这里拉回「同一自然日 + 当前起点」
        runCatching { day = T.dayStartOf(T.dateOf(day)) }
        runCatching { ensureCycles() }
        refreshTodo()
        if (page == Page.REVIEW) refreshReview()
        if (page == Page.SETTINGS) safeBuildSettings()
        if (page == Page.TREE) refreshTree()
        runCatching { FloatNow.sync(this, store) }
        runCatching { NowNotify.update(this, store) }
    }

    /** 时间轴块：计时中的任务 sub 里带实时 ⏱，由 fastTick 每秒重建 */
    private fun buildTimelineBlocks(tasks: List<Task> = store.tasksOfDay(day)): List<TimelineView.Block> =
        tasks.map { t ->
            val s = T.minutesOf(t.startMs!!)
            TimelineView.Block(
                id = t.id,
                title = pathTitle(t),
                startMin = s,
                endMin = (s + t.durMin).coerceAtMost(24 * 60),
                color = Ui.prioColor(this, t.prio),
                done = t.done,
                sub = (t.tag?.trim()?.takeIf { it.isNotEmpty() }?.let { "#$it · " } ?: "") +
                    "${T.fmtTime(t.startMs)}–${T.fmtTime(t.startMs + t.durMin.toLong() * 60000)}" +
                    when {
                        t.done -> " · 已完成"
                        t.resched == 1 -> " · 逾期·已重排"
                        else -> ""
                    } +
                    (runCatching { TimerMan.activeFor(this, t.id) }.getOrNull()
                        ?.let { " · ⏱ " + T.fmtDur(it.elapsed()) } ?: ""),
                tag = t
            )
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

        val plan = store.scheduledOfDay(day)
        val grouped = Prefs.planGrouped(this)
        btnPlanMode.text = if (grouped) "时间" else "分类"
        if (planModeApplied != grouped) {
            planModeApplied = grouped
            rvPlan.adapter = if (grouped) groupAdapter else planAdapter
        }
        if (grouped) {
            groupAdapter.submit(plan)
            tvPlanTitle.text = "已安排 ${plan.size}"
        } else {
            planAdapter.submit(plan)
            tvPlanTitle.text = "已安排 ${plan.size}"
        }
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


    // ---------------- 任务页：四象限 ----------------

    private fun quadName(q: Int): String = when (q) {
        1 -> "分级"
        2 -> "周期"
        3 -> "临时"
        else -> "紧急"
    }

    private fun quadColor(q: Int): Int = when (q) {
        1 -> ContextCompat.getColor(this, R.color.accent1)
        2 -> ContextCompat.getColor(this, R.color.accent2)
        3 -> ContextCompat.getColor(this, R.color.textDim)
        else -> ContextCompat.getColor(this, R.color.warn)
    }

    private fun refreshTree() {
        bodyRows.clear()
        buildQuads()
    }

    /** 四象限：每格自带标题、任务行、右下角 ＋ */
    private fun buildQuads() {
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
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.textDim))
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

    private fun quadHeader(q: Int, n: Int): View {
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
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text))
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
    private fun quadAddButton(q: Int): View {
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

    private fun addBodyRow(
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

    private fun cycleLabel(t: Task): String = when (t.cycle) {
        1 -> "每天"
        2 -> "每周 " + (t.cycleDays ?: "").split(",").filter { it.isNotBlank() }
            .mapNotNull { it.trim().toIntOrNull() }
            .joinToString("") { "周" + "一二三四五六日".getOrNull(it - 1).toString() }
        3 -> "每 ${t.cycleN} 天"
        else -> "无周期"
    }

    // ---------- 新建 / 编辑本体 ----------

    private fun newBody(quad: Int, parentId: Long = 0) {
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

    private fun toggleBodyDone(t: Task) {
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

    private fun applyBodyDone(t: Task, old: Task, target: Boolean) {
        store.setDoneCascade(t.id, target, true)
        pushUndo(if (target) "已完成" else "已取消完成") { store.restoreSnapshot(old) }
        refreshTree()
        refreshTodo()
        Remind.scheduleAll(this, store)
        syncChanged()
    }

    private fun bodyActions(t: Task) {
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

    private fun bodyMore(t: Task) {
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
    private fun pushBodyToTodo(b: Task): Long {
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

    private fun locateInstance(t: Task) {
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
    private fun ensureCycles() {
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
    private fun bodyRowAt(rawX: Float, rawY: Float): Task? {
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

    private fun startBodyDrag(t: Task) {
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

    private fun ensureTreeGhost(): TextView {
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

    private fun bodyMove(rawX: Float, rawY: Float) {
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

    private fun bodyDrop() {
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

    private fun endBodyDrag() {
        bodyDragActive = false
        lastZone = DropKind.NONE
        dragBody = null
        treeGhost?.visibility = View.GONE
        showDropUi(false)
        zoneMode = 0
        applyZoneLabels()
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
        val done = store.doneTasksOfDay(day)
        val planned = store.tasksOfDay(day)
        val nowMs = System.currentTimeMillis()
        val focus = sessions.sumOf { s -> ((s.endMs ?: nowMs) - s.startMs - s.pausedMs).coerceAtLeast(0L) }

        tvDateR.text = T.fmtDate(day)
        tvSubR.text = "回看 · 计划 ${planned.size} 项 · 专注 ${focus / 60000} 分 · 完成 ${done.size} 项"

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
        val tracks = ArrayList<TimelineView.Track>()
        val timedIds = sessions.map { it.taskId }.toSet()
        sessions.forEach { s ->
            val end = s.endMs ?: nowMs
            val min = ((end - s.startMs - s.pausedMs) / 60000).toInt()
            val a = T.minutesOf(s.startMs)
            tracks.add(
                TimelineView.Track(
                    a, T.minutesOf(end).coerceAtLeast(a + 6),
                    (if (s.endMs == null) "⏱ " else "") + s.title + " · " + T.fmtMinutes(min),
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
        timelineR.track = tracks
        timelineR.showNow = T.isToday(day)

        buildReviewStat(sessions, done, nowMs, focus)
        scrollR.post { if (firstReviewScroll) { firstReviewScroll = false; scrollRToNow() } }
    }

    /** 一日页下半张卡：左环 + 右数字，口径与分类都能切 */
    private fun buildReviewStat(
        sessions: List<Session>,
        done: List<Task>,
        nowMs: Long,
        focus: Long
    ) {
        findViewById<TextView>(R.id.btnStatMetric).text =
            if (statMetric == 0) "专注时长" else "完成任务"
        findViewById<TextView>(R.id.btnStatCat).text =
            if (statCat == 0) "按标签" else "按优先级"
        findViewById<TextView>(R.id.tvStatTitle).text = "今日统计"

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
            if (statMetric == 0) T.fmtMinutes((focus / 60000).toInt()) else "${done.size} 项",
            if (statMetric == 0) "专注" else "完成"
        )
        list.take(5).forEach { e ->
            val pct = (e.value / total * 100).toInt()
            val v = if (statMetric == 0) T.fmtMinutes(e.value.toInt()) else "${e.value.toInt()} 项"
            box.addView(statLine(e.key, colorOf[e.key], v, pct))
        }
        if (list.size > 5) {
            box.addView(statLine("另外 ${list.size - 5} 类", null, ""))
        }
        box.addView(statLine("完成 ${done.size} 项 · 专注 ${T.fmtMinutes((focus / 60000).toInt())}", null, ""))
    }

    /** 统计右列的一行：圆点 + 名称 + 数值（· 百分比） */
    private fun statLine(name: String, color: Int?, right: String, pct: Int = -1): LinearLayout {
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
    private fun backfillTimerDialog(defaultStartMin: Int? = null) {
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
                    Toast.makeText(c, "已记一条：" + title + " " + T.fmtMinutes(d), Toast.LENGTH_SHORT).show()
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
    private fun reviewBlockMenu(t: Task) {
        val items = arrayOf("编辑任务", if (t.done) "标记未完成" else "标记完成", "删除")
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
                    2 -> {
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
            TaskDialog.show(this, store, t, day, ::onDataChanged, onLocateMemo = ::locateMemo)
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

    /** 拖动开始：右侧三框 + 待办页左侧复制框；待办区临时收起，时间轴铺满 */
    private fun showDropUi(on: Boolean) {
        if (on) {
            // 三框与左侧复制框已被「按住位置的一圈菜单」取代，这里只负责时间轴铺满

            if (page == Page.TODO &&
                (boxTimeline.layoutParams as LinearLayout.LayoutParams).weight != 1f
            ) {
                // 等这一帧触摸处理完再改布局，避免在事件分发里重排整棵树
                splitBox.post {
                    if (page == Page.TODO &&
                        (boxTimeline.layoutParams as LinearLayout.LayoutParams).weight != 1f
                    ) {
                        boxBottom.visibility = View.GONE
                        (boxTimeline.layoutParams as LinearLayout.LayoutParams).weight = 1f
                        splitBox.requestLayout()
                    }
                }
            }
        } else {
            hideRing()
            setHover(DropKind.NONE)
            if (boxBottom.visibility == View.GONE) {
                boxBottom.visibility = View.VISIBLE
                applySplit()
            }
        }
    }

    /** 手指现在落在环菜单的哪个相位；圈外 = NONE（交回排程逻辑） */
    private fun dropZoneAt(rawX: Float, rawY: Float): Int {
        val r = ring ?: return DropKind.NONE
        if (r.visibility != View.VISIBLE) return DropKind.NONE
        val dx = rawX - ringCx
        val dy = rawY - ringCy
        val dist = Math.hypot(dx.toDouble(), dy.toDouble())
        // 正中间：什么都不做
        if (dist < r.innerPx) return DropKind.CANCEL
        if (dist > r.outerPx) return DropKind.NONE
        val ang = Math.toDegrees(Math.atan2(dy.toDouble(), dx.toDouble()))
        // 已完成任务的复制模式：右半边复制、左半边取消，没有别的选项
        if (r.copyOnly) {
            return if (ang >= -90 && ang < 90) DropKind.COPY else DropKind.CANCEL
        }
        return when {
            ang >= -45 && ang < 45 -> DropKind.COPY        // 右：复制
            ang >= 45 && ang < 135 -> DropKind.PENDING     // 下：进待办
            ang >= 135 || ang < -135 -> DropKind.CANCEL    // 左：取消
            else -> DropKind.DELETE                        // 上：删除
        }
    }

    /** 在手指位置浮出环形菜单（不出屏）；判定用屏幕坐标，摆放用 rootView 内坐标 */
    private fun showRing(rawX: Float, rawY: Float, copyOnly: Boolean = false) {
        val r = ensureRing()
        r.copyOnly = copyOnly
        val half = r.outerPx
        val loc = IntArray(2)
        rootView.getLocationOnScreen(loc)
        val margin = Ui.dp(this, 4f)
        val localX = rawX - loc[0]
        val localY = rawY - loc[1]
        val cx = localX.coerceIn(half + margin, (rootView.width - half - margin).coerceAtLeast(half + margin))
        val cy = localY.coerceIn(half + margin, (rootView.height - half - margin).coerceAtLeast(half + margin))
        val lp = r.layoutParams as android.widget.FrameLayout.LayoutParams
        lp.width = (half * 2).toInt()
        lp.height = (half * 2).toInt()
        lp.leftMargin = (cx - half).toInt()
        lp.topMargin = (cy - half).toInt()
        r.layoutParams = lp
        // 判定用屏幕绝对坐标
        ringCx = cx + loc[0]
        ringCy = cy + loc[1]
        r.hover = DropKind.NONE
        r.visibility = View.VISIBLE
        r.alpha = 0f
        r.scaleX = 0.86f
        r.scaleY = 0.86f
        r.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(110).start()
    }

    private fun hideRing() {
        val r = ring ?: return
        r.hover = DropKind.NONE
        r.copyOnly = false
        r.animate().cancel()
        r.visibility = View.GONE
    }

    private fun ensureRing(): RingMenu {
        ring?.let { return it }
        val v = RingMenu(this)
        v.visibility = View.GONE
        rootView.addView(
            v,
            android.widget.FrameLayout.LayoutParams(
                (v.outerPx * 2).toInt(), (v.outerPx * 2).toInt()
            )
        )
        ring = v
        return v
    }

    private fun dropZones(): List<DropZone> {
        if (boxDrops.visibility != View.VISIBLE) return emptyList()
        val pad = Ui.dp(this, 10f).toInt()
        val out = ArrayList<DropZone>(4)

        // 左侧「复制」框：只在待办页拖动时出现
        if (boxCopyLeft.visibility == View.VISIBLE) {
            val l = IntArray(2)
            boxCopyLeft.getLocationOnScreen(l)
            val w = if (boxCopyLeft.width > 0) boxCopyLeft.width else Ui.dp(this, 64f).toInt()
            val h = if (boxCopyLeft.height > 0) boxCopyLeft.height else Ui.dp(this, 40f).toInt()
            out.add(
                DropZone(
                    DropKind.COPY,
                    android.graphics.Rect(l[0] - pad, l[1] - pad, l[0] + w + pad, l[1] + h + pad)
                )
            )
        }

        if (dropDelete.width > 0 && dropDelete.height > 0) {
            val base = IntArray(2)
            boxDrops.getLocationOnScreen(base)
            val bx = base[0]
            val bw = boxDrops.width
            val entries = listOf(
                DropKind.DELETE to dropDelete,
                DropKind.PENDING to dropCopy,
                DropKind.CANCEL to dropPending
            )
            entries.forEach { (kind, v) ->
                val top = base[1] + v.top
                out.add(DropZone(kind, android.graphics.Rect(bx - pad, top - pad, bx + bw + pad, top + v.height + pad)))
            }
            return out
        }

        // 还没走完 layout 的兜底：右侧纵向三等分
        val bh = Ui.dp(this, 134f).toInt()
        val top = (resources.displayMetrics.heightPixels - bh) / 2 + boxDrops.translationY.toInt()
        val right = resources.displayMetrics.widthPixels
        val left = right - Ui.dp(this, 64f).toInt() - Ui.dp(this, 10f).toInt()
        var y = top
        listOf(DropKind.DELETE, DropKind.PENDING, DropKind.CANCEL).forEach { k ->
            out.add(DropZone(k, android.graphics.Rect(left - pad, y - pad, right + pad, y + bh / 3 + pad)))
            y += bh / 3
        }
        return out
    }

    /** 三个框的文字：删除 / 待办 / 取消（两页统一） */
    private fun applyZoneLabels() {
        dropDelete.text = "删除"
        dropCopy.text = "待办"
        dropPending.text = "取消"
        dropDelete.setTextColor(ContextCompat.getColor(this, R.color.warn))
        dropCopy.setTextColor(ContextCompat.getColor(this, R.color.primary))
        dropPending.setTextColor(ContextCompat.getColor(this, R.color.textDim))
        dropDelete.setBackgroundResource(R.drawable.bg_drop_del)
        dropCopy.setBackgroundResource(R.drawable.bg_copy_zone)
        dropPending.setBackgroundResource(R.drawable.bg_copy_zone)
    }

    private fun showQuadPicker() {
        AlertDialog.Builder(this)
            .setTitle("在哪个象限新建")
            .setItems(
                arrayOf("分级任务（可拆子任务）", "周期任务（每天 / 每周 / 每 N 天）", "临时任务", "紧急任务")
            ) { _, i -> newBody(i + 1) }
            .show()
    }

    /** 手指悬停在哪个框上，就把哪个框点亮 */
    private fun setHover(kind: Int) {
        ring?.hover = kind
        if (kind == hoverZone) return
        hoverZone = kind
        dropDelete.setBackgroundResource(
            if (kind == DropKind.DELETE) R.drawable.bg_drop_del_on else R.drawable.bg_drop_del
        )
        dropCopy.setBackgroundResource(
            if (kind == DropKind.PENDING) R.drawable.bg_drop_on else R.drawable.bg_copy_zone
        )
        dropPending.setBackgroundResource(
            if (kind == DropKind.CANCEL) R.drawable.bg_drop_on else R.drawable.bg_copy_zone
        )
        if (boxCopyLeft.visibility == View.VISIBLE) {
            boxCopyLeft.setBackgroundResource(
                if (kind == DropKind.COPY) R.drawable.bg_drop_on else R.drawable.bg_copy_zone
            )
        }
        val big = Ui.dp(this, 1.06f)
        listOf(dropDelete, dropCopy, dropPending).forEach { it.scaleX = 1f; it.scaleY = 1f }
        boxCopyLeft.scaleX = 1f
        boxCopyLeft.scaleY = 1f
        when (kind) {
            DropKind.DELETE -> { dropDelete.scaleX = big; dropDelete.scaleY = big }
            DropKind.PENDING -> { dropCopy.scaleX = big; dropCopy.scaleY = big }
            DropKind.CANCEL -> { dropPending.scaleX = big; dropPending.scaleY = big }
            DropKind.COPY -> { boxCopyLeft.scaleX = big; boxCopyLeft.scaleY = big }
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
        lp.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.START
        lp.leftMargin = 24
        lp.bottomMargin = Ui.dp(this, 80f).toInt()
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
            DropKind.CANCEL -> Toast.makeText(this, "已取消", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleBlockZone(b: TimelineView.Block, kind: Int) {
        val t = store.getTask(b.id) ?: return
        handleZone(t, kind)
    }

    /** 长按拖已完成任务 → 环形菜单的「复制」：复制一份到待办区（不带时间、不勾完成） */
    private fun copyDoneBlockTo(b: TimelineView.Block) {
        val t = store.getTask(b.id) ?: return
        val title = if (Prefs.copySuffix(this) && !t.title.endsWith("（副本）")) t.title + "（副本）" else t.title
        val dur = if (t.durMin > 0) t.durMin else (b.endMin - b.startMin).coerceAtLeast(5)
        val newId = store.addTask(title, t.note, t.prio, null, dur, tag = t.tag)
        pushUndo("已复制一条") { store.deleteTask(newId, title) }
        refresh()
        runCatching { Remind.scheduleAll(this, store) }
        Toast.makeText(this, "已复制「${t.title}」到待办区", Toast.LENGTH_SHORT).show()
    }

    /** 复制一条同样的任务：普通任务进「自由」区，本体任务复制成同一个象限的新本体 */
    private fun copyTask(t: Task) {
        val title = if (Prefs.copySuffix(this) && !t.title.endsWith("（副本）")) t.title + "（副本）" else t.title
        if (t.isBody == 1) {
            val newId = store.addTask(
                title, t.note, t.prio, null, t.durMin,
                parentId = t.parentId, inTodo = 0, isBody = 1,
                quad = t.quad, cycle = t.cycle, cycleDays = t.cycleDays,
                cycleN = t.cycleN, bodyTime = t.bodyTime, tag = t.tag
            )
            pushUndo("已复制一条") { store.deleteBody(store.getTask(newId) ?: t) }
            refreshTree()
            syncChanged()
            Toast.makeText(this, "已复制「${t.title}」", Toast.LENGTH_SHORT).show()
            return
        }
        val newId = store.addTask(title, t.note, t.prio, null, t.durMin, tag = t.tag)
        pushUndo("已复制一条") { store.deleteTask(newId, title) }
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(this, "已复制「${t.title}」到自由区", Toast.LENGTH_SHORT).show()
    }

    // ---------------- 备忘 ----------------

    private fun p(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun col(id: Int): Int = ContextCompat.getColor(this, id)

    private fun refreshMemo() {
        memoBox.removeAllViews()
        memoCards.clear()
        val all = runCatching { store.memos() }.getOrDefault(emptyList())
        val q = memoQuery.trim()
        val list = if (q.isEmpty()) all else all.filter { m ->
            m.title.contains(q, ignoreCase = true) ||
                m.items().any { it.contains(q, ignoreCase = true) }
        }
        tvMemoEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        tvMemoEmpty.text =
            if (q.isNotEmpty()) "没找到含「$q」的备忘"
            else "还没有备忘录\n点右上角 ＋ 新建一条（一行就是一个事项）"
        tvMemoSub.text = when {
            q.isNotEmpty() -> "找到 ${list.size} 条 · 关键词「$q」"
            list.isEmpty() -> "一行就是一个事项，可拖到待办区"
            else -> "${list.size} 条备忘 · 长按左侧 ⋮⋮ 可拖到下方加入待办"
        }
        list.forEach { memoBox.addView(memoCard(it)) }
    }

    private fun memoCard(m: Memo): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(p(12), p(10), p(10), p(8))
            setBackgroundResource(R.drawable.bg_card)
        }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleHit = memoQuery.trim().let { q ->
            q.isNotEmpty() && m.title.contains(q, ignoreCase = true)
        }
        head.addView(TextView(this).apply {
            text = m.title.ifBlank { "（无标题）" }
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(col(if (titleHit) R.color.primary else R.color.text))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(this).apply {
            text = "${m.items().size} 项"
            textSize = 10f
            setTextColor(col(R.color.textDim))
            setPadding(0, 0, p(6), 0)
        })
        head.addView(TextView(this).apply {
            text = "⋯"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.primary))
            width = p(30)
            height = p(26)
            setOnClickListener { memoMenu(m) }
        })
        card.addView(head)

        val items = m.items()
        if (items.isEmpty()) {
            card.addView(TextView(this).apply {
                text = "正文是空的，点右上角的 ⋯ 编辑"
                textSize = 11.5f
                setTextColor(col(R.color.textDim))
                setPadding(0, p(6), 0, p(4))
            })
        }
        items.forEach { line -> card.addView(memoItemRow(m, line)) }

        card.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = p(8) }
        memoCards[m.id] = card
        return card
    }

    private fun memoItemRow(m: Memo, text: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, p(3), 0, p(3))
        }
        val handle = TextView(this).apply {
            this.text = "⋮⋮"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.textDim))
            width = p(26)
            height = p(32)
        }
        row.addView(handle)
        val hit = memoQuery.trim().let { q ->
            q.isNotEmpty() && text.contains(q, ignoreCase = true)
        }
        row.addView(TextView(this).apply {
            this.text = text
            textSize = 12.5f
            setTextColor(col(if (hit) R.color.primary else R.color.text))
            if (hit) setTypeface(null, android.graphics.Typeface.BOLD)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(p(2), 0, p(6), 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            this.text = "＋"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.primary))
            setBackgroundResource(R.drawable.bg_chip)
            width = p(30)
            height = p(26)
            setOnClickListener { addTaskFromMemo(m, text) }
        })
        // 只有左侧 ⋮⋮ 手柄能拖：正文区域留给列表滚动
        attachMemoDrag(handle, m, text)
        return row
    }

    /** 长按一条事项开始拖动（不用系统拖拽，自己画跟手浮层） */
    private fun attachMemoDrag(row: View, m: Memo, text: String) {
        // row 现在是左侧的 ⋮⋮ 手柄
        var started = false
        var downX = 0f
        var downY = 0f
        var hold: Runnable? = null
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        row.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    started = false
                    downX = e.rawX
                    downY = e.rawY
                    // 这里先不抢父级（ScrollView）的拦截权，否则在事项行上上下滑就滚不动列表
                    val r = Runnable {
                        if (!started) {
                            started = true
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            memoDrag.begin(m, text, downX, downY)
                        }
                    }
                    hold = r
                    v.postDelayed(r, 300)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (started) {
                        memoDrag.move(e.rawX, e.rawY)
                    } else if (Math.abs(e.rawY - downY) > slop || Math.abs(e.rawX - downX) > slop) {
                        // 手指明显移动了 → 当滚动处理，不再触发长按拖动
                        hold?.let { v.removeCallbacks(it) }
                        hold = null
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    hold?.let { v.removeCallbacks(it) }
                    hold = null
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    if (started) memoDrag.end(e.rawX, e.rawY)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    hold?.let { v.removeCallbacks(it) }
                    hold = null
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    if (started) memoDrag.cancel()
                    true
                }
                else -> false
            }
        }
    }

    /** 备忘的一条 → 待办区的一条任务（默认 30 分钟，可再改） */
    private fun addTaskFromMemo(m: Memo, text: String) {
        val title = text.trim()
        if (title.isEmpty()) return
        // 同一条事项已经有未完成的待办就不再重复生成，避免误点出一堆同名任务
        val exist = runCatching {
            store.allTasks().firstOrNull {
                it.memoId == m.id && it.title == title && !it.done
            }
        }.getOrNull()
        if (exist != null) {
            Toast.makeText(this, "这条已经在待办区了：$title", Toast.LENGTH_SHORT).show()
            return
        }
        val id = store.addTask(title, null, 1, null, 30, inTodo = 1, memoId = m.id)
        refresh()
        Remind.scheduleAll(this, store)
        syncChanged()
        Toast.makeText(this, "已加入待办区：$title", Toast.LENGTH_SHORT).show()
        pushUndo("已加入待办") {
            store.deleteTask(id, title)
            refresh()
            syncChanged()
        }
    }

    private fun memoMenu(m: Memo) {
        val labels = arrayOf("编辑", "全部加入待办区", "删除")
        AlertDialog.Builder(this)
            .setTitle(m.title.ifBlank { "（无标题）" })
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> memoDialog(m)
                    1 -> {
                        var n = 0
                        m.items().forEach { line ->
                            store.addTask(line, null, 1, null, 30, inTodo = 1, memoId = m.id)
                            n++
                        }
                        refresh()
                        Remind.scheduleAll(this, store)
                        syncChanged()
                        Toast.makeText(this, "已加入待办区 $n 条", Toast.LENGTH_SHORT).show()
                    }
                    2 -> AlertDialog.Builder(this)
                        .setMessage("删除备忘「${m.title}」？已经生成的任务不受影响。")
                        .setPositiveButton("删除") { _, _ ->
                            store.deleteMemo(m.id, m.title)
                            refreshMemo()
                            syncChanged()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun memoDialog(src: Memo?) {
        val v = LayoutInflater.from(this).inflate(R.layout.dialog_memo, null, false)
        val etTitle = v.findViewById<EditText>(R.id.etMemoTitle)
        val etBody = v.findViewById<EditText>(R.id.etMemoBody)
        etTitle.setText(src?.title ?: "")
        etBody.setText(src?.body ?: "")
        val dlg = AlertDialog.Builder(this)
            .setTitle(if (src == null) "新建备忘" else "编辑备忘")
            .setView(v)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = etTitle.text.toString().trim()
                val body = etBody.text.toString()
                if (title.isEmpty() && body.trim().isEmpty()) {
                    Toast.makeText(this, "标题或正文至少写一样", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                store.saveMemo(src?.id ?: 0L, title.ifEmpty { "（无标题）" }, body)
                refreshMemo()
                syncChanged()
                if (page == Page.MEMO) refreshMemo()
                dlg.dismiss()
            }
        }
        dlg.show()
    }

    /** 从任务跳回它的来源备忘：切到备忘页、滚到那条并闪一下 */
    private fun locateMemo(memoId: Long, line: String? = null) {
        val m = store.memoById(memoId)
        if (m == null) {
            Toast.makeText(this, "这条备忘已经被删掉了", Toast.LENGTH_SHORT).show()
            return
        }
        switchPage(Page.MEMO)
        refreshMemo()
        val card = memoCards[m.id] ?: return
        card.post {
            runCatching {
                val sv = pageMemo as? ScrollView
                sv?.smoothScrollTo(0, memoBox.top + card.top - p(6))
                val old = card.background
                card.setBackgroundColor(Prefs.accentColor(this@MainActivity) and 0x33FFFFFF)
                card.postDelayed({
                    runCatching { card.background = old }
                }, 1600)
            }
        }
        Toast.makeText(this, "已定位到备忘：${m.title}", Toast.LENGTH_SHORT).show()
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

    private var lastGoDayAt = 0L

    private fun goDay(delta: Long) {
        // 一次滑动只翻一天：注入的滑动事件很密，不节流会一下跳好几天
        val now = System.currentTimeMillis()
        if (now - lastGoDayAt < 450) return
        lastGoDayAt = now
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
        if (bodyDragActive) {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    bodyMove(ev.rawX, ev.rawY)
                }
                android.view.MotionEvent.ACTION_UP -> {
                    lastZone = dropZoneAt(ev.rawX, ev.rawY)
                    bodyDrop()
                }
                android.view.MotionEvent.ACTION_CANCEL -> endBodyDrag()
            }
            return true
        }
        // 任务页长按（自己计时，不依赖 View 的 long click）
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                pendingBody = null
                handler.removeCallbacks(bodyLp)
                if (page == Page.TREE) {
                    val hit = bodyRowAt(ev.rawX, ev.rawY)
                    if (hit != null) {
                        pendingBody = hit
                        bodyDownX = ev.rawX
                        bodyDownY = ev.rawY
                        // 先抢手势，别让 ScrollView 把长按吃掉
                        findViewById<android.view.ViewGroup>(R.id.svQuad).requestDisallowInterceptTouchEvent(true)
                        handler.postDelayed(bodyLp, 300)
                    }
                }
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val p = pendingBody
                if (p != null && !bodyDragActive) {
                    val d = Math.hypot((ev.rawX - bodyDownX).toDouble(), (ev.rawY - bodyDownY).toDouble())
                    if (d > dp(10)) {
                        pendingBody = null
                        handler.removeCallbacks(bodyLp)
                    }
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(bodyLp)
                pendingBody = null
                runCatching {
                    findViewById<android.view.ViewGroup>(R.id.svQuad).requestDisallowInterceptTouchEvent(false)
                }
            }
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
                runCatching {
                    val sv = pageSettings as? ScrollView
                    android.util.Log.d("yiri", "DBG up scrollY=" + (sv?.scrollY) + " svH=" + pageSettings.height +
                        " boxH=" + settingsBox.height + " canScroll=" + (sv?.canScrollVertically(1)))
                }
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
        val fromMemo = if (task.memoId > 0) store.memoById(task.memoId) else null
        if (fromMemo != null) {
            msg.append("\n📝 来自备忘：").append(fromMemo.title.ifBlank { "（无标题）" })
            msg.append("\n（点这段文字可以跳回备忘）")
        }
        val dlg = AlertDialog.Builder(this)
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
                TaskDialog.show(this, store, task, day, ::onDataChanged, onLocateMemo = ::locateMemo)
            }
            .create()
        dlg.show()
        if (fromMemo != null) {
            runCatching {
                dlg.findViewById<TextView>(android.R.id.message)?.setOnClickListener {
                    dlg.dismiss()
                    locateMemo(fromMemo.id)
                }
            }
        }
    }

    private fun blockActions(b: TimelineView.Block) {
        if (!editOn) {
            blockInfo(b)
            return
        }
        val task = store.getTask(b.id) ?: return
        val startMs = task.startMs ?: return
        TaskDialog.show(this, store, task, day, ::onDataChanged, onLocateMemo = ::locateMemo)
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

    private fun quickCreate(minute: Int) {
        val start = T.at(day, minute)
        AlertDialog.Builder(this)
            .setTitle("在 ${T.fmtTime(start)} 新建任务？")
            .setPositiveButton("新建") { _, _ ->
                TaskDialog.show(this, store, null, day, ::onDataChanged, presetStart = start, onLocateMemo = ::locateMemo)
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
        val items = ArrayList(listOf("修改", "删除"))
        if (t.memoId > 0) items.add("定位到备忘")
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

    private fun editEntry(e: ReviewEntry) {
        if (e.kind == "timer") {
            val s = store.sessionsOfDay(day).firstOrNull { it.id == e.refId }
            if (s != null) editSession(s) else refreshReview()
        } else {
            editRecordTime(e)
        }
    }

    /** 一日页右栏点一条记录：调整 / 删除 / 在这一点再加一条 */
    private fun sessionMenu(s: Session) {
        val c = this
        val end = s.endMs ?: System.currentTimeMillis()
        val min = ((end - s.startMs - s.pausedMs) / 60000).toInt().coerceAtLeast(0)
        val head = s.title + "  " + T.fmtTime(s.startMs) + "–" +
            (if (s.endMs == null) "进行中" else T.fmtTime(end)) + "  ·  " + T.fmtMinutes(min)
        val items = arrayOf("调整这条记录", "在同一点再加一条", "删除这条记录")
        AlertDialog.Builder(c)
            .setTitle(head)
            .setItems(items) { _, w ->
                when (w) {
                    0 -> editSession(s)
                    1 -> backfillTimerDialog(T.minutesOf(s.startMs))
                    2 -> AlertDialog.Builder(c)
                        .setTitle("删除这条记录？")
                        .setMessage(s.title + " · " + T.fmtMinutes(min) + "\n删掉后专注时长与统计会一起减掉，可以马上撤销。")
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
    private fun editSession(s: Session) {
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

        addSection("悬浮窗（现在做什么 + 计时；点一下放大，× 收成贴边胶囊）")
        addCard().let { c ->
            addRow(
                c, "显示悬浮窗",
                if (Prefs.floatOn(this)) "开" else "关", "float_on"
            ) {
                if (Prefs.floatOn(this)) {
                    Prefs.setFloatOn(this, false)
                    FloatNow.hide()
                    syncTimerFloat()
                    safeBuildSettings()
                } else {
                    Prefs.setFloatOn(this, true)
                    if (!FloatNow.canDraw(this)) {
                        AlertDialog.Builder(this)
                            .setTitle("需要「显示在其他应用上层」权限")
                            .setMessage("安卓要求先手动授权一次，悬浮窗才能浮在别的 App 上面。点「去授权」，打开「一日」后面的开关，返回即可。")
                            .setPositiveButton("去授权") { _, _ -> FloatNow.askPermission(this) }
                            .setNegativeButton("算了", null)
                            .show()
                    } else {
                        FloatNow.sync(this, store)
                        syncTimerFloat()
                        safeBuildSettings()
                    }
                }
            }
            val a = Prefs.floatAlpha(this)
            addRow(c, "透明度", "$a%", "float_alpha") {
                val next = when {
                    a <= 40 -> 70
                    a <= 70 -> 100
                    else -> 40
                }
                Prefs.setFloatAlpha(this, next)
                FloatNow.styled()
                safeBuildSettings()
            }
            addRow(c, "大小", when (Prefs.floatSize(this)) { 0 -> "小"; 2 -> "大"; else -> "中" }, "float_size") {
                val next = (Prefs.floatSize(this) + 1) % 3
                Prefs.setFloatSize(this, next)
                FloatNow.styled()
                safeBuildSettings()
            }
            addRow(c, "回到右上角", "›", "float_pos") {
                FloatNow.resetPosition(this)
                Toast.makeText(this, "已放回右上角", Toast.LENGTH_SHORT).show()
            }
            c.addView(TextView(this).apply {
                text = "实时显示现在该做什么；没有正在做的就显示接下来那一项。" +
                    "点右上角 × 收成一条小胶囊，点胶囊展开；长按拖动换位置；点卡片回到 App。"
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.textDim))
                setPadding(dp(14), 0, dp(14), dp(10))
            })
            c
        }.let { settingsBox.addView(it) }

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

        addSection("同步（同一 WiFi，自动）")
        addCard().also { c ->
            lanStatusView = addRow(c, "局域网状态", WifiSync.statusText(this), "lan_state") {
                lanSyncMenu()
            }
            addRow(c, "自动同步（WiFi）", if (Prefs.lanSync(this)) "开" else "关", "lan") {
                val on = !Prefs.lanSync(this)
                Prefs.setLanSync(this, on)
                if (on) {
                    startLanSync()
                    WifiSync.nudge()
                } else {
                    WifiSync.stop()
                }
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (on) "已开：两台连同一个 WiFi（或手机热点）就会自动同步" else "已关",
                    Toast.LENGTH_SHORT
                ).show()
            }
            c.addView(TextView(this).apply {
                text = "手机和平板连同一个 WiFi 就行，不用配对、不用点按钮；" +
                    "改动 2 秒内推到对方，没有改动也会每 25 秒对齐一次。" +
                    "外出没 WiFi 时，可以一台开热点、另一台连上，效果一样。配对码不同不会互传。"
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.textDim))
                setPadding(dp(14), 0, dp(14), dp(10))
            })
        }.let { settingsBox.addView(it) }

        addSection("布局")
        addCard().also { c ->
            addRow(c, "两区比例", Prefs.ratioLabel(this), "ratio") { pickRatio() }
            addRow(c, "两区位置", Prefs.positionLabel(this), "pos") { pickPosition() }
            addRow(
                c, "已安排区显示",
                if (Prefs.planGrouped(this)) "按标签分类" else "按时间",
                "plan_grouped"
            ) {
                Prefs.setPlanGrouped(this, !Prefs.planGrouped(this))
                planModeApplied = null
                refresh()
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (Prefs.planGrouped(this)) "已安排区按标签分类" else "已安排区按时间排序",
                    Toast.LENGTH_SHORT
                ).show()
            }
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
            addRow(c, "提醒提前量", Prefs.leadLabel(this), "remind_lead") {
                val labels = arrayOf("关", "提前 3 分钟", "提前 5 分钟", "提前 10 分钟", "提前 15 分钟")
                val vals = intArrayOf(0, 3, 5, 10, 15)
                AlertDialog.Builder(this)
                    .setTitle("到点前多久提醒")
                    .setItems(labels) { _, which ->
                        Prefs.setRemindLead(this, vals[which])
                        runCatching { Remind.scheduleAll(this, store) }
                        safeBuildSettings()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            addRow(c, "一天的起始时间", Prefs.dayStartLabel(this), "day_start") {
                val labels = (0..12).map { String.format(java.util.Locale.US, "%02d:00", it) }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("一天从几点开始")
                    .setItems(labels) { _, which ->
                        Prefs.setDayStartHour(this, which)
                        T.startHour = which
                        // 起点变了，「这一天」的 0 分钟也跟着变；不重算会让拖动落点按旧起点算
                        day = T.dayStartOf(T.dateOf(day))
                        refresh()
                        safeBuildSettings()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }.let { settingsBox.addView(it) }

        addSection("数据")
        addCard().also { c ->
            addRow(c, "本机自动备份", "每天一份 · 留 7 天", "auto_bak") { showBackups() }
            addRow(c, "立刻备份一份", "", "bak_now") {
                Thread {
                    runCatching {
                        val f = java.io.File(store.backupDir(), "yiri-manual-" + System.currentTimeMillis() + ".json")
                        java.io.FileOutputStream(f).use { out -> store.exportJson(out); out.flush() }
                    }
                    runOnUiThread { Toast.makeText(this, "已备份到本机", Toast.LENGTH_SHORT).show() }
                }.start()
            }
            addRow(c, "导出备份（JSON）", "", "export") {
                exportLauncher.launch("yiri-backup-${T.dateOf(System.currentTimeMillis())}.json")
            }
            addRow(c, "导入备份（JSON）", "", "import") { confirmImport() }
            addRow(c, "合并另一台的数据（JSON）", "", "merge") { confirmMerge() }
            addRow(c, "数据在哪里", "", "where") { whereData() }
        }.let { settingsBox.addView(it) }

        addSection("关于")
        addCard().also { c ->
            addRow(c, "版本", "3.10.0", "ver") { about() }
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
    ): TextView {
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
        val valView = TextView(this).apply {
            text = if (value.isEmpty()) "›" else value
            textSize = 13f
            setTextColor(
                if (value.isEmpty()) ContextCompat.getColor(this@MainActivity, R.color.textDim)
                else Prefs.accentColor(this@MainActivity)
            )
        }
        row.addView(valView)
        parent.addView(row)
        return valView
    }

    override fun onDestroy() {
        // 停掉自己的循环，避免重建后多个定时器叠加、重复推送
        runCatching { handler.removeCallbacks(dirtyWatcher) }
        runCatching { handler.removeCallbacks(ticker) }
        FloatNow.onTimerChanged = null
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

    /** 局域网同步：详情 / 扫网段 / 手动填对方 IP */
    private fun lanSyncMenu() {
        if (!Prefs.lanSync(this)) {
            Toast.makeText(this, "先打开下面的「自动同步（WiFi）」开关", Toast.LENGTH_SHORT).show()
            return
        }
        startLanSync()
        AlertDialog.Builder(this)
            .setTitle("局域网同步")
            .setMessage(WifiSync.detailText(this))
            .setPositiveButton("扫描本网段") { _, _ ->
                WifiSync.scanNow()
                Toast.makeText(this, "正在扫本网段，几秒后看这一行", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("手动填 IP") { _, _ -> editLanPeer() }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun editLanPeer() {
        val et = android.widget.EditText(this).apply {
            setText(Prefs.lanPeer(this@MainActivity))
            hint = "例如 192.168.43.1"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        AlertDialog.Builder(this)
            .setTitle("对方设备的 IP")
            .setMessage("热点挡广播时用这个：开热点那台填自己的地址给另一台用（安卓热点通常是 192.168.43.1）。")
            .setView(et)
            .setPositiveButton("保存并同步") { _, _ ->
                val v = et.text.toString().trim()
                Prefs.setLanPeer(this, v)
                WifiSync.nudge()
                safeBuildSettings()
                Toast.makeText(this, if (v.isBlank()) "已清空" else "正在连 $v", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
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
                syncTimerFloat()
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

    /** 从本机备份恢复：列出最近几份，点哪份覆盖恢复哪份 */
    private fun showBackups() {
        val list = store.backups()
        if (list.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("本机备份")
                .setMessage("还没有备份。每次打开 App 会自动备份一份，最多留 7 天。")
                .setPositiveButton("知道了", null)
                .show()
            return
        }
        val names = list.map { f ->
            val kb = (f.length() / 1024).coerceAtLeast(1)
            f.name.replace(".json", "") + "  ·  $kb KB"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("从本机备份恢复")
            .setItems(names) { _, which ->
                val f = list[which]
                AlertDialog.Builder(this)
                    .setTitle("恢复 " + f.name)
                    .setMessage("会用这份备份覆盖当前全部数据，确定继续？")
                    .setPositiveButton("恢复") { _, _ ->
                        val r = runCatching { store.restoreBackup(f) }.getOrNull()
                        refresh(); safeBuildSettings()
                        Toast.makeText(this, r ?: "恢复失败", Toast.LENGTH_LONG).show()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 首次打开（或大改动后第一次）给一次手势说明，只弹一次 */
    private fun maybeGuide() {
        if (Prefs.flag(this, "seen_guide")) return
        Prefs.setFlag(this, "seen_guide", true)
        val msg = "\n待办：长按任务条最左端拖动，拖到右方圈圈上松手\n" +
            "　· 上＝删除　右＝复制　下＝放回待办　左＝取消\n\n" +
            "时间轴：拖动任务改时间；已完成的任务可长按拖动复制到待办\n\n" +
            "悬浮窗（卡片态）：按住 0.75 秒后卡片锁住，上滑＝完成、下滑＝开始/结束计时\n" +
            "　滑太远＝不操作；拖到屏幕中间松手＝打开 App 并定位当前任务\n\n" +
            "所有「完成」都要再确认一次，误触不会把任务结掉"
        AlertDialog.Builder(this)
            .setTitle("几处手势")
            .setMessage(msg)
            .setPositiveButton("开始用", null)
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
        FloatNow.onTimerChanged = { runCatching { refresh() } }
        syncTimerFloat()
        runCatching { checkOverdue() }
        Remind.scheduleAll(this, store)
        if (!firstLoad) refresh()
        runCatching { NowNotify.update(this, store) }
        runCatching { startAutoSync() }
        runCatching { startLanSync() }
        // 从「授权悬浮窗」返回时这里会把窗口补上；App 在前台时浮窗不消失，只收成胶囊
        runCatching { FloatNow.enterApp(this, store) }
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        handler.removeCallbacks(fastTick)
        handler.post(fastTick)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(fastTick)
        // 退到后台，把浮窗还原成进 App 前的形态
        runCatching { FloatNow.leaveApp(this, store) }
        runCatching {
            val f = File(filesDir, "auto_backup.json")
            f.outputStream().use { store.exportJson(it) }
        }
    }
}
