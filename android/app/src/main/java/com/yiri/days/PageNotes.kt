package com.yiri.days

import android.app.Dialog
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import java.io.File

/**
 * 笔记：列表 + 写笔记界面（标题 / 正文 / 图片 / 文件）。
 *
 * 附件二进制存在 filesDir/notes/<uuid>，同步时另一台按缺失清单去对方的 /file 端点取，
 * 所以列表里可能先看到附件名字、过一会儿缩略图才出来（那就是正在拉）。
 */

private const val MAX_ATTACH = 25 * 1024 * 1024   // 单个附件上限 25MB，太大不适合走局域网 JSON 那套

internal fun MainActivity.fmtSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format("%.1f GB", bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024L -> String.format("%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun noteExt(name: String): String =
    name.substringAfterLast('.', "").uppercase().take(4).ifBlank { "文件" }

/** 状态栏高度：编辑界面是整屏 Dialog，得自己让出状态栏 */
internal fun MainActivity.statusBarHeight(): Int = runCatching {
    val id = resources.getIdentifier("status_bar_height", "dimen", "android")
    if (id > 0) resources.getDimensionPixelSize(id) else p(24)
}.getOrDefault(p(24))

private fun isTextLike(name: String, mime: String): Boolean {
    if (mime.startsWith("text/")) return true
    val n = name.lowercase()
    return listOf(".txt", ".md", ".json", ".csv", ".log", ".xml", ".html", ".kt", ".java", ".py", ".ini", ".yaml", ".yml")
        .any { n.endsWith(it) }
}

// ---------------- 列表页 ----------------

/** 笔记搜索关键词：切页回来还保留，清空后恢复全部 */
internal var noteQuery: String = ""

/** 私密笔记是否已在本次解锁（离开笔记页或 App 退后台就重新上锁） */
internal var noteUnlocked: Boolean = false

/** 当前打开的编辑界面改的是私密笔记（退后台时一并关掉，避免回来还敞着） */
internal var noteEditingPrivate: Boolean = false

private fun pinDigits(s: String): String = s.trim().filter { it.isDigit() }

private fun MainActivity.pinInput(hintText: String): EditText = EditText(this).apply {
    hint = hintText
    textSize = 15f
    inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
    setSingleLine(true)
    setTextColor(col(R.color.text))
    setHintTextColor(col(R.color.textDim))
    setBackgroundResource(R.drawable.bg_edit)
    setPadding(p(12), p(10), p(12), p(10))
}

/** 第一次用私密笔记：设置 4-6 位数字密码（输两遍）。密码摘要只存本机，不同步 */
internal fun MainActivity.askSetNotePin(onDone: () -> Unit) {
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(p(20), p(8), p(20), p(4))
    }
    box.addView(TextView(this).apply {
        text = "请设置 4-6 位数字密码。以后打开私密笔记都要输入它；密码只保存在这台设备上，忘了无法找回。"
        textSize = 12f
        setTextColor(col(R.color.textDim))
        setLineSpacing(p(2).toFloat(), 1f)
    })
    val et1 = pinInput("输入 4-6 位数字密码")
    val et2 = pinInput("再输一次")
    box.addView(et1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = p(10) })
    box.addView(et2, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = p(8) })
    val dlg = AlertDialog.Builder(this)
        .setTitle("设置私密笔记密码")
        .setView(box)
        .setPositiveButton("确定", null)
        .setNegativeButton("取消", null)
        .create()
    dlg.setOnShowListener {
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val a = pinDigits(et1.text.toString())
            val b = pinDigits(et2.text.toString())
            when {
                a.length !in 4..6 -> Toast.makeText(this, "密码要是 4-6 位数字", Toast.LENGTH_SHORT).show()
                a != b -> { Toast.makeText(this, "两次输入的密码不一样", Toast.LENGTH_SHORT).show(); et2.setText("") }
                else -> {
                    Prefs.setNotePin(this, a)
                    dlg.dismiss()
                    Toast.makeText(
                        this,
                        "私密笔记密码已设置" + (if (NoteBio.available(this)) "，之后可用指纹解锁" else ""),
                        Toast.LENGTH_SHORT
                    ).show()
                    onDone()
                }
            }
        }
    }
    dlg.show()
}

