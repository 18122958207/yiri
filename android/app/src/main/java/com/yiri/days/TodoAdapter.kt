package com.yiri.days

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

interface DragHandler {
    fun onDown(v: View, t: Task, rawX: Float, rawY: Float)
    fun onMove(rawX: Float, rawY: Float)
    fun onUp(rawX: Float, rawY: Float)
    fun onCancel()
}

class TodoAdapter(
    private val onClick: (Task) -> Unit,
    private val onLongClick: (Task) -> Unit,
    private val onTimer: (Task) -> Unit,
    private val onDone: (Task) -> Unit,
    private val dragHandler: DragHandler
) : RecyclerView.Adapter<TodoAdapter.VH>() {

    private val data = ArrayList<Task>()

    /** 分级任务在列表里显示「总任务-子任务」 */
    var titleOf: ((Task) -> String)? = null

    fun submit(list: List<Task>) {
        data.clear()
        data.addAll(list)
        notifyDataSetChanged()
    }

    inner class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.tvTitle)
        val sub: TextView = v.findViewById(R.id.tvSub)
        val bar: View = v.findViewById(R.id.prioBar)
        val grip: TextView = v.findViewById(R.id.tvGrip)
        val btnTimer: TextView = v.findViewById(R.id.btnTimer)
        val btnDone: TextView = v.findViewById(R.id.btnDone)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_todo, parent, false))

    override fun getItemCount(): Int = data.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val t = data[position]
        val c = holder.itemView.context
        holder.title.text = titleOf?.invoke(t) ?: t.title
        val overdue = t.flag == 1
        holder.bar.setBackgroundColor(
            if (overdue) ContextCompat.getColor(c, R.color.warn) else Ui.prioColor(c, t.prio)
        )
        holder.title.setTextColor(
            ContextCompat.getColor(c, if (overdue) R.color.warn else R.color.text)
        )
        holder.sub.setTextColor(
            ContextCompat.getColor(c, if (overdue) R.color.warn else R.color.textDim)
        )
        val bits = ArrayList<String>()
        t.tag?.trim()?.takeIf { it.isNotEmpty() }?.let { bits.add("#$it") }
        if (overdue) bits.add(if (t.startMs != null) "逾期后已重排" else "已过期未完成")
        bits.add("${Ui.prioLabel(t.prio)}优先级")
        if (!t.note.isNullOrBlank()) bits.add(t.note)
        holder.sub.text = bits.joinToString(" · ")

        holder.btnTimer.setOnClickListener { onTimer(t) }
        holder.btnDone.setOnClickListener { onDone(t) }

        holder.itemView.setOnClickListener { onClick(t) }

        // 整行长按即可拖动（不必非要按住右侧的小把手）；轻点仍是打开详情
        var started = false
        var downX = 0f
        var downY = 0f
        var hold: Runnable? = null
        holder.itemView.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    started = false
                    downX = e.rawX
                    downY = e.rawY
                    // 先抢下手势：主线程忙时 320ms 的定时器会迟到，
                    // 只要 RecyclerView 先吃到 MOVE 就会把长按打断成 CANCEL
                    v.parent.requestDisallowInterceptTouchEvent(true)
                    val r = Runnable {
                        if (!started) {
                            started = true
                            v.parent.requestDisallowInterceptTouchEvent(true)
                            dragHandler.onDown(v, t, downX, downY)
                        }
                    }
                    hold = r
                    v.postDelayed(r, 280)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (started) dragHandler.onMove(e.rawX, e.rawY)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    hold?.let { v.removeCallbacks(it) }
                    hold = null
                    v.parent.requestDisallowInterceptTouchEvent(false)
                    if (started) {
                        dragHandler.onUp(e.rawX, e.rawY)
                    } else {
                        v.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    hold?.let { v.removeCallbacks(it) }
                    hold = null
                    if (started) dragHandler.onCancel()
                    v.parent.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> false
            }
        }

        holder.grip.setOnClickListener { onLongClick(t) }
        holder.grip.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // 关键：不让 RecyclerView 把手势当成列表滚动抢走
                    v.parent.requestDisallowInterceptTouchEvent(true)
                    dragHandler.onDown(v, t, e.rawX, e.rawY)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    dragHandler.onMove(e.rawX, e.rawY)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.parent.requestDisallowInterceptTouchEvent(false)
                    dragHandler.onUp(e.rawX, e.rawY)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.parent.requestDisallowInterceptTouchEvent(false)
                    dragHandler.onCancel()
                    true
                }
                else -> false
            }
        }
    }
}
