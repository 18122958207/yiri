package com.yiri.days

import android.graphics.Rect

/**
 * 拖动时右侧浮出的投放框：删除 / 复制 / 待办。
 * 用屏幕绝对坐标判定，时间轴色块和待办行共用同一套。
 */
class DropZone(val kind: Int, val rect: Rect)

object DropKind {
    const val NONE = 0
    const val DELETE = 1
    const val COPY = 2
    const val PENDING = 3
    /** 分级任务拖动专用：取消，不安排也不进待办 */
    const val CANCEL = 4
    /** 待办页：拖到「今日待办」卡片上 → 把这条自由待办挪进今日待办 */
    const val TODAY_TODO = 5
    /** 待办页：拖到「自由」卡片上 → 把这条今日待办挪回自由区 */
    const val FREE_TODO = 6
}
