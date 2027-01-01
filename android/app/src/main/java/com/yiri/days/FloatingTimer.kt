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
 * App 内的计时条（没有悬浮窗权限时的回退）。
 * v3.5：支持多条计时同时显示，点一下选一条来暂停 / 停止 / 停止并完成。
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
        if (TimerMan.isAnyRunning(act)) show() else hide()
    }

    fun show() {
        if (!TimerMan.isAnyRunning(act)) {
            hide()
            return
        }
        if (view == null) view = build()
        update()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    fun hide() {
        handler.removeCallbacks(ticker)
        view?.let { parent.removeView(it) }
        view = null
    }

    fun drop() = hide()

    private fun update() {
        val v = view ?: return
        val text = v.findViewById<TextView>(R.id.tvFloatText)
        val dot = v.findViewById<TextView>(R.id.tvFloatDot)
        val list = TimerMan.list(act)
        if (list.isEmpty()) {
            hide()
            return
        }
        val first = list.first()
        val paused = list.any { it.pausedAt > 0L } && list.all { it.pausedAt > 0L }
        text.text = (if (paused) "⏸ " else "⏱ ") + T.fmtDur(first.elapsed()) + " · " +
            first.title + if (list.size > 1) "  +${list.size - 1}" else ""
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
        val list = TimerMan.list(act)
        if (list.isEmpty()) {
            hide()
            return
        }
        if (list.size == 1) {
            askAction(list.first())
            return
        }
        val names = list.map { "${T.fmtDur(it.elapsed())}  ${it.title}" }.toTypedArray()
        AlertDialog.Builder(act)
            .setTitle("正在计时 ${list.size} 条")
            .setItems(names) { _, which -> askAction(list[which]) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun askAction(s: Session) {
        val paused = s.pausedAt > 0L
        val items = arrayOf(if (paused) "继续计时" else "暂停计时", "停止计时", "停止并完成")
        AlertDialog.Builder(act)
            .setTitle(s.title.ifBlank { "计时" })
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        if (paused) TimerMan.resume(act, s.taskId) else TimerMan.pause(act, s.taskId)
                        update()
                    }
                    1 -> stopAndFinish(s, false)
                    2 -> stopAndFinish(s, true)
                }
            }
            .setNegativeButton("收起", null)
            .show()
    }

    private fun stopAndFinish(s: Session, complete: Boolean) {
        val ms = TimerMan.stop(act, s.taskId)
        if (TimerMan.list(act).isEmpty()) hide() else update()
        if (complete && s.taskId > 0) Store.of(act).setDone(s.taskId, true, s.title)
        onChange()
        android.widget.Toast.makeText(
            act,
            if (complete) "已完成 · 用时 ${T.fmtMinutes((ms / 60000).toInt())}"
            else "计时结束 · 用时 ${T.fmtMinutes((ms / 60000).toInt())}",
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }
}
