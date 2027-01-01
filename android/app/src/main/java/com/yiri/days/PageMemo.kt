package com.yiri.days

import com.yiri.days.MainActivity.Page
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import kotlin.math.max

internal fun MainActivity.refreshMemo() {
        memoBox.removeAllViews()
        memoCards.clear()
        val all = runCatching { store.memos() }.getOrDefault(emptyList())
        val q = memoQuery.trim()
        val list = if (q.isEmpty()) all else all.filter { m ->
            m.title.contains(q, ignoreCase = true) ||
                m.items().any { it.contains(q, ignoreCase = true) }
        }
        tvMemoEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        tvMemoEmpty.text =
            if (q.isNotEmpty()) "没找到含「$q」的分组任务"
            else "还没有分组任务\n点右上角 ＋ 新建一组（一行就是一个事项）"
        tvMemoSub.text = when {
            q.isNotEmpty() -> "找到 ${list.size} 条 · 关键词「$q」"
            list.isEmpty() -> "一组任务一份清单，长按 ⋮⋮ 可拖进待办区"
            else -> "${list.size} 组 · 长按左侧 ⋮⋮ 可拖进待办区"
        }
        list.forEach { memoBox.addView(memoCard(it)) }
    }

internal fun MainActivity.memoCard(m: Memo): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(p(12), p(10), p(10), p(8))
            setBackgroundResource(R.drawable.bg_card)
        }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleHit = memoQuery.trim().let { q ->
            q.isNotEmpty() && m.title.contains(q, ignoreCase = true)
        }
        head.addView(TextView(this).apply {
            text = m.title.ifBlank { "（无标题）" }
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(col(if (titleHit) R.color.primary else R.color.text))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(this).apply {
            text = "${m.items().size} 项"
            textSize = 10f
            setTextColor(col(R.color.textDim))
            setPadding(0, 0, p(6), 0)
        })
        head.addView(TextView(this).apply {
            text = "⋯"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.primary))
            width = p(30)
            height = p(26)
            setOnClickListener { memoMenu(m) }
        })
        card.addView(head)

        val items = m.items()
        if (items.isEmpty()) {
            card.addView(TextView(this).apply {
                text = "正文是空的，点右侧的 ⋯ 编辑"
                textSize = 11.5f
                setTextColor(col(R.color.textDim))
                setPadding(0, p(6), 0, p(4))
            })
        }
        items.forEach { line -> card.addView(memoItemRow(m, line)) }

        card.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = p(8) }
        memoCards[m.id] = card
        return card
    }

internal fun MainActivity.memoItemRow(m: Memo, text: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, p(3), 0, p(3))
        }
        val handle = TextView(this).apply {
            this.text = "⋮⋮"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.textDim))
            width = p(26)
            height = p(32)
        }
        row.addView(handle)
        val hit = memoQuery.trim().let { q ->
            q.isNotEmpty() && text.contains(q, ignoreCase = true)
        }
        row.addView(TextView(this).apply {
            this.text = text
            textSize = 12.5f
            setTextColor(col(if (hit) R.color.primary else R.color.text))
            if (hit) setTypeface(null, android.graphics.Typeface.BOLD)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(p(2), 0, p(6), 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            this.text = "＋"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.primary))
            setBackgroundResource(R.drawable.bg_chip)
            width = p(30)
            height = p(26)
            setOnClickListener { addTaskFromMemo(m, text) }
        })
        // 只有左侧 ⋮⋮ 手柄能拖：正文区域留给列表滚动
        attachMemoDrag(handle, m, text)
        return row
    }

    /** 长按一条事项开始拖动（不用系统拖拽，自己画跟手浮层） */

internal fun MainActivity.attachMemoDrag(row: View, m: Memo, text: String) {
        // row 现在是左侧的 ⋮⋮ 手柄
        var started = false
        var downX = 0f
        var downY = 0f
        var hold: Runnable? = null
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        row.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    started = false
                    downX = e.rawX
                    downY = e.rawY
                    // 这里先不抢父级（ScrollView）的拦截权，否则在事项行上上下滑就滚不动列表
                    val r = Runnable {
                        if (!started) {
                            started = true
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            memoDrag.begin(m, text, downX, downY)
                        }
                    }
                    hold = r
                    v.postDelayed(r, 300)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (started) {
                        memoDrag.move(e.rawX, e.rawY)
                    } else if (Math.abs(e.rawY - downY) > slop || Math.abs(e.rawX - downX) > slop) {
                        // 手指明显移动了 → 当滚动处理，不再触发长按拖动
                        hold?.let { v.removeCallbacks(it) }
                        hold = null
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    hold?.let { v.removeCallbacks(it) }
                    hold = null
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    if (started) memoDrag.end(e.rawX, e.rawY)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    hold?.let { v.removeCallbacks(it) }
                    hold = null
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    if (started) memoDrag.cancel()
                    true
                }
                else -> false
            }
        }
    }

    /** 备忘的一条 → 待办区的一条任务（默认 30 分钟，可再改） */

