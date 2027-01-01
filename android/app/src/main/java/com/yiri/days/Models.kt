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
    val treeRoot: Int = 0
)

data class Session(
    val id: Long,
    val taskId: Long,
    val title: String,
    val startMs: Long,
    val endMs: Long?,
    val pausedMs: Long
)

data class Rec(
    val id: Long,
    val kind: String,
    val taskId: Long,
    val title: String,
    val ts: Long,
    val detail: String?
)
