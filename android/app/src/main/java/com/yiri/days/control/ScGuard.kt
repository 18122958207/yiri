package com.yiri.days.control

import com.yiri.days.ThemeKit
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Vibrator

/**
 * 常驻服务：每秒采样一次前台应用，累计时长与次数，判断是否该锁定。
 * 锁定后弹出全屏浮层，到点自动解除。
 */
class ScGuard : Service() {

    companion object {
        const val TICK = 1000L

        @Volatile
        var instance: ScGuard? = null

        /** 当前前台应用，供悬浮窗展示「按应用」剩余时间 */
        @Volatile
        var foreground = ""

        fun start(ctx: Context) {
            val i = Intent(ctx, ScGuard::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, ScGuard::class.java))
        }

        /** 根据一条使用事件推进前台包名：切走/停止时清掉，避免退回桌面后仍被当成还在使用。 */
        internal fun nextForeground(current: String, type: Int, pkg: String): String {
            return when (type) {
                android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND,
                android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED -> pkg
                android.app.usage.UsageEvents.Event.MOVE_TO_BACKGROUND,
                android.app.usage.UsageEvents.Event.ACTIVITY_STOPPED -> if (pkg == current) "" else current
                else -> current
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastTick = 0L
    private var lastPkg = ""
    /** 最近一次确认的前台包名（包含桌面/其他未管控应用），用于增量读取使用事件 */
    private var fgCache = ""
    private var fgQueryAt = 0L
    private var lastMinute = -1
    private var overlay: LockOverlay? = null
    private var ask: AskOverlay? = null
    private var currentBlock: Decision = Decision.allow()
    private var currentPkg = ""
    private var snoozePkg = ""
    private var snoozeAt = 0L

    /**
     * 回充余量：按毫秒×百分比累积，攒够 1 秒才写回额度。
     * 原实现每秒单独算一次 1000ms×50%/100000 = 0，整数除法把零头丢光，导致息屏/离开后额度永远不涨。
     */
    private val refillCarry = HashMap<String, Long>()

    /** 息屏起点：屏幕亮起时把还没被 tick 结算的息屏尾段补上（Doze 下定时器会被冻结） */
    private var offSince = 0L

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val now = System.currentTimeMillis()
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    offSince = now
                    lastTick = now
                }
                Intent.ACTION_SCREEN_ON -> {
                    val off = if (offSince > 0) now - offSince else 0L
                    offSince = 0
                    lastTick = now
                    if (off > 0) {
                        try {
                            ScStore.rollover(now)
                            refillRest(off, now)
                            expireLocks(now)
                            updateNotification(now)
                        } catch (e: Exception) {
                        }
                    }
                }
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            try {
                tick()
            } catch (e: Exception) {
            }
            handler.postDelayed(this, TICK)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ThemeKit.sync(this)
        ScStore.init(this)
        ScUsage.init(this)
        ScNotify.channels(this)
        instance = this
        try {
            ContextCompat.registerReceiver(
                this, screenReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (e: Exception) {
        }
        startForeground(ScNotify.ID_RUN, ScNotify.running(this, "监督运行中", "正在记录使用情况"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ScStore.init(this)
        val now = System.currentTimeMillis()
        lastTick = now
        if (!isInteractive()) offSince = now
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        try {
            unregisterReceiver(screenReceiver)
        } catch (e: Exception) {
        }
        ask?.hide()
        ask = null
        hideBlock()
        ScUsage.flush()
        instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------- 主循环 ----------------

    private fun tick() {
        val now = System.currentTimeMillis()
        ScStore.rollover(now)
        val prev = lastTick
        lastTick = now
        // 真实经过的毫秒数（息屏/Doze 时定时器会被延迟，不能按 1 秒一刀切，否则休息时长会被吃掉）
        val raw = (now - prev).coerceAtLeast(0)
        val dt = raw.coerceAtMost(3000)

        if (!isInteractive()) {
            // 息屏：不算连续使用，也不弹窗；静置时间按「离开回充」比例补回额度（任务额度 + 按应用额度都补）
            refillRest(raw, now)
            offSince = now
            ScStore.resetAskFlags("")
            expireLocks(now)
            updateNotification(now)
            return
        }

        val pkg = foregroundPackage()
        foreground = pkg
        if (pkg.isNotEmpty()) {
            currentPkg = pkg
        }
        val counting = pkg.isNotEmpty() && !ScApps.hardAllowed(this, pkg)

        if (counting) {
            ScUsage.add(pkg, dt / 1000)
            ScUsage.track(pkg, now)
            ScUsageSync.tick(this, now)
            countOpen(pkg, now)
            accumulate(pkg, dt / 1000, raw, now)
        } else {
            // 切到白名单/桌面等不受管控的界面：同样按离开时间回充
            if (pkg != lastPkg) lastPkg = pkg
            refillRest(raw, now)
            ScStore.resetAskFlags("")
        }

        expireLocks(now)
        if (counting) evaluate(pkg, now) else hideBlock()
        updateNotification(now)

        val minute = (now / 60_000).toInt()
        if (minute != lastMinute) {
            lastMinute = minute
            ScUsage.flush()
        }
    }

    private fun foregroundPackage(): String {
        try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as android.app.usage.UsageStatsManager
            val now = System.currentTimeMillis()
            val from = when {
                fgQueryAt <= 0L -> now - 24 * 60 * 60_000L
                now - fgQueryAt > 30 * 60_000L -> now - 24 * 60 * 60_000L
                else -> fgQueryAt - 10_000L
            }
            val events = usm.queryEvents(from, now)
            var pkg = fgCache
            val e = android.app.usage.UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                pkg = nextForeground(pkg, e.eventType, e.packageName ?: "")
            }
            fgCache = pkg
            fgQueryAt = now
            return pkg
        } catch (e: Exception) {
        }
        return fgCache
    }

    /** 打开次数：前台应用变化时记一次，只统计受管控的应用。 */
    private fun countOpen(pkg: String, now: Long) {
        if (pkg == lastPkg) return
        lastPkg = pkg
        // 换了应用：其它应用的「已询问」标记清掉，下次打开重新问时长
        ScStore.resetAskFlags(pkg)
        ScUsage.addOpen(pkg, now)
        val minute = ScTime.minute(now)
        val dow = ScTime.dow(now)
        ScStore.cfg.superviseTasks.filter { it.running(minute, dow) && it.hit(pkg) && it.hasMode() }
            .forEach { task ->
                val rt = ScStore.runtimeOf(task)
                ScStore.save(rt.copy(opens = rt.opens + 1))
            }
    }

    /**
     * 计时主逻辑：
     * - 在范围内的应用：累计当天时长，同时扣本次额度；额度扣完就锁一会儿。
     * - 不在范围（切走、回桌面、息屏）：按任务设定的比例把额度回充。
     */
    private fun accumulate(pkg: String, sec: Long, awayMs: Long, now: Long) {
        if (sec <= 0 && awayMs <= 0) return
        val minute = ScTime.minute(now)
        val dow = ScTime.dow(now)
        ScStore.cfg.superviseTasks.forEach { task ->
            var rt = ScStore.runtimeOf(task)
            val scoped = task.running(minute, dow) && task.hit(pkg) &&
                    !task.whitelist.contains(pkg) && !ScStore.cfg.whitelist.contains(pkg)
            val locked = rt.lockUntil > now
            val playing = scoped && !locked && sec > 0
            val quota = task.consecutiveMin * 60L

            var play = rt.playSec
            var balance = rt.balanceSec
            var lockUntil = rt.lockUntil
            var kind = rt.lockKind
            var justLocked = false

            if (playing) play += sec
            if (task.consecutiveOn) {
                if (playing) {
                    if (balance <= 0) balance = quota
                    balance -= sec
                    if (balance <= 0) {
                        balance = 0
                        lockUntil = now + task.lockMin * 60_000L
                        kind = LockKind.REST
                        justLocked = true
                    }
                } else if (!locked) {
                    // 切走/没用受管控应用时按离开时长回充；锁定休息期间不回充，到点统一给满
                    rt = refillTask(task, rt, awayMs, now)
                    balance = rt.balanceSec
                }
            }

            if (play != rt.playSec || balance != rt.balanceSec || lockUntil != rt.lockUntil || kind != rt.lockKind) {
                ScStore.save(rt.copy(playSec = play, balanceSec = balance, lockUntil = lockUntil, lockKind = kind))
            }
            if (justLocked) {
                alert(
                    "「" + task.name + "」该休息了",
                    "本次额度用完了，休息 " + ScTime.minutes(task.lockMin)
                )
            }
        }

        accumulatePerApp(pkg, sec, awayMs, now)
    }

    /** 息屏或停在白名单/桌面：所有任务额度和按应用额度都按静置时长回充。 */
    private fun refillRest(awayMs: Long, now: Long) {
        if (awayMs <= 0) return
        ScStore.cfg.superviseTasks.forEach { task ->
            if (task.consecutiveOn) {
                val rt = ScStore.runtimeOf(task)
                val next = refillTask(task, rt, awayMs, now)
                if (next.balanceSec != rt.balanceSec) ScStore.save(next)
            }
            if (task.perAppOn) {
                task.perApp.forEach app@{ (app, limit) ->
                    if (task.whitelist.contains(app) || ScStore.cfg.whitelist.contains(app)) return@app
                    val rt = ScStore.appRuntime(task.id, app)
                    val next = refillApp(task.id, app, limit.recoverPct, rt, awayMs, now)
                    if (next.balanceSec != rt.balanceSec) ScStore.saveApp(task.id, app, next)
                }
            }
        }
    }

    /** 任务级额度回充：毫秒级累积，攒够 1 秒再加，不会因整数除法把每秒零头吞掉。 */
    private fun refillTask(task: SuperviseTask, rt: TaskRuntime, awayMs: Long, now: Long): TaskRuntime {
        if (!task.consecutiveOn || rt.lockUntil > now) return rt
        val quota = task.consecutiveMin * 60L
        val key = "t" + task.id
        if (quota <= 0 || rt.balanceSec >= quota || task.recoverPct <= 0) {
            refillCarry.remove(key)
            return rt
        }
        val pct = task.recoverPct.coerceIn(0, 100)
        val acc = (refillCarry[key] ?: 0L) + awayMs * pct
        val gain = acc / 100_000L
        refillCarry[key] = acc % 100_000L
        if (gain <= 0) return rt
        return rt.copy(balanceSec = (rt.balanceSec + gain).coerceAtMost(quota))
    }

    /** 按应用额度回充：同上，锁定休息期间不回充，解锁后重新询问本次时长。 */
    private fun refillApp(taskId: Int, app: String, pct: Int, rt: ScStore.AppRuntime, awayMs: Long, now: Long): ScStore.AppRuntime {
        val key = "a" + taskId + "|" + app
        if (rt.lockUntil > now || rt.quotaSec <= 0 || rt.balanceSec >= rt.quotaSec || pct <= 0) {
            refillCarry.remove(key)
            return rt
        }
        val acc = (refillCarry[key] ?: 0L) + awayMs * pct.coerceIn(0, 100)
        val gain = acc / 100_000L
        refillCarry[key] = acc % 100_000L
        if (gain <= 0) return rt
        return rt.copy(balanceSec = (rt.balanceSec + gain).coerceAtMost(rt.quotaSec))
    }

    /**
     * 按应用额度：每次打开先问本次玩多久，玩的时候扣额度，离开按比例回充，扣完只锁这个应用。
     */
    private fun accumulatePerApp(pkg: String, sec: Long, awayMs: Long, now: Long) {
        val minute = ScTime.minute(now)
        val dow = ScTime.dow(now)
        ScStore.cfg.superviseTasks.forEach { task ->
            if (!task.perAppOn) return@forEach
            task.perApp.forEach app@{ (app, limit) ->
                if (!task.running(minute, dow)) return@app
                val whitelisted = task.whitelist.contains(app) || ScStore.cfg.whitelist.contains(app)
                val rt = ScStore.appRuntime(task.id, app)
                val playing = app == pkg && !whitelisted && rt.lockUntil <= now && rt.balanceSec > 0

                if (playing) {
                    val balance = rt.balanceSec - sec
                    if (Engine.shouldLockByPerApp(task, app, balance)) {
                        ScStore.saveApp(
                            task.id, app,
                            rt.copy(balanceSec = 0, lockUntil = now + limit.lockMin * 60_000L, asked = false)
                        )
                        alert(
                            "「" + ScApps.label(this, app) + "」该休息了",
                            "本次额度用完了，休息 " + ScTime.minutes(limit.lockMin)
                        )
                    } else {
                        ScStore.saveApp(task.id, app, rt.copy(balanceSec = balance))
                    }
                } else if (!whitelisted) {
                    // 没在用（切到别的应用）：按离开时长回充；锁定期间不回充，解锁后重新问时长
                    val next = refillApp(task.id, app, limit.recoverPct, rt, awayMs, now)
                    if (next.balanceSec != rt.balanceSec) ScStore.saveApp(task.id, app, next)
                }

                // 刚进入这个应用、这一轮还没问过额度 → 弹窗问本次玩多久
                if (app == pkg && !whitelisted && limit.askOnOpen && rt.lockUntil <= now &&
                    !rt.asked && rt.balanceSec <= 0
                ) {
                    askDuration(task, app, limit, now)
                }
            }
        }
    }

    /** 询问本次玩多久：选完开始扣额度，取消则退出应用、下次再问。 */
    private fun askDuration(task: SuperviseTask, pkg: String, limit: AppLimit, now: Long) {
        if (ask != null) return
        val label = ScApps.label(this, pkg)
        val overlay = AskOverlay(
            this, pkg, label, limit,
            onPick = { minutes ->
                ask = null
                ScStore.saveApp(
                    task.id, pkg,
                    ScStore.AppRuntime(
                        balanceSec = minutes * 60L,
                        quotaSec = minutes * 60L,
                        lockUntil = 0,
                        asked = true
                    )
                )
            },
            onCancel = {
                ask = null
                ScStore.saveApp(task.id, pkg, ScStore.appRuntime(task.id, pkg).copy(asked = true))
                goHome()
            }
        )
        ask = overlay
        overlay.show()
    }

    private fun expireLocks(now: Long) {
        ScStore.clearAppLocks(now)
        ScStore.cfg.superviseTasks.forEach { task ->
            val rt = ScStore.runtimeOf(task)
            if (rt.lockUntil in 1 until now) {
                // 休息结束：额度重新给满（与设置页「休息结束后额度重新给满」一致）
                val full = if (task.consecutiveOn) task.consecutiveMin * 60L else rt.balanceSec
                ScStore.save(rt.copy(lockUntil = 0, lockKind = LockKind.NONE, balanceSec = full))
            }
        }
    }

    // ---------------- 判定与锁定页 ----------------

    private fun evaluate(pkg: String, now: Long) {
        if (ScApps.hardAllowed(this, pkg)) {
            hideBlock()
            return
        }
        val decision = Engine.decide(ScStore.cfg, snapshot(pkg, now), pkg)
        if (!decision.blocked) {
            hideBlock()
            return
        }
        if (pkg == snoozePkg && now - snoozeAt < 4000) return
        currentBlock = decision
        currentPkg = pkg
        showBlock(decision, pkg, now)
    }

    private fun snapshot(pkg: String, now: Long): Snapshot {
        val minute = ScTime.minute(now)
        val dow = ScTime.dow(now)
        val tasks = ScStore.cfg.superviseTasks
            .filter { it.running(minute, dow) && it.hasMode() }
            .map { ScStore.runtimeOf(it) }
        val sleep = ScStore.cfg.sleepTasks.firstOrNull { it.running(minute, dow) }
        val appLock = ScStore.appLock(now, pkg)
        return Snapshot(
            now = now,
            minute = minute,
            dow = dow,
            pkg = pkg,
            exempt = ScApps.hardAllowed(this, pkg) || ScStore.cfg.whitelist.contains(pkg),
            tasks = tasks,
            sleep = sleep,
            appLockUntil = appLock?.first ?: 0,
            appLockDetail = appLock?.let {
                it.second.name + " · 「" + ScApps.label(this, pkg) + "」本次额度用完，休息 " +
                        ScTime.minutes(it.third.lockMin)
            } ?: ""
        )
    }

    private fun showBlock(d: Decision, pkg: String, now: Long) {
        val view = overlay
        if (view != null) {
            view.update(d, pkg, now)
            return
        }
        val v = LockOverlay(this, d, pkg, now) {
            snoozePkg = pkg
            snoozeAt = System.currentTimeMillis()
            hideBlock()
            goHome()
        }
        overlay = v
        v.show()
        buzz()
        d.reason?.let { reason ->
            if (reason != BlockReason.SUPERVISE_REST) {
                alert(reason.title, ScApps.label(this, pkg) + " 已锁定")
            }
        }
    }

    private fun goHome() {
        try {
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (e: Exception) {
        }
    }

    private fun hideBlock() {
        overlay?.let {
            it.hide()
            overlay = null
        }
        currentBlock = Decision.allow()
    }

    // ---------------- 通知 ----------------

    private fun updateNotification(now: Long) {
        if (!ScStore.cfg.notify) return
        val (title, text) = status(now)
        try {
            val nm = getSystemService(android.app.NotificationManager::class.java)
            nm?.notify(ScNotify.ID_RUN, ScNotify.running(this, title, text))
        } catch (e: Exception) {
        }
    }

    private fun status(now: Long): Pair<String, String> {
        val blocked = currentBlock
        if (blocked.blocked && blocked.until > now) {
            return "锁定中 · " + ScTime.countdown(blocked.until - now) to (blocked.reason?.title ?: "已锁定")
        }
        val minute = ScTime.minute(now)
        val dow = ScTime.dow(now)
        val sleep = ScStore.cfg.sleepTasks.firstOrNull { it.running(minute, dow) }
        if (sleep != null) {
            return "睡眠时段 · " + ScTime.countdown(sleep.until(now) - now) to (sleep.name + " " + sleep.range())
        }
        val rt = ScStore.displayRuntime(now)
        if (rt != null) {
            val text = ScText.of(rt, now, ScStore.cfg.ballMode().name)
            return "监督中 · " + rt.task.name to text
        }
        if (!ScStore.cfg.master) return "监督已暂停" to "点按进入应用开启"
        return "今日已用 " + ScTime.duration(ScUsage.totalSec()) to "打开 " + ScUsage.openTotal() + " 次"
    }

    private fun alert(title: String, text: String) {
        if (ScStore.cfg.notify) ScNotify.alert(this, title, text)
        buzz()
    }

    private fun buzz() {
        if (!ScStore.cfg.vibrate) return
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(android.os.VibrationEffect.createOneShot(160, 120))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(160)
            }
        } catch (e: Exception) {
        }
    }

    private fun isInteractive(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) pm.isInteractive else true
    }
}

/** 悬浮窗与通知栏共用的文案：剩余时间 / 剩余次数 / 今日已用。 */
object ScText {

    fun of(rt: TaskRuntime, now: Long, mode: String): String {
        val task: SuperviseTask = rt.task
        if (rt.lockUntil > now) return "锁机 " + ScTime.countdown(rt.lockUntil - now)
        return when (mode) {
            "TIMES" -> {
                if (task.timesOn) "剩 " + (task.timesLimit - rt.opens).coerceAtLeast(0) + " 次"
                else "已用 " + ScTime.duration(rt.playSec)
            }
            "USED" -> "今日 " + ScTime.duration(rt.playSec)
            else -> {
                var left = Long.MAX_VALUE
                if (task.consecutiveOn) {
                    left = minOf(left, if (rt.balanceSec > 0) rt.balanceSec else task.consecutiveMin * 60L)
                }
                if (task.totalOn) left = minOf(left, task.totalMin * 60L - rt.playSec)
                if (left == Long.MAX_VALUE) "已用 " + ScTime.duration(rt.playSec)
                else "剩 " + ScTime.duration(left.coerceAtLeast(0))
            }
        }
    }
}