/** 输入密码解锁私密笔记；设备有指纹时自动弹系统指纹验证，指纹过了直接解锁，没过/取消可继续输密码 */
internal fun MainActivity.askNotePin(onOk: () -> Unit) {
    val bioOn = NoteBio.available(this)
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(p(20), p(8), p(20), p(4))
    }
    val tvHint = TextView(this).apply {
        text = if (bioOn) "触一下指纹传感器即可解锁，也可以在下面输入数字密码" else "输入私密笔记密码查看"
        textSize = 12f
        setTextColor(col(R.color.textDim))
    }
    val tvBio = TextView(this).apply {
        text = "👆 用指纹解锁"
        textSize = 13f
        setTypeface(null, Typeface.BOLD)
        setTextColor(col(R.color.primary))
        setBackgroundResource(R.drawable.bg_chip)
        setPadding(p(12), p(7), p(12), p(7))
        visibility = if (bioOn) View.VISIBLE else View.GONE
    }
    box.addView(tvHint)
    box.addView(tvBio, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = p(8) })
    val et = pinInput("4-6 位数字密码")
    box.addView(et, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = p(10) })
    val dlg = AlertDialog.Builder(this)
        .setTitle(if (bioOn) "🔒 私密笔记 · 指纹或密码" else "🔒 私密笔记")
        .setView(box)
        .setPositiveButton("解锁", null)
        .setNegativeButton("取消", null)
        .create()
    dlg.setOnDismissListener { NoteBio.cancel() }
    dlg.setOnShowListener {
        fun startBio() {
            if (!dlg.isShowing) return
            tvHint.text = "等待指纹…也可以直接输入数字密码"
            NoteBio.authenticate(this@askNotePin, onOk = {
                if (!dlg.isShowing) return@authenticate
                dlg.dismiss()
                onOk()
            }, onFail = {
                if (!dlg.isShowing) return@authenticate
                tvHint.text = "指纹没通过，再点一次上面的指纹按钮，或直接输入数字密码"
            })
        }
        tvBio.setOnClickListener { startBio() }
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pin = pinDigits(et.text.toString())
            if (Prefs.checkNotePin(this, pin)) {
                NoteBio.cancel()
                dlg.dismiss()
                onOk()
            } else {
                Toast.makeText(this, "密码不对，再试一次", Toast.LENGTH_SHORT).show()
                et.setText("")
                et.requestFocus()
            }
        }
        // 有指纹设备：弹框一出来就自动拉起系统指纹验证
        if (bioOn) dlg.window?.decorView?.post { if (dlg.isShowing) startBio() }
    }
    dlg.show()
}

/** 要进私密区：没设过密码先设密码，设过了就验密码 */
internal fun MainActivity.gatePrivateNotes(onOk: () -> Unit) {
    if (!Prefs.notePinSet(this)) askSetNotePin(onOk) else askNotePin(onOk)
}

private fun MainActivity.noteMatches(n: Note, q: String): Boolean {
    if (q.isBlank()) return true
    if (n.title.contains(q, ignoreCase = true)) return true
    if (n.body.contains(q, ignoreCase = true)) return true
    val files = runCatching { store.noteFiles(n.uuid ?: "") }.getOrDefault(emptyList())
    return files.any { it.name.contains(q, ignoreCase = true) }
}

