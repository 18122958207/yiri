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

    internal enum class Page { TODO, TREE, NOTE, REVIEW, SETTINGS }

    internal lateinit var store: Store
    internal lateinit var timeline: TimelineView
    internal lateinit var scroll: ScrollView
    internal lateinit var boxBottom: LinearLayout
    internal lateinit var boxTimeline: View
    internal lateinit var splitBox: android.widget.LinearLayout
    internal lateinit var boxRTimeline: View
    internal lateinit var boxRList: View   // 一日页下半：统计卡
    internal lateinit var gapMid: View
    internal var btStatusView: TextView? = null
    internal var lanStatusView: TextView? = null
    internal var btPending: (() -> Unit)? = null
    internal lateinit var adapter: TodoAdapter
    /** 左下「今日待办」用的列表适配器：和自由区同一套交互（点/长按/计时/完成/拖动） */
    internal lateinit var todayAdapter: TodoAdapter
    internal lateinit var rv: RecyclerView
    internal lateinit var rvPlan: RecyclerView
    internal var planModeApplied: Boolean? = null
    internal lateinit var btnEdit: TextView
    internal lateinit var btnNow: TextView
    internal lateinit var boxDrops: View
    internal lateinit var dropDelete: TextView
    internal lateinit var dropCopy: TextView
    internal lateinit var dropPending: TextView
    internal var btnUndo: TextView? = null
    internal var undoAction: (() -> Unit)? = null
    internal var undoRunnable: Runnable? = null
    internal var hoverZone = DropKind.NONE
    internal var editOn = false
    internal lateinit var tvPlanTitle: TextView
    internal lateinit var tvPlanEmpty: TextView

    internal lateinit var timelineR: TimelineView
    internal lateinit var scrollR: ScrollView
    /** 一日页统计：口径 0=专注时长 1=完成任务数；分类 0=按标签 1=按优先级 */
    internal var statMetric = 0
    internal var statCat = 0

    internal lateinit var tvDate: TextView
    internal lateinit var tvSub: TextView
    internal lateinit var tvDateR: TextView
    internal lateinit var tvSubR: TextView
    internal lateinit var tvTodoTitle: TextView
    internal lateinit var tvTodoEmpty: TextView
    internal lateinit var layDue: View
    internal lateinit var tvDue: TextView
    internal lateinit var btnDueDone: TextView

    internal lateinit var pageTodo: View
    internal lateinit var pageReview: View
    internal lateinit var pageSettings: View
    internal lateinit var pageTree: View
    internal lateinit var pageNotes: View
    internal lateinit var notesBox: android.widget.LinearLayout
    /** 正在显示的笔记编辑界面（返回键 / 保存后统一从这里关） */
    internal var noteDialog: android.app.Dialog? = null
    internal var onNoteImagesPicked: ((List<Uri>) -> Unit)? = null
    internal var onNoteFilesPicked: ((List<Uri>) -> Unit)? = null
    /** 笔记里正在挑附件（系统选择器在前台）：这期间 App 会 onPause，但不算真正退后台，不锁私密笔记 */
    internal var notePickerPending = false
    internal var memoBox: LinearLayout? = null
    internal var tvMemoSub: TextView? = null
    internal var tvMemoEmpty: TextView? = null
    internal var etMemoSearch: EditText? = null
    internal var memoQuery = ""
    internal lateinit var memoDrag: MemoDrag
    internal val memoCards = HashMap<Long, View>()
    internal var tvTreeSub: TextView? = null
    internal var treeGhost: TextView? = null
    internal var dragBody: Task? = null
    internal var bodyDragActive = false
    internal var zoneMode = 0
    internal var lastZone = DropKind.NONE
    internal lateinit var boxCopyLeft: View
    internal val collapsedTree = HashSet<Long>()

    // 快速添加 / 批量选择（v3.4）
    internal lateinit var selRow: View
    internal lateinit var tvSelCount: TextView
    internal var selMode = false
    internal val selIds = LinkedHashSet<Long>()
    internal val quickChain = ArrayList<Long>()
    internal var quickAutoSeq = 0

    internal var lastTouchX = 0f
    internal var titleMap: Map<Long, Task> = emptyMap()
    internal var lastTouchY = 0f
    internal lateinit var settingsBox: LinearLayout
    internal lateinit var navInds: List<View>
    internal lateinit var navLabels: List<TextView>

    internal lateinit var timer: FloatingTimer
    internal lateinit var todoDrag: TodoDrag

    internal var day: Long = 0L
    internal var page: Page = Page.TODO
    internal var firstLoad = true
    internal var dueTaskId: Long = 0L

    internal val handler = Handler(Looper.getMainLooper())

    internal lateinit var rootView: android.view.ViewGroup

    // 拖动时按住位置的一圈菜单
    internal var ring: RingMenu? = null
    internal var ringCx = 0f
    internal var ringCy = 0f

    // 任务页：自己判长按（View 的长按会被 ScrollView 抢走手势，模拟器和真机都不稳）
    internal val bodyRows = HashMap<View, Task>()
    internal var pendingBody: Task? = null
    internal var bodyDownX = 0f
    internal var bodyDownY = 0f
    internal val bodyLp = Runnable {
        val t = pendingBody ?: return@Runnable
        if (!bodyDragActive) {
            pendingBody = null
            beginTaskDrag(t, lastTouchX, lastTouchY)
        }
    }
    internal var stampSeen = -1L
    /** 每 2 秒看一眼库有没有变：变过就补推一次（完成/删除/撤销/计时这类入口都不必各自挂同步） */
    internal val dirtyWatcher = object : Runnable {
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
    internal val fastTick = object : Runnable {
        override fun run() {
            runCatching {
                if (page == Page.TODO && TimerMan.isAnyRunning(this@MainActivity)) {
                    timeline.blocks = buildTimelineBlocks()
                }
                val now = System.currentTimeMillis()
                if (page == Page.REVIEW && now - lastUsageRefresh > 10_000L) {
                    lastUsageRefresh = now
                    if (reviewWeek) refreshReviewWeek() else timelineR.usage = buildTimelineUsage()
                }
            }
            handler.postDelayed(this, 1000)
        }
    }
    private var lastUsageRefresh = 0L

    internal val ticker = object : Runnable {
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

    internal val exportLauncher =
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

    internal val mergeLauncher =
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

    internal val importLauncher =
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

    /** 笔记：一次选多张图 */
    internal val noteImagesLauncher =
        registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris: List<Uri> ->
            notePickerPending = false
            if (uris.isNotEmpty()) onNoteImagesPicked?.invoke(uris)
        }

    /** 笔记：一次选多个文件 */
    internal val noteFilesLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
            notePickerPending = false
            if (uris.isNotEmpty()) onNoteFilesPicked?.invoke(uris)
        }

    internal fun dismissNoteEditor() {
        runCatching { noteDialog?.dismiss() }
        noteDialog = null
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
        // 屏幕控制（原自律锁）：初始化配置与使用统计；总开关开着就把常驻监控服务拉起来
        runCatching {
            com.yiri.days.control.ScStore.init(this)
            com.yiri.days.control.ScUsage.init(this)
            com.yiri.days.control.ScNotify.channels(this)
            if (com.yiri.days.control.ScStore.cfg.master &&
                com.yiri.days.control.ScGuard.instance == null
            ) com.yiri.days.control.ScGuard.start(this)
        }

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

        adapter = newTodoAdapter(true)
        adapter.titleOf = { t -> pathTitle(t) }
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        todayAdapter = newTodoAdapter(false)
        todayAdapter.titleOf = { t -> pathTitle(t) }
        rvPlan.layoutManager = LinearLayoutManager(this)
        rvPlan.adapter = todayAdapter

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
        // 一日页时间轴：日 / 周 切换；周视图点某列跳回那一天的日视图
        findViewById<View>(R.id.btnRViewDay).setOnClickListener { reviewWeek = false; refreshReview() }
        findViewById<View>(R.id.btnRViewWeek).setOnClickListener { reviewWeek = true; refreshReview() }
        findViewById<ReviewWeekView>(R.id.reviewWeekView).onPickDay = { d ->
            day = T.dayStart(d)
            reviewWeek = false
            refresh()
        }
        // 右栏：点记录条 → 调整 / 删除；点空白 → 在这一点加一条
        timelineR.onTrackClick = { tr ->
            when (val tag = tr.tag) {
                is Session -> sessionMenu(tag)
                is Task -> reviewBlockMenu(tag)
            }
        }
        timelineR.onTrackEmptyClick = { min -> backfillTimerDialog(min) }
        timelineR.onUsageClick = { u -> showUsageDetail(u) }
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
        findViewById<View>(R.id.btnTaskAdd).setOnClickListener { showTaskEditor(null) }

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
        // 仅调试包：adb 启动时用 --es dbg_page settings 直接落到设置页，方便自动化截图
        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (debuggable && intent?.getStringExtra("dbg_page") == "settings") {
            handler.postDelayed({ switchPage(Page.SETTINGS) }, 600)
        }
        // 仅调试包：dbg_page=notes 打开笔记页（可带 dbg_query 直接设置搜索词）；
        // dbg_page=trash 打开垃圾桶（带 dbg_restore=1 时自动恢复第一条，验证旧框不会叠在后面）
        if (debuggable) {
            val dp = intent?.getStringExtra("dbg_page")
            if (dp == "notes") {
                handler.postDelayed({
                    switchPage(Page.NOTE)
                    val q = intent.getStringExtra("dbg_query") ?: ""
                    if (q.isNotEmpty()) noteQuery = q
                    refreshNotes()
                }, 700)
            } else if (dp == "day") {
                handler.postDelayed({
                    switchPage(Page.REVIEW)
                    if (intent.getBooleanExtra("dbg_now", false)) jumpToNow()
                }, 700)
            } else if (dp == "task") {
                handler.postDelayed({ switchPage(Page.TREE) }, 700)
            } else if (dp == "todo") {
                handler.postDelayed({
                    switchPage(Page.TODO)
                    dayView = 2
                    applyDayView()
                    refreshTodo()
                }, 700)
            } else if (dp == "trash") {
                handler.postDelayed({
                    switchPage(Page.SETTINGS)
                    handler.postDelayed({
                        showTrash()
                        if (intent.getBooleanExtra("dbg_restore", false)) {
                            handler.postDelayed({
                                val list = store.trashList()
                                if (list.isNotEmpty()) {
                                    store.trashRestore(list[0].id)
                                    refresh(); onDataChanged(); reopenTrash()
                                }
                            }, 900)
                        }
                    }, 900)
                }, 700)
            }
        }
        // 仅调试包：--es dbg_note image|pdf 直接打开笔记里第一张图片 / 第一个 PDF，方便自动化验证查看器
        if (debuggable) {
            val kind = intent?.getStringExtra("dbg_note")
            if (kind == "image" || kind == "pdf") {
                handler.postDelayed({
                    val files = runCatching { store.notes().flatMap { n -> store.noteFiles(n.uuid.orEmpty()) } }.getOrDefault(emptyList())
                    val target = if (kind == "pdf") files.firstOrNull { it.name?.lowercase()?.endsWith(".pdf") == true || it.mime?.equals("application/pdf", ignoreCase = true) == true }
                    else files.firstOrNull { it.isImage }
                    if (target != null) openNoteAttachment(target)
                    else Toast.makeText(this, "没有找到可测试的附件：$kind", Toast.LENGTH_SHORT).show()
                }, 800)
                // --ei dbg_zoom 1：打开图片后模拟一次双击放大，再 --ei dbg_zoom 2 再双击缩回
                val z = intent?.getIntExtra("dbg_zoom", 0) ?: 0
                if (z == 1) handler.postDelayed(object : Runnable {
                    override fun run() {
                        val v = debugLastZoomView
                        if (v != null && v.width > 0) v.toggleZoom(v.width * 0.68f, v.height * 0.55f)
                        else handler.postDelayed(this, 300)
                    }
                }, 1500)
            }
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
    internal fun jumpToNow() {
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

    internal fun bind() {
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
        findViewById<TimelineHeaderView>(R.id.timelineRHeader).also { hdr ->
            hdr.timeline = timelineR
            timelineR.onColsChanged = { hdr.invalidate() }
        }
        boxBottom = findViewById(R.id.boxBottom)
        boxTimeline = findViewById(R.id.boxTimeline)
        splitBox = findViewById(R.id.splitBox)
        boxRTimeline = findViewById(R.id.boxRTimeline)
        gapMid = findViewById(R.id.gapMid)
        boxRList = findViewById(R.id.boxRStat)
        rvPlan = findViewById(R.id.rvPlan)
        tvPlanTitle = findViewById(R.id.tvPlanTitle)
        tvPlanEmpty = findViewById(R.id.tvPlanEmpty)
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
        findViewById<View>(R.id.btnViewDay).setOnClickListener { dayView = 0; applyDayView(); refreshTodo() }
        findViewById<View>(R.id.btnView3).setOnClickListener { dayView = 1; applyDayView(); refreshTodo() }
        findViewById<View>(R.id.btnViewWeek).setOnClickListener { dayView = 2; applyDayView(); refreshTodo() }
        findViewById<View>(R.id.btnViewMonth).setOnClickListener { dayView = 3; applyDayView(); refreshTodo() }
        findViewById<WeekView>(R.id.weekView).onPickDay = { d ->
            day = T.dayStart(d); dayView = 0; applyDayView(); refresh()
        }
        findViewById<MonthView>(R.id.monthView).onPickDay = { d ->
            day = T.dayStart(d); dayView = 0; applyDayView(); refresh()
        }
        findViewById<View>(R.id.btnCopy).setOnClickListener { showPlanStatsPanel() }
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
        pageNotes = findViewById(R.id.pageNotes)
        notesBox = findViewById(R.id.notesBox)
        tvTreeSub = findViewById(R.id.tvTreeSub)

        boxCopyLeft = findViewById(R.id.boxCopyLeft)

        navInds = listOf(
            findViewById(R.id.indTodo), findViewById(R.id.indTree), findViewById(R.id.indNotes),
            findViewById(R.id.indReview), findViewById(R.id.indSettings)
        )
        navLabels = listOf(
            findViewById(R.id.tvNavTodo), findViewById(R.id.tvNavTree), findViewById(R.id.tvNavNotes),
            findViewById(R.id.tvNavReview), findViewById(R.id.tvNavSettings)
        )
        findViewById<View>(R.id.navTodo).setOnClickListener { switchPage(Page.TODO) }
        findViewById<View>(R.id.navTree).setOnClickListener { switchPage(Page.TREE) }
        findViewById<View>(R.id.navNotes).setOnClickListener { switchPage(Page.NOTE) }
        findViewById<View>(R.id.navReview).setOnClickListener { switchPage(Page.REVIEW) }
        findViewById<View>(R.id.navSettings).setOnClickListener { switchPage(Page.SETTINGS) }

        setupQuickAdd()
    }

    // ---------------- 快速添加 / 批量选择（v3.4） ----------------

    internal fun switchPage(p: Page) {
        if (page != p) hideUndo()
        // 离开笔记页就自动上锁，私密笔记下次进来还要密码
        if (page == Page.NOTE && p != Page.NOTE) noteUnlocked = false
        page = p
        pageTodo.visibility = if (p == Page.TODO) View.VISIBLE else View.GONE
        pageReview.visibility = if (p == Page.REVIEW) View.VISIBLE else View.GONE
        pageSettings.visibility = if (p == Page.SETTINGS) View.VISIBLE else View.GONE
        pageTree.visibility = if (p == Page.TREE) View.VISIBLE else View.GONE
        pageNotes.visibility = if (p == Page.NOTE) View.VISIBLE else View.GONE
        navInds.forEachIndexed { i, v ->
            v.visibility = if (i == p.ordinal) View.VISIBLE else View.INVISIBLE
        }
        val accent = Prefs.accentColor(this)
        navLabels.forEachIndexed { i, tv ->
            tv.setTextColor(if (i == p.ordinal) accent else ContextCompat.getColor(this, R.color.textDim))
            tv.typeface = if (i == p.ordinal) android.graphics.Typeface.DEFAULT_BOLD else null
        }
        if (p == Page.SETTINGS) safeBuildSettings()
        if (p == Page.TODO) refreshTodo()
        if (p == Page.REVIEW) refreshReview()
        if (p == Page.TREE) refreshTaskPage()
        if (p == Page.NOTE) refreshNotes()
    }

    internal fun applyAccent() {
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

    internal fun fixSystemBarOverlap() {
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
    internal fun isWide(): Boolean {
        val c = resources.configuration
        return c.screenWidthDp >= 720 || (c.screenWidthDp >= 600 && c.screenWidthDp > c.screenHeightDp)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applySplit()
        refresh()
    }

    internal fun applySplit() {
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
    internal fun syncTimerFloat() {
        runCatching {
            if (FloatNow.isShown()) {
                timer.hide()
                FloatNow.refresh()
            } else {
                timer.sync()
            }
        }
    }

    internal fun startTimerFor(t: Task) {
        TimerMan.start(this, t.id, t.title)
        syncTimerFloat()
        Toast.makeText(this, "开始计时：${t.title}", Toast.LENGTH_SHORT).show()
    }

    /** 所有「完成」都先过这一层确认 */
    internal fun completeTask(t: Task) {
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

    internal fun doCompleteTask(t: Task) {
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
    internal fun syncBodyDone(inst: Task, done: Boolean) {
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
    internal fun taskActions(t: Task) {
        val s = t.startMs
        if (s == null) {
            val memo = if (t.memoId > 0) store.memoById(t.memoId) else null
            val items = ArrayList(listOf("计时", "完成", "修改", "删除"))
            if (memo != null) items.add("定位到分组任务")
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

    /** 待办列表适配器：自由区和今日待办共用同一套交互（点击、长按菜单、计时、完成、拖到时间轴/投放框） */
    internal fun newTodoAdapter(allowSel: Boolean): TodoAdapter = TodoAdapter(
        onClick = { t ->
            if (allowSel && selMode) toggleSel(t)
            else TaskDialog.show(this, store, t, day, ::onDataChanged, onLocateMemo = ::locateMemo)
        },
        onLongClick = { t -> todoMenu(t) },
        onTimer = { t -> startTimerFor(t) },
        onDone = { t -> completeTask(t) },
        dragHandler = object : DragHandler {
            override fun onDown(v: View, t: Task, rawX: Float, rawY: Float) {
                showRing(rawX, rawY)
                todoDrag.begin(t, rawX, rawY)
            }
            override fun onMove(rawX: Float, rawY: Float) = todoDrag.move(rawX, rawY)
            override fun onUp(rawX: Float, rawY: Float) = todoDrag.end(rawX, rawY)
            override fun onCancel() = todoDrag.cancel()
        }
    )

    internal fun onDataChanged() {
        refresh()
        Remind.scheduleAll(this, store)
        syncChanged()
    }

    /** 任何改动之后都往两个通道推一次：蓝牙（近距离）+ 同一 WiFi（局域网） */
    internal fun syncChanged() {
        runCatching { BtSync.nudge() }
        if (Prefs.lanSync(this)) runCatching { WifiSync.nudge() }
    }

    internal fun startLanSync() {
        if (!Prefs.lanSync(this)) return
        WifiSync.onStatus = { msg -> runOnUiThread { setLanStatus(msg) } }
        WifiSync.onMerged = { msg ->
            runOnUiThread {
                setLanStatus(msg)
                refresh()
                if (page == Page.NOTE) refreshNotes()
                // 另一台设备的计时状态（开始/暂停/停止）跟着刷新到本机浮窗与时间轴
                syncTimerFloat()
                // 对方新排的任务也要在本机排上到点提醒，不然「同步过来了但不响」
                runCatching { Remind.scheduleAll(this, store) }
            }
        }
        WifiSync.start(this, store)
        // 前台保活服务：息屏后继续同步（CPU + WiFi 锁）
        SyncService.start(this)
    }

    internal fun setLanStatus(msg: String) {
        runCatching { lanStatusView?.text = msg }
    }

    internal fun refresh() {
        // 起始时间被改过、或 day 是旧起点算出来的，这里拉回「同一自然日 + 当前起点」
        runCatching { day = T.dayStartOf(T.dateOf(day)) }
        runCatching { migrateMemosToTasks() }
        runCatching { ensureCycles() }
        refreshTodo()
        if (page == Page.REVIEW) refreshReview()
        if (page == Page.SETTINGS) safeBuildSettings()
        if (page == Page.TREE) refreshTaskPage()
        if (page == Page.NOTE) refreshNotes()
        runCatching { FloatNow.sync(this, store) }
        runCatching { NowNotify.update(this, store) }
    }

    /** 不同设备固定用不同颜色（按设备号散列到调色板） */
    /** 「设备 + 应用」的固定配色：按排好序的序号取黄金角，颜色彼此拉得开 */
    internal fun usageColorOf(index: Int): Int {
        val hue = (index * 137.508f) % 360f
        val value = if (index < 12) 0.84f else 0.68f
        return Color.HSVToColor(floatArrayOf(hue, 0.52f, value))
    }

    /**
     * 屏幕控制应用使用区间 → 时间轴底色色带。
     * 「全设备共用」时合并 app_usage 表里所有同步来的设备；「仅该设备」只显示本机。
     * 今天还会叠加本机内存里尚未落库的实时区间。
     */
    /** 点一日时间轴「使用」列里的色块 → 弹出这条使用记录的详细 */
    internal fun showUsageDetail(u: TimelineView.UsageBar) {
        fun clock(min: Int): String {
            val c = com.yiri.days.control.ScTime.clock(((min % 1440) + T.startHour * 60) % 1440)
            return c
        }
        val endClock = if (u.endMin >= 1440) clock(0) else clock(u.endMin)
        val msg = "应用：${u.label}\n设备：${u.deviceName.ifBlank { "未知设备" }}\n时间：${clock(u.startMin)}–$endClock\n时长：${T.fmtMinutes(u.durMin)}"
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(u.label)
            .setMessage(msg)
            .setPositiveButton("好", null)
            .show()
    }

    /**
     * 某一条时间轴（dayStart 起 24 小时）里的软件使用区间。
     * 起始时间不是 0 点（比如 06:00）时，一天会跨两个自然日：00:00–06:00 的记录虽然记在第二天名下，
     * 但属于前一天这条轴的最后 6 小时；这里按区间是否落在 [dayStart, dayStart+24h) 里来取，并按窗口裁剪。
     */
    internal fun usageBarsForDay(dayStart0: Long): List<TimelineView.UsageBar> {
        runCatching {
            data class Item(
                val device: String, val deviceName: String, val pkg: String,
                val label: String, val start: Long, val end: Long
            )
            val dayStart = T.dayStartOf(T.dateOf(dayStart0))
            val dayEnd = dayStart + T.DAY
            // 这条时间轴跨到的所有自然日（0 点起算时只有一个）
            val dayKeys = LinkedHashSet<String>()
            var t = dayStart
            while (t < dayEnd) {
                dayKeys.add(com.yiri.days.control.ScTime.dayKey(t))
                t += 3600_000L
            }
            val shared = com.yiri.days.control.ScStore.cfg.usageShared
            val dev = Prefs.deviceTag(this)
            val map = LinkedHashMap<String, Item>()
            fun put(device: String, deviceName: String, pkg: String, label: String, s: Long, e: Long) {
                if (e <= dayStart || s >= dayEnd) return
                val cs = maxOf(s, dayStart)
                val ce = minOf(e, dayEnd)
                if (ce <= cs) return
                val slot = device + "|" + pkg + "|" + s
                val old = map[slot]
                if (old == null) {
                    map[slot] = Item(device, deviceName, pkg, label, cs, ce)
                } else if (ce > old.end) {
                    map[slot] = old.copy(end = ce)
                }
            }
            dayKeys.forEach { key ->
                store.appUsageForDay(key).forEach { r ->
                    if (!shared && r.device != dev) return@forEach
                    put(
                        r.device, r.deviceName.ifBlank { "设备" }, r.pkg,
                        r.label.ifBlank { r.pkg }, r.startMs, r.endMs
                    )
                }
            }
            val dn = com.yiri.days.control.ScUsageSync.deviceName(this)
            dayKeys.forEach { key ->
                com.yiri.days.control.ScUsage.segments(key).forEach { seg ->
                    val lbl = runCatching { com.yiri.days.control.ScApps.label(this, seg.pkg) }
                        .getOrDefault(seg.pkg)
                    put(dev, dn, seg.pkg, lbl, seg.start, seg.end)
                }
            }
            val mine = Prefs.deviceName(this)
            val items = map.values.map { it0 ->
                if (it0.device == dev) it0.copy(deviceName = mine) else it0
            }.sortedBy { it.start }
            // 同一台设备上的不同应用各占一个颜色，序号稳定（按 设备|应用 排序），重画不会跳色
            val keys = items.map { it.device + "|" + it.pkg }.distinct().sorted()
            items.mapNotNull { it0 ->
                // 低于 5 分钟的使用片段不显示，避免时间轴被零碎记录刷满
                val durMin = ((it0.end - it0.start) / 60_000L).toInt()
                if (it0.end - it0.start < 5 * 60_000L) return@mapNotNull null
                val sm = ((it0.start - dayStart) / 60_000L).toInt().coerceIn(0, 1439)
                var em = ((it0.end - dayStart) / 60_000L).toInt().coerceIn(0, 1440)
                if (em <= sm) em = (sm + 1).coerceAtMost(1440)
                if (em <= sm) null else {
                    val ci = keys.indexOf(it0.device + "|" + it0.pkg).coerceAtLeast(0)
                    TimelineView.UsageBar(
                        sm, em, usageColorOf(ci), it0.label,
                        it0.device, it0.deviceName, durMin.coerceAtLeast(1)
                    )
                }
            }.sortedBy { it.startMin }
        }.getOrDefault(emptyList()).let { return it }
    }

    internal fun buildTimelineUsage(): List<TimelineView.UsageBar> = usageBarsForDay(day)

    /** 时间轴块：计时中的任务 sub 里带实时 ⏱，由 fastTick 每秒重建 */
    internal fun buildTimelineBlocks(tasks: List<Task> = store.tasksOfDay(day)): List<TimelineView.Block> =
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
    internal fun pathTitle(t: Task): String {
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

    internal var firstReviewScroll = true

    internal fun screenRect(v: View, pad: Int): android.graphics.Rect {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return android.graphics.Rect(loc[0] - pad, loc[1] - pad,
            loc[0] + v.width + pad, loc[1] + v.height + pad)
    }

    /** 拖动开始：右侧三框 + 待办页左侧复制框；待办区临时收起，时间轴铺满 */
    internal fun showDropUi(on: Boolean) {
        if (on) {
            // 三框与左侧复制框已被「按住位置的一圈菜单」取代，这里只负责时间轴铺满

            // 拖待办行时不收起下方两张卡片：「今日待办」要留着当投放目标；
            // 只有拖时间轴色块（todoDrag 没在拖）才把待办区收起、让时间轴铺满
            if (page == Page.TODO && !todoDrag.isActive() &&
                (boxTimeline.layoutParams as LinearLayout.LayoutParams).weight != 1f
            ) {
                // 等这一帧触摸处理完再改布局，避免在事件分发里重排整棵树
                splitBox.post {
                    if (page == Page.TODO && !todoDrag.isActive() &&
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

    /** 待办页：拖自由区的待办时，手指落在「今日待办」卡片范围内 = 投放进去 */
    internal fun planDropAt(rawX: Float, rawY: Float): Int {
        if (page != Page.TODO || !todoDrag.isActive()) return DropKind.NONE
        val dragged = todoDrag.draggingTask ?: return DropKind.NONE
        if (dragged.forDay == day) return DropKind.NONE // 本来就是今日待办，不用再投
        val card = findViewById<View>(R.id.cardPlan) ?: return DropKind.NONE
        if (card.visibility != View.VISIBLE || card.width <= 0 || card.height <= 0) return DropKind.NONE
        val loc = IntArray(2)
        card.getLocationOnScreen(loc)
        val pad = Ui.dp(this, 4f).toInt()
        return if (rawX >= loc[0] - pad && rawX <= loc[0] + card.width + pad &&
            rawY >= loc[1] - pad && rawY <= loc[1] + card.height + pad
        ) DropKind.TODAY_TODO else DropKind.NONE
    }

    /** 待办页：拖「今日待办」里的待办时，手指落在「自由」卡片范围内 = 挪回自由区 */
    internal fun freeDropAt(rawX: Float, rawY: Float): Int {
        if (page != Page.TODO || !todoDrag.isActive()) return DropKind.NONE
        val dragged = todoDrag.draggingTask ?: return DropKind.NONE
        if (dragged.forDay != day) return DropKind.NONE // 本来就是自由区的，不用再投
        val card = findViewById<View>(R.id.cardFree) ?: return DropKind.NONE
        if (card.visibility != View.VISIBLE || card.width <= 0 || card.height <= 0) return DropKind.NONE
        val loc = IntArray(2)
        card.getLocationOnScreen(loc)
        val pad = Ui.dp(this, 4f).toInt()
        return if (rawX >= loc[0] - pad && rawX <= loc[0] + card.width + pad &&
            rawY >= loc[1] - pad && rawY <= loc[1] + card.height + pad
        ) DropKind.FREE_TODO else DropKind.NONE
    }

    /** 手指现在落在环菜单的哪个相位；圈外 = NONE（交回排程逻辑） */
    internal fun dropZoneAt(rawX: Float, rawY: Float): Int {
        // 两张卡片优先：拖进「今日待办」= 移进今日待办，拖进「自由」= 挪回自由区
        val plan = planDropAt(rawX, rawY)
        if (plan != DropKind.NONE) return plan
        val free = freeDropAt(rawX, rawY)
        if (free != DropKind.NONE) return free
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
    internal fun showRing(rawX: Float, rawY: Float, copyOnly: Boolean = false) {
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

    internal fun hideRing() {
        val r = ring ?: return
        r.hover = DropKind.NONE
        r.copyOnly = false
        r.animate().cancel()
        r.visibility = View.GONE
    }

    internal fun ensureRing(): RingMenu {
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

    internal fun dropZones(): List<DropZone> {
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
    internal fun applyZoneLabels() {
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

    internal fun showQuadPicker() {
        AlertDialog.Builder(this)
            .setTitle("在哪个象限新建")
            .setItems(
                arrayOf("分级任务（可拆子任务）", "周期任务（每天 / 每周 / 每 N 天）", "临时任务", "紧急任务")
            ) { _, _ -> showTaskEditor(null) }
            .show()
    }

    /** 手指悬停在哪个框上，就把哪个框点亮 */
    internal fun setHover(kind: Int) {
        ring?.hover = kind
        if (kind == hoverZone) return
        hoverZone = kind
        // 拖到「今日待办」/「自由」卡片上：对应卡片描边高亮，标题变成投放提示
        val planCard = findViewById<View>(R.id.cardPlan)
        if (planCard != null) {
            planCard.background = ContextCompat.getDrawable(
                this, if (kind == DropKind.TODAY_TODO) R.drawable.bg_chip_sel else R.drawable.bg_card
            )
            val tp = findViewById<TextView>(R.id.tvPlanTitle)
            if (tp != null) {
                tp.text = if (kind == DropKind.TODAY_TODO) "松手 → 移到今日待办"
                else if (page == Page.TODO) "今日待办 ${store.todayTodo(day).size}" else tp.text
            }
        }
        val freeCard = findViewById<View>(R.id.cardFree)
        if (freeCard != null) {
            freeCard.background = ContextCompat.getDrawable(
                this, if (kind == DropKind.FREE_TODO) R.drawable.bg_chip_sel else R.drawable.bg_card
            )
            val ft = findViewById<TextView>(R.id.tvTodoTitle)
            if (ft != null) {
                ft.text = if (kind == DropKind.FREE_TODO) "松手 → 移到自由区"
                else if (page == Page.TODO) "自由 ${store.pendingTasks(day).size}" else ft.text
            }
        }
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
    internal fun pushUndo(tip: String, action: () -> Unit) {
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

    internal fun ensureUndo(): TextView {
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

    internal fun hideUndo() {
        undoRunnable?.let { handler.removeCallbacks(it) }
        undoRunnable = null
        undoAction = null
        btnUndo?.animate()?.cancel()
        btnUndo?.visibility = View.GONE
    }

    internal fun runUndo() {
        android.util.Log.d("YIRI", "runUndo has=${undoAction != null}")
        val a = undoAction ?: return
        hideUndo()
        a()
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(this, "已撤销", Toast.LENGTH_SHORT).show()
    }

    /** 删除（带撤销） */
    internal fun deleteTaskUndo(t: Task) {
        val snap = t
        pushUndo("已删除") { store.insertSnapshot(snap) }
        store.deleteTask(t.id, t.title)
        refresh()
        Remind.scheduleAll(this, store)
        Toast.makeText(this, "已删除「${t.title}」", Toast.LENGTH_SHORT).show()
    }

    /** 待办行掉进某个框 */
    internal fun handleZone(t: Task, kind: Int) {
        when (kind) {
            DropKind.DELETE -> deleteTaskUndo(t)
            DropKind.COPY -> copyTask(t)
            DropKind.PENDING -> toPendingUndo(t)
            DropKind.CANCEL -> Toast.makeText(this, "已取消", Toast.LENGTH_SHORT).show()
            DropKind.TODAY_TODO -> moveTodoToToday(t)
            DropKind.FREE_TODO -> moveTodoToFree(t)
        }
    }

    /** 待办页：把一条「今日待办」挪回「自由」区（for_day 清零），可撤销 */
    internal fun moveTodoToFree(t: Task) {
        if (t.forDay == 0L) {
            Toast.makeText(this, "「${t.title}」已经在自由区了", Toast.LENGTH_SHORT).show()
            return
        }
        val oldForDay = t.forDay
        store.setForDay(t.id, 0L, t.title)
        pushUndo("已移到自由区") {
            store.setForDay(t.id, oldForDay, t.title)
            refresh()
            syncChanged()
        }
        refresh()
        syncChanged()
        Toast.makeText(this, "「${t.title}」已移到自由区", Toast.LENGTH_SHORT).show()
    }

    /** 待办页：把一条自由待办挪进「今日待办」（for_day = 当前这一天），可撤销 */
    internal fun moveTodoToToday(t: Task) {
        if (t.forDay == day) {
            Toast.makeText(this, "「${t.title}」已经在今日待办里了", Toast.LENGTH_SHORT).show()
            return
        }
        val oldForDay = t.forDay
        store.setForDay(t.id, day, t.title)
        pushUndo("已移到今日待办") {
            store.setForDay(t.id, oldForDay, t.title)
            refresh()
            syncChanged()
        }
        refresh()
        syncChanged()
        Toast.makeText(this, "「${t.title}」已移到今日待办", Toast.LENGTH_SHORT).show()
    }

    internal fun handleBlockZone(b: TimelineView.Block, kind: Int) {
        val t = store.getTask(b.id) ?: return
        handleZone(t, kind)
    }

    /** 长按拖已完成任务 → 环形菜单的「复制」：复制一份到待办区（不带时间、不勾完成） */
    internal fun copyDoneBlockTo(b: TimelineView.Block) {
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
    internal fun copyTask(t: Task) {
        val title = if (Prefs.copySuffix(this) && !t.title.endsWith("（副本）")) t.title + "（副本）" else t.title
        if (t.isBody == 1) {
            val newId = store.addTask(
                title, t.note, t.prio, null, t.durMin,
                parentId = t.parentId, inTodo = 0, isBody = 1,
                quad = t.quad, cycle = t.cycle, cycleDays = t.cycleDays,
                cycleN = t.cycleN, bodyTime = t.bodyTime, tag = t.tag
            )
            pushUndo("已复制一条") { store.deleteBody(store.getTask(newId) ?: t, false) }
            refreshTaskPage()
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

    internal fun p(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    internal fun col(id: Int): Int = ContextCompat.getColor(this, id)

    internal fun locateTask(t: Task) {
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

    internal fun dropBackToPending(b: TimelineView.Block) {
        val t = store.getTask(b.id) ?: return
        toPendingUndo(t)
    }

    /** 挪回待办区（带撤销） */
    internal fun toPendingUndo(t: Task) {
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

    /** 待办页时间轴当前视图：0 日 / 1 三日 / 2 周 / 3 月 */
    internal var dayView = 0

    /** 一日页时间轴：false 日视图 / true 周视图（只展示专注完成和软件使用） */
    internal var reviewWeek = false

    /** 周视图第一次打开时是否已经自动滚到当前时刻 */
    internal var reviewWeekScrolled = false

    internal var lastGoDayAt = 0L

    internal var swDownX = 0f
    internal var swDownY = 0f
    internal var swDownT = 0L

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        lastTouchX = ev.rawX
        lastTouchY = ev.rawY
        if (taskDrag != null) {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> moveTaskDrag(ev.rawX, ev.rawY)
                android.view.MotionEvent.ACTION_UP -> endTaskDrag(ev.rawX, ev.rawY)
                android.view.MotionEvent.ACTION_CANCEL -> cancelTaskDrag()
            }
            return true
        }
        // 任务页：长按拖动（自己计时，不依赖 View 的 long click）+ 从左到右滑任务条完成/取消完成
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                pendingBody = null
                taskSwipe = null
                taskSwipeView = null
                taskSwipeActive = false
                handler.removeCallbacks(bodyLp)
                if (page == Page.TREE) {
                    val hit = taskRowAt(ev.rawX, ev.rawY)
                    if (hit != null) {
                        pendingBody = hit
                        bodyDownX = ev.rawX
                        bodyDownY = ev.rawY
                        handler.postDelayed(bodyLp, 320)
                        taskSwipeStart(hit, ev.rawX, ev.rawY)
                    }
                }
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (taskDrag == null && taskSwipe != null) {
                    if (taskSwipeMove(ev.rawX, ev.rawY)) {
                        pendingBody = null
                        handler.removeCallbacks(bodyLp)
                        return true
                    }
                }
                val p = pendingBody
                if (p != null && taskDrag == null) {
                    val d = Math.hypot((ev.rawX - bodyDownX).toDouble(), (ev.rawY - bodyDownY).toDouble())
                    if (d > dp(10)) {
                        pendingBody = null
                        handler.removeCallbacks(bodyLp)
                    }
                }
            }
            android.view.MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(bodyLp)
                pendingBody = null
                if (taskSwipe != null) {
                    val wasActive = taskSwipeActive
                    taskSwipeEnd(true)
                    if (wasActive) return true
                }
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(bodyLp)
                pendingBody = null
                if (taskSwipe != null) taskSwipeEnd(false)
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
    internal fun confirmDelete(t: Task) {
        AlertDialog.Builder(this)
            .setMessage("删除「${t.title}」？")
            .setPositiveButton("删除") { _, _ ->
                deleteTaskUndo(t)
            }
            .setNegativeButton("取消", null)
            .show()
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
    internal var btReceiver: android.content.BroadcastReceiver? = null
    internal val btFound = LinkedHashMap<String, android.bluetooth.BluetoothDevice>()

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
        runCatching { FloatNow.refresh() }
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        handler.removeCallbacks(fastTick)
        handler.post(fastTick)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(fastTick)
        // 退到后台：私密笔记重新上锁；正开着私密编辑界面的话先保存并关掉，免得回来还敞着。
        // 正在用系统选择器挑笔记附件时不算退后台，保持原样，回来接着加图/加文件。
        if (!notePickerPending) {
            if (noteEditingPrivate) runCatching { dismissNoteEditor() }
            noteUnlocked = false
            if (page == Page.NOTE) runCatching { refreshNotes() }
        }
        // 退到后台，把浮窗还原成进 App 前的形态
        runCatching { FloatNow.leaveApp(this, store) }
        runCatching {
            val f = File(filesDir, "auto_backup.json")
            f.outputStream().use { store.exportJson(it) }
        }
    }
}
