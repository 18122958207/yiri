package com.yiri.days.control

/**
 * 数据模型：只有监督任务、睡眠任务、白名单和悬浮窗设置。
 * 所有页面与服务都围绕这里的结构工作，序列化统一放在 ScStore。
 */

/** 拦截原因：既是判定结果，也是拦截页与通知的文案来源。 */
enum class BlockReason(val title: String, val hint: String) {
    SUPERVISE_REST("连续玩机到时间了", "先歇一会儿，锁机结束会自动放开"),
    SUPERVISE_TOTAL("今日玩机时间用完了", "这条监督任务的额度已经用完，明天再来"),
    SUPERVISE_TIMES("今日使用次数用完了", "打开次数到了上限，明天再来"),
    SLEEP("现在是睡眠时段", "手机该休息了，白名单之外都不能用")
}

/** 一次锁定的类型，决定锁到什么时候。 */
enum class LockKind { NONE, REST, TOTAL, TIMES, SLEEP }

/**
 * 单个应用的「本次额度」限制。
 *
 * 每次打开这个应用先问「这次玩多久」（上限 [maxMin]），玩的时候额度一直在减少；
 * 退出应用后按 [recoverPct] 的比例把额度回充（例如 50% 就是休息 2 分钟涨回 1 分钟）。
 * 额度耗尽就锁 [lockMin] 分钟，锁完下次打开重新问。
 */
data class AppLimit(
    /** 单次最多能选多少分钟 */
    var maxMin: Int = 30,
    /** 额度耗尽后锁多久 */
    var lockMin: Int = 5,
    /** 离开应用后额度回充比例（0–100） */
    var recoverPct: Int = 50,
    /** 每次打开是否询问本次时长 */
    var askOnOpen: Boolean = true
) {
    fun text() = "单次≤" + ScTime.minutes(maxMin) + " · 休息 " + ScTime.minutes(lockMin) + " · 回充 " + recoverPct + "%"
}

/**
 * 一条监督任务。
 *
 * 三种限制可以单独开，也可以任意混合：
 * - 连续玩机 [consecutiveMin] 分钟后锁 [lockMin] 分钟（锁完继续计时，循环）
 * - 当天累计玩机 [totalMin] 分钟后锁到当天结束
 * - 当天使用次数到 [timesLimit] 次后锁到当天结束
 */
data class SuperviseTask(
    var id: Int = 1,
    var name: String = "监督",
    var enabled: Boolean = false,
    /** 周几生效，位掩码，0 = 周一 */
    var days: Int = EVERY_DAY,
    /** 生效时段（分钟） */
    var startMin: Int = 8 * 60,
    var endMin: Int = 23 * 60,
    /** 管控范围：空表示除白名单外全部应用 */
    var targets: MutableSet<String> = mutableSetOf(),
    /** 单次额度：玩的时候扣时间，离开按比例回充，扣完锁一会儿 */
    var consecutiveOn: Boolean = true,
    var consecutiveMin: Int = 15,
    var lockMin: Int = 5,
    /** 离开后额度回充比例（0–100） */
    var recoverPct: Int = 50,
    /** 当天累计玩机额度 */
    var totalOn: Boolean = false,
    var totalMin: Int = 120,
    /** 当天使用次数 */
    var timesOn: Boolean = false,
    var timesLimit: Int = 10,
    /** 任务自己的白名单，与全局白名单一起放行 */
    var whitelist: MutableSet<String> = mutableSetOf(),
    /** 按应用分别限制：每个应用自己的「本次连玩 + 锁机」 */
    var perAppOn: Boolean = false,
    var perApp: MutableMap<String, AppLimit> = mutableMapOf()
) {
    fun onDay(dow: Int) = (days shr dow) and 1 == 1

    fun running(minute: Int, dow: Int) =
        enabled && onDay(dow) && ScTime.inWindow(minute, startMin, endMin)

    fun range() = ScTime.clock(startMin) + "–" + ScTime.clock(endMin)

    fun daysText(): String = when (days) {
        EVERY_DAY -> "每天"
        WORKDAY -> "工作日"
        WEEKEND -> "周末"
        else -> (0..6).filter { onDay(it) }.joinToString(" ") { ScTime.WEEK[it] }
    }

    /** 空 = 除白名单外全部 */
    fun allApps() = targets.isEmpty()

    fun scopeText(): String = if (allApps()) "除白名单外全部应用" else targets.size.toString() + " 个指定应用"

    fun hit(pkg: String): Boolean = allApps() || targets.contains(pkg)

    fun modesText(): String {
        val list = ArrayList<String>()
        if (consecutiveOn) list.add("单次 " + ScTime.minutes(consecutiveMin) + " 休 " + ScTime.minutes(lockMin) + " 回充 " + recoverPct + "%")
        if (totalOn) list.add("累计 " + ScTime.minutes(totalMin) + " 锁到明天")
        if (timesOn) list.add("用 " + timesLimit + " 次锁到明天")
        if (perAppOn && perApp.isNotEmpty()) list.add("按应用 " + perApp.size + " 个每次先选时长")
        return if (list.isEmpty()) "没有开启限制" else list.joinToString(" + ")
    }

    fun hasMode() = consecutiveOn || totalOn || timesOn || (perAppOn && perApp.isNotEmpty())

    /** 该应用是否有单独的「本次额度」限制 */
    fun perAppLimit(pkg: String): AppLimit? = if (perAppOn) perApp[pkg] else null

    fun perAppText(): String {
        if (!perAppOn) return "未开启"
        if (perApp.isEmpty()) return "还没添加应用"
        return perApp.size.toString() + " 个应用各自设置"
    }

    companion object {
        const val EVERY_DAY = 0b1111111
        const val WORKDAY = 0b0011111
        const val WEEKEND = 0b1100000
    }
}

