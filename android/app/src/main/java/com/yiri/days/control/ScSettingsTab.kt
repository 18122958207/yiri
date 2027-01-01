package com.yiri.days.control

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.yiri.days.FloatNow

/** 设置页：白名单、悬浮窗（已并入一日的悬浮窗）、提醒、权限、数据。 */
object ScSettingsTab {

    fun build(a: AppCompatActivity): View {
        val (scroll, col) = scrollPage(a)
        col.addView(V.header(a, "设置", "屏幕控制 · 一日 3.16.20 · 本地运行，不联网", { a.finish() }))

        // 白名单
        val wl = V.card(a)
        wl.addView(V.text(a, "白名单", 15f, C.ink, true))
        val wsub = V.text(a, "任何规则下都放行，用来保留电话、微信、地图这类必要应用", 11f, C.muted)
        wsub.setPadding(0, a.dp(4f), 0, a.dp(6f))
        wl.addView(wsub)
        wl.addView(V.row(a, "白名单应用", ScStore.cfg.whitelist.size.toString() + " 个", null) {
            a.startActivity(Intent(a, ScPickerPage::class.java).putExtra(ScPickerPage.EXTRA_MODE, ScPickerPage.MODE_GLOBAL))
        })
        col.addView(wl)

        // 悬浮窗（已并入一日的悬浮窗）
        val ball = V.card(a)
        ball.addView(V.text(a, "悬浮窗", 15f, C.ink, true))
        val bsub = V.text(
            a,
            "屏幕控制不再单独弹悬浮窗：剩余额度、锁定倒计时直接显示在「一日」的悬浮窗上，" +
                "形态（卡片 / 胶囊 / 大面板）、透明度、大小都跟着一日的悬浮窗走",
            11f, C.muted
        )
        bsub.setPadding(0, a.dp(4f), 0, a.dp(8f))
        ball.addView(bsub)
        ball.addView(
            V.switchRow(
                a, "在悬浮窗显示屏幕控制",
                "关掉后一日悬浮窗里不再出现屏幕控制那一行；悬浮窗总开关在「一日 → 设置 → 悬浮窗」",
                ScStore.cfg.ball
            ) { on ->
                ScStore.cfg.ball = on
                if (on) ScStore.cfg.ballHideUntil = 0
                ScStore.saveConfig()
                FloatNow.refresh()
                (a as ScShell).render(3)
            }
        )

        if (ScStore.cfg.ball) {
            ball.addView(V.divider(a))

            ball.addView(V.row(a, "显示内容", ScStore.cfg.ballMode().label) {
                val modes = BallMode.values()
                ScAsk.choose(a, "悬浮窗里屏幕控制显示什么", modes.map { it.label }.toTypedArray()) { i ->
                    ScStore.cfg.ballMode = modes[i].name
                    ScStore.saveConfig()
                    FloatNow.refresh()
                    (a as ScShell).render(3)
                }
            })

            ball.addView(
                V.switchRow(
                    a, "只在任务生效时显示",
                    "没有生效任务、也不是锁定时，悬浮窗里不显示屏幕控制那一行",
                    ScStore.cfg.ballOnlyActive
                ) { on ->
                    ScStore.cfg.ballOnlyActive = on
                    ScStore.saveConfig()
                    FloatNow.refresh()
                    (a as ScShell).render(3)
                }
            )

            ball.addView(V.row(a, "暂时隐藏", ScFloat.hiddenLabel()) {
                ScAsk.choose(a, "暂时隐藏屏幕控制", ScFloat.hideLabels()) { i ->
                    ScFloat.hide(i)
                    FloatNow.refresh()
                    (a as ScShell).render(3)
                }
            })

            val btip = V.text(a, "也可以直接长按一日悬浮窗里的屏幕控制那一行：隐藏 15 分钟 / 1 小时 / 今天，或立即恢复。", 11f, C.muted)
            btip.setPadding(0, a.dp(8f), 0, 0)
            ball.addView(btip)
        }
        col.addView(ball)

        // 提醒
        val remind = V.card(a)
        remind.addView(V.text(a, "提醒", 15f, C.ink, true))
        val rsub = V.text(a, "锁定、休息、额度用完时通知你", 11f, C.muted)
        rsub.setPadding(0, a.dp(4f), 0, a.dp(8f))
        remind.addView(rsub)
        remind.addView(V.switchRow(a, "通知栏状态与提醒", null, ScStore.cfg.notify) { on ->
            ScStore.cfg.notify = on
            ScStore.saveConfig()
            (a as ScShell).render(3)
        })
        remind.addView(V.switchRow(a, "锁定时震动", null, ScStore.cfg.vibrate) { on ->
            ScStore.cfg.vibrate = on
            ScStore.saveConfig()
        })
        col.addView(remind)

        // 权限
        val perm = V.card(a)
        perm.addView(V.text(a, "权限", 15f, C.ink, true))
        val psub = V.text(a, "只有「使用情况访问 + 悬浮窗」是必须的（悬浮窗权限一日已经在用）", 11f, C.muted)
        psub.setPadding(0, a.dp(4f), 0, a.dp(4f))
        perm.addView(psub)
        perm.addView(V.row(a, "使用情况访问", if (ScPerms.usage(a)) "已开启" else "未开启") { ScPerms.openUsage(a) })
        perm.addView(V.row(a, "悬浮窗权限", if (ScPerms.overlay(a)) "已开启" else "未开启") { ScPerms.openOverlay(a) })
        perm.addView(V.row(a, "忽略电池优化", "防止后台被杀") { ScPerms.openBattery(a) })
        perm.addView(V.row(a, "通知权限", "锁定提醒需要") { ScPerms.openNotification(a) })
        perm.addView(V.row(a, "全部权限检查", null) { a.startActivity(Intent(a, ScPermPage::class.java)) })
        col.addView(perm)

        // 数据
        val data = V.card(a)
        data.addView(V.text(a, "数据", 15f, C.ink, true))
        val dsub = V.text(a, "今天已记录 " + ScTime.duration(ScUsage.totalSec()), 11f, C.muted)
        dsub.setPadding(0, a.dp(4f), 0, a.dp(6f))
        data.addView(dsub)
        data.addView(V.row(
            a, "使用时间",
            if (ScStore.cfg.usageShared) "全设备共用" else "仅该设备",
            if (ScStore.cfg.usageShared) "合并已同步设备的使用时长，并在时间轴按设备颜色一起显示"
            else "只统计和显示这台设备的使用时长"
        ) {
            ScAsk.choose(a, "使用时间", arrayOf("全设备共用", "仅该设备")) { idx ->
                ScStore.cfg.usageShared = (idx == 0)
                ScStore.saveConfig()
                V.toast(a, if (idx == 0) "使用时间：全设备共用" else "使用时间：仅该设备")
                (a as ScShell).render(3)
            }
        })
        data.addView(V.row(a, "清空全部使用记录", null) {
            ScAsk.confirm(a, "清空使用记录", "会删除本机保存的所有使用时长、次数与时间轴，不可恢复。", {
                ScUsage.clear()
                V.toast(a, "已清空")
                (a as ScShell).render(3)
            })
        })
        col.addView(data)

        // 关于
        val about = V.card(a)
        about.addView(V.text(a, "关于", 15f, C.ink, true))
        val text = V.text(
            a,
            "屏幕控制只保留四件事：监督任务、睡眠任务、悬浮窗、每日使用情况。\n" +
                "所有判断都在本机完成，不上传任何数据。\n" +
                "锁定由全屏浮层实现，除白名单外的应用都会被盖住，到点自动解除；\n" +
                "剩余额度与锁定倒计时显示在一日的悬浮窗里。",
            12f, C.muted
        )
        text.setPadding(0, a.dp(8f), 0, 0)
        about.addView(text)
        col.addView(about)

        return scroll
    }
}
