package com.yiri.days.control

import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity

/** 应用多选页：全局白名单、任务范围、任务白名单共用。 */
class ScPickerPage : AppCompatActivity() {

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_TASK = "task"

        const val MODE_GLOBAL = "global"
        const val MODE_TARGET = "target"
        const val MODE_TASK_WHITE = "task_white"
        const val MODE_PER_APP = "per_app"
    }

    private var mode = MODE_GLOBAL
    private var taskId = 0
    private lateinit var listBox: LinearLayout
    private lateinit var search: EditText
    private var showSystem = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScStore.init(this)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_GLOBAL
        taskId = intent.getIntExtra(EXTRA_TASK, 0)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(C.bg)
        root.setPadding(dp(18f), dp(14f), dp(18f), 0)

        val title = when (mode) {
            MODE_TARGET -> "选择要锁定的应用"
            MODE_TASK_WHITE -> "任务白名单"
            MODE_PER_APP -> "选择要单独限制的应用"
            else -> "全局白名单"
        }
        val sub = when (mode) {
            MODE_TARGET -> "不选任何应用 = 除白名单外全部"
            MODE_TASK_WHITE -> "这些应用不受本条任务限制"
            MODE_PER_APP -> "选中的每个应用可以分别设置连玩与锁机时长"
            else -> "任何规则下都放行"
        }
        val done = V.text(this, "完成", 14f, C.greenDark, true)
        done.setOnClickListener { finish() }
        root.addView(V.header(this, title, sub, { finish() }, done))

        search = EditText(this)
        search.hint = "搜索应用"
        search.setTextSize(13f)
        search.setSingleLine()
        search.setBackgroundColor(Color.WHITE)
        search.setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                fill()
            }
        })
        val slp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        slp.bottomMargin = dp(8f)
        root.addView(search, slp)

        val tools = LinearLayout(this)
        tools.orientation = LinearLayout.HORIZONTAL
        val sys = V.text(this, "显示系统应用", 12f, C.muted)
        sys.setPadding(0, dp(6f), 0, dp(6f))
        sys.setOnClickListener {
            showSystem = !showSystem
            sys.text = if (showSystem) "隐藏系统应用" else "显示系统应用"
            sys.setTextColor(if (showSystem) C.greenDark else C.muted)
            fill()
        }
        tools.addView(sys, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val clear = V.text(this, "清空选择", 12f, C.red)
        clear.setPadding(0, dp(6f), 0, dp(6f))
        clear.setOnClickListener {
            if (mode == MODE_PER_APP) task()?.perApp?.clear() else target().clear()
            ScStore.saveConfig()
            fill()
        }
        tools.addView(clear)
        root.addView(tools)

        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        listBox = LinearLayout(this)
        listBox.orientation = LinearLayout.VERTICAL
        listBox.setPadding(0, dp(6f), 0, dp(20f))
        scroll.addView(listBox, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        fill()
    }

    private fun task() = ScStore.cfg.superviseTasks.firstOrNull { it.id == taskId }

    private fun contains(pkg: String): Boolean = when (mode) {
        MODE_PER_APP -> task()?.perApp?.containsKey(pkg) ?: false
        else -> target().contains(pkg)
    }

    private fun toggle(pkg: String, on: Boolean) {
        if (mode == MODE_PER_APP) {
            val t = task() ?: return
            if (on) {
                if (!t.perApp.containsKey(pkg)) t.perApp[pkg] = AppLimit()
            } else {
                t.perApp.remove(pkg)
            }
        } else {
            val set = target()
            if (on) set.add(pkg) else set.remove(pkg)
        }
        ScStore.saveConfig()
    }

    private fun target(): MutableSet<String> = when (mode) {
        MODE_TARGET -> ScStore.cfg.superviseTasks.firstOrNull { it.id == taskId }?.targets ?: mutableSetOf()
        MODE_TASK_WHITE -> ScStore.cfg.superviseTasks.firstOrNull { it.id == taskId }?.whitelist ?: mutableSetOf()
        else -> ScStore.cfg.whitelist
    }

    private fun fill() {
        listBox.removeAllViews()
        val q = search.text.toString().trim()
        val apps = ScApps.list(this).filter { showSystem || !it.system }
            .filter { q.isEmpty() || it.label.contains(q, true) || it.pkg.contains(q, true) }
            .sortedBy { it.label }

        if (apps.isEmpty()) {
            listBox.addView(emptyHint(this, "没有找到应用"))
            return
        }

        apps.forEach { app ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, dp(7f), 0, dp(7f))
            row.addView(appIcon(this, app.pkg, 30f), LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginEnd = dp(10f) })

            val texts = LinearLayout(this)
            texts.orientation = LinearLayout.VERTICAL
            texts.addView(V.text(this, app.label, 14f, C.ink))
            if (app.system) {
                val s = V.text(this, "系统应用", 10f, C.muted)
                s.setPadding(0, dp(2f), 0, 0)
                texts.addView(s)
            }
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val cb = CheckBox(this)
            cb.isChecked = contains(app.pkg)
            cb.setOnCheckedChangeListener { _, on -> toggle(app.pkg, on) }
            cb.setOnClickListener { toggle(app.pkg, cb.isChecked) }
            row.addView(cb)

            row.setOnClickListener { cb.isChecked = !cb.isChecked }
            listBox.addView(row)
        }
    }

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()
}