/** 睡眠任务：进入时段就锁机，醒来自动解除。 */
data class SleepTask(
    var id: Int = 1,
    var name: String = "睡眠",
    var enabled: Boolean = true,
    var days: Int = SuperviseTask.EVERY_DAY,
    var startMin: Int = 23 * 60,
    var endMin: Int = 7 * 60
) {
    fun onDay(dow: Int) = (days shr dow) and 1 == 1

    fun running(minute: Int, dow: Int) =
        enabled && onDay(dow) && ScTime.inWindow(minute, startMin, endMin)

    fun range() = ScTime.clock(startMin) + "–" + ScTime.clock(endMin)

    fun daysText(): String = when (days) {
        SuperviseTask.EVERY_DAY -> "每天"
        SuperviseTask.WORKDAY -> "工作日"
        SuperviseTask.WEEKEND -> "周末"
        else -> (0..6).filter { onDay(it) }.joinToString(" ") { ScTime.WEEK[it] }
    }

    fun hours(): String {
        val mins = if (startMin <= endMin) endMin - startMin else 1440 - startMin + endMin
        return (mins / 60).toString() + " 小时" + (if (mins % 60 > 0) (mins % 60).toString() + " 分" else "")
    }

    /** 本次睡眠结束的时间戳 */
    fun until(now: Long): Long {
        var end = ScTime.dayStart(now) + endMin * 60_000L
        if (end <= now) end += ScTime.DAY
        return end
    }
}

/** 悬浮窗显示什么。 */
enum class BallMode(val label: String) {
    TIME("剩余玩机时间"),
    TIMES("剩余使用次数"),
    USED("今日已用时间")
}

/** 悬浮窗长什么样。 */
enum class BallStyle(val label: String) {
    BAR("完整条（文字）"),
    DOT("小圆点（数字）")
}

/** 全部配置。 */
data class Config(
    var master: Boolean = false,
    /** 全局白名单：任何规则下都放行 */
    var whitelist: MutableSet<String> = mutableSetOf(),
    var superviseTasks: MutableList<SuperviseTask> = mutableListOf(),
    var sleepTasks: MutableList<SleepTask> = mutableListOf(),
    var ball: Boolean = true,
    var ballMode: String = BallMode.TIME.name,
    /** BAR / DOT */
    var ballStyle: String = BallStyle.BAR.name,
    /** 透明度，10–100 */
    var ballAlpha: Int = 90,
    /** 尺寸档位：0 小 / 1 中 / 2 大 */
    var ballSize: Int = 1,
    /** 松手后贴到屏幕边缘 */
    var ballSnap: Boolean = true,
    /** 只有任务生效或锁定时才显示 */
    var ballOnlyActive: Boolean = false,
    /** 暂时隐藏到这个时刻（0 = 不隐藏） */
    var ballHideUntil: Long = 0,
    var ballY: Int = 260,
    var notify: Boolean = true,
    var vibrate: Boolean = true,
    /** 使用时间：true = 全设备共用（汇总/时间轴合并同步来的其它设备），false = 仅该设备 */
    var usageShared: Boolean = true
) {
    fun nextTaskId() = ((superviseTasks.maxOfOrNull { it.id } ?: 0)
        .coerceAtLeast(sleepTasks.maxOfOrNull { it.id } ?: 0)) + 1

    fun ballMode(): BallMode = BallMode.values().firstOrNull { it.name == ballMode } ?: BallMode.TIME

    fun ballStyle(): BallStyle = BallStyle.values().firstOrNull { it.name == ballStyle } ?: BallStyle.BAR

    fun ballVisible(now: Long) = ball && now >= ballHideUntil
}

/**
 * 判定快照：引擎不依赖 Android，方便单测。
 */
data class Snapshot(
    val now: Long,
    val minute: Int,
    val dow: Int,
    val pkg: String,
    /** 白名单 / 系统必备应用，直接放行 */
    val exempt: Boolean = false,
    /** 正在生效的监督任务状态 */
    val tasks: List<TaskRuntime> = emptyList(),
    /** 正在生效的睡眠任务 */
    val sleep: SleepTask? = null,
    /** 当前应用被「按应用限制」锁定的截止时间，0 表示没锁 */
    val appLockUntil: Long = 0,
    val appLockDetail: String = ""
)

/** 一条监督任务在当下的运行状态。 */
data class TaskRuntime(
    val task: SuperviseTask,
    val playSec: Long = 0,
    /** 本次还能玩多少秒：玩的时候减少，离开按比例回充，0 表示额度用完 */
    val balanceSec: Long = 0,
    val opens: Int = 0,
    val lockUntil: Long = 0,
    val lockKind: LockKind = LockKind.NONE
)

/** 判定结果。 */
data class Decision(
    val blocked: Boolean,
    val reason: BlockReason? = null,
    val until: Long = 0,
    val detail: String = "",
    val taskId: Int = 0
) {
    companion object {
        fun allow() = Decision(false)
    }
}

/** 应用展示数据。 */
data class AppInfo(
    val pkg: String,
    val label: String,
    val system: Boolean = false
)
