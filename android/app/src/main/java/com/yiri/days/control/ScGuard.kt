package com.yiri.days.control

import android.app.Service
import android.content.Context
import android.content.Intent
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
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastTick = 0L
    private var lastPkg = ""
    private var lastMinute = -1
    private var overlay: LockOverlay? = null
    private var ask: AskOverlay? = null
    private var currentBlock: Decision = Decision.allow()
    private var currentPkg = ""
    private var snoozePkg = ""
    private var snoozeAt = 0L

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
        ScStore.init(this)
        ScUsage.init(this)
        ScNotify.channels(this)
        instance = this
        startForeground(ScNotify.ID_RUN, ScNotify.running(this, "监督运行中", "正在记录使用情况"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ScStore.init(this)
        lastTick = System.currentTimeMillis()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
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
        val dt = (now - lastTick).coerceIn(0, 3000)
        lastTick = now

        if (!isInteractive()) {
            // 息屏时不算连续使用，也不弹窗
            ScStore.cfg.superviseTasks.forEach { task ->
                val rt = ScStore.runtimeOf(task)
                if (rt.balanceSec < task.consecutiveMin * 60L) {
                    val refilled = Engine.refill(rt.balanceSec, task.consecutiveMin * 60L, 1000, task.recoverPct, false)
                    if (refilled != rt.balanceSec) ScStore.save(rt.copy(balanceSec = refilled))
                }
            }
            ScStore.resetAskFlags("")
            expireLocks(now)
            updateNotification(now)
            return
        }

        val pkg = foregroundPackage()
        if (pkg.isNotEmpty()) {
            currentPkg = pkg
            foreground = pkg
        }
        val counting = pkg.isNotEmpty() && !ScApps.hardAllowed(this, pkg)

        if (counting) {
            ScUsage.add(pkg, dt / 1000)
            ScUsage.track(pkg, now)
            countOpen(pkg, now)
            accumulate(pkg, dt / 1000, now)
        } else {
            ScStore.cfg.superviseTasks.forEach { task ->
                val rt = ScStore.runtimeOf(task)
                if (rt.balanceSec < task.consecutiveMin * 60L) {
                    val refilled = Engine.refill(rt.balanceSec, task.consecutiveMin * 60L, 1000, task.recoverPct, false)
                    if (refilled != rt.balanceSec) ScStore.save(rt.copy(balanceSec = refilled))
                }
            }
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
            val events = usm.queryEvents(now - 60_000, now)
            var pkg = ""
            var ts = 0L
            val e = android.app.usage.UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                val type = e.eventType
                if (type == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND ||
                    type == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED
                ) {
                    if (e.timeStamp >= ts) {
                        ts = e.timeStamp
                        pkg = e.packageName ?: ""
                    }
                }
            }
            if (pkg.isNotEmpty()) return pkg
        } catch (e: Exception) {
        }
        return lastPkg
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
    private fun accumulate(pkg: String, sec: Long, now: Long) {
        if (sec <= 0) return
        val minute = ScTime.minute(now)
        val dow = ScTime.dow(now)
        ScStore.cfg.superviseTasks.forEach { task ->
            val rt = ScStore.runtimeOf(task)
            val scoped = task.running(minute, dow) && task.hit(pkg) &&
                    !task.whitelist.contains(pkg) && !ScStore.cfg.whitelist.contains(pkg)
            val locked = rt.lockUntil > now
            val playing = scoped && !locked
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
                } else {
                    balance = Engine.refill(balance, quota, sec * 1000, task.recoverPct, false)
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

        accumulatePerApp(pkg, sec, now)
    }

    /**
     * 按应用额度：每次打开先问本次玩多久，玩的时候扣额度，离开按比例回充，扣完只锁这个应用。
     */
    private fun accumulatePerApp(pkg: String, sec: Long, now: Long) {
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
                } else if (rt.balanceSec < rt.quotaSec && !whitelisted) {
                    // 没在用：按比例回充（息屏也算休息）
                    val refilled = Engine.refill(rt.balanceSec, rt.quotaSec, sec * 1000, limit.recoverPct, false)
                    if (refilled != rt.balanceSec) ScStore.saveApp(task.id, app, rt.copy(balanceSec = refilled))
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
            if (rt.lockUntil in 1 until now) ScStore.clearLock(task)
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
