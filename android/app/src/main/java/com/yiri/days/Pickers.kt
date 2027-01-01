package com.yiri.days

import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import java.util.Calendar

object Pickers {

    /** 选日期再选时间，返回完整时间戳。 */
    fun dateTime(act: Activity, initial: Long, onPick: (Long) -> Unit) {
        val c = Calendar.getInstance().apply { timeInMillis = initial }
        DatePickerDialog(
            act,
            { _, y, m, d ->
                TimePickerDialog(
                    act,
                    { _, h, mi ->
                        val cal = Calendar.getInstance().apply {
                            set(y, m, d, h, mi, 0)
                            set(Calendar.MILLISECOND, 0)
                        }
                        onPick(cal.timeInMillis)
                    },
                    c.get(Calendar.HOUR_OF_DAY),
                    c.get(Calendar.MINUTE),
                    true
                ).show()
            },
            c.get(Calendar.YEAR),
            c.get(Calendar.MONTH),
            c.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    /** 只改时分，日期沿用 initial 当天。 */
    fun timeOnly(act: Activity, initial: Long, onPick: (Long) -> Unit) {
        val c = Calendar.getInstance().apply { timeInMillis = initial }
        TimePickerDialog(
            act,
            { _, h, mi ->
                val cal = Calendar.getInstance().apply {
                    timeInMillis = initial
                    set(Calendar.HOUR_OF_DAY, h)
                    set(Calendar.MINUTE, mi)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                onPick(cal.timeInMillis)
            },
            c.get(Calendar.HOUR_OF_DAY),
            c.get(Calendar.MINUTE),
            true
        ).show()
    }

    fun date(act: Activity, initial: Long, onPick: (Long) -> Unit) {
        val c = Calendar.getInstance().apply { timeInMillis = initial }
        DatePickerDialog(
            act,
            { _, y, m, d ->
                val cal = Calendar.getInstance().apply {
                    timeInMillis = initial
                    set(y, m, d)
                }
                onPick(cal.timeInMillis)
            },
            c.get(Calendar.YEAR),
            c.get(Calendar.MONTH),
            c.get(Calendar.DAY_OF_MONTH)
        ).show()
    }
}