/** 把搜索关键词在文字里出现的地方高亮：蓝字 + 浅蓝底 + 加粗 */
private fun MainActivity.highlightMatches(text: CharSequence, q: String): CharSequence {
    if (q.isEmpty()) return text
    val src = text.toString()
    val sp = SpannableString(src)
    var from = 0
    var guard = 0
    while (guard++ < 200) {
        val i = src.indexOf(q, from, ignoreCase = true)
        if (i < 0) break
        val end = (i + q.length).coerceAtMost(src.length)
        if (i < end) {
            sp.setSpan(BackgroundColorSpan(col(R.color.primarySoft)), i, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(ForegroundColorSpan(col(R.color.primary)), i, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(StyleSpan(Typeface.BOLD), i, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        from = end.coerceAtLeast(i + 1)
    }
    return sp
}

private fun MainActivity.renderNoteList(box: LinearLayout, all: List<Note>) {
    box.removeAllViews()
    val q = noteQuery.trim()
    val list = if (q.isEmpty()) all else all.filter { noteMatches(it, q) }
    if (q.isNotEmpty()) {
        box.addView(TextView(this).apply {
            text = if (list.isEmpty()) "没有找到匹配「$q」的笔记" else "找到 ${list.size} 条匹配「$q」的笔记"
            textSize = 11.5f
            setTextColor(col(R.color.textDim))
            setPadding(p(4), p(8), p(4), p(2))
        })
    }
    list.forEach { box.addView(noteCard(it)) }
}

internal fun MainActivity.refreshNotes() {
    notesBox.removeAllViews()
    val all = runCatching { store.notes() }.getOrDefault(emptyList())
    val privateNotes = all.filter { it.isPrivate }
    val publicNotes = all.filter { !it.isPrivate }
    val unlocked = noteUnlocked
    // 上锁时私密笔记完全不进列表：搜索、卡片、预览都看不到
    val list = if (unlocked) privateNotes + publicNotes else publicNotes

    val head = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(p(4), p(2), p(4), p(2))
    }
    val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    titleCol.addView(TextView(this).apply {
        text = "笔记"
        textSize = 19f
        setTypeface(null, Typeface.BOLD)
        setTextColor(col(R.color.text))
    })
    titleCol.addView(TextView(this).apply {
        val privHint = when {
            privateNotes.isEmpty() -> ""
            unlocked -> " · 私密 ${privateNotes.size} 条已解锁"
            else -> " · 私密 ${privateNotes.size} 条已上锁"
        }
        text = if (all.isEmpty()) "标题 + 正文，可以挂图片和文件，同步到另一台"
        else "${all.size} 条笔记$privHint · 点开就能看附件"
        textSize = 11f
        setTextColor(col(R.color.textDim))
    })
    head.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    head.addView(TextView(this).apply {
        text = "＋ 新建"
        textSize = 13f
        setTextColor(col(R.color.primary))
        setBackgroundResource(R.drawable.bg_chip)
        gravity = Gravity.CENTER
        setPadding(p(12), p(7), p(12), p(7))
        setOnClickListener { openNoteEditor(0L) }
    })
    notesBox.addView(head)

    if (all.isEmpty()) {
        noteQuery = ""
        notesBox.addView(TextView(this).apply {
            text = "还没有笔记\n点右上角「＋ 新建」写第一条"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.textDim))
            setPadding(0, p(80), 0, 0)
        })
        return
    }

    // 私密笔记入口：上锁时只是一个不露标题的锁卡片；解锁后显示「已解锁 + 上锁」
    if (privateNotes.isNotEmpty()) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_card)
            setPadding(p(12), p(10), p(12), p(10))
            isClickable = true
        }
        val col2 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col2.addView(TextView(this).apply {
            text = if (unlocked) "🔓 私密笔记 · ${privateNotes.size} 条已解锁" else "🔒 私密笔记 · ${privateNotes.size} 条"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.text))
        })
        col2.addView(TextView(this).apply {
            text = if (unlocked) "只在本页本次打开有效，离开笔记页会自动上锁"
            else if (NoteBio.available(this@refreshNotes)) "已上锁，不显示标题和正文 · 可用指纹或密码查看"
            else "已上锁，不显示标题和正文 · 输入密码查看"
            textSize = 11f
            setTextColor(col(R.color.textDim))
            setPadding(0, p(2), 0, 0)
        })
        bar.addView(col2, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(TextView(this).apply {
            text = if (unlocked) "上锁" else "解锁"
            textSize = 12.5f
            setTextColor(col(R.color.primary))
            setBackgroundResource(R.drawable.bg_chip)
            setPadding(p(12), p(6), p(12), p(6))
            setOnClickListener {
                if (noteUnlocked) {
                    noteUnlocked = false
                    noteQuery = ""
                    refreshNotes()
                    Toast.makeText(this@refreshNotes, "私密笔记已上锁", Toast.LENGTH_SHORT).show()
                } else {
                    gatePrivateNotes {
                        noteUnlocked = true
                        refreshNotes()
                    }
                }
            }
        })
        bar.setOnClickListener {
            if (noteUnlocked) {
                noteUnlocked = false
                noteQuery = ""
                refreshNotes()
            } else {
                gatePrivateNotes {
                    noteUnlocked = true
                    refreshNotes()
                }
            }
        }
        notesBox.addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = p(6) })
    }

    // 上锁且只有私密笔记：搜索栏不出现，免得空搜
    if (list.isEmpty()) return

    // 搜索栏：按标题 / 正文 / 附件名实时过滤，不重建整个笔记页
    val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val searchRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(p(2), p(6), p(2), p(4))
    }
    val input = EditText(this).apply {
        hint = "搜索标题、正文、附件"
        textSize = 13f
        setSingleLine(true)
        setTextColor(col(R.color.text))
        setHintTextColor(col(R.color.textDim))
        setBackgroundResource(R.drawable.bg_card)
        setPadding(p(12), p(8), p(12), p(8))
        setText(noteQuery)
        setSelection(text.length)
    }
    val clear = TextView(this).apply {
        text = "✕"
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(col(R.color.textDim))
        setPadding(p(10), p(8), p(6), p(8))
        visibility = if (noteQuery.isEmpty()) View.GONE else View.VISIBLE
        setOnClickListener {
            input.setText("")
            input.requestFocus()
        }
    }
    searchRow.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    searchRow.addView(clear)
    notesBox.addView(searchRow)
    notesBox.addView(listBox)
    input.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            noteQuery = s?.toString() ?: ""
            clear.visibility = if (noteQuery.isEmpty()) View.GONE else View.VISIBLE
            renderNoteList(listBox, list)
        }
    })
    renderNoteList(listBox, list)
}

