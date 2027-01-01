package com.yiri.days

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat

/** 设置项：主题色、深浅色、提醒开关。存在 SharedPreferences 里，换版本不丢。 */
object Prefs {
    private const val NAME = "yiri_prefs"

    private fun sp(c: Context) = c.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** 0 蓝 1 紫 2 绿 3 橙 */
    fun accentIndex(c: Context): Int = sp(c).getInt("accent", 0)

    fun setAccent(c: Context, i: Int) {
        sp(c).edit().putInt("accent", i).apply()
    }

    fun accentColor(c: Context, index: Int = accentIndex(c)): Int = ContextCompat.getColor(
        c,
        when (index) {
            1 -> R.color.accent1
            2 -> R.color.accent2
            3 -> R.color.accent3
            else -> R.color.accent0
        }
    )

    val accentNames = arrayOf("蓝", "紫", "绿", "橙")

    /** 0 跟随系统 1 浅色 2 深色 */
    fun nightMode(c: Context): Int = sp(c).getInt("night", 0)

    fun setNightMode(c: Context, mode: Int) {
        sp(c).edit().putInt("night", mode).apply()
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    fun nightLabel(c: Context): String = when (nightMode(c)) {
        1 -> "浅色"
        2 -> "深色"
        else -> "跟随系统"
    }

    /** 0 = 1:1，1 = 时间轴 2 : 待办 1，2 = 时间轴 1 : 待办 2 */
    fun ratioIndex(c: Context): Int = sp(c).getInt("ratio", 0)

    fun setRatioIndex(c: Context, i: Int) {
        sp(c).edit().putInt("ratio", i).apply()
    }

    fun ratioLabel(c: Context): String = "两区 " + when (ratioIndex(c)) {
        1 -> "时间轴 2 : 待办 1"
        2 -> "时间轴 1 : 待办 2"
        else -> "时间轴 1 : 待办 1"
    }

    fun ratioWeights(c: Context): Pair<Float, Float> = when (ratioIndex(c)) {
        1 -> 2f to 1f
        2 -> 1f to 2f
        else -> 1f to 1f
    }

    /** 待办区放在下半屏（false）还是上半屏（true） */
    fun bottomOnTop(c: Context): Boolean = sp(c).getBoolean("bottom_top", false)

    fun setBottomOnTop(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("bottom_top", v).apply()
    }

    fun positionLabel(c: Context): String = if (bottomOnTop(c)) "待办区在前" else "时间轴在前"

    fun remindOn(c: Context): Boolean = sp(c).getBoolean("remind", true)

    fun setRemindOn(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("remind", on).apply()
    }

    /** 逾期任务是否自动在待办区生成红色同名项 */
    fun overdueAuto(c: Context): Boolean = sp(c).getBoolean("overdue_auto", true)

    fun setOverdueAuto(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("overdue_auto", on).apply()
    }

    /** 一天从几点开始（0–12），默认 0 点 */
    fun dayStartHour(c: Context): Int = sp(c).getInt("day_start", 0)

    fun setDayStartHour(c: Context, h: Int) {
        sp(c).edit().putInt("day_start", h).apply()
    }

    fun dayStartLabel(c: Context): String = String.format(java.util.Locale.US, "%02d:00", dayStartHour(c))

    fun applyNight(c: Context) {
        AppCompatDelegate.setDefaultNightMode(
            when (nightMode(c)) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }
}
