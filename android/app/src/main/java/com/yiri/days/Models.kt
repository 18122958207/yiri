package com.yiri.days

data class Task(
    val id: Long,
    val title: String,
    val note: String?,
    val prio: Int,
    val startMs: Long?,
    val durMin: Int,
    val done: Boolean,
    val doneAt: Long?,
    /** 本体任务的「标记」：右滑标记/取消，不写入完成时间与一日时间轴，也不产生完成记录 */
    val marked: Boolean = false,
    val createdMs: Long,
    /** 1 = 逾期自动生成的红色待办 */
    val flag: Int = 0,
    /** 由哪个任务的逾期生成而来，0 表示不是派生项 */
    val srcId: Long = 0,
    /** 1 = 逾期后已经重新安排过（只在时间轴上标「逾期·已重排」，不再生成红色待办） */
    val resched: Int = 0,
    /** 1 = 事后补排（排到一个已经过完的时段），不按逾期处理 */
    val backdated: Int = 0,
    /** 分级任务的父任务 id，0 = 根任务 */
    val parentId: Long = 0,
    /** 1 = 会出现在待办区；0 = 只在分级页（还没拖进待办） */
    val inTodo: Int = 1,
    /** 1 = 在分级页创建的大任务（分级页只显示这类根） */
    val treeRoot: Int = 0,
    /** 1 = 本体任务（住在任务页），0 = 待办/时间轴上的实例 */
    val isBody: Int = 0,
    /** 实例的来源本体 id，0 = 自建（没有本体） */
    val originId: Long = 0,
    /** 本体象限：1 分级 2 周期 3 临时 4 紧急 */
    val quad: Int = 3,
    /** 周期：0 无 1 每天 2 每周 3 每 N 天 */
    val cycle: Int = 0,
    /** 每周的星期，逗号分隔：1=周一 … 7=周日 */
    val cycleDays: String? = null,
    val cycleN: Int = 1,
    /** 本体固定时间点（当天分钟数），-1 = 没设 */
    val bodyTime: Int = -1,
    /** 实例属于哪一天（day start ms） */
    val forDay: Long = 0,
    /** 周期任务本体：最近一次完成的时刻 */
    val lastDoneMs: Long = 0,
    /** 标签（如「数学」），用于按分类看已安排的任务，null/空 = 未分类 */
    val tag: String? = null,
    /** 由哪条备忘录的事项生成，0 = 不是来自备忘 */
    val memoId: Long = 0,
    /** 同一父任务下的排序号（小的在前），拖动排序时整体重写 */
    val ord: Int = 0,
    /** 周期实例的去处：0 跟着 bodyTime（有时间轴就落时间轴），1 今日待办，2 自由待办 */
    val cycInto: Int = 0
)

/** 备忘录：正文一行 = 一个「事项」，可拖到待办区变成任务 */
data class Memo(
    val id: Long,
    val title: String,
    val body: String,
    val createdMs: Long,
    val updatedMs: Long,
    val uuid: String? = null
) {
    /** 正文里所有非空行 */
    fun items(): List<String> = body
        .replace("\r\n", "\n")
        .replace("\\n", "\n")   // 兼容从别处粘进来、带字面 \n 的文本
        .split("\n").map { it.trim() }.filter { it.isNotEmpty() }
}

/** 笔记：标题 + 正文 + 若干附件（图片 / 文件） */
data class Note(
    val id: Long,
    val title: String,
    val body: String,
    val createdMs: Long,
    val updatedMs: Long,
    val uuid: String? = null,
    /** 附件条数，列表里显示用 */
    val fileCount: Int = 0
)

/** 笔记的一个附件：二进制在 filesDir/notes/<uuid>，这里只有元信息 */
data class NoteFile(
    val id: Long,
    val uuid: String,
    val noteUuid: String,
    val name: String,
    val mime: String,
    val size: Long,
    val createdMs: Long,
    val updatedMs: Long
) {
    val isImage: Boolean get() = mime.startsWith("image/")
}

data class Session(
    val id: Long,
    val taskId: Long,
    val title: String,
    val startMs: Long,
    val endMs: Long?,
    val pausedMs: Long,
    /** >0 表示这条计时正暂停在这一刻 */
    val pausedAt: Long = 0L
) {
    /** 到 now 为止的净计时（不含暂停时间） */
    fun elapsed(now: Long = System.currentTimeMillis()): Long {
        // 暂停中就把读数停在暂停那一刻，避免暂停后时长还在涨
        val stop = endMs ?: (if (pausedAt > 0L) pausedAt else now)
        val raw = (stop - startMs) - pausedMs
        return raw.coerceAtLeast(0L)
    }

    val running: Boolean get() = endMs == null
}

data class Rec(
    val id: Long,
    val kind: String,
    val taskId: Long,
    val title: String,
    val ts: Long,
    val detail: String?
)
