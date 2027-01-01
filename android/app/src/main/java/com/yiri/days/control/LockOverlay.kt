package com.yiri.days.control

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * 全屏锁定浮层：不依赖 Activity，直接用悬浮窗盖在当前应用上。
 * 到点由 ScGuard 关闭；点「返回桌面」会先回桌面，再把浮层收起来。
 */
class LockOverlay(
    private val ctx: Context,
    private var decision: Decision,
    private var pkg: String,
    private var now: Long,
    private val onHome: () -> Unit
) {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var title: android.widget.TextView? = null
    private var hint: android.widget.TextView? = null
    private var detail: android.widget.TextView? = null
    private var reset: android.widget.TextView? = null

    fun show() {
        val root = content()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_SYSTEM_ALERT

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        try {
            wm.addView(root, lp)
            view = root
            params = lp
        } catch (e: Exception) {
            view = null
        }
    }

    /** 构建锁定界面：全屏浮层与模拟运行截图共用。 */
    fun content(): LinearLayout {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(C.night)
        root.gravity = Gravity.CENTER_HORIZONTAL
        root.setPadding(ctx.dp(26f), ctx.dp(70f), ctx.dp(26f), ctx.dp(34f))

        val drawable = ScApps.icon(ctx, pkg)
        if (drawable != null) {
            val icon = ImageView(ctx)
            icon.setImageDrawable(drawable)
            root.addView(icon, LinearLayout.LayoutParams(ctx.dp(64f), ctx.dp(64f)))
        } else {
            val box = LinearLayout(ctx)
            box.gravity = Gravity.CENTER
            box.background = V.round(android.graphics.Color.parseColor("#22263F"), 18f, ctx)
            val g = V.text(ctx, ScApps.label(ctx, pkg).take(1), 26f, android.graphics.Color.WHITE, true)
            g.gravity = Gravity.CENTER
            box.addView(g)
            root.addView(box, LinearLayout.LayoutParams(ctx.dp(64f), ctx.dp(64f)))
        }

        val appName = V.text(ctx, ScApps.label(ctx, pkg), 15f, android.graphics.Color.parseColor("#9AA1BD"))
        appName.gravity = Gravity.CENTER
        appName.setPadding(0, ctx.dp(10f), 0, 0)
        root.addView(appName)

        val glyph = V.text(ctx, "⏳", 40f, android.graphics.Color.WHITE)
        glyph.gravity = Gravity.CENTER
        glyph.setPadding(0, ctx.dp(26f), 0, 0)
        root.addView(glyph)

        title = V.text(ctx, decision.reason?.title ?: "已锁定", 26f, android.graphics.Color.WHITE, true)
        title?.gravity = Gravity.CENTER
        title?.setPadding(0, ctx.dp(14f), 0, 0)
        root.addView(title)

        hint = V.text(ctx, decision.reason?.hint ?: "", 14f, android.graphics.Color.parseColor("#9AA1BD"))
        hint?.gravity = Gravity.CENTER
        hint?.setPadding(0, ctx.dp(10f), 0, 0)
        root.addView(hint)

        detail = V.text(ctx, decision.detail, 13f, android.graphics.Color.parseColor("#7C84A3"))
        detail?.gravity = Gravity.CENTER
        detail?.setPadding(0, ctx.dp(12f), 0, 0)
        root.addView(detail)

        reset = V.text(ctx, "", 13f, android.graphics.Color.parseColor("#7C84A3"))
        reset?.gravity = Gravity.CENTER
        reset?.setPadding(0, ctx.dp(14f), 0, 0)
        root.addView(reset)

        val spacer = View(ctx)
        root.addView(spacer, LinearLayout.LayoutParams(1, 0, 1f))

        val home = V.primary(ctx, "返回桌面")
        home.setOnClickListener { onHome() }
        root.addView(home, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val tip = V.text(ctx, "锁定由「一日 · 屏幕控制」执行，到点自动解除", 11f, android.graphics.Color.parseColor("#5E6688"))
        tip.gravity = Gravity.CENTER
        tip.setPadding(0, ctx.dp(16f), 0, 0)
        root.addView(tip)

        refresh()
        return root
    }

    fun update(d: Decision, pkgName: String, ts: Long) {
        decision = d
        pkg = pkgName
        now = ts
        refresh()
    }

    private fun refresh() {
        val left = decision.until - now
        title?.text = decision.reason?.title ?: "已锁定"
        hint?.text = decision.reason?.hint ?: ""
        detail?.text = decision.detail
        reset?.text = when {
            left <= 0 -> "马上解除"
            left > 20 * 3600 * 1000 -> "明天 00:00 解除"
            else -> "还有 " + ScTime.countdown(left) + " 自动解除"
        }
    }

    fun hide() {
        view?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
            }
        }
        view = null
    }
}