internal fun MainActivity.noteCard(n: Note): View {
    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(p(12), p(10), p(12), p(10))
        setBackgroundResource(R.drawable.bg_card)
        isClickable = true
        setOnClickListener { openNoteEditor(n.id) }
    }

    val headRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val q = noteQuery.trim()
    if (n.isPrivate) {
        headRow.addView(TextView(this).apply {
            text = "🔒 私密"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.primary))
            setBackgroundResource(R.drawable.bg_chip)
            setPadding(p(6), p(2), p(6), p(2))
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = p(6) })
    }
    headRow.addView(TextView(this).apply {
        text = highlightMatches(n.title.ifBlank { "（无标题）" }, q)
        textSize = 15f
        setTypeface(null, Typeface.BOLD)
        setTextColor(col(R.color.text))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    headRow.addView(TextView(this).apply {
        text = "⋯"
        textSize = 16f
        gravity = Gravity.CENTER
        setTextColor(col(R.color.primary))
        setPadding(p(8), 0, 0, 0)
        setOnClickListener { noteMenu(n) }
    })
    card.addView(headRow)

    var body = n.body.trim()
    // 搜索命中的位置靠后时，预览从命中处附近截一段出来，保证高亮看得到
    if (q.isNotEmpty() && body.isNotEmpty()) {
        val hit = body.indexOf(q, ignoreCase = true)
        if (hit > 40) {
            val from = (hit - 20).coerceAtLeast(0)
            val to = (hit + q.length + 60).coerceAtMost(body.length)
            body = "…" + body.substring(from, to).replace('\n', ' ') + "…"
        }
    }
    card.addView(TextView(this).apply {
        text = if (body.isEmpty()) "（没有正文）" else highlightMatches(body, q)
        textSize = 12.5f
        setTextColor(col(R.color.textDim))
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, p(5), 0, 0)
    })

    // 附件摘要：图片 / 文件各几个，缺二进制的标「待同步」
    val files = runCatching { store.noteFiles(n.uuid ?: "") }.getOrDefault(emptyList())
    // 搜索时附件名命中的也单独列出来并高亮
    if (q.isNotEmpty() && files.isNotEmpty()) {
        val hitFiles = files.filter { it.name.contains(q, ignoreCase = true) }
        if (hitFiles.isNotEmpty()) {
            card.addView(TextView(this).apply {
                text = highlightMatches("📎 " + hitFiles.take(3).joinToString("、") { it.name }, q)
                textSize = 11f
                setTextColor(col(R.color.textDim))
                setPadding(0, p(5), 0, 0)
            })
        }
    }
    if (files.isNotEmpty()) {
        val img = files.count { it.isImage }
        val other = files.size - img
        val missing = files.count { !store.hasNoteFile(it.uuid) }
        val parts = ArrayList<String>()
        if (img > 0) parts.add("图片 $img")
        if (other > 0) parts.add("文件 $other")
        if (missing > 0) parts.add("待同步 $missing")
        card.addView(TextView(this).apply {
            text = "📎 " + parts.joinToString(" · ")
            textSize = 11f
            setTextColor(if (missing > 0) col(R.color.warn) else col(R.color.primary))
            setPadding(0, p(5), 0, 0)
        })
    }

    card.addView(TextView(this).apply {
        text = T.fmtDate(n.updatedMs) + " " + T.fmtTime(n.updatedMs)
        textSize = 10f
        setTextColor(col(R.color.textDim))
        setPadding(0, p(6), 0, 0)
    })

    card.layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = p(8) }
    return card
}

