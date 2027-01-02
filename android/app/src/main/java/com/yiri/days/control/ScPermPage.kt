package com.yiri.days.control

import com.yiri.days.ThemeKit
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/** 权限检查页：三项必需 + 两项建议。 */
class ScPermPage : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeKit.applySc(this)
        super.onCreate(savedInstanceState)
        val col = V.page(this, 30f)
        col.addView(V.header(this, "权限", null, { finish() }))

        val core = V.card(this)
        core.addView(V.text(this, "必需", 15f, C.ink, true))
        core.addView(item("使用情况访问", ScPerms.usage(this)) { ScPerms.openUsage(this) })
        core.addView(V.divider(this))
        core.addView(item("悬浮窗权限", ScPerms.overlay(this)) { ScPerms.openOverlay(this) })
        col.addView(core)

        val opt = V.card(this)
        opt.addView(V.text(this, "建议开启", 15f, C.ink, true))
        opt.addView(item("忽略电池优化", true) { ScPerms.openBattery(this) })
        opt.addView(V.divider(this))
        opt.addView(item("通知权限", true) { ScPerms.openNotification(this) })
        col.addView(opt)

    }

    private fun item(title: String, ok: Boolean, onClick: () -> Unit) = V.row(
        this, title, if (ok) "已开启" else "未开启", null, onClick
    )

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()
}
