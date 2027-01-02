package com.yiri.days

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.TextView
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w393dp-h852dp-xhdpi")
class ShotTest {

    private val outDir = File("/home/user/Doubao/chats/38461536559861506/效果图-v3.43.0")
    private val hour = 3600_000L
    private val w = 786
    private val h = 1704

    private fun idle(sec: Long = 1) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(sec))
    }

    private fun seedForDay(day: Long) {
        val store = Store.of(RuntimeEnvironment.getApplication())
        store.addTask("英语阅读 · 真题精读", "2019 Text 3", 1, day + 3 * hour, 60, tag = "英语")
        store.addTask("数学一 · 高数强化", null, 1, day + 5 * hour, 90, tag = "数学")
        store.addTask("信号与系统 · 深大 802 真题", null, 1, day + 8 * hour, 120, tag = "专业课")
        store.addTask("通信原理 · 功率谱密度", null, 2, day + 10 * hour + 1800_000L, 60, tag = "专业课")
        val done = store.addTask("背单词 100 个", null, 2, day + 2 * hour, 30, tag = "英语")
        store.setDone(done, true, "背单词 100 个")
        store.addTask("跑步 3 公里", null, 3, day + 13 * hour, 30, tag = "运动")
        store.addTask("整理错题本", null, 2, null, 30, tag = "复盘")
        store.addTask("回邮件给导师", null, 2, null, 20, forDay = day, tag = "杂事")

        // 任务页：本体 + 子任务链
        val b1 = store.addTask(
            "考研数学 · 一轮强化", null, 1, null, 0,
            inTodo = 0, treeRoot = 1, isBody = 1, quad = 1, ord = 0
        )
        store.addTask(
            "高数 · 中值定理与导数应用", null, 1, null, 0,
            inTodo = 0, isBody = 1, quad = 1, ord = 0, parentId = b1
        )
        val sub = store.addTask(
            "线代 · 特征值与二次型", null, 1, null, 0,
            inTodo = 0, isBody = 1, quad = 1, ord = 10, parentId = b1
        )
        store.addTask(
            "二次型 · 配方法练习 20 题", null, 2, null, 0,
            inTodo = 0, isBody = 1, quad = 1, ord = 0, parentId = sub
        )
        store.addTask(
            "英语 · 二轮真题精读", null, 1, null, 0,
            inTodo = 0, treeRoot = 1, isBody = 1, quad = 2, cycle = 1, cycInto = 1, ord = 20
        )
        // 一条周期任务下挂 4 个子任务，其中 3 条已完成：任务页会把这 3 条折成一行
        val en = store.bodies().first { it.title == "英语 · 二轮真题精读" }
        listOf("真题 2019 · Text 1", "真题 2020 · Text 2", "真题 2021 · Text 3", "真题 2022 · Text 4")
            .forEachIndexed { i, name ->
                val id = store.addTask(
                    name, null, 1, null, 0,
                    inTodo = 0, isBody = 1, quad = 2, ord = i * 10, parentId = en.id
                )
                if (i < 3) store.setDone(id, true, name)
            }
        store.addTask(
            "专业课 · 802 真题刷题", null, 1, null, 0,
            inTodo = 0, treeRoot = 1, isBody = 1, quad = 3, cycle = 3, cycleN = 2, ord = 30
        )
        val b4 = store.addTask(
            "政治 · 马原框架整理", null, 2, null, 0,
            inTodo = 0, treeRoot = 1, isBody = 1, quad = 4, ord = 40
        )
        store.setDone(b4, true, "政治 · 马原框架整理")
        store.addTask(
            "信号与系统 · 傅里叶变换复习", null, 1, null, 0,
            inTodo = 0, treeRoot = 1, isBody = 1, quad = 1, ord = 50
        )
        store.addTask(
            "错题 · 概率论假设检验", null, 2, null, 0,
            inTodo = 0, treeRoot = 1, isBody = 1, quad = 2, ord = 60
        )
    }

    private fun save(v: View, width: Int, height: Int, name: String) {
        if (!outDir.exists()) outDir.mkdirs()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SHOT $name ok")
    }

    private fun shotScreen(v: View, name: String) {
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        v.layout(0, 0, w, h)
        idle(1)
        save(v, w, h, name)
    }

    private fun shotDialogCenter(screen: View, dialog: View, name: String) {
        screen.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        screen.layout(0, 0, w, h)
        idle(1)
        val base = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        screen.draw(Canvas(base))
        dialog.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST)
        )
        val dw = dialog.measuredWidth
        val dh = dialog.measuredHeight
        dialog.layout(0, 0, dw, dh)
        idle(1)
        val panel = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
        dialog.draw(Canvas(panel))
        val out = base.copy(Bitmap.Config.ARGB_8888, true)
        Canvas(out).drawBitmap(panel, ((w - dw) / 2f), ((h - dh) / 2f), null)
        if (!outDir.exists()) outDir.mkdirs()
        FileOutputStream(File(outDir, "$name.png")).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SHOT $name ok")
    }

    private fun findByText(v: View, text: String, exact: Boolean = false): android.widget.TextView? {
        if (v is android.widget.TextView) {
            val t = v.text.toString()
            if (if (exact) t == text else t.contains(text)) return v
        }
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) findByText(v.getChildAt(i), text, exact)?.let { return it }
        }
        return null
    }

    private fun collectEdits(v: View, out: MutableList<android.widget.EditText>) {
        if (v is android.widget.EditText) out.add(v)
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) collectEdits(v.getChildAt(i), out)
    }

    private fun findTextView(v: View, text: String): TextView? {
        if (v is TextView && v.text?.toString() == text) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findTextView(v.getChildAt(i), text)?.let { return it }
        return null
    }

    private fun allTexts(v: View): String {
        val sb = StringBuilder()
        fun rec(x: View) {
            if (x is android.widget.TextView) sb.append(x.text.toString()).append("\n")
            if (x is android.view.ViewGroup) for (i in 0 until x.childCount) rec(x.getChildAt(i))
        }
        rec(v)
        return sb.toString()
    }

    @Test
    fun shots() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        Prefs.setDayStartHour(ctx, 6)
        Prefs.setDeviceName(ctx, "小江的Mate70")
        val act = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(ctx, MainActivity::class.java).putExtra("dbg_page", "todo")
        ).setup().get()
        idle(2)
        val day = T.dayStartOf(T.dateOf(act.day))
        println("DAY start=$day now=${System.currentTimeMillis()} hour=${T.startHour}")
        seedForDay(day)

        // ---- 软件使用记录：同一天 + 跨 0 点 ----
        val store = Store.of(ctx)
        val dev = Prefs.deviceTag(ctx)
        val dn = Prefs.deviceName(ctx)
        val k0 = com.yiri.days.control.ScTime.dayKey(day + 3 * hour)
        val k1 = com.yiri.days.control.ScTime.dayKey(day + 18 * hour)
        println("KEYS $k0 / $k1")
        store.upsertAppUsage(dev, dn, k0, "com.tencent.mm", "微信", day + 3 * hour, day + 3 * hour + 42 * 60_000L)
        store.upsertAppUsage(dev, dn, k0, "com.ss.android.ugc.aweme", "抖音", day + 5 * hour + 10 * 60_000L, day + 5 * hour + 47 * 60_000L)
        // 23:30 -> 00:24 跨自然日（按开始日存）
        store.upsertAppUsage(dev, dn, k0, "com.yiri.days", "一日", day + 17 * hour + 30 * 60_000L, day + 18 * hour + 24 * 60_000L)
        // 00:30 -> 01:12 已过 0 点（按新自然日存）
        store.upsertAppUsage(dev, dn, k1, "com.tencent.mm", "微信", day + 18 * hour + 30 * 60_000L, day + 19 * hour + 12 * 60_000L)

        act.reviewWeek = false
        act.switchPage(MainActivity.Page.REVIEW)
        idle(2)
        try { act.refreshReview() } catch (e: Throwable) { println("REVIEW FAIL $e") }
        idle(1)

        val bars = act.usageBarsForDay(day)
        println("BARS for day: " + bars.joinToString { "${it.displayLabel}[${it.startMin}-${it.endMin}](${it.durMin}m) dev=${it.deviceName}" })
        val usageLabelOk = bars.isNotEmpty() && bars.all { it.displayLabel == it.label + "·" + it.deviceName } &&
            bars.any { it.displayLabel == "微信·$dn" } && bars.any { it.displayLabel == "一日·$dn" }
        println("CHECK 时间轴应用使用显示为app·设备 = $usageLabelOk")
        val barsNext = act.usageBarsForDay(day + T.DAY)
        println("BARS next day: " + barsNext.joinToString { "${it.label}[${it.startMin}-${it.endMin}]" })
        val ok = bars.any { it.label == "微信" && it.startMin == 18 * 60 + 30 && it.endMin == 19 * 60 + 12 } &&
            bars.any { it.label == "一日" && it.startMin == 17 * 60 + 30 && it.endMin == 18 * 60 + 24 } &&
            bars.none { it.label == "微信" && it.startMin < 600 && it.startMin > 1100 } &&
            barsNext.isEmpty()
        println("CHECK 跨0点归到前一天轴末尾 = $ok")

        shotScreen(act.window.decorView, "1-一日页-日视图")
        // 滚到底看 0 点后的记录
        act.findViewById<android.widget.ScrollView>(R.id.scrollR)?.scrollTo(0, 99999)
        idle(1)
        shotScreen(act.window.decorView, "2-一日页-日视图-轴底部")

        act.reviewWeek = true
        try { act.refreshReview() } catch (e: Throwable) { println("WEEK FAIL $e") }
        idle(1)
        shotScreen(act.window.decorView, "3-一日页-周视图")

        // ---- 一日页：点专注记录 → 菜单里有「同名统计」，点开把同名记录摊平 ----
        var sessionStatOk = false
        runCatching {
            val st = Store.of(ctx)
            st.addManualSession(0L, "英语阅读 · 真题精读", day + 19 * hour, day + 19 * hour + 40 * 60_000L)
            st.addManualSession(0L, "英语阅读 · 真题精读", day + 20 * hour, day + 20 * hour + 25 * 60_000L)
            act.switchPage(MainActivity.Page.REVIEW)
            idle(1)
            val ses = st.sessionsOfDay(day).first { it.title.contains("英语阅读") }
            act.sessionMenu(ses)
            idle(1)
            val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog() as? androidx.appcompat.app.AlertDialog
            val lv = dlg?.listView
            val items = (0 until (lv?.adapter?.count ?: 0)).map { lv!!.adapter!!.getItem(it).toString() }
            println("SESSMENU items=$items")
            shotDialogCenter(act.window.decorView, dlg!!.window!!.decorView, "3a-一日页-专注记录菜单")
            val idx = items.indexOf("同名统计")
            if (idx >= 0) {
                shadowOf(lv!!).performItemClick(idx)
                idle(1)
                val stats = org.robolectric.shadows.ShadowDialog.getLatestDialog() as? androidx.appcompat.app.AlertDialog
                val texts = stats?.window?.decorView?.let { allTexts(it) } ?: ""
                println("SESSSTATS showing=${stats?.isShowing} texts=${texts.replace("\n", " | ").take(220)}")
                shotDialogCenter(act.window.decorView, stats!!.window!!.decorView, "3b-一日页-专注记录同名统计")
                sessionStatOk = stats.isShowing && texts.contains("英语阅读 · 真题精读") && texts.contains("专注")
                stats.dismiss()
            }
        }.onFailure { println("SESSSTATS FAIL $it") }
        idle(1)
        println("SESSSTATS ok=$sessionStatOk")

        // ---- 待办页：自由区待办拖到今日待办区 ----
        act.reviewWeek = false
        act.switchPage(MainActivity.Page.TODO)
        act.dayView = 0
        act.refresh()
        idle(2)
        shotScreen(act.window.decorView, "10-待办页-拖动前自由区与今日待办")
        runCatching {
            val free = Store.of(ctx).pendingTasks(day).first { it.title.contains("整理错题本") }
            val planCard = act.findViewById<View>(R.id.cardPlan)
            val freeCard = act.findViewById<View>(R.id.cardFree)
            val boxBottom = act.findViewById<View>(R.id.boxBottom)
            val pl = IntArray(2); planCard.getLocationOnScreen(pl)
            val fl = IntArray(2); freeCard.getLocationOnScreen(fl)
            val tx = pl[0] + planCard.width / 2f
            val ty = pl[1] + planCard.height / 2f
            val sx = fl[0] + freeCard.width / 2f
            val sy = fl[1] + freeCard.height / 3f
            act.todoDrag.begin(free, sx, sy)
            idle(1)
            println("TODODRAG start active=${act.todoDrag.isActive()} boxBottomVis=${boxBottom.visibility} planCardVis=${planCard.visibility} size=${planCard.width}x${planCard.height} free=${freeCard.width}x${freeCard.height}")
            act.todoDrag.move(tx, ty)
            idle(1)
            println("TODODRAG hover=${act.hoverZone} expect=${DropKind.TODAY_TODO} title=${act.findViewById<android.widget.TextView>(R.id.tvPlanTitle).text}")
            shotScreen(act.window.decorView, "11-待办页-拖到今日待办高亮")
            act.todoDrag.end(tx, ty)
            idle(2)
            val nt = Store.of(ctx).getTask(free.id)
            println("TODODRAG done forDay=${nt?.forDay} expected=$day inPending=${Store.of(ctx).pendingTasks(day).any { it.id == free.id }} inToday=${Store.of(ctx).todayTodo(day).any { it.id == free.id }} title=${act.findViewById<android.widget.TextView>(R.id.tvPlanTitle).text}")
        }.onFailure { println("TODODRAG FAIL $it") }
        idle(1)
        shotScreen(act.window.decorView, "12-待办页-移入今日待办后")

        // ---- 待办页：今日待办拖回自由区（用周期实例验一下不会又补生成一张） ----
        runCatching {
            val inst = Store.of(ctx).todayTodo(day).first { it.title.contains("英语 · 二轮") }
            val planCard = act.findViewById<View>(R.id.cardPlan)
            val freeCard = act.findViewById<View>(R.id.cardFree)
            val pl = IntArray(2); planCard.getLocationOnScreen(pl)
            val fl = IntArray(2); freeCard.getLocationOnScreen(fl)
            val sx = pl[0] + planCard.width / 2f
            val sy = pl[1] + planCard.height / 3f
            val tx = fl[0] + freeCard.width / 2f
            val ty = fl[1] + freeCard.height / 2f
            act.todoDrag.begin(inst, sx, sy)
            idle(1)
            act.todoDrag.move(tx, ty)
            idle(1)
            println("FREEDRAG hover=${act.hoverZone} expect=${DropKind.FREE_TODO} title=${act.findViewById<android.widget.TextView>(R.id.tvTodoTitle).text} origin=${inst.originId}")
            shotScreen(act.window.decorView, "13-待办页-拖到自由区高亮")
            act.todoDrag.end(tx, ty)
            idle(2)
            val nt = Store.of(ctx).getTask(inst.id)
            val dup = Store.of(ctx).todayTodo(day).count { it.originId == inst.originId }
            println("FREEDRAG done forDay=${nt?.forDay} inPending=${Store.of(ctx).pendingTasks(day).any { it.id == inst.id }} inToday=${Store.of(ctx).todayTodo(day).any { it.id == inst.id }} cycleRegen=$dup title=${act.findViewById<android.widget.TextView>(R.id.tvTodoTitle).text}")
        }.onFailure { println("FREEDRAG FAIL $it") }
        idle(1)
        shotScreen(act.window.decorView, "14-待办页-移入自由区后")

        // ---- 任务页：两列 + 新任务条 ----
        act.reviewWeek = false
        act.switchPage(MainActivity.Page.TREE)
        idle(2)
        // 默认收起：进来只看到根任务，子任务不摊开
        var collapseOk = false
        runCatching {
            val st = Store.of(ctx)
            val math = st.bodies().first { it.title.startsWith("考研数学") }
            val child = st.bodies().first { it.title.startsWith("高数") }
            println("COLLAPSE rows=${taskRowViews.size} mathVis=${taskRowViews.containsKey(math.id)} childVis=${taskRowViews.containsKey(child.id)} expanded=${taskIsExpanded(math.id)}")
            collapseOk = taskRowViews.containsKey(math.id) && !taskRowViews.containsKey(child.id) && !taskIsExpanded(math.id)
            println("COLLAPSE ok=$collapseOk")
        }.onFailure { println("COLLAPSE FAIL $it") }
        shotScreen(act.window.decorView, "4-任务页-默认收起")
        // 展开一级，后面要看子任务的样式与手势
        runCatching {
            val math = Store.of(ctx).bodies().first { it.title.startsWith("考研数学") }
            taskExpanded.add(math.id)
            act.refreshTaskPage()
            idle(1)
            println("EXPAND rows=${taskRowViews.size} childVis=${taskRowViews.values.any { (it as? LinearLayout)?.findViewWithTag<View>("arrow") != null }}")
        }.onFailure { println("EXPAND FAIL $it") }
        idle(1)
        val rows = taskRowViews
        println("TASK rows=${rows.size} rowChildren=${rows.values.firstOrNull()?.let { (it as LinearLayout).childCount }}")
        runCatching {
            val group = rows.values.first().parent as LinearLayout
            val colsWrap = group.parent.parent as LinearLayout
            println("COLS ${colsWrap.childCount} w0=${colsWrap.getChildAt(0).width} w1=${colsWrap.getChildAt(1).width} groups0=${(colsWrap.getChildAt(0) as LinearLayout).childCount} groups1=${(colsWrap.getChildAt(1) as LinearLayout).childCount}")
        }.onFailure { println("COLS FAIL $it") }
        shotScreen(act.window.decorView, "4-任务页-两列新任务条")

        // 任务条里：箭头 28×36dp 的可点区域、右侧只剩 +、没有那行状态小字
        runCatching {
            val r0 = rows.values.first() as LinearLayout
            val arrow = r0.findViewWithTag<View>("arrow")
            val tags = (0 until r0.childCount).map { r0.getChildAt(it).tag?.toString() ?: "" }
            println("ROW arrowW=${arrow?.width} arrowH=${arrow?.height} childTags=$tags")
        }.onFailure { println("ROW FAIL $it") }

        // ---- 右滑标记（带提示）→ 再右滑取消标记 ----
        var swipeMarkOk = false
        runCatching {
            val target = taskRowTasks.values.first { it.title.contains("高数") }
            val v = taskRowViews[target.id]!!
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            val x0 = loc[0] + v.width / 4f; val y0 = loc[1] + v.height / 2f
            val t0 = android.os.SystemClock.uptimeMillis()
            val beforeMarked = Store.of(ctx).getTask(target.id)?.marked
            val beforeDone = Store.of(ctx).getTask(target.id)?.done
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, x0, y0, 0))
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 30, android.view.MotionEvent.ACTION_MOVE, x0 + 140, y0, 0))
            idle(1)
            val midHint = taskSwipeHint?.text?.toString() ?: ""
            println("SWIPE mid translationX=${v.translationX} hint=$midHint vis=${taskSwipeHint?.visibility}")
            shotScreen(act.window.decorView, "5-任务页-右滑标记提示")
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 60, android.view.MotionEvent.ACTION_MOVE, x0 + 280, y0, 0))
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 90, android.view.MotionEvent.ACTION_UP, x0 + 280, y0, 0))
            idle(1)
            val afterMarked = Store.of(ctx).getTask(target.id)?.marked
            val afterDone = Store.of(ctx).getTask(target.id)?.done
            println("SWIPE marked before=$beforeMarked after=$afterMarked done=$beforeDone->$afterDone hint=$midHint")
            swipeMarkOk = beforeMarked == false && beforeDone == false && afterMarked == true && afterDone == false && midHint.contains("标记")
        }.onFailure { println("SWIPE FAIL $it") }
        shotScreen(act.window.decorView, "5b-任务页-右滑标记后")

        // 再右滑一次 = 取消标记
        runCatching {
            val target = taskRowTasks.values.first { it.title.contains("高数") }
            val v = taskRowViews[target.id]!!
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            val x0 = loc[0] + v.width / 4f; val y0 = loc[1] + v.height / 2f
            val t0 = android.os.SystemClock.uptimeMillis()
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, x0, y0, 0))
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 30, android.view.MotionEvent.ACTION_MOVE, x0 + 140, y0, 0))
            idle(1)
            println("SWIPE undo hint=${taskSwipeHint?.text}")
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 60, android.view.MotionEvent.ACTION_MOVE, x0 + 280, y0, 0))
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 90, android.view.MotionEvent.ACTION_UP, x0 + 280, y0, 0))
            idle(1)
            println("SWIPE2 undo marked=${Store.of(ctx).getTask(target.id)?.marked} done=${Store.of(ctx).getTask(target.id)?.done}")
        }.onFailure { println("SWIPE2 FAIL $it") }

        // ---- 左滑 = 待：给这条任务排一张今天的待办（带提示） ----
        runCatching {
            val target = taskRowTasks.values.first { it.title.contains("二次型") }
            val v = taskRowViews[target.id]!!
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            val x0 = loc[0] + v.width * 3 / 4f; val y0 = loc[1] + v.height / 2f
            val t0 = android.os.SystemClock.uptimeMillis()
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, x0, y0, 0))
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 30, android.view.MotionEvent.ACTION_MOVE, x0 - 140, y0, 0))
            idle(1)
            println("TODOSWIPE mid translationX=${v.translationX} hint=${taskSwipeHint?.text} vis=${taskSwipeHint?.visibility}")
            shotScreen(act.window.decorView, "5c-任务页-左滑待办提示")
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 60, android.view.MotionEvent.ACTION_MOVE, x0 - 280, y0, 0))
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 90, android.view.MotionEvent.ACTION_UP, x0 - 280, y0, 0))
            idle(1)
            val inst = Store.of(ctx).instanceOfDay(target.id, T.dayStart(System.currentTimeMillis()))
            println("TODOSWIPE inst=${inst?.title} forDay=${inst?.forDay} start=${inst?.startMs} inTodo=${inst?.inTodo}")
        }.onFailure { println("TODOSWIPE FAIL $it") }
        shotScreen(act.window.decorView, "5d-任务页-左滑后已加入今日待办")

        // ---- 本体任务标记：级联子任务 / 不上时间轴 / 右滑取消提示 ----
        var cascadeMarkOk = false
        var timelineCleanOk = false
        runCatching {
            val st = Store.of(ctx)
            val today = T.dayStart(System.currentTimeMillis())
            val parent = st.bodies().first { it.title.startsWith("考研数学") }
            val kidsTitles = listOf("考研数学", "高数", "线代", "二次型")
            act.toggleBodyMarked(parent)
            idle(1)
            val subtree = st.allTasks().filter { t -> t.isBody == 1 && kidsTitles.any { t.title.startsWith(it) } }
            val allMarked = subtree.isNotEmpty() && subtree.all { it.marked && !it.done }
            val prog = act.taskProgress(st.getTask(parent.id)!!)
            val doneIds = st.doneTasksOfDay(today).map { it.id }
            val doneRecs = st.recordsOfDay(today).filter { it.kind == "done" && it.taskId == parent.id }
            cascadeMarkOk = allMarked && prog == 1f && st.getTask(parent.id)?.done == false
            timelineCleanOk = parent.id !in doneIds && doneRecs.isEmpty()
            println("MARK cascade allMarked=$allMarked prog=$prog marked=${subtree.map { it.title.take(6) + ":" + it.marked }}")
            println("MARK timeline notInDone=${parent.id !in doneIds} doneRecs=${doneRecs.size} bodyDone=${st.getTask(parent.id)?.done}")
        }.onFailure { println("MARK FAIL $it") }
        idle(1)
        shotScreen(act.window.decorView, "5e-任务页-标记父任务及全部子任务")

        // 已标记时右滑应提示取消标记，松手后整棵子树取消标记
        var cancelHintOk = false
        runCatching {
            val st = Store.of(ctx)
            val parent = st.bodies().first { it.title.startsWith("考研数学") }
            val v = taskRowViews[parent.id]!!
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            val x0 = loc[0] + v.width / 4f; val y0 = loc[1] + v.height / 2f
            val t0 = android.os.SystemClock.uptimeMillis()
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, x0, y0, 0))
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 30, android.view.MotionEvent.ACTION_MOVE, x0 + 140, y0, 0))
            idle(1)
            val hint = taskSwipeHint?.text?.toString() ?: ""
            println("MARKCANCEL hint=$hint")
            cancelHintOk = hint.contains("取消标记")
            shotScreen(act.window.decorView, "5f-任务页-右滑取消标记提示")
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 60, android.view.MotionEvent.ACTION_MOVE, x0 + 280, y0, 0))
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 90, android.view.MotionEvent.ACTION_UP, x0 + 280, y0, 0))
            idle(1)
            val left = Store.of(ctx).allTasks().filter { t -> t.isBody == 1 && listOf("考研数学", "高数", "线代", "二次型").any { t.title.startsWith(it) } && t.marked }
            println("MARKCANCEL cleared=${left.isEmpty()} remaining=${left.map { it.title }}")
            cancelHintOk = cancelHintOk && left.isEmpty()
        }.onFailure { println("MARKCANCEL FAIL $it") }
        idle(1)
        shotScreen(act.window.decorView, "5g-任务页-取消标记后")

        // ---- 衍生的待办任务完成 → 本体任务标记（且不写本体 done / 不产生本体完成记录） ----
        var derivedMarkOk = false
        runCatching {
            val st = Store.of(ctx)
            val today = T.dayStart(System.currentTimeMillis())
            // 左滑「线代 · 特征值与二次型」生成了今日待办，完成它 → 线代本体（连同其子任务二次型）被标记
            val body = st.bodies().first { it.title.startsWith("线代") }
            val child = st.bodies().first { it.title.startsWith("二次型") }
            val inst = st.instanceOfDay(body.id, today)
            println("DERIVED inst=${inst?.id} title=${inst?.title} bodyMarkedBefore=${st.getTask(body.id)?.marked}")
            if (inst != null) {
                act.doCompleteTask(inst)
                idle(1)
                val b2 = st.getTask(body.id)!!
                val c2 = st.getTask(child.id)!!
                val doneIds = st.doneTasksOfDay(today).map { it.id }
                val doneRecs = st.recordsOfDay(today).filter { it.kind == "done" && it.taskId == body.id }
                derivedMarkOk = st.getTask(inst.id)?.done == true && b2.marked && !b2.done && c2.marked && body.id !in doneIds && doneRecs.isEmpty()
                println("DERIVED instDone=${st.getTask(inst.id)?.done} bodyMarked=${b2.marked} childMarked=${c2.marked} bodyDone=${b2.done} timelineContainsBody=${body.id in doneIds} bodyDoneRecs=${doneRecs.size}")
            }
        }.onFailure { println("DERIVED FAIL $it") }
        idle(1)
        shotScreen(act.window.decorView, "5h-任务页-衍生待办完成后本体已标记")

        // 取消待办完成后，本体标记同步取消
        var derivedUndoOk = false
        runCatching {
            val st = Store.of(ctx)
            val today = T.dayStart(System.currentTimeMillis())
            val body = st.bodies().first { it.title.startsWith("线代") }
            val child = st.bodies().first { it.title.startsWith("二次型") }
            val inst = st.instanceOfDay(body.id, today)
            if (inst != null && inst.done) {
                st.setDone(inst.id, false, inst.title)
                act.switchPage(MainActivity.Page.TREE)
                idle(1)
                val b2 = st.getTask(body.id)!!
                val c2 = st.getTask(child.id)!!
                derivedUndoOk = st.getTask(inst.id)?.done == false && !b2.marked && !c2.marked
                println("DERIVED undo marked=${b2.marked} childMarked=${c2.marked} done=${b2.done}")
            }
        }.onFailure { println("DERIVED_UNDO FAIL $it") }

        // ---- 点任务条 = 时间轴同款信息框：状态 / 周期 / 下一次 / 一排按钮，完成在框里 ----
        var menuDoneOk = false
        runCatching {
            val st = Store.of(ctx)
            val body = st.bodies().first { it.title.startsWith("信号与系统 · 傅里叶") }
            val row = taskRowViews[body.id] as View
            row.performClick()
            idle(1)
            val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog() as? androidx.appcompat.app.AlertDialog
            if (dlg != null && dlg.isShowing) {
                shotDialogCenter(act.window.decorView, dlg.window!!.decorView, "5i-任务页-点任务的信息框")
                val texts = allTexts(dlg.window!!.decorView)
                val buttons = ArrayList<String>()
                val btnNames = listOf("修改任务", "加子任务", "安排到今天", "放到时间轴", "完成", "取消完成", "统计", "删除")
                fun collectBtn(v: View) {
                    if (v is TextView && v.text?.toString() in btnNames) buttons.add(v.text.toString())
                    if (v is android.view.ViewGroup) for (i in 0 until v.childCount) collectBtn(v.getChildAt(i))
                }
                collectBtn(dlg.window!!.decorView)
                println("SHEET texts=${texts.replace("\n", " | ")}")
                println("SHEET buttons=$buttons noListView=${dlg.listView == null}")
                val doneBtn = findByText(dlg.window!!.decorView, "完成", exact = true)
                if (doneBtn != null) {
                    doneBtn.performClick()
                    idle(1)
                    val confirm = org.robolectric.shadows.ShadowDialog.getLatestDialog() as? androidx.appcompat.app.AlertDialog
                    println("SHEET confirm=${confirm?.isShowing}")
                    if (confirm != null && confirm !== dlg) {
                        shotDialogCenter(act.window.decorView, confirm.window!!.decorView, "5i2-任务页-信息框里完成确认")
                        confirm.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick()
                        idle(2)
                    }
                }
                val b2 = Store.of(ctx).getTask(body.id)!!
                menuDoneOk = b2.done && buttons.contains("完成") && texts.contains("状态：") && !texts.contains("标记")
                println("SHEET bodyDone=${b2.done} ok=$menuDoneOk")
            }
        }.onFailure { println("SHEET FAIL $it") }
        idle(1)
        shotScreen(act.window.decorView, "5j-任务页-信息框里完成后")

        // ---- 周期任务的信息框：规则 + 下一次几天后 ----
        var cycleInfoOk = false
        runCatching {
            val st = Store.of(ctx)
            val daily = st.bodies().first { it.title.startsWith("英语 · 二轮") }
            val every2 = st.bodies().first { it.title.startsWith("专业课 · 802") }
            val d1 = act.cycleNextDay(daily)
            val d2 = act.cycleNextDay(every2)
            val today = T.dayStart(System.currentTimeMillis())
            println("CYCLE daily=${act.cycleLabel(daily)} next=${act.cycleNextText(daily)} diff=${d1?.let { (it - today) / T.DAY }}")
            println("CYCLE every2=${act.cycleLabel(every2)} next=${act.cycleNextText(every2)} diff=${d2?.let { (it - today) / T.DAY }}")

            val row = taskRowViews[daily.id] as View
            row.performClick()
            idle(1)
            val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog() as? androidx.appcompat.app.AlertDialog
            if (dlg != null && dlg.isShowing) {
                val texts = allTexts(dlg.window!!.decorView)
                shotDialogCenter(act.window.decorView, dlg.window!!.decorView, "5k-任务页-周期任务信息框")
                println("CYCLE sheet=${texts.replace("\n", " | ")}")
                cycleInfoOk = texts.contains("周期：每天") && texts.contains("下一次：") &&
                    texts.contains("每次出现在：") && act.cycleLabel(every2) == "每 2 天" &&
                    d1 != null && d2 != null
                dlg.dismiss()
            }
        }.onFailure { println("CYCLE FAIL $it") }
        idle(1)

        // ---- 已完成的子任务超过 2 条 → 折成一行，点开再看 ----
        var doneGroupOk = false
        runCatching {
            val st = Store.of(ctx)
            val en = st.bodies().first { it.title.startsWith("英语 · 二轮") }
            val doneKids = st.childrenOf(en.id).filter { it.done }
            taskExpanded.add(en.id)
            taskDoneExpanded.remove(en.id)
            act.refreshTaskPage()
            idle(1)
            val listTexts = allTexts(act.findViewById<View>(R.id.taskList))
            val hidden = doneKids.none { taskRowViews.containsKey(it.id) }
            val groupText = listTexts.contains("已完成 3 项")
            println("DONEGROUP doneKids=${doneKids.size} hidden=$hidden groupText=$groupText rows=${taskRowViews.size}")
            shotScreen(act.window.decorView, "5l-任务页-已完成子任务折成一行")
            // 点这一行 → 展开，已完成的子任务重新出现
            val list = act.findViewById<View>(R.id.taskList)
            var grp: View? = null
            fun findGrp(v: View) {
                if (v is TextView && v.text.toString().contains("已完成 3 项")) grp = v.parent as? View
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findGrp(v.getChildAt(i))
            }
            findGrp(list)
            grp?.performClick()
            idle(1)
            val shown = doneKids.all { taskRowViews.containsKey(it.id) }
            println("DONEGROUP afterClick shown=$shown")
            shotScreen(act.window.decorView, "5m-任务页-已完成子任务展开后")
            doneGroupOk = hidden && groupText && shown
            // 收回去，后面截图保持紧凑
            taskDoneExpanded.remove(en.id)
            act.refreshTaskPage()
            idle(1)
        }.onFailure { println("DONEGROUP FAIL $it") }

        // 标记语义断言
        println("MARKCHECK swipe=$swipeMarkOk cascade=$cascadeMarkOk timelineClean=$timelineCleanOk cancelHint=$cancelHintOk derived=$derivedMarkOk derivedUndo=$derivedUndoOk menuDone=$menuDoneOk cycleInfo=$cycleInfoOk doneGroup=$doneGroupOk")

        // ---- 长按拖动：拖进另一条任务里 = 变成它的子任务 ----
        runCatching {
            val src = taskRowTasks.values.first { it.title.startsWith("信号与系统") }
            val dst = taskRowTasks.values.first { it.title.startsWith("专业课") }
            val sv = taskRowViews[src.id]!!
            val dv = taskRowViews[dst.id]!!
            val ls = IntArray(2); sv.getLocationOnScreen(ls)
            val ld = IntArray(2); dv.getLocationOnScreen(ld)
            println("LOC src=$ls..${sv.width}x${sv.height} dst=$ld..${dv.width}x${dv.height}")
            val t0 = android.os.SystemClock.uptimeMillis()
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, ls[0] + sv.width / 2f, ls[1] + sv.height / 2f, 0))
            idle(1)
            println("DRAG started=${taskDrag?.title} ghost=${taskDragGhost?.visibility} hint=${taskDragHint?.text}")
            val mx = ld[0] + dv.width / 2f
            val my = ld[1] + dv.height / 2f
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 400, android.view.MotionEvent.ACTION_MOVE, mx, my, 0))
            idle(1)
            println("DRAG kind=$taskDragKind target=$taskDragTargetId hint=${taskDragHint?.text} line=${taskDragLine?.visibility}")
            shotScreen(act.window.decorView, "6-任务页-长按拖动变成子任务")
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 500, android.view.MotionEvent.ACTION_UP, mx, my, 0))
            idle(1)
            println("DRAG child parent=${Store.of(ctx).getTask(src.id)?.parentId} expected=${dst.id}")
        }.onFailure { println("DRAG FAIL $it") }
        idle(1)
        shotScreen(act.window.decorView, "7-任务页-拖成子任务后同框")

        // ---- 长按拖动：拖到两任务之间 = 调顺序 ----
        runCatching {
            val src = taskRowTasks.values.first { it.title.startsWith("错题") }
            val dst = taskRowTasks.values.first { it.title.startsWith("英语 · 二轮") }
            val sv = taskRowViews[src.id]!!
            val dv = taskRowViews[dst.id]!!
            val ls = IntArray(2); sv.getLocationOnScreen(ls)
            val ld = IntArray(2); dv.getLocationOnScreen(ld)
            val t0 = android.os.SystemClock.uptimeMillis()
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, ls[0] + sv.width / 2f, ls[1] + sv.height / 2f, 0))
            idle(1)
            // 放到 dst 上边缘外 2dp：两行之间
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 400, android.view.MotionEvent.ACTION_MOVE, ld[0] + dv.width / 2f, ld[1] - 6f, 0))
            idle(1)
            println("DRAG2 kind=$taskDragKind hint=${taskDragHint?.text} line=${taskDragLine?.visibility}")
            shotScreen(act.window.decorView, "8-任务页-长按拖动调顺序")
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 500, android.view.MotionEvent.ACTION_UP, ld[0] + dv.width / 2f, ld[1] - 6f, 0))
            idle(1)
            val flat = Store.of(ctx).flattenBodies(Store.of(ctx).bodiesOrdered()).map { it.first.title }
            println("DRAG2 order=${flat.take(6)} srcBeforeDst=${flat.indexOf(src.title) < flat.indexOf(dst.title)} parent=${Store.of(ctx).getTask(src.id)?.parentId}")
        }.onFailure { println("DRAG2 FAIL $it") }

        // ---- 点「+」：新建子任务并保存 ----
        runCatching {
            val rows2 = taskRowViews
            val row = rows2.values.first() as LinearLayout
            val plus = row.findViewWithTag<View>("plus")
            val id = rows2.keys.first()
            plus.performClick()
            idle(1)
            val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            println("PLUS click taskId=$id dialogShowing=${dlg?.isShowing}")
            if (dlg != null && dlg.isShowing) {
                shotDialogCenter(act.window.decorView, dlg.window!!.decorView, "9-任务页-点加号添加子任务")
                val edits = ArrayList<android.widget.EditText>()
                fun collect(v: View) {
                    if (v is android.widget.EditText) edits.add(v)
                    if (v is android.view.ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i))
                }
                collect(dlg.window!!.decorView)
                edits.firstOrNull()?.setText("测试子任务")
                (dlg as androidx.appcompat.app.AlertDialog).getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick()
                idle(1)
                val kids = Store.of(ctx).childrenOf(id).map { it.title }
                println("PLUS saved child=${kids.contains("测试子任务")} parent=$id kids=$kids")
            }
        }.onFailure { println("PLUS FAIL $it") }

        // ---- 任务页：新建任务（没定时间）不自动进待办 ----
        var taskAddFocusOk = false
        runCatching {
            act.switchPage(MainActivity.Page.TREE)
            idle(1)
            act.showTaskEditor(null)
            idle(1)
            val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog() as? androidx.appcompat.app.AlertDialog
            println("TASKADD dialog=${dlg?.isShowing}")
            if (dlg != null && dlg.isShowing) {
                val edits = ArrayList<android.widget.EditText>()
                collectEdits(dlg.window!!.decorView, edits)
                // 新建时标题自动获得焦点、全选，并请求弹出输入法
                val et0 = edits.first()
                val ime = (dlg.window!!.attributes.softInputMode and android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE) ==
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                taskAddFocusOk = et0.isFocused && et0.selectionStart == 0 && et0.selectionEnd == et0.text.length && ime
                println("TASKADD focus=${et0.isFocused} sel=${et0.selectionStart}-${et0.selectionEnd} len=${et0.text.length} ime=$ime ok=$taskAddFocusOk")
                shotDialogCenter(act.window.decorView, dlg.window!!.decorView, "15a-任务页-新建任务自动选中标题")
                edits.first().setText("只建任务不进待办")
                dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick()
                idle(2)
                val st = Store.of(ctx)
                val today = T.dayStart(System.currentTimeMillis())
                val nt = st.bodies().firstOrNull { it.title == "只建任务不进待办" }
                val inst = nt?.let { st.instanceOfDay(it.id, today) }
                val inToday = nt != null && st.todayTodo(today).any { it.id == nt.id || it.originId == nt.id }
                val inFree = nt != null && st.pendingTasks(today).any { it.id == nt.id || it.originId == nt.id }
                println("TASKADD created=${nt != null} isBody=${nt?.isBody} inst=${inst?.id} inToday=$inToday inFree=$inFree sub=${nt?.let { act.bodySubText(it) }}")
            }
        }.onFailure { println("TASKADD FAIL $it") }
        idle(1)
        shotScreen(act.window.decorView, "15-任务页-新建任务不进待办")

        // ---- 笔记（回退私密笔记后的普通回归：列表 / 搜索 / 编辑界面无锁） ----
        runCatching {
            noteQuery = ""
            act.switchPage(MainActivity.Page.NOTE)
            idle(1)
            val st = Store.of(ctx)
            st.saveNote(0L, "考研政治 · 肖四背诵要点", "先把马原部分的四套卷做一遍，错题按考点归档。")
            st.saveNote(0L, "英语作文 · 模板整理", "图表作文开头三句，背熟。")
            act.refreshNotes(); idle(1)
            val t = allTexts(act.notesBox)
            println("NOTES list n=${st.notes().count { it.title.contains("肖四") || it.title.contains("模板") }} both=${t.contains("肖四背诵要点") && t.contains("模板整理")} lockUi=${t.contains("私密") || t.contains("解锁") || t.contains("指纹")}")
            shotScreen(act.window.decorView, "16-笔记页-普通笔记")
            val edits = ArrayList<android.widget.EditText>()
            collectEdits(act.notesBox, edits)
            edits.firstOrNull()?.setText("肖四"); idle(1)
            val ft = allTexts(act.notesBox)
            println("NOTES search hit=${ft.contains("肖四背诵要点")} filtered=${!ft.contains("模板整理")} countHint=${ft.contains("找到 1 条匹配")}")
            edits.firstOrNull()?.setText(""); idle(1)
            act.openNoteEditor(0L); idle(1)
            val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            val dt = dlg?.window?.decorView?.let { allTexts(it) } ?: ""
            println("NOTES editor open=${dlg?.isShowing} noLockUi=${!dt.contains("私密") && !dt.contains("公开") && !dt.contains("指纹")}")
            act.dismissNoteEditor(); idle(1)
        }.onFailure { println("NOTES FAIL $it") }

        // ---- 我的首页 + 设置子页：自启动与保活分区 ----
        var myUiOk = false
        var keepUiOk = false
        runCatching {
            act.switchPage(MainActivity.Page.SETTINGS)
            act.settingsSub = false
            act.refresh()
            idle(1)
            val myTexts = allTexts(act.settingsBox)
            val myTop = listOf("屏幕控制", "日记", "设置", "版本", "同步", "我的设备")
            myUiOk = myTop.all { myTexts.contains(it) } && myTexts.contains("›") && !myTexts.contains("后台保活")
            shotScreen(act.window.decorView, "17-我的-首页")
            println("MYUI top=${myTop.associateWith { myTexts.contains(it) }} ok=$myUiOk")
            act.settingsSub = true
            act.safeBuildSettings()
            act.refresh()
            idle(1)
            val sv = act.pageSettings as android.widget.ScrollView
            var sec: View? = null
            for (i in 0 until act.settingsBox.childCount) {
                val ch = act.settingsBox.getChildAt(i)
                if (ch is TextView && ch.text?.toString() == "自启动与保活") sec = ch
            }
            sv.scrollTo(0, ((sec?.top ?: 0) - 12).coerceAtLeast(0))
            idle(1)
            val texts = allTexts(act.settingsBox)
            val items = listOf("后台保活", "开机自启动", "电池优化", "系统自启动权限", "常驻服务状态")
            keepUiOk = items.all { texts.contains(it) } && !texts.contains("ColorOS") && !texts.contains("关闭主窗口") && !texts.contains("本机配对码") && !texts.contains("我的设备")
            println("KEEPUI items=${items.associateWith { texts.contains(it) }} keep=${Prefs.keepAlive(ctx)} auto=${Prefs.autoStart(ctx)} ok=$keepUiOk")
            shotScreen(act.window.decorView, "18-设置页-自启动与保活")
        }.onFailure { println("KEEPUI FAIL $it") }

        // ---- 日记：密码 / 存储 / 锁屏 ----
        var diaryOk = false
        runCatching {
            ctx.getSharedPreferences("yiri_diary_lock", 0).edit().clear().commit()
            Store.of(ctx).writeRaw("DELETE FROM diary", emptyArray())
            Store.of(ctx).writeRaw("DELETE FROM tombstones", emptyArray())
            val setup0 = !DiaryLock.isSetUp(ctx)
            DiaryLock.setPassword(ctx, "1234")
            DiaryCrypto.unlock("1234")
            val setOk = DiaryLock.isSetUp(ctx)
            val wrong = !DiaryLock.verify(ctx, "0000")
            val right = DiaryLock.verify(ctx, "1234")
            val ds = DiaryStore(ctx)
            val id = ds.add("标题一", "正文一")
            val added = ds.list().any { it.id == id && it.title == "标题一" && it.content == "正文一" }
            val upd = ds.update(id, "标题二", "正文二")
            val updated = ds.list().any { it.id == id && it.title == "标题二" && it.content == "正文二" && it.updatedMs >= it.createdMs }
            val del = ds.delete(id)
            val deleted = ds.list().none { it.id == id }
            ds.close()
            val da = Robolectric.buildActivity(DiaryActivity::class.java).setup().get()
            idle(1)
            val lockTexts = allTexts(da.window.decorView)
            val lockOk = lockTexts.contains("日记已锁定") && lockTexts.contains("解锁") && lockTexts.contains("‹ 我的")
            shotScreen(da.window.decorView, "21-日记-锁屏")
            fun allHints(v: View): String {
                val sb = StringBuilder()
                fun rec(x: View) {
                    if (x is TextView) sb.append(x.hint ?: "").append("\n")
                    if (x is android.view.ViewGroup) for (i in 0 until x.childCount) rec(x.getChildAt(i))
                }
                rec(v)
                return sb.toString()
            }
            fun countImages(v: View): Int {
                var n = 0
                if (v is android.widget.ImageView) n++
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) n += countImages(v.getChildAt(i))
                return n
            }
            val ds2 = DiaryStore(ctx)
            val bmp = android.graphics.Bitmap.createBitmap(360, 240, android.graphics.Bitmap.Config.ARGB_8888)
            bmp.eraseColor(0xFF6FA8FF.toInt())
            val bo = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, bo)
            bmp.recycle()
            val pic = ds2.saveImageBytes(bo.toByteArray())
            ds2.add("时间轴标题一", "今天把时间轴日记页面做好了", listOfNotNull(pic))
            ds2.add("", "下午去跑步，状态不错")
            ds2.close()
            da.previewUnlockedForTest()
            idle(1)
            val listTexts = allTexts(da.window.decorView)
            val timelineOk = listTexts.contains("时间轴标题一") && listTexts.contains("今天把时间轴日记页面做好了") &&
                listTexts.contains("下午去跑步，状态不错") && listTexts.contains("修改密码") && listTexts.contains("＋ 写日记") &&
                countImages(da.window.decorView) >= 1
            shotScreen(da.window.decorView, "22-日记-时间轴")
            da.openCompose(null)
            idle(1)
            val compTexts = allTexts(da.window.decorView) + "\n" + allHints(da.window.decorView)
            val composeOk = compTexts.contains("取消") && compTexts.contains("发表") &&
                compTexts.contains("标题（可选）") && compTexts.contains("这一刻的想法") && compTexts.contains("＋")
            shotScreen(da.window.decorView, "23-日记-发表")
            val withPic = DiaryStore(ctx).list().first { it.title == "时间轴标题一" }
            da.openCompose(withPic)
            idle(1)
            val compPicTexts = allTexts(da.window.decorView) + "\n" + allHints(da.window.decorView)
            val composePicOk = compPicTexts.contains("取消") && compPicTexts.contains("发表") &&
                compPicTexts.contains("＋") && countImages(da.window.decorView) >= 1
            shotScreen(da.window.decorView, "24-日记-发表-带图")
            fun clickText(v: View, label: String): Boolean {
                if (v is android.widget.TextView && v.text.toString() == label) { v.performClick(); return true }
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) if (clickText(v.getChildAt(i), label)) return true
                return false
            }
            clickText(da.window.decorView, "发表")
            idle(1)
            val savedAfter = DiaryStore(ctx).list().first { it.title == "时间轴标题一" }
            val savePicOk = savedAfter.images.size == 1 && countImages(da.window.decorView) >= 1
            da.finish()
            diaryOk = setup0 && setOk && wrong && right && added && upd && updated && del && deleted && lockOk && timelineOk && composeOk && composePicOk && savePicOk
            println("DIARY setup=$setup0 set=$setOk wrong=$wrong right=$right add=$added upd=$updated del=$deleted lock=$lockOk timeline=$timelineOk compose=$composeOk composePic=$composePicOk savePic=$savePicOk ok=$diaryOk")
        }.onFailure { println("DIARY FAIL $it") }

        // ---- 悬浮窗：同一时间多个任务都显示（纯逻辑 + 实渲染卡片） ----
        var tempCloseOk = false
        val savedTimerCb = FloatNow.onTimerChanged
        FloatNow.onTimerChanged = null
        runCatching {
            val now0 = System.currentTimeMillis()
            val d0 = T.dayStart(now0)
            val mk = { id: Long, title: String, start: Long, dur: Int, done: Boolean ->
                Task(id = id, title = title, note = null, prio = 1, startMs = start, durMin = dur, done = done,
                    doneAt = if (done) start + 60_000L else null, createdMs = start - 60_000L,
                    flag = 0, srcId = 0, resched = 0, tag = null)
            }
            // 同一时段正在进行两个（开始时间不同、结束时间也不同）
            val planA = listOf(
                mk(1, "英语 · 真题精读", now0 - 20 * 60_000L, 60, false),
                mk(2, "数学 · 高数强化", now0 - 10 * 60_000L, 60, false),
                mk(3, "信号与系统", now0 + 3600_000L, 60, false),
                mk(4, "政治 · 肖四背诵", now0 + 3600_000L, 45, false),
                mk(5, "已完成任务", now0 - 20 * 60_000L, 60, true)
            )
            val pa = computeNowPane(planA, now0, 1)
            // 同一时间开始、同一时段结束的两个
            val planB = listOf(
                mk(11, "数学 · 高数强化", now0 - 10 * 60_000L, 90, false),
                mk(12, "英语 · 真题精读", now0 - 10 * 60_000L, 90, false)
            )
            val pb = computeNowPane(planB, now0, 0)
            // 没有进行中 → 接下来同一时间两个
            val planC = listOf(
                mk(21, "专业课 A", now0 + 30 * 60_000L, 60, false),
                mk(22, "专业课 B", now0 + 30 * 60_000L, 30, false),
                mk(23, "晚一点的任务", now0 + 120 * 60_000L, 30, false)
            )
            val pc = computeNowPane(planC, now0, 0)
            val pd = computeNowPane(emptyList(), now0, 0)
            println("FLOATLOGIC nowA tag=${pa.tag} titles=${pa.titles} primary=${pa.primaryId} sub=${pa.sub}")
            println("FLOATLOGIC sameRange tag=${pb.tag} titles=${pb.titles} sub=${pb.sub}")
            println("FLOATLOGIC next tag=${pc.tag} titles=${pc.titles} sub=${pc.sub}")
            println("FLOATLOGIC idle tag=${pd.tag} titles=${pd.titles} sub=${pd.sub} titleText=${nowTitleText(pd.titles)}")
            val ok = pa.tag == "现在" && pa.titles == listOf("英语 · 真题精读", "数学 · 高数强化") && pa.primaryId == 1L &&
                pa.sub.contains("共 2 项同时进行") && !pa.titles.any { it == "已完成任务" } &&
                pb.titles.size == 2 && pb.sub.contains("共 2 项同时进行") && pb.sub.contains("还剩") &&
                pc.tag == "接下来" && pc.titles == listOf("专业课 A", "专业课 B") && pc.sub.contains("共 2 项同时开始") &&
                pd.tag == "空档" && pd.titles.isEmpty() && nowTitleText(pa.titles).contains("\n")
            println("FLOATLOGIC ok=$ok")

            // 实际弹出悬浮窗卡片截图（避开启始/结束边界时间）
            if (now0 - d0 > 45 * 60_000L && d0 + T.DAY - now0 > 45 * 60_000L) {
                val fs = Store.of(ctx)
                fs.addTask("英语 · 真题精读（同时段）", null, 1, now0 - 12 * 60_000L, 60, tag = "英语")
                fs.addTask("数学 · 高数强化（同时段）", null, 1, now0 - 6 * 60_000L, 60, tag = "数学")
                fs.addTask("信号与系统 · 复习", null, 1, now0 + 3600_000L, 60)
                fs.addTask("政治 · 肖四背诵", null, 1, now0 + 3600_000L, 45)
                Prefs.setFloatOn(ctx, true)
                FloatNow.showForTest(ctx, fs)
                idle(1)
                println("FLOATCARD texts=${FloatNow.debugTexts()} pill=${FloatNow.debugPill()}")
                val cv = FloatNow.debugCard()
                if (cv != null) {
                    cv.measure(
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                    )
                    cv.layout(0, 0, cv.measuredWidth, cv.measuredHeight)
                    idle(1)
                    save(cv, cv.measuredWidth, cv.measuredHeight, "17-悬浮窗-同时两个任务")
                }
                // 最大形态（大面板）新增「临时关闭悬浮窗」：只隐藏，不改总开关；下次打开 App 恢复
                FloatNow.toBigForTest()
                idle(1)
                val bv = FloatNow.debugBig()
                val bigTexts = bv?.let { allTexts(it) } ?: ""
                if (bv != null) {
                    bv.measure(
                        View.MeasureSpec.makeMeasureSpec(690, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                    )
                    bv.layout(0, 0, bv.measuredWidth, bv.measuredHeight)
                    idle(1)
                    save(bv, bv.measuredWidth, bv.measuredHeight, "18-悬浮窗-大面板")
                }
                val closeBtn = bv?.let { findTextView(it, "隐藏悬浮窗") }
                val tempBtn = bv?.let { findTextView(it, "⏱ 临时计时") }
                var directOk = false
                if (closeBtn != null) {
                    closeBtn.performClick()
                    idle(1)
                    val menuTexts = FloatNow.scPanelViewForTest()?.let { allTexts(it) } ?: ""
                    val menuShown = menuTexts.contains("隐藏 30 分钟") && menuTexts.contains("隐藏 1 小时") && menuTexts.contains("直接隐藏")
                    println("CLOSEMENU shown=$menuShown")
                    FloatNow.scPanelCloseForTest()
                    FloatNow.closeTemporarily()
                    idle(1)
                    val hiddenAfter = !FloatNow.isShown()
                    val flag = Prefs.floatTempHidden(ctx)
                    FloatNow.sync(ctx, fs)
                    idle(1)
                    val stayedHidden = !FloatNow.isShown()
                    FloatNow.enterApp(ctx, fs)
                    idle(1)
                    val cleared = !Prefs.floatTempHidden(ctx)
                    if (!FloatNow.isShown()) FloatNow.showForTest(ctx, fs)
                    idle(1)
                    directOk = menuShown && hiddenAfter && flag && stayedHidden && cleared && FloatNow.isShown()
                }
                // 定时关闭到点自动恢复
                var timedOk = false
                if (FloatNow.isShown()) {
                    FloatNow.hideFor(60_000L)
                    idle(1)
                    val hiddenNow = !FloatNow.isShown()
                    val until = Prefs.floatHideUntil(ctx) > System.currentTimeMillis()
                    FloatNow.sync(ctx, fs)
                    idle(1)
                    val stayed = !FloatNow.isShown()
                    idle(61)
                    val backFlag = Prefs.floatHideUntil(ctx) == 0L
                    if (!FloatNow.isShown()) FloatNow.showForTest(ctx, fs)
                    idle(1)
                    timedOk = hiddenNow && until && stayed && backFlag
                }
                // 临时计时：创建「临时」任务并可暂停/继续，不依赖当前日程
                var tempTimerOk = false
                if (tempBtn != null) {
                    tempBtn.performClick()
                    idle(1)
                    val list1 = TimerMan.list(ctx)
                    val s1 = list1.firstOrNull { it.title == "临时" }
                    val started = s1 != null && s1.pausedAt == 0L
                    val pausedLabel = FloatNow.debugBig()?.let { findTextView(it, "⏸ 暂停临时计时") } != null
                    tempBtn.performClick()
                    idle(1)
                    val s2 = TimerMan.list(ctx).firstOrNull { it.id == s1?.id }
                    val paused = s2 != null && s2.pausedAt > 0L
                    tempBtn.performClick()
                    idle(1)
                    val s3 = TimerMan.list(ctx).firstOrNull { it.id == s1?.id }
                    val resumed = s3 != null && s3.pausedAt == 0L
                    tempTimerOk = started && pausedLabel && paused && resumed
                    println("TEMPTIMER id=${s1?.id} started=$started pausedLabel=$pausedLabel paused=$paused resumed=$resumed ok=$tempTimerOk")
                    runCatching { TimerMan.stop(ctx, s1?.taskId ?: 0L) }
                }
                tempCloseOk = bigTexts.contains("隐藏悬浮窗") && bigTexts.contains("⏱ 临时计时") &&
                    bigTexts.contains("✓ 完成") && bigTexts.contains("↗ App") &&
                    directOk && timedOk && tempTimerOk
                println("HIDECASE direct=$directOk timed=$timedOk tempTimer=$tempTimerOk ok=$tempCloseOk")
                runCatching { FloatNow.hide() }
                Prefs.setFloatTempHidden(ctx, false)
                Prefs.setFloatHideUntil(ctx, 0L)
                Prefs.setFloatOn(ctx, false)
            } else {
                println("FLOATCARD skipped near boundary")
            }
        }.onFailure { println("FLOAT FAIL $it") }
        runCatching { FloatNow.hide() }
        FloatNow.onTimerChanged = savedTimerCb

        // ---- 设置页：统一同步 + 我的设备 ----
        var syncUiOk = false
        runCatching {
            val now1 = System.currentTimeMillis()
            SyncDevices.clear(ctx)
            SyncDevices.touch(ctx, "dev:111111", "小江的手机", "WiFi", now1 - 3600_000L, "已同步")
            SyncDevices.touch(ctx, "dev:222222", "电脑", "WiFi", now1 - 1800_000L, "已同步")
            val pcTimeText = SyncDevices.timeText(now1 - 1800_000L)
            SyncRouter.setEnabled(ctx, false)
            act.settingsSub = false
            act.refresh()
            idle(1)
            val sv2 = act.pageSettings as android.widget.ScrollView
            var syncSec: View? = null
            var devSec: View? = null
            for (i in 0 until act.settingsBox.childCount) {
                val ch = act.settingsBox.getChildAt(i)
                if (ch is TextView) {
                    val tx = ch.text?.toString() ?: ""
                    if (tx == "同步") syncSec = ch
                    if (tx == "我的设备") devSec = ch
                }
            }
            sv2.scrollTo(0, ((syncSec?.top ?: 0) - 12).coerceAtLeast(0))
            idle(1)
            val texts = allTexts(act.settingsBox)
            shotScreen(act.window.decorView, "19-我的-同步")
            sv2.scrollTo(0, ((devSec?.top ?: 0) - 12).coerceAtLeast(0))
            idle(1)
            val devTexts = allTexts(act.settingsBox)
            syncUiOk = texts.contains("同步") && texts.contains("当前方式") && texts.contains("本机配对码") &&
                texts.contains("立即同步") && texts.contains("局域网状态") &&
                !texts.contains("蓝牙") && !texts.contains("仅用蓝牙试同步") &&
                devTexts.contains("我的设备") && devTexts.contains("小江的手机 · WiFi") &&
                devTexts.contains("电脑 · WiFi") && devTexts.contains(pcTimeText)
            shotScreen(act.window.decorView, "20-我的-我的设备")
            println("SYNCUI wifi=${texts.contains("当前方式")} noBt=${!texts.contains("蓝牙")} devices=${devTexts.contains("小江的手机 · WiFi")} ok=$syncUiOk")
        }.onFailure { println("SYNCUI FAIL $it") }

        println("SUMMARY tempClose=$tempCloseOk collapse=$collapseOk sheetDone=$menuDoneOk cycleInfo=$cycleInfoOk doneGroup=$doneGroupOk addFocus=$taskAddFocusOk sessionStat=$sessionStatOk myUi=$myUiOk keepUi=$keepUiOk syncUi=$syncUiOk diary=$diaryOk usageLabel=$usageLabelOk")
        org.junit.Assert.assertTrue("任务页默认收起", collapseOk)
        org.junit.Assert.assertTrue("信息框里完成 + 周期信息", menuDoneOk && cycleInfoOk)
        org.junit.Assert.assertTrue("已完成子任务折成一行", doneGroupOk)
        org.junit.Assert.assertTrue("新建任务自动选中标题并弹输入法", taskAddFocusOk)
        org.junit.Assert.assertTrue("专注记录同名统计", sessionStatOk)
        org.junit.Assert.assertTrue("我的首页入口", myUiOk)
        org.junit.Assert.assertTrue("设置页自启动与保活分区", keepUiOk)
        org.junit.Assert.assertTrue("我的页显示 WiFi 同步与我的设备", syncUiOk)
        org.junit.Assert.assertTrue("悬浮窗大面板临时关闭", tempCloseOk)
        org.junit.Assert.assertTrue("日记密码与锁屏", diaryOk)
    }
}