internal fun MainActivity.noteMenu(n: Note) {
    val items = arrayOf("打开编辑", if (n.isPrivate) "取消私密" else "设为私密", "删除")
    AlertDialog.Builder(this)
        .setTitle(n.title.ifBlank { "（无标题）" })
        .setItems(items) { _, which ->
            when (which) {
                0 -> openNoteEditor(n.id)
                2 -> {
                    val hasFiles = runCatching { store.noteFiles(n.uuid ?: "") }.getOrDefault(emptyList()).isNotEmpty()
                    AlertDialog.Builder(this)
                        .setMessage(
                            "删除笔记「${n.title.ifBlank { "（无标题）" }}」？" +
                                if (hasFiles) "\n（它的附件会一起删掉，垃圾桶里只能找回标题和正文）" else ""
                        )
                        .setPositiveButton("删除") { _, _ ->
                            store.deleteNote(n.id, n.title)
                            refreshNotes()
                            syncChanged()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
                1 -> {
                    if (n.isPrivate) {
                        store.setNotePrivate(n.id, false)
                        refreshNotes()
                        syncChanged()
                        Toast.makeText(this, "「${n.title.ifBlank { "（无标题）" }}」已取消私密", Toast.LENGTH_SHORT).show()
                    } else {
                        val mark = {
                            store.setNotePrivate(n.id, true)
                            refreshNotes()
                            syncChanged()
                            Toast.makeText(this, "已设为私密笔记，下次要输密码才能看", Toast.LENGTH_SHORT).show()
                        }
                        if (!Prefs.notePinSet(this)) askSetNotePin { mark() } else mark()
                    }
                }
            }
        }
        .setNegativeButton("关闭", null)
        .show()
}

// ---------------- 写笔记界面 ----------------

internal fun MainActivity.openNoteEditor(noteId: Long) {
    val src = if (noteId > 0L) runCatching { store.noteById(noteId) }.getOrNull() else null
    var curId = src?.id ?: 0L
    var lastTitle = src?.title ?: ""
    var lastBody = src?.body ?: ""
    var priv = src?.isPrivate ?: false
    var lastPriv = priv
    noteEditingPrivate = priv

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(col(R.color.bg))
        setPadding(0, statusBarHeight(), 0, 0)
    }

    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(p(10), p(6), p(10), p(6))
        setBackgroundColor(col(R.color.panel))
    }

    val tvAuto = TextView(this).apply {
        textSize = 10f
        setTextColor(col(R.color.textDim))
        visibility = View.GONE
        setPadding(p(6), 0, p(2), 0)
    }

    // 从搜索列表点进来时，保留搜索词高亮，方便在编辑界面里一眼找到命中的内容
    val hlQ = noteQuery.trim()
    val etTitle = EditText(this).apply {
        hint = "标题"
        textSize = 16f
        setTypeface(null, Typeface.BOLD)
        setTextColor(col(R.color.text))
        setHintTextColor(col(R.color.textDim))
        setBackgroundResource(R.drawable.bg_edit)
        setPadding(p(12), p(10), p(12), p(10))
        val st = src?.title ?: ""
        setText(if (hlQ.isEmpty()) st else highlightMatches(st, hlQ))
        isSingleLine = true
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    val etBody = EditText(this).apply {
        hint = "正文…"
        textSize = 14f
        setTextColor(col(R.color.text))
        setHintTextColor(col(R.color.textDim))
        setBackgroundResource(R.drawable.bg_edit)
        setPadding(p(12), p(10), p(12), p(10))
        val sb = src?.body ?: ""
        setText(if (hlQ.isEmpty()) sb else highlightMatches(sb, hlQ))
        gravity = Gravity.TOP
        minHeight = p(200)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }

    val attachBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    fun saveNow(): Long {
        val t = etTitle.text.toString()
        val b = etBody.text.toString()
        if (curId <= 0L) {
            if (t.isBlank() && b.isBlank()) return 0L
            curId = store.saveNote(0L, t, b)
            if (priv) store.setNotePrivate(curId, true)
            lastTitle = t
            lastBody = b
            lastPriv = priv
        } else if (t != lastTitle || b != lastBody || priv != lastPriv) {
            if (t != lastTitle || b != lastBody) store.saveNote(curId, t, b)
            if (priv != lastPriv) store.setNotePrivate(curId, priv)
            lastTitle = t
            lastBody = b
            lastPriv = priv
        }
        return curId
    }

    fun reloadAttach() {
        attachBox.removeAllViews()
        if (curId <= 0L) {
            attachBox.addView(TextView(this).apply {
                text = "还没有附件（先写点标题或正文，或者直接加也行）"
                textSize = 11.5f
                setTextColor(col(R.color.textDim))
                setPadding(0, p(6), 0, p(4))
            })
            return
        }
        val note = runCatching { store.noteById(curId) }.getOrNull() ?: return
        val files = runCatching { store.noteFiles(note.uuid ?: "") }.getOrDefault(emptyList())
        if (files.isEmpty()) {
            attachBox.addView(TextView(this).apply {
                text = "还没有附件，点上面的「＋ 图片」「＋ 文件」加"
                textSize = 11.5f
                setTextColor(col(R.color.textDim))
                setPadding(0, p(6), 0, p(4))
            })
            return
        }
        files.forEach { f -> attachBox.addView(noteFileRow(f) { saveNow(); reloadAttach() }) }
    }

    // ---- 自动保存：编辑中有改动就排一个 1 分钟后的保存；期间继续改不会重复排，
    //      到点保存一次后再有改动才重新计下一分钟 ----
    val autoHandler = Handler(Looper.getMainLooper())
    var autoPosted = false
    lateinit var autoRunnable: Runnable
    fun scheduleAuto() {
        if (autoPosted) return
        autoPosted = true
        autoHandler.postDelayed(autoRunnable, 60_000L)
    }
    autoRunnable = object : Runnable {
        override fun run() {
            autoPosted = false
            val t = etTitle.text.toString()
            val b = etBody.text.toString()
            if (t == lastTitle && b == lastBody && priv == lastPriv) return
            val wasNew = curId <= 0L
            val id = saveNow()
            if (id > 0L) {
                if (wasNew) reloadAttach()
                tvAuto.text = "已自动保存 " + T.fmtTime(System.currentTimeMillis())
                tvAuto.visibility = View.VISIBLE
                syncChanged()
                refreshNotes()
            } else {
                scheduleAuto()
            }
        }
    }
    val autoWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            val t = etTitle.text.toString()
            val b = etBody.text.toString()
            if (t != lastTitle || b != lastBody || priv != lastPriv) scheduleAuto()
        }
    }
    etTitle.addTextChangedListener(autoWatcher)
    etBody.addTextChangedListener(autoWatcher)
    fun cancelAuto() {
        autoHandler.removeCallbacks(autoRunnable)
        autoPosted = false
    }

    fun addUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val id = saveNow()
        if (id <= 0L) {
            Toast.makeText(this, "先写个标题或正文，再加附件", Toast.LENGTH_SHORT).show()
            return
        }
        var ok = 0
        var tooBig = 0
        uris.forEach { u ->
            runCatching {
                val name = queryDisplayName(u) ?: "附件"
                val mime = contentResolver.getType(u) ?: "application/octet-stream"
                val bytes = contentResolver.openInputStream(u)?.use { it.readBytes() } ?: return@runCatching
                if (bytes.size > MAX_ATTACH) { tooBig++; return@runCatching }
                if (store.addNoteFile(id, name, mime, bytes) != null) ok++
            }
        }
        reloadAttach()
        if (ok > 0) syncChanged()
        refreshNotes()
        val extra = if (tooBig > 0) "，$tooBig 个超过 25MB 没加" else ""
        Toast.makeText(this, "已添加 $ok 个附件$extra", Toast.LENGTH_SHORT).show()
    }

    val btnBack = TextView(this).apply {
        text = "‹ 返回"
        textSize = 14f
        setTextColor(col(R.color.primary))
        setPadding(p(6), p(8), p(10), p(8))
        setOnClickListener {
            cancelAuto()
            saveNow()
            refreshNotes()
            syncChanged()
            dismissNoteEditor()
        }
    }
    val tvBarTitle = TextView(this).apply {
        text = if (src == null) "新建笔记" else "笔记"
        textSize = 15f
        setTypeface(null, Typeface.BOLD)
        setTextColor(col(R.color.text))
        gravity = Gravity.CENTER
    }
    val tvPrivHint = TextView(this).apply {
        text = "🔒 私密笔记：列表里只显示锁卡片，输入密码后才显示标题和正文"
        textSize = 11f
        setTextColor(col(R.color.primary))
        setBackgroundResource(R.drawable.bg_chip)
        setPadding(p(10), p(6), p(10), p(6))
        visibility = View.GONE
    }
    // 私密开关：点一下在「公开 / 私密」之间切换，第一次用会引导设置密码
    val tvPriv = TextView(this).apply {
        textSize = 12f
        setPadding(p(9), p(6), p(9), p(6))
        gravity = Gravity.CENTER
    }
    fun paintPriv() {
        tvPriv.text = if (priv) "🔒 私密" else "🔓 公开"
        tvPriv.setTextColor(col(if (priv) R.color.primary else R.color.textDim))
        tvPriv.setBackgroundResource(if (priv) R.drawable.bg_chip_sel else R.drawable.bg_chip)
        tvPrivHint.visibility = if (priv) View.VISIBLE else View.GONE
    }
    tvPriv.setOnClickListener {
        if (!priv) {
            val turnOn = {
                priv = true
                noteEditingPrivate = true
                paintPriv()
                if (curId > 0L) saveNow()
            }
            if (!Prefs.notePinSet(this)) askSetNotePin { turnOn() }
            else if (!noteUnlocked) askNotePin { turnOn() }
            else turnOn()
        } else {
            priv = false
            noteEditingPrivate = false
            paintPriv()
            if (curId > 0L) saveNow()
            Toast.makeText(this, "已改为公开笔记，保存后出现在普通列表", Toast.LENGTH_SHORT).show()
        }
    }
    paintPriv()
    val btnSave = TextView(this).apply {
        text = "保存"
        textSize = 14f
        setTextColor(col(R.color.primary))
        setPadding(p(10), p(8), p(6), p(8))
        setOnClickListener {
            cancelAuto()
            saveNow()
            tvAuto.text = "已保存 " + T.fmtTime(System.currentTimeMillis())
            tvAuto.visibility = View.VISIBLE
            refreshNotes()
            syncChanged()
            Toast.makeText(this@openNoteEditor, "已保存", Toast.LENGTH_SHORT).show()
        }
    }
    bar.addView(btnBack)
    bar.addView(tvBarTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    bar.addView(tvAuto)
    bar.addView(tvPriv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = p(4) })
    bar.addView(btnSave)
    root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    val sv = ScrollView(this).apply { isFillViewport = true }
    val inner = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(p(12), p(10), p(12), p(24))
    }
    inner.addView(etTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    inner.addView(tvPrivHint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = p(5)
    })
    inner.addView(etBody, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = p(8)
    })

    val attachHead = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, p(12), 0, p(4))
    }
    attachHead.addView(TextView(this).apply {
        text = "附件"
        textSize = 12.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(col(R.color.text))
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    attachHead.addView(TextView(this).apply {
        text = "＋ 图片"
        textSize = 12f
        setTextColor(col(R.color.primary))
        setBackgroundResource(R.drawable.bg_chip)
        setPadding(p(10), p(6), p(10), p(6))
        setOnClickListener {
            onNoteImagesPicked = { uris -> addUris(uris) }
            notePickerPending = true
            runCatching { noteImagesLauncher.launch("image/*") }.onFailure { notePickerPending = false }
        }
    })
    attachHead.addView(TextView(this).apply {
        text = "＋ 文件"
        textSize = 12f
        setTextColor(col(R.color.primary))
        setBackgroundResource(R.drawable.bg_chip)
        setPadding(p(10), p(6), p(10), p(6))
        setOnClickListener {
            onNoteFilesPicked = { uris -> addUris(uris) }
            notePickerPending = true
            runCatching { noteFilesLauncher.launch(arrayOf("*/*")) }.onFailure { notePickerPending = false }
        }
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        leftMargin = p(8)
    })
    inner.addView(attachHead)
    inner.addView(attachBox)
    sv.addView(inner, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

    val dlg = Dialog(this)
    dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    dlg.setContentView(root)
    dlg.setCanceledOnTouchOutside(false)
    dlg.setOnDismissListener {
        cancelAuto()
        saveNow()
        refreshNotes()
        syncChanged()
        noteDialog = null
        noteEditingPrivate = false
    }
    dlg.window?.let { w ->
        w.setBackgroundDrawable(ColorDrawable(col(R.color.bg)))
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    }
    noteDialog = dlg
    dlg.show()
    reloadAttach()
    // 正文里有命中：滚到第一处命中的位置（等布局完成再滚）
    if (hlQ.isNotEmpty()) {
        sv.post {
            sv.post {
                val bodyText = etBody.text.toString()
                val hit = bodyText.indexOf(hlQ, ignoreCase = true)
                if (hit >= 0) {
                    val lay = etBody.layout
                    if (lay != null) {
                        val line = lay.getLineForOffset(hit.coerceIn(0, bodyText.length))
                        val y = (lay.getLineTop(line) - p(36)).coerceAtLeast(0)
                        sv.smoothScrollTo(0, y)
                    }
                }
            }
        }
    }
}

/** 编辑界面的附件行：缩略图（图片）或后缀块，点开查看，右侧 × 删除 */
internal fun MainActivity.noteFileRow(f: NoteFile, onChanged: () -> Unit): View {
    val act = this
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, p(6), 0, p(6))
    }
    val icon = FrameLayout(this).apply {
        setBackgroundResource(R.drawable.bg_edit)
    }
    val exists = runCatching { store.hasNoteFile(f.uuid) }.getOrDefault(false)
    if (f.isImage && exists) {
        val bmp = runCatching {
            val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(store.noteFileOf(f.uuid).absolutePath, opt)
            var s = 1
            while (opt.outWidth / (s * 2) >= p(44)) s *= 2
            BitmapFactory.decodeFile(store.noteFileOf(f.uuid).absolutePath, BitmapFactory.Options().apply { inSampleSize = s })
        }.getOrNull()
        if (bmp != null) {
            icon.addView(ImageView(this).apply {
                setImageBitmap(bmp)
                scaleType = ImageView.ScaleType.CENTER_CROP
            }, FrameLayout.LayoutParams(p(44), p(44)))
        }
    } else {
        icon.addView(TextView(this).apply {
            text = if (f.isImage) "图片" else noteExt(f.name)
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.primary))
        }, FrameLayout.LayoutParams(p(44), p(44)))
    }
    row.addView(icon, LinearLayout.LayoutParams(p(44), p(44)))

    val mid = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(p(10), 0, p(6), 0)
    }
    mid.addView(TextView(this).apply {
        text = f.name
        textSize = 12.5f
        setTextColor(col(R.color.text))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
    })
    mid.addView(TextView(this).apply {
        text = if (exists) fmtSize(f.size) + " · " + f.mime else "还没同步过来 · " + fmtSize(f.size)
        textSize = 10f
        setTextColor(if (exists) col(R.color.textDim) else col(R.color.warn))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    })
    row.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

    val deleteFile: () -> Unit = {
        AlertDialog.Builder(act)
            .setMessage("删掉附件「${f.name}」？")
            .setPositiveButton("删除") { _, _ ->
                store.deleteNoteFile(f.id)
                syncChanged()
                onChanged()
            }
            .setNegativeButton("取消", null)
            .show()
    }
    row.addView(TextView(this).apply {
        text = "×"
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(col(R.color.textDim))
        setPadding(p(8), p(4), 0, p(4))
        setOnClickListener { deleteFile() }
    })
    row.setOnClickListener { openNoteAttachment(f) }
    // 长按附件：可以改用别的应用打开，或者直接删掉
    row.setOnLongClickListener {
        showAttachmentMenu(act, f, exists, onOpenInApp = { act.openNoteAttachment(f) }, onDelete = deleteFile)
        true
    }
    return row
}

