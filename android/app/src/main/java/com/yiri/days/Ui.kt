package com.yiri.days

import android.content.Context
import androidx.core.content.ContextCompat

object Ui {
    fun dp(c: Context, v: Float): Float = v * c.resources.displayMetrics.density

    fun prioColor(c: Context, p: Int): Int = ContextCompat.getColor(
        c,
        when (p) {
            2 -> R.color.prioHigh
            0 -> R.color.prioLow
            else -> R.color.prioMid
        }
    )

    fun prioLabel(p: Int): String = when (p) {
        2 -> "高"
        0 -> "低"
        else -> "中"
    }
}
