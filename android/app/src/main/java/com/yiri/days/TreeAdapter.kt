package com.yiri.days

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

/** 分级页一行：任务 + 层级 + 进度 + 与外部的联动状态 */
class TreeRow(
    val task: Task,
    val level: Int,
    val hasChild: Boolean,
    val expanded: Boolean,
    val progText: String,
    val progress: Int,
    val doneLeaves: Int,
    val allLeaves: Int,
    val stateText: String,
    /** 0 未安排 1 已安排时间轴 2 在待办区 3 已完成 */
    val stateKind: Int
)

class TreeAdapter(
    private val onRowClick: (TreeRow) -> Unit,
    private val onRowLong: (TreeRow, View) -> Unit,
    private val onArrow: (TreeRow) -> Unit,
    private val onCheck: (TreeRow) -> Unit,
    private val onAddChild: (TreeRow) -> Unit,
    private val onMore: (TreeRow, View) -> Unit
) : RecyclerView.Adapter<TreeAdapter.VH>() {

    var rows: List<TreeRow> = emptyList()
        set(v) {
            field = v
            notifyDataSetChanged()
        }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val arrow: TextView = v.findViewById(R.id.tvArrow)
        val check: TextView = v.findViewById(R.id.tvCheck)
        val name: TextView = v.findViewById(R.id.tvTreeName)
        val prog: TextView = v.findViewById(R.id.tvTreeProg)
        val state: TextView = v.findViewById(R.id.tvTreeState)
        val add: TextView = v.findViewById(R.id.btnTreeChild)
        val more: TextView = v.findViewById(R.id.btnTreeMore)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_tree, parent, false))

    override fun getItemCount(): Int = rows.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val r = rows[position]
        val ctx = h.itemView.context
        val accent = ContextCompat.getColor(ctx, R.color.primary)
        val dim = ContextCompat.getColor(ctx, R.color.textDim)
        val text = ContextCompat.getColor(ctx, R.color.text)
        val warn = ContextCompat.getColor(ctx, R.color.warn)

        val padStart = (8 + r.level * 18) * ctx.resources.displayMetrics.density
        h.itemView.setPadding(padStart.toInt(), h.itemView.paddingTop, h.itemView.paddingEnd, h.itemView.paddingBottom)

        h.arrow.visibility = if (r.hasChild) View.VISIBLE else View.INVISIBLE
        h.arrow.text = if (r.expanded) "▾" else "▸"

        h.check.text = if (r.task.done) "●" else "○"
        h.check.setTextColor(if (r.task.done) accent else dim)

        h.name.text = r.task.title
        h.name.setTypeface(null, if (r.level == 0) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        h.name.setTextColor(if (r.task.done) dim else text)

        // 进度：有子任务按叶子汇总，无子任务只显示自身
        if (r.allLeaves > 1) {
            h.prog.visibility = View.VISIBLE
            h.prog.text = "${r.doneLeaves}/${r.allLeaves} · ${r.progress}%"
            h.prog.setTextColor(if (r.progress >= 100) accent else dim)
        } else {
            h.prog.visibility = View.GONE
        }

        h.state.text = r.stateText
        h.state.setTextColor(
            when (r.stateKind) {
                1 -> accent
                3 -> accent
                2 -> dim
                else -> dim
            }
        )
        if (r.stateKind == 0) h.state.setTextColor(warn)

        h.add.setOnClickListener { onAddChild(r) }
        h.more.setOnClickListener { onMore(r, it) }
        h.arrow.setOnClickListener { onArrow(r) }
        h.check.setOnClickListener { onCheck(r) }
        h.itemView.setOnClickListener { onRowClick(r) }
        h.itemView.setOnLongClickListener {
            onRowLong(r, it)
            true
        }
    }
}
