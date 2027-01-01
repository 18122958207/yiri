package com.yiri.days

import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.abs

/**
 * 计时悬浮窗：小方块浮在界面上，可拖动，点一下弹出暂停/停止/完成。
 */
class FloatingTimer(
    private val act: AppCompatActivity,
    private val parent: ViewGroup,
    private val onChange: () -> Unit
) {
    private var view: View? = null
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            update()
            handler.postDelayed(this, 1000)
        }
    }

    fun sync() {
        if (TimerMan.isActive(act)) show() else hide()
    }

    fun show() {
        if (TimerMan.sessionId(act) == 0L) {
            hide()
            return
        }
        if (view == null) {
            view = build()
        }
        update()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    fun hide() {
        handler.removeCallbacks(ticker)
        view?.let { parent.removeView(it) }
        view = null
    }

    fun drop() {
        hide()
    }

    private fun update() {
        val v = view ?: return
        val text = v.findViewById<TextView>(R.id.tvFloatText)
        val dot = v.findViewById<TextView>(R.id.tvFloatDot)
        val paused = TimerMan.isPaused(act)
        val t = TimerMan.title(act)
        text.text = (if (paused) "⏸ " else "") + T.fmtDur(TimerMan.elapsed(act)) + " · " + t
        dot.alpha = if (paused) 0.35f else 1f
    }

    private fun build(): View {
        val v = LayoutInflater.from(act).inflate(R.layout.floating_timer, parent, false)
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        )
        lp.gravity = Gravity.TOP or Gravity.END
        lp.topMargin = Ui.dp(act, 150f).toInt()
        lp.rightMargin = Ui.dp(act, 10f).toInt()
        parent.addView(v, lp)

        var downX = 0f
        var downY = 0f
        var baseTx = 0f
        var baseTy = 0f
        var moved = false

        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    baseTx = v.translationX
                    baseTy = v.translationY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) + abs(dy) > Ui.dp(act, 8f)) moved = true
                    if (moved) {
                        v.translationX = baseTx + dx
                        v.translationY = baseTy + dy
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) options()
                    true
                }
                else -> false
            }
        }
        return v
    }

    private fun options() {
        val paused = TimerMan.isPaused(act)
        val items = if (paused) {
            arrayOf("继续计时", "停止计时", "停止并完成")
        } else {
            arrayOf("暂停计时", "停止计时", "停止并完成")
        }
        AlertDialog.Builder(act)
            .setTitle(TimerMan.title(act))
            .setItems(items) { _, which ->
                when {
                    paused && which == 0 -> {
                        TimerMan.resume(act)
                        update()
                    }
                    !paused && which == 0 -> {
                        TimerMan.pause(act)
                        update()
                    }
                    which == 1 -> stopAndFinish(false)
                    which == 2 -> stopAndFinish(true)
                }
            }
            .setNegativeButton("收起悬浮窗") { _, _ -> hide() }
            .show()
    }

    private fun stopAndFinish(complete: Boolean) {
        val taskId = TimerMan.taskId(act)
        val title = TimerMan.title(act)
        val ms = TimerMan.stop(act)
        hide()
        if (complete && taskId > 0) {
            Store.of(act).setDone(taskId, true, title)
        }
        onChange()
        android.widget.Toast.makeText(
            act,
            if (complete) "已完成 · 用时 ${T.fmtMinutes((ms / 60000).toInt())}"
            else "计时结束 · 用时 ${T.fmtMinutes((ms / 60000).toInt())}",
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }
}