internal fun MainActivity.addTaskFromMemo(m: Memo, text: String) {
        val title = text.trim()
        if (title.isEmpty()) return
        // 同一条事项已经有未完成的待办就不再重复生成，避免误点出一堆同名任务
        val exist = runCatching {
            store.allTasks().firstOrNull {
                it.memoId == m.id && it.title == title && !it.done
            }
        }.getOrNull()
        if (exist != null) {
            Toast.makeText(this, "这条已经在待办区了：$title", Toast.LENGTH_SHORT).show()
            return
        }
        val id = store.addTask(title, null, 1, null, 30, inTodo = 1, memoId = m.id)
        refresh()
        Remind.scheduleAll(this, store)
        syncChanged()
        Toast.makeText(this, "已加入待办区：$title", Toast.LENGTH_SHORT).show()
        pushUndo("已加入待办") {
            store.deleteTask(id, title)
            refresh()
            syncChanged()
        }
    }

internal fun MainActivity.memoMenu(m: Memo) {
        val labels = arrayOf("编辑", "全部加入待办区", "删除")
        AlertDialog.Builder(this)
            .setTitle(m.title.ifBlank { "（无标题）" })
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> memoDialog(m)
                    1 -> {
                        var n = 0
                        m.items().forEach { line ->
                            store.addTask(line, null, 1, null, 30, inTodo = 1, memoId = m.id)
                            n++
                        }
                        refresh()
                        Remind.scheduleAll(this, store)
                        syncChanged()
                        Toast.makeText(this, "已加入待办区 $n 条", Toast.LENGTH_SHORT).show()
                    }
                    2 -> AlertDialog.Builder(this)
                        .setMessage("删除分组任务「${m.title}」？已经生成的任务不受影响。")
                        .setPositiveButton("删除") { _, _ ->
                            store.deleteMemo(m.id, m.title)
                            refreshMemo()
                            syncChanged()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

internal fun MainActivity.memoDialog(src: Memo?) {
        val v = LayoutInflater.from(this).inflate(R.layout.dialog_memo, null, false)
        val etTitle = v.findViewById<EditText>(R.id.etMemoTitle)
        val etBody = v.findViewById<EditText>(R.id.etMemoBody)
        etTitle.setText(src?.title ?: "")
        etBody.setText(src?.body ?: "")
        val dlg = AlertDialog.Builder(this)
            .setTitle(if (src == null) "新建分组任务" else "编辑分组任务")
            .setView(v)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = etTitle.text.toString().trim()
                val body = etBody.text.toString()
                if (title.isEmpty() && body.trim().isEmpty()) {
                    Toast.makeText(this, "标题或正文至少写一样", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                store.saveMemo(src?.id ?: 0L, title.ifEmpty { "（无标题）" }, body)
                refreshMemo()
                syncChanged()
                if (page == Page.TREE) refreshMemo()
                dlg.dismiss()
            }
        }
        dlg.show()
    }

    /** 从任务跳回它的来源分组任务：切到任务页、滚到那组并闪一下 */

internal fun MainActivity.locateMemo(memoId: Long, line: String? = null) {
    val act: MainActivity = this
        val m = store.memoById(memoId)
        if (m == null) {
            Toast.makeText(this, "这组分组任务已经被删掉了", Toast.LENGTH_SHORT).show()
            return
        }
        switchPage(Page.TREE)
        refreshMemo()
        val card = memoCards[m.id] ?: return
        card.post {
            runCatching {
                val sv = findViewById<ScrollView>(R.id.svQuad)
                val cardLoc = IntArray(2)
                val svLoc = IntArray(2)
                card.getLocationOnScreen(cardLoc)
                sv.getLocationOnScreen(svLoc)
                sv.smoothScrollTo(0, (sv.scrollY + cardLoc[1] - svLoc[1] - p(10)).coerceAtLeast(0))
                val old = card.background
                card.setBackgroundColor(Prefs.accentColor(act) and 0x33FFFFFF)
                card.postDelayed({
                    runCatching { card.background = old }
                }, 1600)
            }
        }
        Toast.makeText(this, "已定位到分组任务：${m.title}", Toast.LENGTH_SHORT).show()
    }

    // ---------------- 定位到时间轴 ----------------
