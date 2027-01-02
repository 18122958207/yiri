package com.yiri.days

import com.yiri.days.MainActivity.Page
import android.Manifest
import android.content.Intent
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
import android.widget.SeekBar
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

/** 当前打开的「垃圾桶」弹窗：恢复/删除后先关掉旧的，再弹新的，避免旧框留在后面叠成两层 */
private var trashDialog: AlertDialog? = null

    // ---------------- 设置页 ----------------

internal fun MainActivity.confirmImport() {
        AlertDialog.Builder(this)
            .setTitle("导入备份")
            .setMessage("覆盖当前全部数据？")
            .setPositiveButton("选择文件") { _, _ -> importLauncher.launch(arrayOf("*/*")) }
            .setNegativeButton("取消", null)
            .show()
    }

internal fun MainActivity.confirmMerge() {
        AlertDialog.Builder(this)
            .setTitle("合并另一台的数据")
            .setMessage("合并到当前数据？")
            .setPositiveButton("选择文件") { _, _ -> mergeLauncher.launch(arrayOf("*/*")) }
            .setNegativeButton("取消", null)
            .show()
    }

internal fun MainActivity.dp(v: Int): Int = Ui.dp(this, v.toFloat()).toInt()

    /** 兜底：设置页哪怕某一项出错，也只提示，不让整个 App 闪退 */

