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

    fun dateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    fun dayStart(ms: Long): Long = dateOf(ms).atStartOfDay(zone).toInstant().toEpochMilli()

    fun addDays(dayStartMs: Long, delta: Long): Long =
        dayStartOf(dateOf(dayStartMs).plusDays(delta))

    fun dayStartOf(d: LocalDate): Long = d.atStartOfDay(zone).toInstant().toEpochMilli()

    fun minutesOf(ms: Long): Int {
        val t = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime()
        return t.hour * 60 + t.minute
    }

    fun at(dayStartMs: Long, minute: Int): Long {
        val m = minute.coerceIn(0, 1439)
        val d = dateOf(dayStartMs)
        return d.atTime(m / 60, m % 60).atZone(zone).toInstant().toEpochMilli()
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
