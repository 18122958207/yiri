package com.yiri.days

import android.app.Activity
import android.content.DialogInterface
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

object TaskDialog {

    /** 标签统一清洗：去掉 # 和空格、限长 8 个字，空则视为没标签 */
    fun cleanTag(raw: String): String? {
        val t = raw.trim().removePrefix("#").trim().replace("\n", " ")
        return t.take(8).ifBlank { null }
    }

    private fun dp(act: Activity, v: Int): Int =
        (v * act.resources.displayMetrics.density).toInt()

    fun show(
        act: Activity,
        store: Store,
        src: Task?,
        defaultDay: Long,
        onChanged: () -> Unit,
        presetStart: Long? = null,
        parentId: Long = 0,
        treeRoot: Int = 0,
        inTodo: Int = 1,
        onSaved: ((Task?, Long) -> Unit)? = null,
        onLocateMemo: ((Long) -> Unit)? = null
    ) {
        val v = LayoutInflater.from(act).inflate(R.layout.dialog_task, null, false)
        val etTitle = v.findViewById<EditText>(R.id.etTitle)
        val etNote = v.findViewById<EditText>(R.id.etNote)
        val etDur = v.findViewById<EditText>(R.id.etDur)
        val etTag = v.findViewById<EditText>(R.id.etTag)
        val tvMemoLink = v.findViewById<TextView>(R.id.tvMemoLink)
        val tagChips = v.findViewById<LinearLayout>(R.id.tagChips)
        val tvTime = v.findViewById<TextView>(R.id.tvTime)
        val btnDate = v.findViewById<TextView>(R.id.btnPickDate)
        val btnTime = v.findViewById<TextView>(R.id.btnPickTime)
        val btnClear = v.findViewById<TextView>(R.id.btnClearTime)
        val p0 = v.findViewById<TextView>(R.id.p0)
        val p1 = v.findViewById<TextView>(R.id.p1)
        val p2 = v.findViewById<TextView>(R.id.p2)

        var dlgRef: androidx.appcompat.app.AlertDialog? = null
        var selStart: Long? = src?.startMs ?: presetStart
        var prio: Int = src?.prio ?: 1
        var dur: Int = src?.durMin ?: 60

        etTitle.setText(src?.title ?: "")
        etNote.setText(src?.note ?: "")
        etDur.setText(dur.toString())
        etTag.setText(src?.tag ?: "")

        // 用过的标签做成快捷芯片，点一下就填进输入框；再点一次清空
        fun renderTagChips() {
            tagChips.removeAllViews()
            val stats = runCatching { store.tagStats() }.getOrDefault(emptyList())
            if (stats.isEmpty()) {
                tagChips.visibility = android.view.View.GONE
                return
            }
            tagChips.visibility = android.view.View.VISIBLE
            stats.forEach { (name, count) ->
                val tv = TextView(act)
                tv.text = "#$name $count"
                tv.textSize = 11f
                tv.setPadding(dp(act, 10), dp(act, 5), dp(act, 10), dp(act, 5))
                tv.setTextColor(
                    androidx.core.content.ContextCompat.getColor(act, R.color.primary)
                )
                tv.setBackgroundResource(R.drawable.bg_chip)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = dp(act, 6)
                tv.layoutParams = lp
                tv.setOnClickListener {
                    etTag.setText(if (etTag.text.toString() == name) "" else name)
                }
                tagChips.addView(tv)
            }
        }
        renderTagChips()

        // 这条任务是从某个分组任务拖出来的：给一个跳回去的入口
        if (src != null && src.memoId > 0 && onLocateMemo != null) {
            val memo = runCatching { store.memoById(src.memoId) }.getOrNull()
            if (memo != null) {
                tvMemoLink.visibility = android.view.View.VISIBLE
                tvMemoLink.text = "📝 来自分组任务「${memo.title.ifBlank { "（无标题）" }}」 · 点这里跳过去"
                tvMemoLink.setOnClickListener {
                    dlgRef?.dismiss()
                    onLocateMemo.invoke(src.memoId)
                }
            }
        }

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
            Pickers.date(act, cur ?: T.at(defaultDay, T.minOfClock(9))) { picked ->
                val dayStart = T.dayStart(picked)
                selStart = if (cur != null) T.at(dayStart, T.minutesOf(cur)) else T.at(dayStart, T.minOfClock(9))
                renderTime()
            }
        }

        btnTime.setOnClickListener {
            Pickers.timeOnly(act, selStart ?: T.at(defaultDay, T.minOfClock(9))) { picked ->
                selStart = picked
                renderTime()
            }
        }

        btnClear.setOnClickListener {
            selStart = null
            renderTime()
        }

        val dlg = AlertDialog.Builder(act)
            .setTitle(
                when {
                    src != null -> "修改任务"
                    parentId > 0 -> "新建子任务"
                    else -> "新建任务"
                }
            )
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
                val tag = cleanTag(etTag.text.toString())
                val d = etDur.text.toString().toIntOrNull()?.coerceIn(5, 1440) ?: 60
                // 过去的时段也允许（补记），不再自动顺延
                val finalStart = selStart
                selStart = finalStart
                var newId = 0L
                if (src == null) {
                    newId = store.addTask(
                        title, note, prio, selStart, d,
                        parentId = parentId, inTodo = inTodo, treeRoot = treeRoot,
                        tag = tag
                    )
                } else {
                    store.updateTask(
                        src.copy(
                            title = title,
                            note = note,
                            prio = prio,
                            startMs = selStart,
                            durMin = d,
                            tag = tag
                        )
                    )
                }
                onSaved?.invoke(src, newId)
                onChanged()
                dlg.dismiss()
            }
        }
        dlgRef = dlg
        dlg.show()
        if (src == null) {
            // 新建：标题直接选中并弹出输入法
            etTitle.requestFocus()
            etTitle.setSelection(0, etTitle.text?.length ?: 0)
            dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            etTitle.post {
                runCatching {
                    val imm = act.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                        as android.view.inputmethod.InputMethodManager
                    imm.showSoftInput(etTitle, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }
    }
}
