package com.yiri.days.control

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/** 睡眠页：多条睡眠任务，进入时段整机锁到结束。 */
object SleepTab {

    fun build(a: AppCompatActivity): View {
        val (scroll, col) = scrollPage(a)
        val now = System.currentTimeMillis()
        val minute = ScTime.minute(now)
        val dow = ScTime.dow(now)

        val active = ScStore.cfg.sleepTasks.firstOrNull { it.running(minute, dow) }
        col.addView(V.header(a, "睡眠", if (active != null) "睡眠时段进行中" else sleepNext(now, minute, dow), { a.finish() }))

        // 状态卡
        val card = V.card(a)
        if (active != null) {
            val left = active.until(now) - now
            card.addView(V.text(a, "现在该睡觉了", 13f, C.muted))
            val big = V.text(a, ScTime.countdown(left), 34f, C.ink, true)
            big.setPadding(0, a.dp(6f), 0, 0)
            card.addView(big)
            val d = V.text(a, "「" + active.name + "」" + active.range() + " · " + ScTime.clock(active.until(now)) + " 自动解除", 12f, C.muted)
            d.setPadding(0, a.dp(6f), 0, 0)
            card.addView(d)
        } else {
            card.addView(V.text(a, "当前不在睡眠时段", 13f, C.muted))
            val big = V.text(a, nextText(now, minute, dow), 26f, C.ink, true)
            big.setPadding(0, a.dp(8f), 0, 0)
            card.addView(big)
            val d = V.text(a, "进入睡眠时段后，白名单以外的应用全部锁定", 12f, C.muted)
            d.setPadding(0, a.dp(8f), 0, 0)
            card.addView(d)
        }
        col.addView(card)

        // 列表头
        val head = LinearLayout(a)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.setPadding(0, a.dp(4f), 0, a.dp(8f))
        head.addView(V.section(a, "睡眠任务"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val add = V.text(a, "＋ 新建", 13f, C.greenDark, true)
        add.setOnClickListener { (a as ScShell).newTask(ScTaskEditPage.KIND_SLEEP) }
        head.addView(add)
        col.addView(head)

        if (ScStore.cfg.sleepTasks.isEmpty()) {
            col.addView(emptyHint(a, "还没有睡眠任务，点右上角新建"))
        }

        ScStore.cfg.sleepTasks.forEach { task ->
            col.addView(item(a, task, minute, dow))
        }

        val tip = V.text(a, "睡眠任务只锁定白名单之外的应用；睡醒前一直有效，不会因为「打开次数」或「玩机时长」被提前解除。", 11f, C.muted)
        tip.setPadding(a.dp(4f), a.dp(6f), a.dp(4f), 0)
        col.addView(tip)

        return scroll
    }

    private fun item(a: AppCompatActivity, task: SleepTask, minute: Int, dow: Int): View {
        val card = V.card(a)
        val top = LinearLayout(a)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL

        val badge = LinearLayout(a)
        badge.gravity = Gravity.CENTER
        badge.background = V.round(if (task.enabled) C.violetSoft else Color.parseColor("#F0F2F8"), 12f, a)
        val g = V.text(a, "☾", 16f, if (task.enabled) C.violet else C.muted, true)
        g.gravity = Gravity.CENTER
        badge.addView(g)
        top.addView(badge, LinearLayout.LayoutParams(a.dp(34f), a.dp(34f)).apply { marginEnd = a.dp(12f) })

        val names = LinearLayout(a)
        names.orientation = LinearLayout.VERTICAL
        names.addView(V.text(a, task.name, 15f, C.ink, true))
        val sub = V.text(a, task.range() + " · " + task.hours(), 11f, C.muted)
        sub.setPadding(0, a.dp(3f), 0, 0)
        names.addView(sub)
        top.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val sw = androidx.appcompat.widget.SwitchCompat(a)
        sw.isChecked = task.enabled
        sw.setOnCheckedChangeListener { _, on ->
            task.enabled = on
            ScStore.saveConfig()
            (a as ScShell).render(1)
        }
        top.addView(sw)
        card.addView(top)

        val row = LinearLayout(a)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, a.dp(9f), 0, 0)
        val days = V.text(a, task.daysText(), 11f, C.ink)
        days.background = V.round(Color.parseColor("#F1F4FA"), 8f, a)
        days.setPadding(a.dp(8f), a.dp(3f), a.dp(8f), a.dp(3f))
        row.addView(days)
        if (task.running(minute, dow)) {
            val on = V.text(a, "生效中", 11f, Color.WHITE, true)
            on.background = V.round(C.green, 8f, a)
            on.setPadding(a.dp(8f), a.dp(3f), a.dp(8f), a.dp(3f))
            row.addView(on, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = a.dp(8f) })
        }
        card.addView(row)

        card.setOnClickListener { (a as ScShell).editSleep(task.id) }
        return card
    }

    private fun sleepNext(now: Long, minute: Int, dow: Int): String {
        val t = next(now, minute, dow) ?: return "没有生效中的睡眠任务"
        return "下次 " + ScTime.clock(t.startMin) + " 开始"
    }

    private fun nextText(now: Long, minute: Int, dow: Int): String {
        val t = next(now, minute, dow) ?: return "—"
        var best = Long.MAX_VALUE
        for (d in 0..7) {
            val day = (dow + d) % 7
            if (!t.onDay(day)) continue
            var ts = ScTime.dayStart(now) + d * ScTime.DAY + t.startMin * 60_000L
            if (ts <= now) continue
            if (ts < best) best = ts
        }
        if (best == Long.MAX_VALUE) return "—"
        val left = best - now
        return ScTime.countdown(left) + " 后开始"
    }

    private fun next(now: Long, minute: Int, dow: Int): SleepTask? =
        ScStore.cfg.sleepTasks.filter { it.enabled }.minByOrNull { d ->
            var best = Long.MAX_VALUE
            for (i in 0..7) {
                val day = (dow + i) % 7
                if (!d.onDay(day)) continue
                val ts = ScTime.dayStart(now) + i * ScTime.DAY + d.startMin * 60_000L
                if (ts > now) best = minOf(best, ts)
            }
            best
        }
}