internal fun MainActivity.safeBuildSettings() {
    val act: MainActivity = this
        try {
            buildSettings()
        } catch (e: Throwable) {
            runCatching {
                settingsBox.addView(TextView(this).apply {
                    text = "页面加载出错：" + (e.message ?: e.javaClass.simpleName)
                    textSize = 12f
                    setTextColor(ThemeKit.color(act, R.color.warn))
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                })
            }
            Toast.makeText(this, "页面出错：" + (e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

internal fun MainActivity.buildSettings() {
    val keepY = (pageSettings as? ScrollView)?.scrollY ?: 0
    settingsBox.removeAllViews()
    val accent = Prefs.accentColor(this)
    if (settingsSub) buildSettingsSub() else buildMyHome()
    navInds.forEach { it.setBackgroundColor(accent) }
    if (keepY > 0) {
        (pageSettings as? ScrollView)?.post { (pageSettings as ScrollView).scrollTo(0, keepY) }
    }
}

/** 我的：屏幕控制、日记、设置、同步、我的设备、版本 */
internal fun MainActivity.buildMyHome() {
    val act: MainActivity = this
    addSection("我的")
    addCard().also { c ->
        runCatching { com.yiri.days.control.ScStore.init(this) }
        val scSummary = runCatching { com.yiri.days.control.ScFloat.summary(this) }.getOrDefault("已关闭")
        addRow(c, "屏幕控制", scSummary, "screen_control") {
            startActivity(Intent(this, com.yiri.days.control.ScShell::class.java))
        }
        addRow(
            c, "日记",
            if (DiaryLock.isSetUp(this)) "已锁定" else "未设置",
            "diary"
        ) {
            startActivity(Intent(this, DiaryActivity::class.java))
        }
        addRow(c, "设置", "›", "settings_menu") {
            settingsSub = true
            (pageSettings as? ScrollView)?.scrollTo(0, 0)
            safeBuildSettings()
        }
    }.let { settingsBox.addView(it) }

    addSyncSection()
    addMyDevicesSection()

    addSection("关于")
    addCard().also { c ->
        val ver = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "3.36.0"
        }.getOrDefault("3.36.0")
        addRow(c, "版本", ver, "ver") {}
        addRow(c, "检查更新", "›", "check_update") { AppUpdater.checkManual(this) }
    }.let { settingsBox.addView(it) }
}

private fun MainActivity.addSyncSection() {
    val act: MainActivity = this
    addSection("同步")
        addCard().also { c ->
            val enabled = SyncRouter.isEnabled(this)
            addRow(c, "同步", if (enabled) "开" else "关", "sync_master") {
                val on = !SyncRouter.isEnabled(this)
                SyncRouter.setEnabled(this, on)
                if (on) {
                    startLanSync()
                    SyncRouter.request(this, store)
                } else {
                    WifiSync.stop()
                    SyncService.apply(this)
                }
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (on) "同步已开启" else "同步已关闭",
                    Toast.LENGTH_SHORT
                ).show()
            }
            addRow(c, "当前方式", SyncRouter.policyText(this, store), "sync_policy") {}
            addRow(c, "上次同步", lastSyncLabel(this), "last") {}
            addRow(c, "本机设备名称", Prefs.deviceName(this), "dev_name") {
                com.yiri.days.control.ScAsk.text(
                    this, "设备名称", "",
                    Prefs.deviceName(this)
                ) { name ->
                    Prefs.setDeviceName(this, name)
                    runCatching { store.renameDevice(Prefs.deviceTag(this), Prefs.deviceName(this)) }
                    if (SyncRouter.isEnabled(this)) SyncRouter.request(this, store)
                    safeBuildSettings()
                    Toast.makeText(this, "已改名为「" + Prefs.deviceName(this) + "」", Toast.LENGTH_SHORT).show()
                }
            }
            addRow(c, "本机配对码", Prefs.pairCode(this), "code") { editPairCode() }
            addRow(c, "立即同步", "", "sync_now") {
                if (!SyncRouter.isEnabled(this)) {
                    Toast.makeText(this, "先打开上面的「同步」开关", Toast.LENGTH_SHORT).show()
                } else {
                    startLanSync()
                    SyncRouter.syncNow(this, store)
                    Toast.makeText(this, "正在同步…", Toast.LENGTH_SHORT).show()
                }
            }
            addRow(c, "局域网状态", WifiSync.statusText(this), "lan_state") { lanSyncMenu() }
        }.let { settingsBox.addView(it) }

        val st = TextView(this).apply {
            text = SyncRouter.lastStatus
            textSize = 11f
            setTextColor(ThemeKit.color(act, R.color.textDim))
            setPadding(dp(16), dp(2), dp(16), dp(8))
        }
        lanStatusView = st
        settingsBox.addView(st)
}

private fun MainActivity.addMyDevicesSection() {
    val act: MainActivity = this
    addSection("我的设备")
        addCard().also { c ->
            val devs = SyncDevices.list(this)
            if (devs.isEmpty()) {
                addRow(c, "连接过的设备", "还没有记录", "dev_empty") {}
            } else {
                for (d in devs) {
                    val title = d.name + " · " + d.kind
                    val time = SyncDevices.timeText(d.lastAt)
                    addRow(c, title, time, "dev_" + d.id) {
                        AlertDialog.Builder(this)
                            .setTitle(d.name)
                            .setMessage(
                                "连接方式：${d.kind}\n" +
                                "上次连接：${SyncDevices.timeText(d.lastAt)}\n" +
                                "设备标识：${d.id}"
                            )
                            .setPositiveButton("移出列表") { _, _ ->
                                SyncDevices.remove(this, d.id)
                                safeBuildSettings()
                                Toast.makeText(this, "已移出「${d.name}」", Toast.LENGTH_SHORT).show()
                            }
                            .setNegativeButton("关闭", null)
                            .show()
                    }
                }
                addRow(c, "清空记录", "", "dev_clear") {
                    AlertDialog.Builder(this)
                        .setTitle("清空我的设备")
                        .setPositiveButton("清空") { _, _ ->
                            SyncDevices.clear(this)
                            safeBuildSettings()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
        }.let { settingsBox.addView(it) }
}

internal fun MainActivity.buildSettingsSub() {
    val act: MainActivity = this
        // 重建后要把滚动位置放回去，否则点完开关页面会跳回顶部，看着像“没反应”
        val keepY = (pageSettings as? ScrollView)?.scrollY ?: 0
        settingsBox.removeAllViews()
        lanStatusView = null
        val accent = Prefs.accentColor(this)
        settingsBox.addView(TextView(this).apply {
            text = "‹ 设置"
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(accent)
            setPadding(dp(6), dp(4), dp(6), dp(2))
            isClickable = true
            setOnClickListener {
                settingsSub = false
                (pageSettings as? ScrollView)?.scrollTo(0, 0)
                safeBuildSettings()
            }
        })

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
            setTextColor(ThemeKit.color(act, R.color.text))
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
                background = if (i == Prefs.accentIndex(act)) ringDrawable(c) else null
                setOnClickListener {
                    Prefs.setAccent(act, i)
                    applyAccent()
                }
            }
            row.addView(dot)
        }
        card.addView(row)
        settingsBox.addView(card)

        addSection("悬浮窗")
        addCard().let { c ->
            addRow(
                c, "显示悬浮窗",
                if (Prefs.floatOn(this)) "开" else "关", "float_on"
            ) {
                if (Prefs.floatOn(this)) {
                    Prefs.setFloatOn(this, false)
                    Prefs.setFloatTempHidden(this, false)
                    Prefs.setFloatHideUntil(this, 0L)
                    FloatNow.hide()
                    syncTimerFloat()
                    safeBuildSettings()
                } else {
                    Prefs.setFloatOn(this, true)
                    Prefs.setFloatTempHidden(this, false)
                    Prefs.setFloatHideUntil(this, 0L)
                    if (!FloatNow.canDraw(this)) {
                        AlertDialog.Builder(this)
                            .setTitle("悬浮窗权限")
                            .setPositiveButton("去授权") { _, _ -> FloatNow.askPermission(this) }
                            .setNegativeButton("取消", null)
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
            addRow(c, "胶囊宽度（最大）", "${Prefs.floatPillW(this)}dp", "float_pill_w") {
                showPillWidthDialog()
            }
            addRow(c, "回到右上角", "›", "float_pos") {
                FloatNow.resetPosition(this)
                Toast.makeText(this, "已放回右上角", Toast.LENGTH_SHORT).show()
            }
            c
        }.let { settingsBox.addView(it) }

        addSection("自启动与保活")
        addCard().also { c ->
            addRow(
                c, "后台保活",
                if (Prefs.keepAlive(this)) "开" else "关",
                "keep_alive"
            ) {
                val on = !Prefs.keepAlive(this)
                Prefs.setKeepAlive(this, on)
                SyncService.apply(this)
                if (on && Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
                }
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (on) "后台保活已开启" else "后台保活已关闭",
                    Toast.LENGTH_SHORT
                ).show()
            }
            addRow(
                c, "开机自启动",
                if (Prefs.autoStart(this)) "开" else "关",
                "auto_start"
            ) {
                val on = !Prefs.autoStart(this)
                Prefs.setAutoStart(this, on)
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (on) "开机自启动已开启" else "开机自启动已关闭",
                    Toast.LENGTH_LONG
                ).show()
            }
            addRow(
                c, "电池优化",
                if (KeepAlive.isIgnoringBattery(this)) "已允许后台运行" else "未允许 · 点我去设置",
                "battery_opt"
            ) { KeepAlive.requestIgnoreBattery(this) }
            addRow(c, "系统自启动权限", "去系统设置", "oem_start") {
                KeepAlive.openAutoStartSettings(this)
            }
            addRow(
                c, "常驻服务状态",
                when {
                    SyncService.alive -> "运行中"
                    Prefs.keepAlive(this) || Prefs.lanSync(this) -> "已开启"
                    else -> "未运行"
                },
                "keep_state"
            ) {
                SyncService.apply(this)
                Toast.makeText(this, "已尝试启动常驻服务", Toast.LENGTH_SHORT).show()
                safeBuildSettings()
            }
        }.let { settingsBox.addView(it) }

        addSection("版本更新")
        addCard().also { c ->
            addRow(c, "检查更新", "当前 v" + AppUpdater.currentVersion(this), "check_update") {
                AppUpdater.checkManual(this)
            }
            addRow(c, "更新源", AppUpdater.sourceLabel(this), "update_source") {
                AlertDialog.Builder(this)
                    .setTitle("更新源")
                    .setItems(arrayOf("GitHub Releases（默认）", "自定义 version.json", "清除下载镜像")) { _, which ->
                        when (which) {
                            0 -> {
                                Prefs.setUpdateSource(this, "")
                                Prefs.setLastUpdateCheckAt(this, 0L)
                                safeBuildSettings()
                            }
                            1 -> com.yiri.days.control.ScAsk.text(
                                this, "version.json 地址", "https://example.com/yiri/version.json",
                                Prefs.updateSource(this)
                            ) { url ->
                                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                                    Toast.makeText(this, "地址需以 http:// 或 https:// 开头", Toast.LENGTH_SHORT).show()
                                } else {
                                    Prefs.setUpdateSource(this, url)
                                    Prefs.setLastUpdateCheckAt(this, 0L)
                                    safeBuildSettings()
                                }
                            }
                            2 -> {
                                Prefs.setUpdateMirror(this, "")
                                safeBuildSettings()
                            }
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            addRow(c, "下载镜像", Prefs.updateMirror(this).ifBlank { "不使用" }, "update_mirror") {
                com.yiri.days.control.ScAsk.text(
                    this, "下载镜像前缀", "https://gh-proxy.com/", Prefs.updateMirror(this)
                ) { url ->
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        Toast.makeText(this, "地址需以 http:// 或 https:// 开头", Toast.LENGTH_SHORT).show()
                    } else {
                        Prefs.setUpdateMirror(this, url)
                        safeBuildSettings()
                    }
                }
            }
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
            addRow(c, "界面主题", Prefs.themeLabel(this), "theme_row") { pickTheme() }
            if (Prefs.themeIndex(this) == Prefs.THEME_ORIGINAL)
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
                    if (on) "任务到点提醒已开启" else "任务到点提醒已关闭",
                    Toast.LENGTH_SHORT
                ).show()
            }
            addRow(
                c, "逾期自动进待办（仅紧急任务）",
                if (Prefs.overdueAuto(this)) "开" else "关",
                "overdue"
            ) {
                val on = !Prefs.overdueAuto(this)
                Prefs.setOverdueAuto(this, on)
                if (on) checkOverdue()
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (on) "逾期自动进待办已开启" else "逾期自动进待办已关闭",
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
                    if (on) "通知栏常驻已开启" else "通知栏常驻已关闭",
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
            addRow(c, "垃圾桶", "30 天", "trash") { showTrash() }
            addRow(c, "本机自动备份", "7 天", "auto_bak") { showBackups() }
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
        }.let { settingsBox.addView(it) }

        navInds.forEach { it.setBackgroundColor(accent) }

        if (keepY > 0) {
            (pageSettings as? ScrollView)?.post { (pageSettings as ScrollView).scrollTo(0, keepY) }
        }
    }

internal fun MainActivity.ringDrawable(c: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.TRANSPARENT)
        setStroke(dp(2), c)
    }

internal fun MainActivity.addSection(title: String) {
    val act: MainActivity = this
        settingsBox.addView(TextView(this).apply {
            text = title
            textSize = 12f
            setTextColor(ThemeKit.color(act, R.color.textDim))
            setPadding(dp(6), dp(10), dp(6), dp(6))
        })
    }

internal fun MainActivity.addCard(): LinearLayout {
    val act: MainActivity = this
    return LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(act, R.drawable.bg_card)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }
}

internal fun MainActivity.addRow(
        parent: LinearLayout,
        label: String,
        value: String,
        key: Any,
        onClick: () -> Unit
    ): TextView {
    val act: MainActivity = this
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
            setTextColor(ThemeKit.color(act, R.color.text))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val valView = TextView(this).apply {
            text = if (value.isEmpty()) "›" else value
            textSize = 13f
            setTextColor(
                if (value.isEmpty()) ThemeKit.color(act, R.color.textDim)
                else Prefs.accentColor(act)
            )
        }
        row.addView(valView)
        parent.addView(row)
        return valView
    }

    /** 等当前弹窗关掉再重建垃圾桶列表，否则新弹窗会被旧的挡住，列表看着没变 */
    internal fun MainActivity.reopenTrash() {
        // 关键：先把旧的垃圾桶弹窗关掉（否则旧的「N 条」框会留在后面，新框叠在前面）
        runCatching { trashDialog?.dismiss() }
        trashDialog = null
        window?.decorView?.postDelayed({
            if (!isFinishing && !isDestroyed) runCatching { showTrash() }
        }, 120L)
    }

internal fun MainActivity.showTrash() {
        runCatching { trashDialog?.dismiss() }
        trashDialog = null
        store.trashPrune(30)
        val list = store.trashList()
        if (list.isEmpty()) {
            val dlg = AlertDialog.Builder(this)
                .setTitle("垃圾桶")
                .setMessage("垃圾桶是空的。")
                .setPositiveButton("知道了", null)
                .create()
            trashDialog = dlg
            dlg.setOnDismissListener { if (trashDialog === dlg) trashDialog = null }
            dlg.show()
            return
        }
        val dp = resources.displayMetrics.density
        val sv = ScrollView(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val names = list.map { it.title.ifBlank { "（无标题）" } }.toTypedArray()
        list.forEach { item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
                isClickable = true
            }
            val kindText = when (item.kind) {
                "memo" -> "分组任务"
                "note" -> "笔记"
                "session" -> "计时"
                "record" -> "记录"
                else -> "任务"
            }
            val tv1 = TextView(this).apply {
                text = item.title.ifBlank { "（无标题）" }
                textSize = 15f
                setTextColor(ThemeKit.color(this@showTrash, R.color.text))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val tv2 = TextView(this).apply {
                text = kindText + " · " + T.fmtDate(item.deletedMs) + " 删除" +
                    (if (item.detail.isBlank()) "" else " · " + item.detail)
                textSize = 12f
                setTextColor(ThemeKit.color(this@showTrash, R.color.textDim))
                setPadding(0, (2 * dp).toInt(), 0, 0)
            }
            row.addView(tv1)
            row.addView(tv2)
            row.setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle(item.title.ifBlank { "（无标题）" })
                    .setItems(arrayOf("放回去", "永久删除")) { _, which ->
                        if (which == 0) {
                            val ok = store.trashRestore(item.id)
                            store.trashPrune(30)
                            refresh(); onDataChanged()
                            Toast.makeText(
                                this,
                                if (ok) "已放回：" + item.title.ifBlank { kindText } else "放回失败",
                                Toast.LENGTH_SHORT
                            ).show()
                            reopenTrash()
                        } else {
                            AlertDialog.Builder(this)
                                .setTitle("永久删除？")
                                .setPositiveButton("永久删除") { _, _ ->
                                    store.trashPurge(item.id)
                                    reopenTrash()
                                }
                                .setNegativeButton("取消", null)
                                .show()
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            box.addView(row)
            val line = View(this).apply {
                setBackgroundColor(ThemeKit.color(this@showTrash, R.color.line))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, (0.7 * dp).toInt()
                )
            }
            box.addView(line)
        }
        sv.addView(box)
        val dlg = AlertDialog.Builder(this)
            .setTitle("垃圾桶 · " + list.size + " 条")
            .setView(sv)
            .setPositiveButton("关闭", null)
            .setNegativeButton("清空垃圾桶") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("清空垃圾桶？")
                    .setMessage("删除 " + list.size + " 条？")
                    .setPositiveButton("清空") { _, _ ->
                        store.trashClear()
                        Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show()
                        reopenTrash()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .create()
        trashDialog = dlg
        dlg.setOnDismissListener { if (trashDialog === dlg) trashDialog = null }
        dlg.show()
    }

internal fun MainActivity.showBackups() {
        val list = store.backups()
        if (list.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("本机备份")
                .setMessage("暂无备份")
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
                    .setMessage("覆盖当前全部数据？")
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

    // ---------------- 生命周期 ----------------

internal fun MainActivity.pickRatio() {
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

internal fun MainActivity.pickPosition() {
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

internal fun MainActivity.pickTheme() {
    val labels = arrayOf("深蓝夜航", "原主题")
    AlertDialog.Builder(this)
        .setTitle("界面主题")
        .setSingleChoiceItems(labels, Prefs.themeIndex(this)) { d, which ->
            Prefs.setTheme(this, which)
            d.dismiss()
            FloatNow.refresh()
            recreate()
        }
        .setNegativeButton("取消", null)
        .show()
}

internal fun MainActivity.pickNight() {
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


/** 胶囊（贴边小条）宽度调整：90–240dp 自己拖，确定后立即生效 */
internal fun MainActivity.showPillWidthDialog() {
    val d = resources.displayMetrics.density
    val cur = Prefs.floatPillW(this)
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((20 * d).toInt(), (16 * d).toInt(), (20 * d).toInt(), (4 * d).toInt())
    }
    val label = TextView(this).apply {
        text = "最大宽度：${cur}dp"
        textSize = 15f
        setTextColor(ThemeKit.color(this@showPillWidthDialog, R.color.text))
        setPadding((2 * d).toInt(), 0, 0, (4 * d).toInt())
    }
    val bar = SeekBar(this).apply {
        max = MAX_PILL_W - MIN_PILL_W
        progress = (cur - MIN_PILL_W).coerceIn(0, MAX_PILL_W - MIN_PILL_W)
    }
    bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            label.text = "最大宽度：${MIN_PILL_W + progress}dp"
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
    })
    box.addView(label)
    box.addView(bar)
    AlertDialog.Builder(this)
        .setTitle("胶囊宽度（最大）")
        .setView(box)
        .setPositiveButton("完成") { _, _ ->
            Prefs.setFloatPillW(this, MIN_PILL_W + bar.progress)
            FloatNow.styled()
            safeBuildSettings()
        }
        .setNeutralButton("恢复默认") { _, _ ->
            Prefs.setFloatPillW(this, 134)
            FloatNow.styled()
            safeBuildSettings()
        }
        .setNegativeButton("取消", null)
        .show()
}

private const val MIN_PILL_W = 90
private const val MAX_PILL_W = 240


private fun lastSyncLabel(act: android.content.Context): String {
    val last = Prefs.lastSyncAt(act)
    return if (last == 0L) "还没同步过" else T.fmtDateOnly(last) + " " + T.fmtTime(last)
}
