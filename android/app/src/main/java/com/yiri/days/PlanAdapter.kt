package com.yiri.days

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

/** 待办区左侧「已安排」列表：一行一条已排上时间轴的任务 */
class PlanAdapter(
    private val onClick: (Task) -> Unit,
    private val onLocate: (Task) -> Unit = {}
) : RecyclerView.Adapter<PlanAdapter.VH>() {

    private val data = ArrayList<Task>()

    /** 分级任务在列表里显示「总任务-子任务」 */
    var titleOf: ((Task) -> String)? = null

    fun submit(list: List<Task>) {
        data.clear()
        data.addAll(list)
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val time: TextView = v.findViewById(R.id.tvTime)
        val title: TextView = v.findViewById(R.id.tvTitle)
        val state: TextView = v.findViewById(R.id.tvState)
        val tagView: TextView = v.findViewById(R.id.tvTag)
        val locate: TextView = v.findViewById(R.id.btnLocate)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_plan, parent, false))

    override fun getItemCount(): Int = data.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val t = data[position]
        val c = holder.itemView.context
        holder.time.text = if (t.startMs == null) "任意" else T.fmtTime(t.startMs)
        holder.title.text = titleOf?.invoke(t) ?: t.title
        holder.time.setTextColor(ContextCompat.getColor(c, if (t.done) R.color.textDim else R.color.primary))
        holder.title.setTextColor(ContextCompat.getColor(c, if (t.done) R.color.textDim else R.color.text))
        holder.state.text = when {
            t.done -> "已完"
            t.resched == 1 -> "重排"
            else -> ""
        }
        val tag = t.tag?.trim()
        holder.tagView.text = if (tag.isNullOrEmpty()) "" else "#$tag"
        holder.tagView.visibility = if (tag.isNullOrEmpty()) View.GONE else View.VISIBLE
        holder.itemView.setOnClickListener { onClick(t) }
        holder.locate.setOnClickListener { onLocate(t) }
    }
}
