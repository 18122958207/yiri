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
    private val dragHandler: DragHandler
) : RecyclerView.Adapter<TodoAdapter.VH>() {

    private val data = ArrayList<Task>()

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
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_todo, parent, false))

    override fun getItemCount(): Int = data.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val t = data[position]
        val c = holder.itemView.context
        holder.title.text = t.title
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
        if (overdue) bits.add("已过期 · 计划时间没完成")
        bits.add("${Ui.prioLabel(t.prio)}优先级")
        if (!t.note.isNullOrBlank()) bits.add(t.note)
        holder.sub.text = bits.joinToString(" · ")

        holder.itemView.setOnClickListener { onClick(t) }
        holder.itemView.setOnLongClickListener {
            onLongClick(t)
            true
        }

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