/** 附件的长按菜单：App 内打开 / 用其他应用打开 / 删除 */
internal fun MainActivity.showAttachmentMenu(
    act: android.content.Context,
    f: NoteFile,
    exists: Boolean,
    onOpenInApp: () -> Unit,
    onDelete: () -> Unit
) {
    val canExternal = exists && store.noteFileOf(f.uuid).let { it.exists() && it.length() > 0L }
    val items = if (canExternal) arrayOf("在这里打开", "用其他应用打开", "删除附件")
    else arrayOf("删除附件")
    AlertDialog.Builder(act)
        .setTitle(f.name)
        .setItems(items) { _, which ->
            when (items[which]) {
                "在这里打开" -> onOpenInApp()
                "用其他应用打开" -> openNoteExternally(store.noteFileOf(f.uuid), f.mime.ifBlank { guessMime(f.name) })
                else -> onDelete()
            }
        }
        .setNegativeButton("取消", null)
        .show()
}

/** 按后缀猜个 mime，老数据里 mime 为空时用 */
internal fun guessMime(name: String): String {
    val n = name.lowercase()
    return when {
        n.endsWith(".jpg") || n.endsWith(".jpeg") -> "image/jpeg"
        n.endsWith(".png") -> "image/png"
        n.endsWith(".gif") -> "image/gif"
        n.endsWith(".webp") -> "image/webp"
        n.endsWith(".bmp") -> "image/bmp"
        n.endsWith(".heic") -> "image/heic"
        n.endsWith(".pdf") -> "application/pdf"
        n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".log") -> "text/plain"
        n.endsWith(".zip") -> "application/zip"
        n.endsWith(".doc") || n.endsWith(".docx") -> "application/msword"
        n.endsWith(".xls") || n.endsWith(".xlsx") -> "application/vnd.ms-excel"
        n.endsWith(".ppt") || n.endsWith(".pptx") -> "application/vnd.ms-powerpoint"
        else -> "*/*"
    }
}

