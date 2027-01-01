package com.yiri.days.control

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** 监督页：总开关 + 多条监督任务（连玩 / 累计 / 次数，可混合）。 */
object SuperviseTab {

    fun build(a: AppCompatActivity): View {
        val (scroll, col) = scrollPage(a)
        val now = System.currentTimeMillis()
        val minute = ScTime.minute(now)
        val dow = ScTime.dow(now)

        val running = ScStore.cfg.superviseTasks.filter { it.running(minute, dow) && it.enabled && it.hasMode() }
        val locked = ScStore.cfg.superviseTasks.map { ScStore.runtimeOf(it) }.filter { it.lockUntil > now }

        val sub = when {
            !ScStore.cfg.master -> "总开关已关，规则全部暂停"
            locked.isNotEmpty() -> "有 " + locked.size + " 条任务正在锁机"
            running.isEmpty() -> "当前没有生效中的任务"
            else -> running.size.toString() + " 条任务正在生效"
        }
        col.addView(V.header(a, "监督", sub, { a.finish() }))

        // 总开关
        val master = V.card(a)
        val line = LinearLayout(a)
        line.orientation = LinearLayout.HORIZONTAL
        line.gravity = Gravity.CENTER_VERTICAL

        val dot = LinearLayout(a)
        dot.gravity = Gravity.CENTER
        dot.background = V.round(if (ScStore.cfg.master) C.greenSoft else Color.parseColor("#F0F2F8"), 12f, a)
        val glyph = V.text(a, if (ScStore.cfg.master) "✓" else "‖", 15f, if (ScStore.cfg.master) C.greenDark else C.muted, true)
        glyph.gravity = Gravity.CENTER
        dot.addView(glyph)
        line.addView(dot, LinearLayout.LayoutParams(a.dp(34f), a.dp(34f)).apply { marginEnd = a.dp(12f) })

        val texts = LinearLayout(a)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(V.text(a, if (ScStore.cfg.master) "监督运行中" else "监督已暂停", 16f, C.ink, true))
        val t2 = V.text(
            a,
            if (ScStore.cfg.master) "今天已用 " + ScTime.duration(ScUsage.totalSec())
            else "打开开关后开始执行监督任务",
            11f, C.muted
        )
        t2.setPadding(0, a.dp(3f), 0, 0)
        texts.addView(t2)
        line.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val sw = androidx.appcompat.widget.SwitchCompat(a)
        sw.isChecked = ScStore.cfg.master
        sw.setOnCheckedChangeListener { _, on ->
            ScStore.setMaster(on)
            if (on) ScGuard.start(a) else ScGuard.stop(a)
            (a as ScShell).render(0)
        }
        line.addView(sw)
        master.addView(line)
        col.addView(master)

        // 权限提醒
        if (!ScPerms.coreReady(a)) {
            val card = V.card(a)
            card.addView(V.text(a, "还差一步才能生效", 15f, C.ink, true))
            val d = V.text(a, permText(a), 12f, C.muted)
            d.setPadding(0, a.dp(6f), 0, a.dp(12f))
            card.addView(d)
            val b = V.primary(a, "去开启权限")
            b.setOnClickListener { a.startActivity(android.content.Intent(a, ScPermPage::class.java)) }
            card.addView(b)
            col.addView(card)
        }

        // 任务列表
        val head = LinearLayout(a)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.setPadding(0, a.dp(4f), 0, a.dp(8f))
        head.addView(V.section(a, "监督任务"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val add = V.text(a, "＋ 新建", 13f, C.greenDark, true)
        add.setOnClickListener { (a as ScShell).newTask(ScTaskEditPage.KIND_SUP) }
        head.addView(add)
        col.addView(head)

        if (ScStore.cfg.superviseTasks.isEmpty()) {
            col.addView(emptyHint(a, "还没有监督任务，点右上角新建"))
        }

        ScStore.cfg.superviseTasks.forEach { task ->
            col.addView(taskCard(a, task, now, minute, dow))
        }

        val tip = V.text(a, "连续玩机锁机会循环执行；累计时长与使用次数用完后，当天到 00:00 才会恢复。", 11f, C.muted)
        tip.setPadding(a.dp(4f), a.dp(6f), a.dp(4f), 0)
        col.addView(tip)

        return scroll
    }

    private fun taskCard(
        a: AppCompatActivity,
        task: SuperviseTask,
        now: Long,
        minute: Int,
        dow: Int
    ): View {
        val card = V.card(a)
        val rt = ScStore.runtimeOf(task)

        val top = LinearLayout(a)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL

        val badge = LinearLayout(a)
        badge.gravity = Gravity.CENTER
        badge.background = V.round(if (task.enabled) C.violetSoft else Color.parseColor("#F0F2F8"), 12f, a)
        val g = V.text(a, "⏱", 16f, if (task.enabled) C.violet else C.muted)
        g.gravity = Gravity.CENTER
        badge.addView(g, LinearLayout.LayoutParams(a.dp(34f), a.dp(34f)))
        top.addView(badge, LinearLayout.LayoutParams(a.dp(34f), a.dp(34f)).apply { marginEnd = a.dp(12f) })

        val names = LinearLayout(a)
        names.orientation = LinearLayout.VERTICAL
        names.addView(V.text(a, task.name, 15f, C.ink, true))
        val whenText = V.text(a, task.daysText() + " · " + task.range(), 11f, C.muted)
        whenText.setPadding(0, a.dp(3f), 0, 0)
        names.addView(whenText)
        top.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val sw = androidx.appcompat.widget.SwitchCompat(a)
        sw.isChecked = task.enabled
        sw.setOnCheckedChangeListener { _, on ->
            task.enabled = on
            ScStore.saveConfig()
            (a as ScShell).render(0)
        }
        top.addView(sw)
        card.addView(top)

        card.addView(V.divider(a))

        card.addView(rule(a, "模式", task.modesText(), C.ink))
        card.addView(rule(a, "范围", task.scopeText(), C.ink))
        if (task.perAppOn) card.addView(rule(a, "按应用", task.perAppText(), C.ink))

        val state = stateText(task, rt, now)
        card.addView(rule(a, "状态", state.first, state.second))

        if (task.whitelist.isNotEmpty()) {
            card.addView(rule(a, "任务白名单", task.whitelist.size.toString() + " 个应用", C.muted))
        }

        card.setOnClickListener { (a as ScShell).editSupervise(task.id) }
        return card
    }

    private fun stateText(
        task: SuperviseTask,
        rt: TaskRuntime,
        now: Long
    ): Pair<String, Int> {
        if (!task.enabled) return "已关闭" to C.muted
        if (rt.lockUntil > now) {
            val kind = when (rt.lockKind) {
                LockKind.TOTAL -> "额度用完"
                LockKind.TIMES -> "次数用完"
                else -> "休息中"
            }
            return kind + " · " + ScTime.countdown(rt.lockUntil - now) to C.red
        }
        val parts = ArrayList<String>()
        if (task.perAppOn && task.perApp.isNotEmpty()) parts.add("按应用 " + task.perApp.size + " 个")
        if (task.consecutiveOn) parts.add("额度剩 " + ScTime.duration(rt.balanceSec))
        if (task.totalOn) parts.add("已玩 " + ScTime.duration(rt.playSec))
        if (task.timesOn) parts.add("已开 " + rt.opens + " 次")
        return if (parts.isEmpty()) "未设置限制" to C.muted else parts.joinToString(" · ") to C.greenDark
    }

    private fun rule(a: Context, label: String, value: String, color: Int): LinearLayout {
        val row = LinearLayout(a)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, a.dp(5f), 0, a.dp(5f))
        val l = V.text(a, label, 12f, C.muted)
        l.minWidth = a.dp(64f)
        row.addView(l)
        val v = V.text(a, value, 12f, color)
        row.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun permText(a: Context): String {
        val list = ArrayList<String>()
        if (!ScPerms.usage(a)) list.add("使用情况访问")
        if (!ScPerms.overlay(a)) list.add("悬浮窗")
        return "缺少「" + list.joinToString("、") + "」权限，监督与锁机无法工作"
    }
}
