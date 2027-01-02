package com.yiri.days

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** 界面主题：深蓝夜航 / 原主题。颜色映射只在新主题下生效。 */
object ThemeKit {
    const val THEME_ORIGINAL = 0
    const val THEME_NAVY = 1

    @Volatile var navy = false
        private set

    fun setNavy(v: Boolean) { navy = v }

    fun isNavy(): Boolean = navy

    fun sync(c: Context) {
        navy = Prefs.themeIndex(c) == THEME_NAVY
    }

    fun applyApp(a: AppCompatActivity) {
        sync(a)
        a.setTheme(if (navy) R.style.AppThemeNavy else R.style.AppTheme)
    }

    fun applySc(a: AppCompatActivity) {
        sync(a)
        a.setTheme(if (navy) R.style.ScThemeNavy else R.style.ScTheme)
    }

    fun color(c: Context, id: Int): Int {
        val n = Prefs.themeIndex(c) == THEME_NAVY
        navy = n
        if (n) navyColor(id)?.let { return it }
        return ContextCompat.getColor(c, id)
    }

    private fun navyColor(id: Int): Int? = when (id) {
        R.color.bg -> 0xFF0A1020.toInt()
        R.color.panel -> 0xFF111A2E.toInt()
        R.color.panel2 -> 0xFF172440.toInt()
        R.color.text -> 0xFFEAF0FF.toInt()
        R.color.textDim -> 0xFF8293B0.toInt()
        R.color.line -> 0xFF22304A.toInt()
        R.color.primary -> 0xFF4CC9F0.toInt()
        R.color.primarySoft -> 0xFF173247.toInt()
        R.color.accent -> 0xFF7B8CFF.toInt()
        R.color.prioHigh -> 0xFFFF7B7B.toInt()
        R.color.prioMid -> 0xFF4CC9F0.toInt()
        R.color.prioLow -> 0xFF8293B0.toInt()
        R.color.now -> 0xFFFF7B7B.toInt()
        R.color.done -> 0xFF3A4A66.toInt()
        R.color.shadow -> 0x33000000
        R.color.floatBg -> 0xFF111A2E.toInt()
        R.color.floatText -> 0xFFEAF0FF.toInt()
        R.color.accent0 -> 0xFF4CC9F0.toInt()
        R.color.accent1 -> 0xFF7B8CFF.toInt()
        R.color.accent2 -> 0xFF5AD7AA.toInt()
        R.color.accent3 -> 0xFFFFB86B.toInt()
        R.color.doneGreen -> 0xFF5AD7AA.toInt()
        R.color.warn -> 0xFFFF7B7B.toInt()
        R.color.warnSoft -> 0xFF2A1822.toInt()
        R.color.navBg -> 0xFF0D1527.toInt()
        else -> null
    }
}
