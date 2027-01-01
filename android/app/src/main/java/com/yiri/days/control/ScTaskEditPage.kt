package com.yiri.days.control

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/** 任务编辑页：监督任务与睡眠任务共用，改动即保存。 */
class ScTaskEditPage : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_KIND = "kind"
        const val KIND_SUP = "sup"
        const val KIND_SLEEP = "sleep"
    }

    private var id = 0
    private var kind = KIND_SUP
    private var sup: SuperviseTask? = null
    private var sleep: SleepTask? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScStore.init(this)
        id = intent.getIntExtra(EXTRA_ID, 0)
        kind = intent.getStringExtra(EXTRA_KIND) ?: KIND_SUP
        load()
        render()
    }

    override fun onResume() {
        super.onResume()
        if (sup != null || sleep != null) render()
    }

    private fun load() {
        if (kind == KIND_SLEEP) {
            sleep = ScStore.cfg.sleepTasks.firstOrNull { it.id == id }
            if (sleep == null) {
                val t = SleepTask(id = ScStore.cfg.nextTaskId(), name = "睡眠任务")
                ScStore.cfg.sleepTasks.add(t)
                ScStore.saveConfig()
                sleep = t
                id = t.id
            }
        } else {
            sup = ScStore.cfg.superviseTasks.firstOrNull { it.id == id }
            if (sup == null) {
                val t = SuperviseTask(id = ScStore.cfg.nextTaskId(), name = "监督任务")
                ScStore.cfg.superviseTasks.add(t)
                ScStore.saveConfig()
                sup = t
                id = t.id
            }
        }
    }

    private fun save() {
        ScStore.saveConfig()
        render()
    }

    private fun render() {
        val col = V.page(this, 30f)
        val back = { finish() }
        val done = V.text(this, "完成", 14f, C.greenDark, true)
        done.setOnClickListener { finish() }
        col.addView(V.header(this, if (kind == KIND_SLEEP) "睡眠任务" else "监督任务", null, back, done))

        if (kind == KIND_SLEEP) renderSleep(col) else renderSup(col)
    }

    // ---------------- 监督任务 ----------------

    private fun renderSup(col: LinearLayout) {
        val t = sup ?: return

        val base = V.card(this)
        base.addView(V.switchRow(this, "启用这条任务", "关闭后不再参与判断", t.enabled) { on ->
            t.enabled = on
            save()
        })
        base.addView(V.divider(this))
        base.addView(V.row(this, "名称", t.name) {
            ScAsk.text(this, "任务名称", "如：工作日白天", t.name) { v ->
                t.name = v
                save()
            }
        })
        base.addView(V.divider(this))
        base.addView(V.row(this, "重复", t.daysText()) {
            ScAsk.days(this, t.days) { mask ->
                t.days = if (mask == 0) t.days else mask
                save()
            }
        })
        col.addView(base)

        col.addView(V.section(this, "生效时段"))
        val time = V.card(this)
        time.addView(V.row(this, "开始", ScTime.clock(t.startMin)) {
            ScAsk.time(this, t.startMin) { m ->
                t.startMin = m
                save()
            }
        })
        time.addView(V.divider(this))
        time.addView(V.row(this, "结束", ScTime.clock(t.endMin)) {
            ScAsk.time(this, t.endMin) { m ->
                t.endMin = m
                save()
            }
        })
        val tip = V.text(this, "时段可以跨零点，例如 22:00–06:00", 11f, C.muted)
        tip.setPadding(0, dp(8f), 0, 0)
        time.addView(tip)
        col.addView(time)

        col.addView(V.section(this, "管控什么"))
        val scope = V.card(this)
        scope.addView(V.row(this, "锁定范围", t.scopeText(), if (t.allApps()) "白名单之外的全部应用" else "只锁选中的应用") {
            startActivity(
                Intent(this, ScPickerPage::class.java)
                    .putExtra(ScPickerPage.EXTRA_MODE, ScPickerPage.MODE_TARGET)
                    .putExtra(ScPickerPage.EXTRA_TASK, t.id)
            )
        })
        scope.addView(V.divider(this))
        scope.addView(V.row(this, "任务白名单", t.whitelist.size.toString() + " 个应用", "只对这条任务放行") {
            startActivity(
                Intent(this, ScPickerPage::class.java)
                    .putExtra(ScPickerPage.EXTRA_MODE, ScPickerPage.MODE_TASK_WHITE)
                    .putExtra(ScPickerPage.EXTRA_TASK, t.id)
            )
        })
        col.addView(scope)

        col.addView(V.section(this, "限制方式（可以同时开多个）"))
        val cons = V.card(this)
        cons.addView(
            V.switchRow(
                this, "单次额度：玩时扣、离开回充",
                "在范围内玩的时候一直扣额度，切走或息屏按比例回充，扣完休息一会儿",
                t.consecutiveOn
            ) { on ->
                t.consecutiveOn = on
                save()
            }
        )
        if (t.consecutiveOn) {
            cons.addView(V.divider(this))
            cons.addView(V.row(this, "单次额度", ScTime.minutes(t.consecutiveMin)) {
                ScAsk.number(this, "一次最多能玩多久", "额度扣完就进入休息", t.consecutiveMin, "分钟") { v ->
                    if (v > 0) {
                        t.consecutiveMin = v
                        save()
                    }
                }
            })
            cons.addView(V.row(this, "休息时长", ScTime.minutes(t.lockMin)) {
                ScAsk.number(this, "休息多久", "休息结束后额度重新给满", t.lockMin, "分钟") { v ->
                    if (v > 0) {
                        t.lockMin = v
                        save()
                    }
                }
            })
            cons.addView(V.row(this, "离开后回充", t.recoverPct.toString() + "%", "休息 2 分钟涨回 1 分钟就是 50%") {
                val opts = arrayOf("不回充（0%）", "慢慢回（25%）", "一半（50%）", "大部分（75%）", "全回（100%）")
                ScAsk.choose(this, "离开后额度怎么回充", opts) { i ->
                    t.recoverPct = intArrayOf(0, 25, 50, 75, 100)[i]
                    save()
                }
            })
        }
        col.addView(cons)

        val total = V.card(this)
        total.addView(V.switchRow(this, "当天累计玩机额度", "累计用满后锁到当天结束，只能等第二天", t.totalOn) { on ->
            t.totalOn = on
            save()
        })
        if (t.totalOn) {
            total.addView(V.divider(this))
            total.addView(V.row(this, "累计额度", ScTime.minutes(t.totalMin)) {
                ScAsk.number(this, "每天最多玩多久", "用满后今天不能再打开", t.totalMin, "分钟") { v ->
                    if (v > 0) {
                        t.totalMin = v
                        save()
                    }
                }
            })
            total.addView(V.row(this, "用完后", "锁到 00:00", null))
        }
        col.addView(total)

        val times = V.card(this)
        times.addView(V.switchRow(this, "当天使用次数上限", "打开一次算一次，达到上限后锁到当天结束", t.timesOn) { on ->
            t.timesOn = on
            save()
        })
        if (t.timesOn) {
            times.addView(V.divider(this))
            times.addView(V.row(this, "次数上限", t.timesLimit.toString() + " 次") {
                ScAsk.number(this, "每天最多打开几次", "每进入一次受管控应用算一次", t.timesLimit, "次") { v ->
                    if (v > 0) {
                        t.timesLimit = v
                        save()
                    }
                }
            })
            times.addView(V.row(this, "用完后", "锁到 00:00", null))
        }
        col.addView(times)

        col.addView(perAppCard(t))

        if (!t.hasMode()) {
            val warn = V.text(this, "还没有开启任何限制，这条任务不会锁机", 12f, C.red)
            warn.setPadding(dp(4f), dp(4f), 0, dp(12f))
            col.addView(warn)
        }

        val del = V.ghost(this, "删除这条任务")
        del.setTextColor(C.red)
        del.setOnClickListener {
            ScAsk.confirm(this, "删除任务", "删除后不可恢复。", {
                ScStore.cfg.superviseTasks.removeAll { it.id == t.id }
                ScStore.runtimes.remove(t.id)
                ScStore.saveConfig()
                finish()
            })
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(10f)
        col.addView(del, lp)
    }

    /** 每次打开先问时长：每个应用自己的单次上限、休息时长、回充比例。 */
    private fun perAppCard(t: SuperviseTask): LinearLayout {
        val card = V.card(this)
        card.addView(
            V.switchRow(
                this, "每次打开先选时长",
                "进入选中的应用时弹窗问「这次玩多久」，玩时扣时间、离开回充，用完只锁这个应用",
                t.perAppOn
            ) { on ->
                t.perAppOn = on
                save()
            }
        )
        if (!t.perAppOn) return card

        card.addView(V.divider(this))
        if (t.perApp.isEmpty()) {
            val hint = V.text(this, "还没有应用，点下面添加", 12f, C.muted)
            hint.setPadding(0, dp(6f), 0, dp(10f))
            card.addView(hint)
        }

        t.perApp.forEach { (pkg, limit) ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, dp(9f), 0, dp(9f))
            row.addView(appIcon(this, pkg, 28f), LinearLayout.LayoutParams(dp(28f), dp(28f)).apply { marginEnd = dp(10f) })
            val name = V.text(this, ScApps.label(this, pkg), 14f, C.ink)
            row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val value = V.text(this, limit.text(), 11f, C.greenDark)
            row.addView(value)
            row.setOnClickListener { editLimit(t, pkg, limit) }
            card.addView(row)
        }

        val add = V.ghost(this, "＋ 添加应用")
        add.setOnClickListener {
            startActivity(
                Intent(this, ScPickerPage::class.java)
                    .putExtra(ScPickerPage.EXTRA_MODE, ScPickerPage.MODE_PER_APP)
                    .putExtra(ScPickerPage.EXTRA_TASK, t.id)
            )
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(8f)
        card.addView(add, lp)
        return card
    }

    private fun editLimit(t: SuperviseTask, pkg: String, limit: AppLimit) {
        val items = arrayOf(
            "单次最多 " + ScTime.minutes(limit.maxMin),
            "休息 " + ScTime.minutes(limit.lockMin),
            "离开回充 " + limit.recoverPct + "%",
            if (limit.askOnOpen) "每次打开都询问：开" else "每次打开都询问：关",
            "移除这个应用"
        )
        ScAsk.choose(this, ScApps.label(this, pkg), items) { i ->
            when (i) {
                0 -> ScAsk.number(this, "单次最多选多久", "弹窗里的自定义时长不会超过这个值", limit.maxMin, "分钟") { v ->
                    if (v > 0) {
                        limit.maxMin = v
                        save()
                    }
                }
                1 -> ScAsk.number(this, "用完休息多久", "休息结束后再打开会重新问时长", limit.lockMin, "分钟") { v ->
                    if (v > 0) {
                        limit.lockMin = v
                        save()
                    }
                }
                2 -> ScAsk.choose(this, "离开后额度怎么回充", arrayOf("不回充（0%）", "慢慢回（25%）", "一半（50%）", "大部分（75%）", "全回（100%）")) { p ->
                    limit.recoverPct = intArrayOf(0, 25, 50, 75, 100)[p]
                    save()
                }
                3 -> {
                    limit.askOnOpen = !limit.askOnOpen
                    save()
                }
                else -> {
                    t.perApp.remove(pkg)
                    save()
                }
            }
        }
    }

    // ---------------- 睡眠任务 ----------------

    private fun renderSleep(col: LinearLayout) {
        val t = sleep ?: return

        val base = V.card(this)
        base.addView(V.switchRow(this, "启用这条任务", "关闭后不再参与判断", t.enabled) { on ->
            t.enabled = on
            save()
        })
        base.addView(V.divider(this))
        base.addView(V.row(this, "名称", t.name) {
            ScAsk.text(this, "任务名称", "如：夜间睡眠", t.name) { v ->
                t.name = v
                save()
            }
        })
        base.addView(V.divider(this))
        base.addView(V.row(this, "重复", t.daysText()) {
            ScAsk.days(this, t.days) { mask ->
                t.days = if (mask == 0) t.days else mask
                save()
            }
        })
        col.addView(base)

        col.addView(V.section(this, "睡眠时段"))
        val time = V.card(this)
        time.addView(V.row(this, "入睡时间", ScTime.clock(t.startMin)) {
            ScAsk.time(this, t.startMin) { m ->
                t.startMin = m
                save()
            }
        })
        time.addView(V.divider(this))
        time.addView(V.row(this, "起床时间", ScTime.clock(t.endMin)) {
            ScAsk.time(this, t.endMin) { m ->
                t.endMin = m
                save()
            }
        })
        time.addView(V.divider(this))
        time.addView(V.row(this, "睡眠时长", t.hours(), null))
        col.addView(time)

        val tip = V.text(this, "进入入睡时间后，白名单以外的应用全部锁定，到起床时间自动解除。", 11f, C.muted)
        tip.setPadding(dp(4f), dp(2f), 0, dp(14f))
        col.addView(tip)

        val del = V.ghost(this, "删除这条任务")
        del.setTextColor(C.red)
        del.setOnClickListener {
            ScAsk.confirm(this, "删除任务", "删除后不可恢复。", {
                ScStore.cfg.sleepTasks.removeAll { it.id == t.id }
                ScStore.saveConfig()
                finish()
            })
        }
        col.addView(del)
    }

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()
}
