package com.yiri.days

import android.app.Activity
import android.content.DialogInterface
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

object TaskDialog {

    fun show(
        act: Activity,
        store: Store,
        src: Task?,
        defaultDay: Long,
        onChanged: () -> Unit,
        presetStart: Long? = null
    ) {
        val v = LayoutInflater.from(act).inflate(R.layout.dialog_task, null, false)
        val etTitle = v.findViewById<EditText>(R.id.etTitle)
        val etNote = v.findViewById<EditText>(R.id.etNote)
        val etDur = v.findViewById<EditText>(R.id.etDur)
        val tvTime = v.findViewById<TextView>(R.id.tvTime)
        val btnDate = v.findViewById<TextView>(R.id.btnPickDate)
        val btnTime = v.findViewById<TextView>(R.id.btnPickTime)
        val btnClear = v.findViewById<TextView>(R.id.btnClearTime)
        val p0 = v.findViewById<TextView>(R.id.p0)
        val p1 = v.findViewById<TextView>(R.id.p1)
        val p2 = v.findViewById<TextView>(R.id.p2)

        var selStart: Long? = src?.startMs ?: presetStart
        var prio: Int = src?.prio ?: 1
        var dur: Int = src?.durMin ?: 60

        etTitle.setText(src?.title ?: "")
        etNote.setText(src?.note ?: "")
        etDur.setText(dur.toString())

        fun renderPrio() {
            listOf(p0, p1, p2).forEachIndexed { i, tv ->
                tv.setBackgroundResource(if (i == prio) R.drawable.bg_chip_sel else R.drawable.bg_chip)
                tv.setTextColor(
                    androidx.core.content.ContextCompat.getColor(
                        act, if (i == prio) R.color.primary else R.color.text
                    )
                )
            }
        }

        fun renderTime() {
            val s = selStart
            tvTime.text = if (s == null) "未安排时间（只在待办区）"
            else "${T.fmtDate(s)}  ${T.fmtTime(s)} – ${T.fmtTime(s + dur.toLong() * 60_000L)}"
            btnClear.visibility = if (s == null) android.view.View.GONE else android.view.View.VISIBLE
        }

        renderPrio()
        renderTime()

        p0.setOnClickListener { prio = 0; renderPrio() }
        p1.setOnClickListener { prio = 1; renderPrio() }
        p2.setOnClickListener { prio = 2; renderPrio() }

        btnDate.setOnClickListener {
            val cur = selStart
            Pickers.date(act, cur ?: T.at(defaultDay, 540)) { picked ->
                val dayStart = T.dayStart(picked)
                selStart = if (cur != null) T.at(dayStart, T.minutesOf(cur)) else T.at(dayStart, 540)
                renderTime()
            }
        }

        btnTime.setOnClickListener {
            Pickers.timeOnly(act, selStart ?: T.at(defaultDay, 540)) { picked ->
                selStart = picked
                renderTime()
            }
        }

        btnClear.setOnClickListener {
            selStart = null
            renderTime()
        }

        val dlg = AlertDialog.Builder(act)
            .setTitle(if (src == null) "新建任务" else "修改任务")
            .setView(v)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()

        if (src != null) {
            dlg.setButton(DialogInterface.BUTTON_NEUTRAL, "删除") { _, _ ->
                AlertDialog.Builder(act)
                    .setMessage("删除「${src.title}」？相关计时记录会保留。")
                    .setPositiveButton("删除") { _, _ ->
                        store.deleteTask(src.id, src.title)
                        onChanged()
                        dlg.dismiss()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = etTitle.text.toString().trim()
                if (title.isEmpty()) {
                    Toast.makeText(act, "请先填写任务名称", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val note = etNote.text.toString().trim().ifEmpty { null }
                val d = etDur.text.toString().toIntOrNull()?.coerceIn(5, 1440) ?: 60
                var finalStart = selStart
                if (finalStart != null &&
                    T.dayStart(finalStart) == T.dayStart(System.currentTimeMillis()) &&
                    finalStart < System.currentTimeMillis()
                ) {
                    // 今天已经过去的时间点没有意义，直接顺延到现在
                    finalStart = System.currentTimeMillis() + 60_000L
                    Toast.makeText(act, "已改到当前时间之后", Toast.LENGTH_SHORT).show()
                }
                selStart = finalStart
                if (src == null) {
                    store.addTask(title, note, prio, selStart, d)
                } else {
                    store.updateTask(
                        src.copy(
                            title = title,
                            note = note,
                            prio = prio,
                            startMs = selStart,
                            durMin = d
                        )
                    )
                }
                onChanged()
                dlg.dismiss()
            }
        }
        dlg.show()
    }
}
