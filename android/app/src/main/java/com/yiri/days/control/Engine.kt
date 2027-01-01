package com.yiri.days.control

/**
 * 规则引擎：给定配置与快照，决定当前应用能不能用、为什么不能用、锁到什么时候。
 * 纯 Kotlin，不碰 Android，方便单元测试。
 *
 * 优先级：
 * 1 总开关 → 2 白名单与系统必备 → 3 睡眠任务 → 4 按应用锁定 → 5 监督任务锁定（连续/累计/次数）
 */
object Engine {

    fun decide(cfg: Config, s: Snapshot, pkg: String): Decision {
        if (!cfg.master) return Decision.allow()
        if (s.exempt) return Decision.allow()
        if (cfg.whitelist.contains(pkg)) return Decision.allow()

        // 睡眠任务：整台手机只留白名单
        s.sleep?.let { t ->
            return Decision(
                blocked = true,
                reason = BlockReason.SLEEP,
                until = t.until(s.now),
                detail = t.name + " " + t.range(),
                taskId = t.id
            )
        }

        // 按应用限制：只锁这一个应用，优先于任务级限制展示
        var result = if (s.appLockUntil > s.now) {
            Decision(
                blocked = true,
                reason = BlockReason.SUPERVISE_REST,
                until = s.appLockUntil,
                detail = s.appLockDetail
            )
        } else {
            Decision.allow()
        }

        // 逐条监督任务，把所有命中的拦截都算出来，取解除时间最晚的一条
        s.tasks.forEach { rt ->
            val task = rt.task
            if (!task.hit(pkg) || !task.hasMode()) return@forEach

            // 连续玩机锁机：正在休息
            if (rt.lockUntil > s.now) {
                val d = Decision(
                    blocked = true,
                    reason = when (rt.lockKind) {
                        LockKind.TOTAL -> BlockReason.SUPERVISE_TOTAL
                        LockKind.TIMES -> BlockReason.SUPERVISE_TIMES
                        else -> BlockReason.SUPERVISE_REST
                    },
                    until = rt.lockUntil,
                    detail = task.name + " · " + lockDetail(rt, s.now),
                    taskId = task.id
                )
                if (!result.blocked || d.until > result.until) result = d
            }

            // 累计玩机额度用尽 → 锁到当天结束
            if (task.totalOn && rt.playSec >= task.totalMin * 60L) {
                val d = Decision(
                    blocked = true,
                    reason = BlockReason.SUPERVISE_TOTAL,
                    until = ScTime.dayStart(s.now) + ScTime.DAY,
                    detail = task.name + " · 已玩 " + ScTime.duration(rt.playSec) + " / 额度 " + ScTime.minutes(task.totalMin),
                    taskId = task.id
                )
                if (!result.blocked || d.until > result.until) result = d
            }

            // 使用次数用尽 → 锁到当天结束
            if (task.timesOn && rt.opens >= task.timesLimit) {
                val d = Decision(
                    blocked = true,
                    reason = BlockReason.SUPERVISE_TIMES,
                    until = ScTime.dayStart(s.now) + ScTime.DAY,
                    detail = task.name + " · 已打开 " + rt.opens + " 次 / 上限 " + task.timesLimit + " 次",
                    taskId = task.id
                )
                if (!result.blocked || d.until > result.until) result = d
            }
        }
        return result
    }

    private fun lockDetail(rt: TaskRuntime, now: Long): String = when (rt.lockKind) {
        LockKind.TOTAL -> "今日额度用完，明天再玩"
        LockKind.TIMES -> "今日次数用完，明天再玩"
        else -> "连续玩机 " + ScTime.minutes(rt.task.consecutiveMin) + "，休息 " + ScTime.countdown(rt.lockUntil - now)
    }

    /**
     * 额度是不是已经用完。ScGuard 每次采样扣完余额后调用，返回 true 时由调用方写入锁定状态。
     */
    fun shouldLockByConsecutive(task: SuperviseTask, balanceSec: Long): Boolean =
        task.consecutiveOn && balanceSec <= 0

    /**
     * 按应用限制：这个应用本次选的额度是不是已经用完。
     */
    fun shouldLockByPerApp(task: SuperviseTask, pkg: String, balanceSec: Long): Boolean {
        if (task.perAppLimit(pkg) == null) return false
        return balanceSec <= 0
    }

    /**
     * 离开应用时额度回充：按已离开的毫秒数乘比例，最多补到本次额度。
     */
    fun refill(balanceSec: Long, quotaSec: Long, awayMs: Long, pct: Int, playing: Boolean): Long {
        if (quotaSec <= 0) return balanceSec
        if (playing) return balanceSec
        if (balanceSec >= quotaSec) return quotaSec
        val gain = awayMs * pct.coerceIn(0, 100) / 100000
        return (balanceSec + gain).coerceAtMost(quotaSec)
    }
}
