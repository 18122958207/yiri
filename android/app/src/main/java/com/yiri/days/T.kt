package com.yiri.days

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object T {
    val zone: ZoneId = ZoneId.systemDefault()
    const val DAY: Long = 24L * 60 * 60 * 1000

    /** 一天从几点开始（设置里改，0 点 = 自然日） */
    var startHour: Int = 0

    fun dateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    fun dayStart(ms: Long): Long {
        val z = Instant.ofEpochMilli(ms).atZone(zone)
        val d = if (z.hour < startHour) z.toLocalDate().minusDays(1) else z.toLocalDate()
        return dayStartOf(d)
    }

    fun addDays(dayStartMs: Long, delta: Long): Long =
        dayStartOf(dateOf(dayStartMs).plusDays(delta))

    fun dayStartOf(d: LocalDate): Long =
        d.atTime(startHour, 0).atZone(zone).toInstant().toEpochMilli()

    /** 距离这一天开始过了多少分钟（0 点起算时为自然时间） */
    fun minutesOf(ms: Long): Int {
        val mins = ((ms - dayStart(ms)) / 60000L).toInt()
        return mins.coerceIn(0, 1439)
    }

    /**
     * 钟点（09:00 这种）→ 当天内部的分钟（从「一天的起始时间」算起）。
     * 起始时间是 04:00 时，09:00 的分钟是 300 而不是 540。
     */
    fun minOfClock(hour: Int, min: Int = 0): Int {
        val m = (hour * 60 + min - startHour * 60) % 1440
        return if (m < 0) m + 1440 else m
    }

    /** 当天内部分钟 → 钟点分钟（0..1439），方便显示 */
    fun clockOfMin(minute: Int): Int = (minute + startHour * 60) % 1440

    fun at(dayStartMs: Long, minute: Int): Long {
        val m = minute.coerceIn(0, 1439)
        return dayStartMs + m * 60000L
    }

    fun fmtTime(ms: Long): String =
        Instant.ofEpochMilli(ms).atZone(zone).toLocalTime()
            .format(DateTimeFormatter.ofPattern("HH:mm"))

    fun fmtDate(ms: Long): String {
        val d = dateOf(ms)
        val w = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[d.dayOfWeek.value - 1]
        return "${d.monthValue}月${d.dayOfMonth}日 $w"
    }

    fun fmtDateOnly(ms: Long): String {
        val d = dateOf(ms)
        return "${d.monthValue}月${d.dayOfMonth}日"
    }

    fun fmtDur(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    }

    /** 精确到秒的时长文案：「45 秒」「12 分 05 秒」「1 小时 05 分 30 秒」 */
    fun fmtDurCn(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return when {
            h > 0 -> "$h 小时 " + String.format(Locale.US, "%02d 分 %02d 秒", m, s)
            m > 0 -> String.format(Locale.US, "%d 分 %02d 秒", m, s)
            else -> "$s 秒"
        }
    }

    fun fmtMinutes(min: Int): String =
        if (min >= 60) "${min / 60}小时" + (if (min % 60 > 0) "${min % 60}分" else "")
        else "${min}分钟"

    fun isToday(ms: Long): Boolean = dayStart(ms) == dayStart(System.currentTimeMillis())

    fun weekday(ms: Long): String {
        val d = dateOf(ms)
        return arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[d.dayOfWeek.value - 1]
    }

    fun relativeDay(ms: Long): String {
        val diff = (dayStart(ms) - dayStart(System.currentTimeMillis())) / DAY
        return when (diff) {
            0L -> "今天"
            1L -> "明天"
            -1L -> "昨天"
            else -> if (diff > 0) "第 ${diff + 1} 天" else "${-diff} 天前"
        }
    }

    fun uuid(): String = java.util.UUID.randomUUID().toString()
}
