package com.yiri.days.control

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout

/**
 * 打开受管应用时弹的「这次玩多久」：选一个时长开始扣额度，或者取消直接退出应用。
 * 用悬浮窗实现，所以能盖在别的应用上，不需要 Activity。
 */
class AskOverlay(
    private val ctx: Context,
    private val pkg: String,
    private val appLabel: String,
    private val limit: AppLimit,
    private val onPick: (Int) -> Unit,
    private val onCancel: () -> Unit
) {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: View? = null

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
        } catch (e: Exception) {
            view = null
            onCancel()
        }
    }

    /** 构建询问界面：悬浮窗与模拟运行截图共用。 */
    fun content(): LinearLayout {
        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER
        root.setBackgroundColor(Color.parseColor("#CC0E1124"))
        root.setPadding(ctx.dp(22f), ctx.dp(22f), ctx.dp(22f), ctx.dp(22f))

        val card = LinearLayout(ctx)
        card.orientation = LinearLayout.VERTICAL
        card.background = V.round(Color.WHITE, 22f, ctx)
        card.setPadding(ctx.dp(20f), ctx.dp(22f), ctx.dp(20f), ctx.dp(18f))

        val head = LinearLayout(ctx)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val icon = ScApps.icon(ctx, pkg)
        if (icon != null) {
            val img = android.widget.ImageView(ctx)
            img.setImageDrawable(icon)
            head.addView(img, LinearLayout.LayoutParams(ctx.dp(34f), ctx.dp(34f)).apply { marginEnd = ctx.dp(10f) })
        } else {
            val box = LinearLayout(ctx)
            box.gravity = Gravity.CENTER
            box.background = V.round(Color.parseColor("#E9EDF6"), 10f, ctx)
            val g = V.text(ctx, appLabel.take(1), 14f, C.muted, true)
            g.gravity = Gravity.CENTER
            box.addView(g)
            head.addView(box, LinearLayout.LayoutParams(ctx.dp(34f), ctx.dp(34f)).apply { marginEnd = ctx.dp(10f) })
        }
        val titles = LinearLayout(ctx)
        titles.orientation = LinearLayout.VERTICAL
        titles.addView(V.text(ctx, appLabel, 17f, C.ink, true))
        val sub = V.text(
            ctx,
            "这次准备玩多久？玩的时候会扣时间，离开按 " + limit.recoverPct + "% 回充",
            11f, C.muted
        )
        sub.setPadding(0, ctx.dp(3f), 0, 0)
        titles.addView(sub)
        head.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(head)

        // 时长选项：常用档位，不超过该应用的单次上限
        val max = limit.maxMin.coerceAtLeast(1)
        val presets = listOf(5, 10, 15, 20, 30, 45, 60).filter { it <= max }.toMutableList()
        if (presets.isEmpty()) presets.add(max)
        if (presets.last() != max) presets.add(max)

        val grid = LinearLayout(ctx)
        grid.orientation = LinearLayout.VERTICAL
        var row: LinearLayout? = null
        presets.forEachIndexed { i, minutes ->
            if (i % 3 == 0) {
                row = LinearLayout(ctx)
                row!!.orientation = LinearLayout.HORIZONTAL
                grid.addView(
                    row,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { topMargin = ctx.dp(8f) }
                )
            }
            val b = V.text(ctx, minutes.toString() + " 分钟", 13f, C.ink, true)
            b.gravity = Gravity.CENTER
            b.background = V.round(Color.parseColor("#F2F5FB"), 12f, ctx)
            b.setPadding(0, ctx.dp(11f), 0, ctx.dp(11f))
            b.setOnClickListener { pick(minutes) }
            row!!.addView(
                b,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if ((i % 3) == 2) 0 else ctx.dp(8f)
                }
            )
        }
        card.addView(grid)

        // 自定义时长
        val custom = LinearLayout(ctx)
        custom.orientation = LinearLayout.HORIZONTAL
        custom.gravity = Gravity.CENTER_VERTICAL
        custom.background = V.round(Color.parseColor("#F7F9FD"), 12f, ctx, C.line, 1f)
        custom.setPadding(ctx.dp(12f), ctx.dp(8f), ctx.dp(8f), ctx.dp(8f))
        val input = EditText(ctx)
        input.hint = "自定义"
        input.setTextSize(13f)
        input.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        input.setSingleLine()
        input.background = null
        input.imeOptions = EditorInfo.IME_ACTION_DONE
        custom.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        custom.addView(V.text(ctx, "分钟", 12f, C.muted))
        val go = V.text(ctx, "开始", 13f, Color.WHITE, true)
        go.gravity = Gravity.CENTER
        go.background = V.round(C.green, 10f, ctx)
        go.setPadding(ctx.dp(14f), ctx.dp(7f), ctx.dp(14f), ctx.dp(7f))
        go.setOnClickListener {
            val v = input.text.toString().toIntOrNull() ?: 0
            if (v <= 0) V.toast(ctx, "请输入分钟数") else pick(v.coerceAtMost(max))
        }
        custom.addView(
            go,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = ctx.dp(8f) }
        )
        card.addView(
            custom,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = ctx.dp(12f) }
        )

        val hint = V.text(
            ctx,
            "单次最多 " + ScTime.minutes(max) + "，用完休息 " + ScTime.minutes(limit.lockMin) + " 后可再来",
            11f, C.muted
        )
        hint.gravity = Gravity.CENTER
        hint.setPadding(0, ctx.dp(12f), 0, 0)
        card.addView(hint)

        val cancel = V.text(ctx, "不玩了，先退出", 12f, C.muted)
        cancel.gravity = Gravity.CENTER
        cancel.setPadding(0, ctx.dp(14f), 0, 0)
        cancel.setOnClickListener {
            hide()
            onCancel()
        }
        card.addView(cancel)

        root.addView(
            card,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        root.setOnClickListener { }
        return root
    }

    private fun pick(minutes: Int) {
        hide()
        onPick(minutes)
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
