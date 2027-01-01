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
        col.addView(V.header(a, "设置", null, { a.finish() }))

        // 白名单
        val wl = V.card(a)
        wl.addView(V.text(a, "白名单", 15f, C.ink, true))
        wl.addView(V.row(a, "白名单应用", ScStore.cfg.whitelist.size.toString() + " 个", null) {
            a.startActivity(Intent(a, ScPickerPage::class.java).putExtra(ScPickerPage.EXTRA_MODE, ScPickerPage.MODE_GLOBAL))
        })
        col.addView(wl)

        // 悬浮窗（已并入一日的悬浮窗）
        val ball = V.card(a)
        ball.addView(V.text(a, "悬浮窗", 15f, C.ink, true))
        ball.addView(
            V.switchRow(
                a, "在悬浮窗显示屏幕控制",
                null,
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
                ScAsk.choose(a, "显示内容", modes.map { it.label }.toTypedArray()) { i ->
                    ScStore.cfg.ballMode = modes[i].name
                    ScStore.saveConfig()
                    FloatNow.refresh()
                    (a as ScShell).render(3)
                }
            })

            ball.addView(
                V.switchRow(
                    a, "只在任务生效时显示",
                    null,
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

        }
        col.addView(ball)

        // 提醒
        val remind = V.card(a)
        remind.addView(V.text(a, "提醒", 15f, C.ink, true))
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
        perm.addView(V.row(a, "使用情况访问", if (ScPerms.usage(a)) "已开启" else "未开启") { ScPerms.openUsage(a) })
        perm.addView(V.row(a, "悬浮窗权限", if (ScPerms.overlay(a)) "已开启" else "未开启") { ScPerms.openOverlay(a) })
        perm.addView(V.row(a, "忽略电池优化", null) { ScPerms.openBattery(a) })
        perm.addView(V.row(a, "通知权限", null) { ScPerms.openNotification(a) })
        perm.addView(V.row(a, "全部权限检查", null) { a.startActivity(Intent(a, ScPermPage::class.java)) })
        col.addView(perm)

        // 数据
        val data = V.card(a)
        data.addView(V.text(a, "数据", 15f, C.ink, true))
        data.addView(V.row(
            a, "使用时间",
            if (ScStore.cfg.usageShared) "全设备共用" else "仅该设备",
            null
        ) {
            ScAsk.choose(a, "使用时间", arrayOf("全设备共用", "仅该设备")) { idx ->
                ScStore.cfg.usageShared = (idx == 0)
                ScStore.saveConfig()
                V.toast(a, if (idx == 0) "使用时间：全设备共用" else "使用时间：仅该设备")
                (a as ScShell).render(3)
            }
        })
        data.addView(V.row(a, "清空全部使用记录", null) {
            ScAsk.confirm(a, "清空使用记录", "不可恢复", {
                ScUsage.clear()
                V.toast(a, "已清空")
                (a as ScShell).render(3)
            })
        })
        col.addView(data)

        return scroll
    }
}
