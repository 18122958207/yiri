package com.yiri.days.control

import android.content.Context

/**
 * 屏幕控制在「一日」悬浮窗里的那一行。
 * 原来自律锁的独立悬浮球（剩余额度 / 锁定倒计时 / 睡眠时段 / 今日已用）并到这里：
 * 不再单独弹窗，由一日的悬浮窗统一显示；这里只负责算文案和状态。
 */
object ScFloat {

    data class Line(val text: String, val alert: Boolean)

    /** 当前该显示的一行；null 表示这一刻不显示（总开关关、被临时隐藏、或只显示生效任务但没有生效任务）。 */
    fun status(ctx: Context, now: Long): Line? {
        ScStore.init(ctx)
        ScUsage.init(ctx)
        val cfg = ScStore.cfg
        if (!cfg.master || !cfg.ball) return null
        if (now < cfg.ballHideUntil) return null

        perAppLine(ctx, now)?.let { return it }

        val minute = ScTime.minute(now)
        val dow = ScTime.dow(now)
        val sleep = cfg.sleepTasks.firstOrNull { it.running(minute, dow) }
        if (sleep != null) {
            return Line("睡眠 " + mins(sleep.until(now) - now), true)
        }

        val rt = ScStore.displayRuntime(now)
        if (rt == null) {
            if (cfg.ballOnlyActive) return null
            return Line("今日已用 " + ScTime.duration(ScUsage.totalSec()), false)
        }
        val locked = rt.lockUntil > now
        if (locked) return Line("锁机 " + mins(rt.lockUntil - now), true)
        return when (cfg.ballMode().name) {
            "TIMES" -> {
                val task = rt.task
                if (task.timesOn) Line("可用 " + (task.timesLimit - rt.opens).coerceAtLeast(0) + "次", false)
                else Line("今日已用 " + ScTime.duration(rt.playSec), false)
            }
            "USED" -> Line("今日已用 " + ScTime.duration(rt.playSec), false)
            else -> {
                var left = Long.MAX_VALUE
                if (rt.task.consecutiveOn) {
                    left = minOf(left, if (rt.balanceSec > 0) rt.balanceSec else rt.task.consecutiveMin * 60L)
                }
                if (rt.task.totalOn) left = minOf(left, rt.task.totalMin * 60L - rt.playSec)
                if (left == Long.MAX_VALUE) Line("今日已用 " + ScTime.duration(rt.playSec), false)
                else Line("可用 " + mins(left * 1000), false)
            }
        }
    }

    /** 毫秒 → 「N分钟」（向上取整，至少 1 分钟） */
    private fun mins(ms: Long): String {
        val m = ((ms.coerceAtLeast(0) + 59_999) / 60_000).coerceAtLeast(1)
        return m.toString() + "分钟"
    }

    /** 当前应用若开了「每次打开先选时长」，优先显示它的余额 */
    private fun perAppLine(ctx: Context, now: Long): Line? {
        val pkg = ScGuard.foreground
        if (pkg.isEmpty()) return null
        val cfg = ScStore.cfg
        cfg.superviseTasks.forEach { task ->
            if (!task.perAppOn) return@forEach
            if (task.whitelist.contains(pkg) || cfg.whitelist.contains(pkg)) return@forEach
            task.perApp[pkg] ?: return@forEach
            val rt = ScStore.appRuntime(task.id, pkg)
            val name = ScApps.label(ctx, pkg)
            if (rt.lockUntil > now) return Line("「" + name + "」锁机 " + mins(rt.lockUntil - now), true)
            if (rt.balanceSec <= 0) return null
            return Line("「" + name + "」可用 " + mins(rt.balanceSec * 1000), rt.balanceSec <= 60)
        }
        return null
    }

    /** 长按悬浮窗里那一行时给出的隐藏选项 */
    fun hideLabels(): Array<String> = arrayOf("隐藏 15 分钟", "隐藏 30 分钟", "隐藏 1 小时", "隐藏到今天结束", "立即恢复显示")

    fun hide(index: Int) {
        val now = System.currentTimeMillis()
        ScStore.cfg.ballHideUntil = when (index) {
            0 -> now + 15 * 60_000L
            1 -> now + 30 * 60_000L
            2 -> now + 60 * 60_000L
            3 -> ScTime.dayStart(now) + ScTime.DAY
            else -> 0
        }
        ScStore.saveConfig()
    }

    fun hiddenLabel(): String =
        if (ScStore.cfg.ballHideUntil > System.currentTimeMillis())
            "已隐藏到 " + ScTime.clock(ScStore.cfg.ballHideUntil)
        else "未隐藏"

    /** 一日设置页里「屏幕控制」那一行的摘要 */
    fun summary(ctx: Context): String {
        ScStore.init(ctx)
        val cfg = ScStore.cfg
        if (!cfg.master) return "已关闭"
        val now = System.currentTimeMillis()
        val minute = ScTime.minute(now)
        val dow = ScTime.dow(now)
        val sleep = cfg.sleepTasks.firstOrNull { it.running(minute, dow) }
        if (sleep != null) return "睡眠时段 · " + sleep.name
        val rt = ScStore.displayRuntime(now)
        if (rt != null && rt.lockUntil > now) return "锁定中 · " + rt.task.name
        val running = cfg.superviseTasks.count { it.running(minute, dow) && it.hasMode() }
        return if (running > 0) "运行中 · " + running + " 条任务生效"
        else "运行中"
    }
}
