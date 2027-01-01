package com.yiri.days

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat

/**
 * 本体任务（任务页四象限里的那张卡）：名称、备注、象限、周期、固定时间点、时长。
 * 周期 > 0 时，每天（或每周几 / 每 N 天）会自动生成一条当天的待办。
 */
object BodyDialog {

    fun show(
        act: Activity,
        store: Store,
        src: Task?,
        quad: Int,
        parentId: Long = 0,
        onSaved: (Task?, Long) -> Unit
    ) {
        val v = LayoutInflater.from(act).inflate(R.layout.dialog_body, null, false)
        val etTitle = v.findViewById<EditText>(R.id.etTitle)
        val etNote = v.findViewById<EditText>(R.id.etNote)
        val etN = v.findViewById<EditText>(R.id.etN)
        val etDur = v.findViewById<EditText>(R.id.etDur)
        val tvTime = v.findViewById<TextView>(R.id.tvTime)
        val btnPick = v.findViewById<TextView>(R.id.btnPickTime)
        val btnClear = v.findViewById<TextView>(R.id.btnClearTime)
        val layWeek = v.findViewById<LinearLayout>(R.id.layWeek)
        val layN = v.findViewById<LinearLayout>(R.id.layN)

        val qChips = listOf<TextView>(
            v.findViewById(R.id.q1), v.findViewById(R.id.q2),
            v.findViewById(R.id.q3), v.findViewById(R.id.q4)
        )
        val cChips = listOf<TextView>(
            v.findViewById(R.id.c0), v.findViewById(R.id.c1),
            v.findViewById(R.id.c2), v.findViewById(R.id.c3)
        )
        val wChips = listOf<TextView>(
            v.findViewById(R.id.w1), v.findViewById(R.id.w2), v.findViewById(R.id.w3),
            v.findViewById(R.id.w4), v.findViewById(R.id.w5), v.findViewById(R.id.w6),
            v.findViewById(R.id.w7)
        )

        var selQuad = src?.quad ?: quad
        var selCycle = src?.cycle ?: if (quad == 2) 1 else 0
        var selN = src?.cycleN ?: 3
        var selDays = HashSet<Int>()
        (src?.cycleDays ?: "").split(",").filter { it.isNotBlank() }.forEach {
            it.trim().toIntOrNull()?.let { d -> selDays.add(d) }
        }
        if (selDays.isEmpty() && selCycle == 2) selDays.add(1)
        var selTime = src?.bodyTime ?: -1
        var dur = src?.durMin ?: 60

        etTitle.setText(src?.title ?: "")
        etNote.setText(src?.note ?: "")
        etDur.setText(dur.toString())
        etN.setText(selN.toString())

        val accent = ContextCompat.getColor(act, R.color.primary)
        val text = ContextCompat.getColor(act, R.color.text)

        fun chip(tv: TextView, on: Boolean) {
            tv.setBackgroundResource(if (on) R.drawable.bg_chip_sel else R.drawable.bg_chip)
            tv.setTextColor(if (on) accent else text)
        }

        fun render() {
            qChips.forEachIndexed { i, tv -> chip(tv, i + 1 == selQuad) }
            cChips.forEachIndexed { i, tv -> chip(tv, i == selCycle) }
            layWeek.visibility = if (selCycle == 2) View.VISIBLE else View.GONE
            layN.visibility = if (selCycle == 3) View.VISIBLE else View.GONE
            wChips.forEachIndexed { i, tv -> chip(tv, selDays.contains(i + 1)) }
            if (selTime < 0) {
                tvTime.text = "没设时间"
                btnClear.visibility = View.GONE
            } else {
                tvTime.text = T.fmtMinutes(selTime) + " 开始"
                btnClear.visibility = View.VISIBLE
            }
        }

        qChips.forEachIndexed { i, tv ->
            tv.setOnClickListener {
                selQuad = i + 1
                if (selQuad == 2 && selCycle == 0) selCycle = 1
                render()
            }
        }
        cChips.forEachIndexed { i, tv ->
            tv.setOnClickListener {
                selCycle = i
                if (selCycle == 2 && selDays.isEmpty()) selDays.add(1)
                render()
            }
        }
        wChips.forEachIndexed { i, tv ->
            tv.setOnClickListener {
                val d = i + 1
                if (selDays.contains(d)) selDays.remove(d) else selDays.add(d)
                render()
            }
        }
        btnPick.setOnClickListener {
            val base = T.at(T.dayStart(System.currentTimeMillis()), if (selTime < 0) 480 else selTime)
            Pickers.timeOnly(act, base) { picked ->
                selTime = T.minutesOf(picked)
                render()
            }
        }
        btnClear.setOnClickListener {
            selTime = -1
            render()
        }
        render()

        val dlg = AlertDialog.Builder(act)
            .setTitle(if (src == null) "新建任务" else "编辑任务")
            .setView(v)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()

        if (src != null) {
            dlg.setButton(android.content.DialogInterface.BUTTON_NEUTRAL, "删除") { _, _ ->
                AlertDialog.Builder(act)
                    .setMessage("删除「${src.title}」？它生成的待办任务会一起删掉。")
                    .setPositiveButton("删除") { _, _ ->
                        store.deleteBody(src)
                        onSaved(src, 0)
                        dlg.dismiss()
                    }
                    .setNegativeButton("取消", null).show()
            }
        }

        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = etTitle.text.toString().trim()
                if (title.isEmpty()) {
                    Toast.makeText(act, "先写个任务名称", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val note = etNote.text.toString().trim().ifEmpty { null }
                val d = etDur.text.toString().toIntOrNull()?.coerceIn(5, 1440) ?: 60
                val n = etN.text.toString().toIntOrNull()?.coerceIn(1, 365) ?: 3
                val days = if (selCycle == 2) selDays.sorted().joinToString(",") else ""
                val now = System.currentTimeMillis()

                var id = 0L
                if (src == null) {
                    id = store.addTask(
                        title, note, if (selQuad == 4) 2 else 1,
                        null, d,
                        parentId = parentId, inTodo = 0, treeRoot = 0,
                        isBody = 1, quad = selQuad,
                        cycle = selCycle, cycleDays = days, cycleN = n,
                        bodyTime = selTime, forDay = 0
                    )
                } else {
                    store.updateTask(
                        src.copy(
                            title = title, note = note,
                            prio = if (selQuad == 4) 2 else 1,
                            durMin = d, quad = selQuad,
                            cycle = selCycle, cycleDays = days, cycleN = n,
                            bodyTime = selTime
                        )
                    )
                    // 周期/时间点/时长改了，今天及以后已预排的旧待办全部清掉，按新设定重排
                    if (src.cycle != selCycle || src.bodyTime != selTime ||
                        src.cycleDays != days || src.cycleN != n || src.durMin != d
                    ) {
                        val today = T.dayStart(now)
                        store.instancesOf(src.id)
                            .filter { it.forDay >= today && !it.done }
                            .forEach { store.deleteTask(it.id, it.title) }
                    }
                }
                onSaved(src, id)
                dlg.dismiss()
            }
        }
        dlg.show()
    }
}
