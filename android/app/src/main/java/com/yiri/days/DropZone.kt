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
}
