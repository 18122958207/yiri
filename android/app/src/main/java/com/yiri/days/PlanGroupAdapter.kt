package com.yiri.days

import android.graphics.Typeface
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

/**
 * 已安排区·分类视图：按标签分组，组头显示「#数学 · 2 个 · 3 小时」，
 * 点组头展开/收起，展开后是具体任务（带时间、状态和 ◎ 定位）。
 */
class PlanGroupAdapter(
    private val onChildClick: (Task) -> Unit,
    private val onLocate: (Task) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    class Group(val tag: String?, val tasks: List<Task>) {
        val key: String get() = tag ?: ""
        val label: String get() = if (tag.isNullOrBlank()) "未分类" else "#$tag"
        val minutes: Int get() = tasks.sumOf { it.durMin }
    }

    private class Row(val group: Group?, val task: Task?)

    private val rows = ArrayList<Row>()
    private val expanded = HashSet<String>()
    private var groups: List<Group> = emptyList()

    var titleOf: ((Task) -> String)? = null

    fun submit(list: List<Task>) {
        // 有标签的按标签聚在一起（按当天第一条的时间先后排），没标签的单独一组放最后
        val buckets = LinkedHashMap<String, MutableList<Task>>()
        list.sortedBy { it.startMs ?: 0L }.forEach { t ->
            val k = t.tag?.trim().orEmpty()
            buckets.getOrPut(k) { ArrayList() }.add(t)
        }
        groups = buckets.map { (k, v) -> Group(k.ifBlank { null }, v) }
            .sortedWith(compareBy({ it.tag == null }, { it.tasks.firstOrNull()?.startMs ?: 0L }))
        expand(expanded.toSet())
    }

    /** 按当前展开状态把「组头 + 子项」摊平；改展开状态后必须重新摊平再通知 */
    private fun expand(openKeys: Set<String>) {
        rows.clear()
        groups.forEach { g ->
            rows.add(Row(g, null))
            if (openKeys.contains(g.key)) g.tasks.forEach { rows.add(Row(g, it)) }
        }
        notifyDataSetChanged()
    }

    /** 分类视图刚切过来时，默认把组都展开？不——默认收起，靠点开 */
    fun collapseAll() {
        expanded.clear()
        expand(emptySet())
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = if (rows[position].task == null) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val c = parent.context
        return if (viewType == 0) {
            val v = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(c, 10), dp(c, 8), dp(c, 8), dp(c, 8))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setBackgroundResource(R.drawable.bg_chip)
                val lp = layoutParams as RecyclerView.LayoutParams
                lp.topMargin = dp(c, 4)
                lp.bottomMargin = dp(c, 1)
            }
            val caret = TextView(c).apply {
                text = "▸"
                textSize = 10f
                setTextColor(ContextCompat.getColor(c, R.color.textDim))
                width = dp(c, 14)
            }
            val name = TextView(c).apply {
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ContextCompat.getColor(c, R.color.text))
            }
            val info = TextView(c).apply {
                textSize = 10f
                setTextColor(ContextCompat.getColor(c, R.color.textDim))
                setPadding(dp(c, 6), 0, 0, 0)
            }
            v.addView(caret)
            v.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            v.addView(info)
            GroupVH(v, caret, name, info)
        } else {
            PlanAdapter.VH(LayoutInflater.from(c).inflate(R.layout.item_plan, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val row = rows[position]
        if (holder is GroupVH) {
            val g = row.group ?: return
            val open = expanded.contains(g.key)
            holder.caret.text = if (open) "▾" else "▸"
            holder.name.text = g.label
            holder.info.text = "${g.tasks.size} 个 · ${durText(g.minutes)}"
            holder.itemView.setOnClickListener {
                if (open) expanded.remove(g.key) else expanded.add(g.key)
                expand(expanded.toSet())
            }
        } else if (holder is PlanAdapter.VH) {
            val t = row.task ?: return
            val c = holder.itemView.context
            holder.time.text = T.fmtTime(t.startMs ?: 0L)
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
            holder.itemView.setOnClickListener { onChildClick(t) }
            holder.locate.setOnClickListener { onLocate(t) }
        }
    }

    class GroupVH(v: View, val caret: TextView, val name: TextView, val info: TextView) :
        RecyclerView.ViewHolder(v)

    private fun dp(c: android.content.Context, v: Int): Int =
        (v * c.resources.displayMetrics.density).toInt()

    /** 45 分钟 / 3 小时 / 3 小时 30 分 */
    private fun durText(min: Int): String {
        if (min <= 0) return "0 分钟"
        if (min < 60) return "$min 分钟"
        val h = min / 60
        val m = min % 60
        return if (m == 0) "$h 小时" else "$h 小时 $m 分"
    }
}
