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
    val backdated: Int = 0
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