// ---------------- 在 App 里看附件 ----------------

internal fun MainActivity.openNoteAttachment(f: NoteFile) {
    val file = store.noteFileOf(f.uuid)
    if (!file.exists() || file.length() <= 0L) {
        Toast.makeText(this, "附件还没同步过来，等两台设备连上同一个 WiFi 就会自动取回", Toast.LENGTH_LONG).show()
        return
    }
    when {
        f.isImage -> showImageNote(file, f.name, f.mime)
        isPdfFile(f.name, f.mime) -> showPdfNote(file, f.name, f.mime)
        isTextLike(f.name, f.mime) -> showTextNote(file, f.name)
        else -> showOtherNote(file, f)
    }
}

internal fun MainActivity.showImageNote(f: File, name: String, mime: String = "") {
    // 大图先按屏幕等比降采样，避免一张 4000px 的原图直接把内存顶爆
    val bmp = runCatching {
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, opt)
        var s = 1
        while (opt.outWidth / (s * 2) >= screenW && s < 16) s *= 2
        BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = s })
    }.getOrNull()
    if (bmp == null) {
        Toast.makeText(this, "这张图打不开（可能不是图片）", Toast.LENGTH_SHORT).show()
        return
    }
    val box = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
    val dlg = Dialog(this)
    val zoomView = ZoomImageView(this, bmp, onSingleTap = { dlg.dismiss() }, onLongPress = {
        // 长按图片：可以不进 App 的查看器，直接交给别的应用打开
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(arrayOf("用其他应用打开", "关闭")) { _, which ->
                when (which) {
                    0 -> openNoteExternally(f, mime.ifBlank { guessMime(name) })
                    else -> dlg.dismiss()
                }
            }
            .show()
    })
    debugLastZoomView = zoomView
    box.addView(zoomView,
        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    box.addView(TextView(this).apply {
        text = name
        textSize = 12f
        setTextColor(Color.WHITE)
        setPadding(p(12), p(10), p(12), p(10))
    }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        gravity = Gravity.TOP or Gravity.START
    })
    // 右上角给个明确的关闭：只看图时不一定想到按返回键
    box.addView(TextView(this).apply {
        text = "关闭"
        textSize = 13f
        setTextColor(Color.WHITE)
        setPadding(p(14), p(10), p(14), p(10))
        setOnClickListener { dlg.dismiss() }
    }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        gravity = Gravity.TOP or Gravity.END
    })

    dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    dlg.setContentView(box)
    dlg.window?.let { w ->
        w.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    dlg.show()
}

