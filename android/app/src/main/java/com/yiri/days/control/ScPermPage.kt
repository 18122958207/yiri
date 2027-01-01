package com.yiri.days.control

import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/** 权限检查页：三项必需 + 两项建议。 */
class ScPermPage : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = V.page(this, 30f)
        col.addView(V.header(this, "权限", "只申请必要权限，不联网", { finish() }))

        val core = V.card(this)
        core.addView(V.text(this, "必需", 15f, C.ink, true))
        core.addView(item("使用情况访问", "用来读取当前前台应用与使用时长", ScPerms.usage(this)) { ScPerms.openUsage(this) })
        core.addView(V.divider(this))
        core.addView(item("悬浮窗权限", "锁定时盖住被管控的应用", ScPerms.overlay(this)) { ScPerms.openOverlay(this) })
        col.addView(core)

        val opt = V.card(this)
        opt.addView(V.text(this, "建议开启", 15f, C.ink, true))
        opt.addView(item("忽略电池优化", "避免后台被系统杀掉导致计时中断", true) { ScPerms.openBattery(this) })
        opt.addView(V.divider(this))
        opt.addView(item("通知权限", "通知栏显示当前监督状态与锁定提醒", true) { ScPerms.openNotification(this) })
        col.addView(opt)

        val tip = V.text(
            this,
            "授权路径：设置 → 应用 → 一日 → 权限。国产系统还需要在「自启动 / 后台运行」里允许本应用常驻。",
            11f, C.muted
        )
        tip.setPadding(dp(4f), dp(2f), 0, 0)
        col.addView(tip)
    }

    private fun item(title: String, sub: String, ok: Boolean, onClick: () -> Unit) = V.row(
        this, title, if (ok) "已开启" else "未开启", sub, onClick
    )

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()
}
