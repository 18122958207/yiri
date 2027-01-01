package com.yiri.days.control

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/** 使用页：今日总量 + 时间轴 + 每小时分布 + 应用明细（每个应用一条迷你时间条）。 */
object UsageTab {

    private val colors = intArrayOf(
        Color.parseColor("#12B886"), Color.parseColor("#6C63D9"), Color.parseColor("#E8A317"),
        Color.parseColor("#3B82F6"), Color.parseColor("#E8618C"), Color.parseColor("#0EA5A5"),
        Color.parseColor("#8B5CF6"), Color.parseColor("#EF7A4A")
    )

    fun build(a: AppCompatActivity): View {
        val (scroll, col) = scrollPage(a)
        val now = System.currentTimeMillis()
        val key = ScTime.dayKey(now)
        val dayStart = ScTime.dayStart(now)
        val segs = ScUsage.segments(key)

        val shared = ScStore.cfg.usageShared
        val localTotal = ScUsage.totalSec(key)
        val total = maxOf(localTotal, ScUsageSync.totalSec(a, key, shared))
        val opens = ScUsage.openTotal(key)
        val active = segs.map { it.pkg }.distinct().size

        col.addView(V.header(a, "使用", "今天 · " + ScTime.dayLabel(now) + " " + ScTime.weekName(now), { a.finish() }))

        val sum = V.card(a)
        val stats = LinearLayout(a)
        stats.orientation = LinearLayout.HORIZONTAL
        stats.addView(V.stat(a, ScTime.duration(total), "总时长"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        stats.addView(V.stat(a, opens.toString(), "打开次数"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        stats.addView(V.stat(a, active.toString(), "使用应用"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sum.addView(stats)
        val devs = ScUsageSync.deviceCount(a, key, shared)
        val modeTxt = if (shared) {
            if (devs > 1) "全设备共用 · " + devs + " 台设备合计（本机 " + ScTime.duration(localTotal) + "）"
            else "全设备共用 · 目前只同步到本机，另一台连上后会合并显示"
        } else "仅该设备 · 只统计本机使用时长"
        val mode = V.text(a, modeTxt, 11f, C.muted)
        mode.setPadding(0, a.dp(6f), 0, 0)
        sum.addView(mode)
        if (shared) {
            val totals = ScUsageSync.deviceTotals(a, key, true)
            if (totals.size > 1) {
                totals.forEach { (dev, name, sec) ->
                    val row = LinearLayout(a)
                    row.orientation = LinearLayout.HORIZONTAL
                    row.gravity = Gravity.CENTER_VERTICAL
                    row.setPadding(0, a.dp(4f), 0, 0)
                    val dot = View(a)
                    val d = a.dp(8f)
                    val bg = android.graphics.drawable.GradientDrawable()
                    bg.shape = android.graphics.drawable.GradientDrawable.OVAL
                    bg.setColor(ScUsageSync.colorOf(dev))
                    dot.background = bg
                    row.addView(dot, LinearLayout.LayoutParams(d, d).apply { rightMargin = a.dp(6f) })
                    val nm = V.text(a, name + (if (dev == com.yiri.days.Prefs.deviceTag(a)) "（本机）" else ""), 12f, C.ink)
                    row.addView(nm, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(V.text(a, ScTime.duration(sec), 12f, C.muted))
                    sum.addView(row)
                }
            }
        }
        col.addView(sum)

        // 时间轴
        val tlCard = V.card(a)
        tlCard.addView(V.text(a, "时间轴", 15f, C.ink, true))
        val sub = V.text(a, "每条泳道是一个应用，色块是它被使用的时间段", 11f, C.muted)
        sub.setPadding(0, a.dp(4f), 0, a.dp(10f))
        tlCard.addView(sub)

        val top = ScUsage.ranking(key, 6).filter { it.second > 0 }
        if (top.isEmpty() || segs.isEmpty()) {
            tlCard.addView(emptyHint(a, "今天还没有使用记录"))
        } else {
            val rows = top.mapIndexed { i, pair ->
                Timeline.Row(
                    ScApps.label(a, pair.first),
                    colors[i % colors.size],
                    ScUsage.segmentsOf(pair.first, key).map { it.start to it.end }
                )
            }
            val tl = Timeline(a)
            tl.laneHeight = 26f
            tl.labelWidth = 66f
            tl.set(rows, dayStart, now)
            tlCard.addView(tl, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, tl.desiredHeight(rows.size)))
        }
        col.addView(tlCard)

        // 每小时
        val hourCard = V.card(a)
        hourCard.addView(V.text(a, "每小时", 15f, C.ink, true))
        val hourly = ScUsage.hourly(key)
        val hsub = V.text(a, peakText(hourly), 11f, C.muted)
        hsub.setPadding(0, a.dp(4f), 0, a.dp(8f))
        hourCard.addView(hsub)
        val bars = Bars(a)
        bars.labelEvery = 3
        bars.set((0..23).map { h ->
            Bars.Bar(if (h % 3 == 0) h.toString() else "", hourly[h], ScTime.hour(now) == h)
        })
        hourCard.addView(bars, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(120f)))
        col.addView(hourCard)

        // 应用明细
        col.addView(V.section(a, "应用明细"))
        val list = ScUsage.ranking(key, 30)
        if (list.isEmpty()) {
            col.addView(emptyHint(a, "今天没有使用记录"))
        }
        list.forEachIndexed { i, pair ->
            col.addView(appCard(a, pair.first, pair.second, colors[i % colors.size], key, dayStart, now))
        }

        return scroll
    }

    private fun appCard(
        a: AppCompatActivity,
        pkg: String,
        sec: Long,
        color: Int,
        key: String,
        dayStart: Long,
        now: Long
    ): View {
        val card = V.card(a, 14f)
        val row = LinearLayout(a)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(appIcon(a, pkg, 30f), LinearLayout.LayoutParams(a.dp(30f), a.dp(30f)).apply { marginEnd = a.dp(10f) })

        val texts = LinearLayout(a)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(V.text(a, ScApps.label(a, pkg), 14f, C.ink, true))
        val d = V.text(a, ScTime.duration(sec) + " · " + ScUsage.openCount(pkg, key) + " 次", 11f, C.muted)
        d.setPadding(0, a.dp(2f), 0, 0)
        texts.addView(d)
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val spans = ScUsage.segmentsOf(pkg, key).map { it.start to it.end }
        val tl = Timeline(a)
        tl.labelWidth = 0f
        tl.showRuler = false
        tl.laneHeight = 18f
        tl.set(listOf(Timeline.Row("", color, spans)), dayStart, now)
        tl.layoutParams = LinearLayout.LayoutParams(a.dp(86f), a.dp(20f))
        row.addView(tl)
        card.addView(row)
        return card
    }

    private fun peakText(hourly: List<Long>): String {
        val max = hourly.maxOrNull() ?: 0L
        if (max <= 0) return "今天还没有记录"
        val h = hourly.indexOf(max)
        return "最集中在 " + h + ":00–" + (h + 1) + ":00（" + ScTime.duration(max) + "）"
    }
}
