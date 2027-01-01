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

    /** 批量选择模式（v3.4）：最左把手让位给选中高亮 */
    var selMode = false
    var selIds: Set<Long> = emptySet()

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

        // 批量选择时：整行高亮表示选中，拖动把手先收起来
        val sel = selMode && selIds.contains(t.id)
        holder.itemView.setBackgroundResource(if (sel) R.drawable.bg_chip_sel else 0)
        holder.grip.visibility = if (selMode) View.GONE else View.VISIBLE
        holder.btnTimer.visibility = if (selMode) View.GONE else View.VISIBLE
        holder.btnDone.visibility = if (selMode) View.GONE else View.VISIBLE

        holder.itemView.setOnClickListener { onClick(t) }

        // 整行不拦触摸：列表要能正常上下滚。拖动请按右侧 ⋮⋮ 手柄，长按整行弹菜单。
        holder.itemView.setOnLongClickListener {
            onLongClick(t)
            true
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
