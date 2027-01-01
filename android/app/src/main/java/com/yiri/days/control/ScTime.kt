package com.yiri.days.control

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 时间工具：分钟、星期、窗口判断、格式化。 */
object ScTime {

    const val DAY = 24L * 3600 * 1000
    val WEEK = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    fun dayStart(ts: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    fun minute(ts: Long): Int {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
    }

    fun hour(ts: Long): Int {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        return c.get(Calendar.HOUR_OF_DAY)
    }

    /** 0 = 周一，6 = 周日 */
    fun dow(ts: Long): Int {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        return (c.get(Calendar.DAY_OF_WEEK) + 5) % 7
    }

    fun dayKey(ts: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ts))

    fun today(): String = dayKey(System.currentTimeMillis())

    fun inWindow(minute: Int, start: Int, end: Int): Boolean = when {
        start == end -> false
        start < end -> minute in start until end
        else -> minute >= start || minute < end
    }

    fun clock(minute: Int): String =
        String.format(Locale.US, "%02d:%02d", (minute / 60) % 24, minute % 60)

    fun clock(ts: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(ts))

    fun duration(sec: Long): String {
        if (sec <= 0) return "0分钟"
        val m = sec / 60
        return when {
            m < 60 -> m.toString() + "分钟"
            m % 60 == 0L -> (m / 60).toString() + "小时"
            else -> (m / 60).toString() + "小时" + (m % 60) + "分"
        }
    }

    fun minutes(min: Int): String = when {
        min <= 0 -> "不限"
        min < 60 -> min.toString() + "分钟"
        min % 60 == 0 -> (min / 60).toString() + "小时"
        else -> (min / 60).toString() + "小时" + (min % 60) + "分"
    }

    fun countdown(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun dayLabel(ts: Long): String = SimpleDateFormat("M月d日", Locale.CHINA).format(Date(ts))

    fun shortDay(ts: Long): String = SimpleDateFormat("MM/dd", Locale.US).format(Date(ts))

    fun weekName(ts: Long): String = WEEK[dow(ts)]

    /** 从某天往前/后偏移 n 天的零点 */
    fun shiftDay(ts: Long, n: Int): Long = dayStart(ts) + n * DAY
}
