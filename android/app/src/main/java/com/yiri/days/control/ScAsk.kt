package com.yiri.days.control

import android.app.TimePickerDialog
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** 统一弹窗：数字、文本、选择、确认、时间、星期。 */
object ScAsk {

    fun number(
        a: AppCompatActivity,
        title: String,
        hint: String?,
        value: Int,
        unit: String,
        onOk: (Int) -> Unit
    ) {
        val box = LinearLayout(a)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(a.dp(22f), a.dp(8f), a.dp(22f), 0)
        if (!hint.isNullOrEmpty()) {
            val t = V.text(a, hint, 12f, C.muted)
            t.setPadding(0, 0, 0, a.dp(10f))
            box.addView(t)
        }
        val edit = EditText(a)
        edit.inputType = InputType.TYPE_CLASS_NUMBER
        edit.setText(value.toString())
        edit.setSelection(edit.text.length)
        edit.hint = unit
        box.addView(edit)
        AlertDialog.Builder(a)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val v = edit.text.toString().toIntOrNull() ?: value
                onOk(v.coerceAtLeast(0))
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun text(
        a: AppCompatActivity,
        title: String,
        hint: String?,
        value: String,
        onOk: (String) -> Unit
    ) {
        val edit = EditText(a)
        edit.setText(value)
        edit.hint = hint
        edit.setSelection(edit.text.length)
        val wrap = LinearLayout(a)
        wrap.setPadding(a.dp(22f), a.dp(10f), a.dp(22f), 0)
        wrap.addView(edit)
        AlertDialog.Builder(a)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton("确定") { _, _ ->
                val v = edit.text.toString().trim()
                if (v.isNotEmpty()) onOk(v)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun choose(a: Context, title: String, items: Array<String>, onPick: (Int) -> Unit) {
        AlertDialog.Builder(a)
            .setTitle(title)
            .setItems(items) { _, i -> onPick(i) }
            .setNegativeButton("取消", null)
            .show()
    }

    fun confirm(a: Context, title: String, message: String, onOk: () -> Unit) {
        AlertDialog.Builder(a)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("确定") { _, _ -> onOk() }
            .setNegativeButton("取消", null)
            .show()
    }

    fun message(a: Context, title: String, message: String) {
        AlertDialog.Builder(a)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("知道了", null)
            .show()
    }

    fun time(a: AppCompatActivity, current: Int, onPick: (Int) -> Unit) {
        TimePickerDialog(a, { _, h, m -> onPick(h * 60 + m) }, current / 60, current % 60, true).show()
    }

    fun days(a: AppCompatActivity, mask: Int, onDone: (Int) -> Unit) {
        val names = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
        val checked = BooleanArray(7) { (mask shr it) and 1 == 1 }
        var result = mask
        AlertDialog.Builder(a)
            .setTitle("重复")
            .setMultiChoiceItems(names, checked) { _, i, on ->
                result = if (on) result or (1 shl i) else result and (1 shl i).inv()
            }
            .setPositiveButton("确定") { _, _ -> onDone(result) }
            .setNegativeButton("取消", null)
            .show()
    }
}
