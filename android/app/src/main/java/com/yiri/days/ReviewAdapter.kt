package com.yiri.days

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

data class ReviewEntry(
    val kind: String,
    val refId: Long,
    val title: String,
    val startMs: Long,
    val endMs: Long?,
    val label: String
)

class ReviewAdapter(
    private val onEdit: (ReviewEntry) -> Unit,
    private val onDelete: (ReviewEntry) -> Unit
) : RecyclerView.Adapter<ReviewAdapter.VH>() {

    private val data = ArrayList<ReviewEntry>()

    fun submit(list: List<ReviewEntry>) {
        data.clear()
        data.addAll(list)
        notifyDataSetChanged()
    }

    inner class VH(v: View) : RecyclerView.ViewHolder(v) {
        val time: TextView = v.findViewById(R.id.tvTime)
        val title: TextView = v.findViewById(R.id.tvTitle)
        val label: TextView = v.findViewById(R.id.tvLabel)
        val edit: TextView = v.findViewById(R.id.btnEdit)
        val del: TextView = v.findViewById(R.id.btnDel)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_review, parent, false))

    override fun getItemCount(): Int = data.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = data[position]
        holder.time.text = T.fmtTime(e.startMs)
        holder.title.text = e.title
        holder.label.text = e.label
        holder.edit.setOnClickListener { onEdit(e) }
        holder.del.setOnClickListener { onDelete(e) }
    }

    companion object {
        fun kindLabel(kind: String): String = when (kind) {
            "timer" -> "计时"
            "done" -> "完成"
            "create" -> "新建"
            "schedule" -> "安排"
            "edit" -> "修改"
            "undone" -> "取消完成"
            "delete" -> "删除"
            "copy" -> "复制"
            else -> kind
        }
    }
}
