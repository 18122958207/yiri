package com.yiri.days

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

/**
 * 同名任务统计：把「叫这个名字的任务」的全部记录摊开看。
 *
 * 上面一块是月视图（每天一格，颜色深浅=当天专注多少），点某天只看那天的记录，再点一下取消；
 * 下面是一份按天倒序的清单：专注时段（起止 + 时长）和完成时间都列出来。
 */
internal fun MainActivity.openTaskStats(title: String) {
    // 统计页是纯展示，万一哪里算错也别把 App 带崩
    val ok = runCatching { TaskStats.show(this, store, title) }
    if (ok.isFailure) {
        android.util.Log.e("yiri", "stats failed", ok.exceptionOrNull())
        android.widget.Toast.makeText(this, "统计页打不开，先把这条反馈给我", android.widget.Toast.LENGTH_SHORT).show()
    }
}

private object TaskStats {

    private data class Row(
        val ts: Long,
        val text: String,
        val kind: Int  // 0 专注 1 完成
    )

    fun show(act: MainActivity, store: Store, title: String) {
        val c = act
        val d = c.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()

        val sessions = runCatching { store.sessionsByTitle(title) }.getOrDefault(emptyList())
        val done = runCatching { store.doneTasksByTitle(title) }.getOrDefault(emptyList())

        // 摊平成一行行记录
        val rows = ArrayList<Row>()
        sessions.forEach { s ->
            val end = s.endMs ?: s.startMs
            val ms = (end - s.startMs - s.pausedMs).coerceAtLeast(0L)
            rows.add(
                Row(
                    s.startMs,
                    T.fmtTime(s.startMs) + "–" + T.fmtTime(end) + " · 专注 " + T.fmtDurCn(ms),
                    0
                )
            )
        }
        done.forEach { t ->
            val at = t.doneAt ?: t.startMs ?: 0L
            if (at > 0L) rows.add(Row(at, T.fmtTime(at) + " · 完成", 1))
        }
        rows.sortBy { it.ts }

        val byDay = LinkedHashMap<Long, MutableList<Row>>()
        rows.forEach { r ->
            val k = T.dayStart(r.ts)
            byDay.getOrPut(k) { ArrayList() }.add(r)
        }
        val focusOfDay = HashMap<Long, Long>()
        sessions.forEach { s ->
            val end = s.endMs ?: s.startMs
            val ms = (end - s.startMs - s.pausedMs).coerceAtLeast(0L)
            val k = T.dayStart(s.startMs)
            focusOfDay[k] = (focusOfDay[k] ?: 0L) + ms
        }
        val doneOfDay = HashMap<Long, Int>()
        done.forEach { t ->
            val at = t.doneAt ?: return@forEach
            val k = T.dayStart(at)
            doneOfDay[k] = (doneOfDay[k] ?: 0) + 1
        }

        val totalFocus = focusOfDay.values.sum()
        val totalDone = done.size

        val bg = ContextCompat.getColor(c, R.color.bg)
        val panel = ContextCompat.getColor(c, R.color.panel)
        val textC = ContextCompat.getColor(c, R.color.text)
        val dim = ContextCompat.getColor(c, R.color.textDim)
        val line = ContextCompat.getColor(c, R.color.line)
        val primary = ContextCompat.getColor(c, R.color.primary)
        val green = ContextCompat.getColor(c, R.color.doneGreen)

        fun card(): LinearLayout = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                setColor(panel)
                cornerRadius = dp(14f).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10f) }
        }

        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(6f), dp(14f), dp(10f))
            setBackgroundColor(bg)
        }

        // ---- 头：任务名 + 总账 ----
        root.addView(TextView(c).apply {
            text = title
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textC)
        })
        root.addView(TextView(c).apply {
            text = "累计专注 " + T.fmtDurCn(totalFocus) + " · 完成 " + totalDone + " 次 · " +
                rows.size + " 条记录"
            textSize = 12f
            setTextColor(dim)
            setPadding(0, dp(4f), 0, dp(10f))
        })

        // ---- 月视图 ----
        val monthCard = card()
        var month: YearMonth = YearMonth.now()
        var selDay: Long = 0L

        val monthTitle = TextView(c).apply {
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textC)
            gravity = Gravity.CENTER
        }
        val btnPrev = navBtn(c, "‹", dim)
        val btnNext = navBtn(c, "›", dim)
        val btnNow = navBtn(c, "本月", primary)
        val head = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(btnPrev, LinearLayout.LayoutParams(dp(36f), dp(32f)))
        head.addView(monthTitle, LinearLayout.LayoutParams(0, dp(32f), 1f))
        head.addView(btnNow, LinearLayout.LayoutParams(dp(52f), dp(32f)))
        head.addView(btnNext, LinearLayout.LayoutParams(dp(36f), dp(32f)))
        monthCard.addView(head)

        val weekRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4f), 0, dp(2f))
        }
        listOf("一", "二", "三", "四", "五", "六", "日").forEach { w ->
            weekRow.addView(TextView(c).apply {
                text = w
                textSize = 10f
                setTextColor(dim)
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(0, dp(18f), 1f))
        }
        monthCard.addView(weekRow)

        val grid = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        monthCard.addView(grid)

        val monthSum = TextView(c).apply {
            textSize = 11f
            setTextColor(dim)
            setPadding(0, dp(6f), 0, 0)
        }
        monthCard.addView(monthSum)
        root.addView(monthCard)

        // ---- 列表 ----
        val listCard = card()
        val listHead = TextView(c).apply {
            textSize = 12f
            setTextColor(dim)
            text = "全部记录"
        }
        listCard.addView(listHead)
        val listBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        listCard.addView(listBox)
        root.addView(listCard)

        fun rebuildList() {
            listBox.removeAllViews()
            val days = if (selDay > 0L) listOf(selDay) else byDay.keys.sortedDescending()
            listHead.text = if (selDay > 0L)
                T.fmtDateOnly(selDay) + " · 这一天"
            else "全部记录 · " + byDay.size + " 天"
            if (days.isEmpty()) {
                listBox.addView(TextView(c).apply {
                    text = "还没有记录。开始计时，或者把任务标记完成，这里就会长出来。"
                    textSize = 12f
                    setTextColor(dim)
                    setPadding(0, dp(10f), 0, 0)
                })
                return
            }
            days.forEach { ds ->
                val items = byDay[ds].orEmpty().sortedBy { it.ts }
                if (items.isEmpty()) return@forEach
                val f = focusOfDay[ds] ?: 0L
                val dn = doneOfDay[ds] ?: 0
                listBox.addView(TextView(c).apply {
                    text = T.fmtDateOnly(ds) + " " + T.weekday(ds) +
                        (if (f > 0) " · 专注 " + T.fmtDurCn(f) else "") +
                        (if (dn > 0) " · 完成 " + dn + " 项" else "")
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(textC)
                    setPadding(0, dp(10f), 0, dp(2f))
                })
                items.forEach { r ->
                    val tv = TextView(c).apply {
                        text = r.text
                        textSize = 12f
                        setTextColor(if (r.kind == 1) green else dim)
                        setPadding(dp(2f), dp(3f), 0, dp(3f))
                    }
                    listBox.addView(tv)
                }
                listBox.addView(View(c).apply { setBackgroundColor(line) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
            }
        }

        fun rebuildGrid() {
            grid.removeAllViews()
            val first = month.atDay(1)
            val lead = (first.dayOfWeek.value + 6) % 7  // 周一开头
            val days = month.lengthOfMonth()
            var day = 1
            for (r in 0 until 6) {
                val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
                for (col in 0 until 7) {
                    val idx = r * 7 + col
                    if (idx < lead || day > days) {
                        row.addView(View(c), LinearLayout.LayoutParams(0, dp(34f), 1f))
                        continue
                    }
                    val dd = day
                    val ds = T.dayStartOf(first.withDayOfMonth(dd))
                    val focus = focusOfDay[ds] ?: 0L
                    val doneN = doneOfDay[ds] ?: 0
                    val has = focus > 0L || doneN > 0
                    val level = when {
                        focus >= 120 * 60_000L -> 170
                        focus >= 60 * 60_000L -> 120
                        focus >= 30 * 60_000L -> 80
                        focus > 0L -> 46
                        doneN > 0 -> 30
                        else -> 0
                    }
                    val tv = TextView(c).apply {
                        text = dd.toString()
                        textSize = 11f
                        gravity = Gravity.CENTER
                        setTextColor(if (level >= 120) 0xFFFFFFFF.toInt() else textC)
                        if (ds == T.dayStart(System.currentTimeMillis())) {
                            setTypeface(typeface, Typeface.BOLD)
                        }
                        background = GradientDrawable().apply {
                            cornerRadius = dp(9f).toFloat()
                            if (level > 0) setColor((primary and 0x00FFFFFF) or (level shl 24)) else setColor(0x00000000)
                            if (ds == selDay) {
                                setStroke(dp(1.6f), primary)
                            } else if (ds == T.dayStart(System.currentTimeMillis())) {
                                setStroke(dp(1f), ContextCompat.getColor(c, R.color.line))
                            }
                        }
                        setOnClickListener {
                            selDay = if (selDay == ds) 0L else ds
                            rebuildGrid()
                            rebuildList()
                        }
                    }
                    val cell = LinearLayout.LayoutParams(0, dp(34f), 1f)
                    cell.setMargins(dp(1.5f), dp(1.5f), dp(1.5f), dp(1.5f))
                    row.addView(tv, cell)
                    day++
                }
                grid.addView(row)
                if (day > days) break
            }
            monthTitle.text = month.year.toString() + " 年 " + month.monthValue + " 月"
            var fm = 0L
            var fc = 0L
            focusOfDay.forEach { (k, v) ->
                val ld = T.dateOf(k)
                if (ld.year == month.year && ld.monthValue == month.monthValue) {
                    fm += v
                    if (v > 0) fc++
                }
            }
            var dc = 0
            doneOfDay.forEach { (k, v) ->
                val ld = T.dateOf(k)
                if (ld.year == month.year && ld.monthValue == month.monthValue) dc += v
            }
            monthSum.text = "本月 专注 " + T.fmtDurCn(fm) + " · 完成 " + dc + " 项 · 有记录 " + fc + " 天"
        }

        btnPrev.setOnClickListener {
            month = month.minusMonths(1)
            rebuildGrid()
        }
        btnNext.setOnClickListener {
            month = month.plusMonths(1)
            rebuildGrid()
        }
        btnNow.setOnClickListener {
            month = YearMonth.now()
            selDay = 0L
            rebuildGrid()
            rebuildList()
        }

        rebuildGrid()
        rebuildList()

        val scroll = ScrollView(c).apply {
            addView(root)
            setBackgroundColor(bg)
        }
        AlertDialog.Builder(c)
            .setView(scroll)
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun navBtn(c: Context, label: String, color: Int): TextView = TextView(c).apply {
        text = label
        textSize = 15f
        setTextColor(color)
        gravity = Gravity.CENTER
    }
}

private val dateFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")