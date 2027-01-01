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

internal fun MainActivity.about() {
        AlertDialog.Builder(this)
            .setTitle("一日 · 使用说明")
            .setMessage(
                "上：时间轴（整天 24 小时）；下：待办区。\n\n" +
                    "· 按住待办行拖到时间轴即排程，松手处就是开始时间\n" +
                    "· 时间轴右下角「编辑」：进入编辑模式后可长按拖动、拉上下边缘改时长，拖回待办区\n" +
                    "· 时间轴右下角「回到现在」：不管在哪一天，一下就跳回今天并定位到当前时刻\n" +
                    "· 平时点块：看时间段 / 时长 / 状态，并可计时、完成、修改\n" +
                    "· 页面左右滑动可切到昨天 / 明天\n" +
                    "· 到计划时间会提醒；紧急任务过点还没完成会在待办区自动生成红色同名项（可在设置里开关）\n" +
                    "· 底部「一日」看当天做了什么（计时段与完成项都在时间轴上），记录可改可删\n" +
                    "· 底部「设置」换主题色、深浅色、提醒开关、导出导入\n" +
                    "· 设置里可开「通知栏常驻」，通知栏会一直显示现在该做的任务\n" +
                    "· 设置 → 自启动与保活：开启后台保活和开机自启动后可常驻通知栏，重启手机会自动恢复；一加/OPPO 还需在系统设置里允许自启动与后台运行\n" +
                    "· 设置 → 屏幕控制：监督玩机/次数、睡眠锁机、白名单与每日使用情况，剩余额度显示在悬浮窗里\n" +
                    "· 两台手机把配对码设成一样，靠近就会自动同步，不用点按钮\n\n" +
                    "数据在 yiri.db，退出时自动备份；换机用导出 JSON 再导入即可。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    // ---------------- 设置页 ----------------

internal fun MainActivity.confirmImport() {
        AlertDialog.Builder(this)
            .setTitle("导入备份")
            .setMessage("导入会用备份内容覆盖当前全部任务、日程和计时记录，确定继续？")
            .setPositiveButton("选择文件") { _, _ -> importLauncher.launch(arrayOf("*/*")) }
            .setNegativeButton("取消", null)
            .show()
    }

internal fun MainActivity.confirmMerge() {
        AlertDialog.Builder(this)
            .setTitle("合并另一台的数据")
            .setMessage("会按每条记录的编号合并：两边都有的取较新的，只有一边的补进来。现有数据不会被覆盖掉。")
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
                    text = "设置页加载出错：" + (e.message ?: e.javaClass.simpleName)
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(act, R.color.warn))
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                })
            }
            Toast.makeText(this, "设置页出错：" + (e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

internal fun MainActivity.buildSettings() {
    val act: MainActivity = this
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
            setTextColor(ContextCompat.getColor(act, R.color.text))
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

        addSection("屏幕控制（监督玩机时长与次数、睡眠锁机、每日使用情况）")
        addCard().also { c ->
            runCatching { com.yiri.days.control.ScStore.init(this) }
            val scSummary = runCatching { com.yiri.days.control.ScFloat.summary(this) }.getOrDefault("已关闭")
            addRow(c, "屏幕控制", scSummary, "screen_control") {
                startActivity(Intent(this, com.yiri.days.control.ScShell::class.java))
            }
            c.addView(TextView(this).apply {
                text = "点进去是「屏幕控制」：监督 / 睡眠 / 使用 / 设置 四个页签。" +
                    "锁机浮层、剩余额度和锁定倒计时都已并进这里的悬浮窗，不再单独弹窗。"
                textSize = 11f
                setTextColor(ContextCompat.getColor(act, R.color.textDim))
                setPadding(dp(14), 0, dp(14), dp(10))
            })
        }.let { settingsBox.addView(it) }

        addSection("悬浮窗（现在做什么 + 计时 + 屏幕控制；点一下放大，× 收成贴边胶囊）")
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
            addRow(c, "胶囊宽度（最大）", "${Prefs.floatPillW(this)}dp", "float_pill_w") {
                showPillWidthDialog()
            }
            addRow(c, "回到右上角", "›", "float_pos") {
                FloatNow.resetPosition(this)
                Toast.makeText(this, "已放回右上角", Toast.LENGTH_SHORT).show()
            }
            c.addView(TextView(this).apply {
                text = "实时显示现在该做什么；没有正在做的就显示接下来那一项。" +
                    "屏幕控制开着时，还会多一行剩余额度 / 锁定倒计时（长按那一行可快速隐藏或恢复）。" +
                    "点右上角 × 收成一条小胶囊（宽度自适应，最大不超过上面「胶囊宽度」里设的值），点胶囊展开；长按拖动换位置；点卡片回到 App。"
                textSize = 11f
                setTextColor(ContextCompat.getColor(act, R.color.textDim))
                setPadding(dp(14), 0, dp(14), dp(10))
            })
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
                val lan = Prefs.lanSync(this)
                Toast.makeText(
                    this,
                    when {
                        on -> "后台保活已开：通知栏会保留一条「一日 · 后台运行中」"
                        lan -> "保活已关；自动同步仍需要在后台运行，服务会继续保留"
                        else -> "后台保活已关"
                    },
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
                    if (on) "已开：重启手机后会自动恢复服务、提醒与悬浮窗（还需系统允许自启动）"
                    else "已关：重启手机后一日不会自己启动",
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
            c.addView(TextView(this).apply {
                text = "开启后，一日会在通知栏保留一条低优先级的「一日 · 后台运行中」：" +
                    "悬浮窗、计时、到点提醒和 WiFi 同步在息屏、切到别的 App、划掉最近任务后仍继续工作；" +
                    "重启手机后会自动恢复。\n\n" +
                    "一加 / OPPO（ColorOS）还需在系统里放行：设置 → 应用 → 应用管理 → 一日 → 允许「自启动」和「后台活动」；" +
                    "在最近任务里把一日下拉锁定；电池 → 一日 → 设为「不优化」。其它品牌在「自启动管理 / 电池优化」里允许即可。"
                textSize = 11f
                setTextColor(ContextCompat.getColor(act, R.color.textDim))
                setPadding(dp(14), 0, dp(14), dp(10))
            })
        }.let { settingsBox.addView(it) }

        addSection("同步（蓝牙 / WiFi 自动选省电）")
        addCard().also { c ->
            val enabled = SyncRouter.isEnabled(this)
            addRow(c, "同步", if (enabled) "开" else "关", "sync_master") {
                val on = !SyncRouter.isEnabled(this)
                SyncRouter.setEnabled(this, on)
                if (on) {
                    startLanSync()
                    startAutoSync()
                    if (SyncRouter.isEnabled(this)) SyncRouter.request(this, store)
                } else {
                    BtSync.stopAuto()
                    WifiSync.stop()
                    SyncService.apply(this)
                }
                safeBuildSettings()
                Toast.makeText(
                    this,
                    if (on) "同步已开：自动选更省电的方式，连不上会自动换另一种" else "同步已关",
                    Toast.LENGTH_SHORT
                ).show()
            }
            addRow(c, "当前方式", SyncRouter.policyText(this, store), "sync_policy") {
                AlertDialog.Builder(this)
                    .setTitle("同步方式怎么选")
                    .setMessage(
                        "小数据、没有附件时优先用蓝牙（耗电更少）；\n" +
                        "首次整库、数据库较大或带笔记附件时优先用 WiFi（更快，总耗电更低）；\n" +
                        "当前方式不行时会自动改用另一种；\n" +
                        "如果两台版本不兼容，会提醒先更新，不会硬同步。"
                    )
                    .setPositiveButton("知道了", null)
                    .show()
            }
            addRow(c, "上次同步", lastSyncLabel(this), "last") {}
            addRow(c, "本机设备名称", Prefs.deviceName(this), "dev_name") {
                com.yiri.days.control.ScAsk.text(
                    this, "设备名称", "用在同步过来的使用记录上，两台起不同名字才好区分",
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
            addRow(c, "立即同步", "自动选省电方式，失败自动换一种", "sync_now") {
                if (!SyncRouter.isEnabled(this)) {
                    Toast.makeText(this, "先打开上面的「同步」开关", Toast.LENGTH_SHORT).show()
                } else {
                    startLanSync()
                    SyncRouter.syncNow(this, store)
                    Toast.makeText(this, "正在同步：优先省电方式…", Toast.LENGTH_SHORT).show()
                }
            }
            addRow(c, "蓝牙（省电通道）", BtSync.stateText(this), "bt") { askEnableBt() }
            addRow(c, "仅用蓝牙试同步", "不切换到 WiFi，失败会说明原因", "bt_only") {
                if (!SyncRouter.isEnabled(this)) {
                    Toast.makeText(this, "先打开上面的「同步」开关", Toast.LENGTH_SHORT).show()
                } else if (Prefs.peerAddr(this).isBlank()) {
                    AlertDialog.Builder(this)
                        .setTitle("还没完成蓝牙配对")
                        .setMessage("先在其中一台点「首次配对：等待另一台来连」，另一台点「首次配对：搜索附近的蓝牙设备」选中对方，成功一次后这里就能直接同步。")
                        .setPositiveButton("知道了", null)
                        .show()
                } else if (!BtSync.hasPermissions(this)) {
                    AlertDialog.Builder(this)
                        .setTitle("需要「附近的设备」权限")
                        .setMessage("请允许一日使用「附近的设备」（扫描和连接两项都要），否则系统会拦截蓝牙连接。")
                        .setPositiveButton("去授权") { _, _ -> requestPermissions(BtSync.permissions(), 77) }
                        .setNegativeButton("取消", null)
                        .show()
                } else if (!BtSync.safeEnabled(BtSync.adapter())) {
                    askEnableBt()
                } else {
                    startAutoSync()
                    Toast.makeText(this, "正在只用蓝牙同步…", Toast.LENGTH_SHORT).show()
                    BtSync.syncOnce(this, store, { msg -> runOnUiThread { setLanStatus(msg) } }) { ok, msg ->
                        runOnUiThread {
                            setLanStatus(msg)
                            safeBuildSettings()
                            AlertDialog.Builder(this)
                                .setTitle(if (ok) "蓝牙同步成功" else "蓝牙同步失败")
                                .setMessage(msg)
                                .setPositiveButton("知道了", null)
                                .show()
                        }
                    }
                }
            }
            addRow(c, "WiFi（快速通道）", WifiSync.statusText(this), "lan_state") { lanSyncMenu() }
            if (Prefs.peerAddr(this).isNotEmpty()) {
                addRow(c, "忘记已配对的蓝牙设备", "", "forget") {
                    Prefs.setPeerAddr(this, "")
                    BtSync.stopAuto()
                    safeBuildSettings()
                    Toast.makeText(this, "已忘记蓝牙设备，重新配对一次即可", Toast.LENGTH_SHORT).show()
                }
            }
            addRow(c, "首次配对：等待另一台来连", "", "srv") { startBtServer() }
            addRow(c, "首次配对：搜索附近的蓝牙设备", "", "cli") { startBtScan() }
            c.addView(TextView(this).apply {
                text = "手机 / 平板 / 电脑连同一个 WiFi（或手机热点）就能自动同步，不用手动配对；" +
                    "两台都有蓝牙且配对过时，小改动优先走蓝牙更省电，蓝牙连不上会自动改用 WiFi。" +
                    "首次整库、带附件或数据较大时优先走 WiFi。两台配对码要一致，不同不会互传。"
                textSize = 11f
                setTextColor(ContextCompat.getColor(act, R.color.textDim))
                setPadding(dp(14), 0, dp(14), dp(10))
            })
        }.let { settingsBox.addView(it) }

        val st = TextView(this).apply {
            text = SyncRouter.lastStatus.ifBlank { "还没有同步过" }
            textSize = 11f
            setTextColor(ContextCompat.getColor(act, R.color.textDim))
            setPadding(dp(16), dp(2), dp(16), dp(8))
        }
        btStatusView = st
        lanStatusView = st
        settingsBox.addView(st)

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
                addRow(c, "清空记录", "只清空列表，不影响同步", "dev_clear") {
                    AlertDialog.Builder(this)
                        .setTitle("清空我的设备")
                        .setMessage("只是清空这里的连接记录，不会断开或删除任何数据。")
                        .setPositiveButton("清空") { _, _ ->
                            SyncDevices.clear(this)
                            safeBuildSettings()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            c.addView(TextView(this).apply {
                text = "每次同步成功都会自动记下对方设备；点某台设备可以查看上次连接时间或移出列表。" +
                    "蓝牙设备用系统蓝牙名称，WiFi 设备优先用对方设置的设备名称。"
                textSize = 11f
                setTextColor(ContextCompat.getColor(act, R.color.textDim))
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
                    if (on) "逾期自动进待办：已开（仅紧急任务）" else "逾期自动进待办：已关",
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
            addRow(c, "垃圾桶", "删掉的任务 / 分组任务 / 笔记 / 计时可找回 · 留 30 天", "trash") { showTrash() }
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
            val ver = runCatching {
                packageManager.getPackageInfo(packageName, 0).versionName ?: "3.29.0"
            }.getOrDefault("3.29.0")
            addRow(c, "版本", ver, "ver") { about() }
            addRow(c, "使用说明", "", "help") { about() }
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
            setTextColor(ContextCompat.getColor(act, R.color.textDim))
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
            setTextColor(ContextCompat.getColor(act, R.color.text))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val valView = TextView(this).apply {
            text = if (value.isEmpty()) "›" else value
            textSize = 13f
            setTextColor(
                if (value.isEmpty()) ContextCompat.getColor(act, R.color.textDim)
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
                .setMessage("垃圾桶是空的。\n删掉的任务、分组任务、笔记、计时和一日记录会先放到这里，可以在 30 天内找回。")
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
                setTextColor(ContextCompat.getColor(this@showTrash, R.color.text))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val tv2 = TextView(this).apply {
                text = kindText + " · " + T.fmtDate(item.deletedMs) + " 删除" +
                    (if (item.detail.isBlank()) "" else " · " + item.detail)
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@showTrash, R.color.textDim))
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
                                .setMessage("这一条会彻底消失，之后不能再找回。")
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
                setBackgroundColor(ContextCompat.getColor(this@showTrash, R.color.line))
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
                    .setMessage("里面的 " + list.size + " 条会全部彻底删除。")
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

internal fun MainActivity.maybeGuide() {
        if (Prefs.flag(this, "seen_guide")) return
        Prefs.setFlag(this, "seen_guide", true)
        val msg = "\n待办：长按任务条最左端拖动，拖到右方圈圈上松手\n" +
            "　· 上＝删除　右＝复制　下＝放回待办　左＝取消\n\n" +
            "时间轴：拖动任务改时间；已完成的任务可长按拖动复制到待办\n\n" +
            "悬浮窗：点卡片展开面板（计时 / 完成 / 打开 App）；有计时时卡片上直接有 ⏸ 和 ■\n" +
            "　长按只是拖动换位置；拖到屏幕边缘收成胶囊，拖到中间松手＝打开 App 并定位当前任务\n\n" +
            "所有「完成」都要再确认一次，误触不会把任务结掉"
        AlertDialog.Builder(this)
            .setTitle("几处手势")
            .setMessage(msg)
            .setPositiveButton("开始用", null)
            .show()
    }

internal fun MainActivity.whereData() {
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
        text = "最大宽度：${cur}dp（内容更短时自动贴合）"
        textSize = 15f
        setTextColor(ContextCompat.getColor(this@showPillWidthDialog, R.color.text))
        setPadding((2 * d).toInt(), 0, 0, (4 * d).toInt())
    }
    val bar = SeekBar(this).apply {
        max = MAX_PILL_W - MIN_PILL_W
        progress = (cur - MIN_PILL_W).coerceIn(0, MAX_PILL_W - MIN_PILL_W)
    }
    bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            label.text = "最大宽度：${MIN_PILL_W + progress}dp（内容更短时自动贴合）"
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