internal fun MainActivity.showTextNote(f: File, name: String) {
    val text = runCatching {
        val bytes = f.inputStream().use { it.readBytes() }
        val cut = bytes.size > 400 * 1024
        val slice = if (cut) bytes.copyOf(400 * 1024) else bytes
        String(slice, Charsets.UTF_8) + if (cut) "\n\n…（文件较大，这里只显示前 400KB）" else ""
    }.getOrDefault("读不出这个文件的内容")
    val sv = ScrollView(this)
    val tv = TextView(this).apply {
        this.text = text
        textSize = 12.5f
        typeface = Typeface.MONOSPACE
        setTextColor(col(R.color.text))
        setTextIsSelectable(true)
        setPadding(p(14), p(12), p(14), p(20))
    }
    sv.addView(tv)
    AlertDialog.Builder(this)
        .setTitle(name)
        .setView(sv)
        .setPositiveButton("关闭", null)
        .show()
}

internal fun MainActivity.showOtherNote(f: File, nf: NoteFile) {
    val info = "类型：${nf.mime.ifBlank { "未知" }}\n大小：${fmtSize(f.length())}\n\n这类文件 App 里不能直接预览，可以交给系统里能打开它的应用。"
    AlertDialog.Builder(this)
        .setTitle(nf.name)
        .setMessage(info)
        .setPositiveButton("用其他应用打开") { _, _ -> openNoteExternally(f, nf.mime) }
        .setNegativeButton("关闭", null)
        .show()
}

internal fun MainActivity.openNoteExternally(f: File, mime: String) {
    runCatching {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        val it = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime.ifBlank { "*/*" })
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(it)
    }.onFailure {
        Toast.makeText(this, "没有能打开这种文件的应用", Toast.LENGTH_SHORT).show()
    }
}

/** 从 content:// 里取原始文件名 */
internal fun MainActivity.queryDisplayName(uri: Uri): String? = runCatching {
    var name: String? = null
    contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (i >= 0 && c.moveToFirst()) name = c.getString(i)
    }
    name
}.getOrNull()