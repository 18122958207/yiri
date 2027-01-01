package com.yiri.days

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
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

    private val outDir = File("/home/user/Doubao/chats/38460874547251970/效果图-v3.24.0")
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
        println("BARS for day: " + bars.joinToString { "${it.label}[${it.startMin}-${it.endMin}](${it.durMin}m) dev=${it.deviceName}" })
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

        // ---- 右滑完成（带提示）→ 再右滑取消 ----
        runCatching {
            val target = taskRowTasks.values.first { it.title.contains("高数") }
            val v = taskRowViews[target.id]!!
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            val x0 = loc[0] + v.width / 4f; val y0 = loc[1] + v.height / 2f
            val t0 = android.os.SystemClock.uptimeMillis()
            val before = Store.of(ctx).getTask(target.id)?.done
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, x0, y0, 0))
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 30, android.view.MotionEvent.ACTION_MOVE, x0 + 140, y0, 0))
            idle(1)
            println("SWIPE mid translationX=${v.translationX} hint=${taskSwipeHint?.text} vis=${taskSwipeHint?.visibility}")
            shotScreen(act.window.decorView, "5-任务页-右滑完成提示")
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 60, android.view.MotionEvent.ACTION_MOVE, x0 + 280, y0, 0))
            act.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 90, android.view.MotionEvent.ACTION_UP, x0 + 280, y0, 0))
            idle(1)
            println("SWIPE done before=$before after=${Store.of(ctx).getTask(target.id)?.done}")
        }.onFailure { println("SWIPE FAIL $it") }
        shotScreen(act.window.decorView, "5b-任务页-右滑完成后")

        // 再右滑一次 = 取消完成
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
            println("SWIPE2 undo done=${Store.of(ctx).getTask(target.id)?.done}")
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

        // ---- 笔记：私密笔记（上锁 / 设密码解锁 / 编辑开关 / 离开自动上锁 / 同步字段） ----
        runCatching {
            noteUnlocked = false
            noteQuery = ""
            act.switchPage(MainActivity.Page.NOTE)
            idle(1)
            val st = Store.of(ctx)
            st.saveNote(0L, "考研政治 · 肖四背诵要点", "先把马原部分的四套卷做一遍，错题按考点归档。")
            val privId = st.saveNote(0L, "日记 · 今天有点累", "只给自己看的一段话：晚上早点睡。")
            st.setNotePrivate(privId, true)
            act.refreshNotes()
            idle(1)
            val lockedTexts = allTexts(act.notesBox)
            println("PRIV locked rec=${st.noteById(privId)?.isPrivate} hidden=${!lockedTexts.contains("今天有点累") && !lockedTexts.contains("只给自己看")} bar=${lockedTexts.contains("私密笔记 · 1 条")} publicShown=${lockedTexts.contains("肖四背诵要点")} pinSet=${Prefs.notePinSet(ctx)}")
            shotScreen(act.window.decorView, "16-笔记页-私密笔记已锁定")

            // 点「解锁」→ 没设过密码，先设密码（输两遍）
            findByText(act.notesBox, "解锁", exact = true)?.performClick()
            idle(1)
            val dlgPin = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            val pe = ArrayList<android.widget.EditText>()
            collectEdits(dlgPin.window!!.decorView, pe)
            println("PRIV setpin dialog=${dlgPin.isShowing} inputs=${pe.size}")
            pe[0].setText("2468"); pe[1].setText("2468")
            dlgPin.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick()
            idle(2)
            val unlockedTexts = allTexts(act.notesBox)
            println("PRIV afterSet pinSet=${Prefs.notePinSet(ctx)} unlocked=$noteUnlocked privTitle=${unlockedTexts.contains("今天有点累")} privBody=${unlockedTexts.contains("只给自己看")} badge=${unlockedTexts.contains("🔒 私密")} plainPin=${st.exportJsonString().contains("2468")}")
            println("PRIVSYNC exportPrivate=${st.exportJsonString().contains("\"private\":1")}")
            shotScreen(act.window.decorView, "17-笔记页-私密笔记已解锁")

            // 上锁 → 再解锁：先输错再输对
            findByText(act.notesBox, "上锁", exact = true)?.performClick()
            idle(1)
            println("PRIV relock unlocked=$noteUnlocked hidden=${!allTexts(act.notesBox).contains("今天有点累")}")
            findByText(act.notesBox, "解锁", exact = true)?.performClick()
            idle(1)
            val dlgAsk = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            val ae = ArrayList<android.widget.EditText>()
            collectEdits(dlgAsk.window!!.decorView, ae)
            ae[0].setText("0000")
            dlgAsk.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick()
            idle(1)
            println("PRIV wrongPin stillShowing=${dlgAsk.isShowing} unlocked=$noteUnlocked")
            ae[0].setText("2468")
            dlgAsk.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick()
            idle(2)
            println("PRIV rightPin unlocked=$noteUnlocked visible=${allTexts(act.notesBox).contains("今天有点累")}")
        }.onFailure { println("PRIV FAIL $it") }

        // ---- 笔记编辑界面：私密开关 ----
        runCatching {
            val st = Store.of(ctx)
            val privId = st.notes().first { it.title.contains("今天有点累") }.id
            act.openNoteEditor(privId)
            idle(2)
            val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            println("PRIVEDIT open=${dlg?.isShowing} chip=${dlg?.window?.decorView?.let { findByText(it, "🔒 私密", exact = true) != null }}")
            if (dlg != null && dlg.isShowing) shotDialogCenter(act.window.decorView, dlg.window!!.decorView, "18-笔记-编辑页-私密开关")
            act.dismissNoteEditor()
            idle(1)

            // 新建一条：输入内容 → 点「🔓 公开」切成私密 → 保存
            act.openNoteEditor(0L)
            idle(1)
            val dlg2 = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            if (dlg2 != null && dlg2.isShowing) {
                val edits = ArrayList<android.widget.EditText>()
                collectEdits(dlg2.window!!.decorView, edits)
                edits[0].setText("私密新笔记 · 测试")
                edits[1].setText("切到私密后保存，列表里要输密码才看得到。")
                findByText(dlg2.window!!.decorView, "🔓 公开", exact = true)?.performClick()
                idle(1)
                println("PRIVEDIT new chipOn=${findByText(dlg2.window!!.decorView, "🔒 私密", exact = true) != null} hint=${allTexts(dlg2.window!!.decorView).contains("私密笔记：列表里只显示锁卡片")}")
                shotDialogCenter(act.window.decorView, dlg2.window!!.decorView, "19-笔记-新建笔记切到私密")
                findByText(dlg2.window!!.decorView, "保存", exact = true)?.performClick()
                idle(1)
                val nn = st.notes().firstOrNull { it.title == "私密新笔记 · 测试" }
                println("PRIVEDIT saved private=${nn?.isPrivate} count=${st.notes().count { it.isPrivate }}")
                act.dismissNoteEditor()
                idle(1)
            }

            // 离开笔记页再回来：自动上锁，两条私密都不露
            act.switchPage(MainActivity.Page.TODO)
            idle(1)
            act.switchPage(MainActivity.Page.NOTE)
            idle(1)
            val backTexts = allTexts(act.notesBox)
            println("PRIV leaveLock unlocked=$noteUnlocked hidden=${!backTexts.contains("今天有点累") && !backTexts.contains("私密新笔记") && !backTexts.contains("只给自己看")} bar=${backTexts.contains("私密笔记 · 2 条")}")
            shotScreen(act.window.decorView, "20-笔记页-回来后重新上锁")
        }.onFailure { println("PRIVEDIT FAIL $it") }

        // ---- 私密笔记：指纹解锁（系统无指纹时只用密码；有指纹时自动弹验证、失败可退回密码） ----
        runCatching {
            val app = RuntimeEnvironment.getApplication()
            println("BIO before available=${NoteBio.available(app)}")
            shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_FINGERPRINT, true)
            val km = app.getSystemService(android.content.Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
            shadowOf(km).setIsDeviceSecure(true)
            println("BIO feature available=${NoteBio.available(app)} hardware=${NoteBio.hasHardware(app)} enrolled=${NoteBio.hasEnrolled(app)}")
            var bioCalls = 0
            var capOk: (() -> Unit)? = null
            var capFail: (() -> Unit)? = null
            NoteBio.overrideAuth = { _, ok, fail -> bioCalls++; capOk = ok; capFail = fail }
            noteUnlocked = false
            act.switchPage(MainActivity.Page.TODO); idle(1)
            act.switchPage(MainActivity.Page.NOTE); idle(1)
            val lockedTexts = allTexts(act.notesBox)
            println("BIO lockBar hint=${lockedTexts.contains("可用指纹或密码查看")} hidden=${!lockedTexts.contains("今天有点累")}")
            findByText(act.notesBox, "解锁", exact = true)?.performClick()
            idle(2)
            val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            val dv = dlg.window!!.decorView
            println("BIO dialog showing=${dlg.isShowing} title=${allTexts(dv).contains("私密笔记 · 指纹或密码")} autoCalls=$bioCalls bioBtn=${findByText(dv, "用指纹解锁", exact = false) != null} hint=${allTexts(dv).contains("等待指纹")}")
            shotDialogCenter(act.window.decorView, dv, "22-笔记-指纹解锁弹框")
            // 指纹没通过 → 弹框不关、未解锁，提示可重试或输密码
            capFail?.invoke(); idle(1)
            println("BIO fail showing=${dlg.isShowing} unlocked=$noteUnlocked failHint=${allTexts(dv).contains("指纹没通过")}")
            // 点「用指纹解锁」重试 → 再次拉起指纹验证
            findByText(dv, "👆 用指纹解锁", exact = true)?.performClick()
            idle(1)
            println("BIO retry calls=$bioCalls")
            // 模拟指纹验证通过 → 自动解锁并关闭弹框
            capOk?.invoke(); idle(2)
            val unlockedTexts = allTexts(act.notesBox)
            println("BIO success dialogShowing=${dlg.isShowing} unlocked=$noteUnlocked privTitle=${unlockedTexts.contains("今天有点累")} privBody=${unlockedTexts.contains("只给自己看")}")
            shotScreen(act.window.decorView, "23-笔记-指纹解锁成功")
            // 上锁后再来：指纹失败时仍可用数字密码兜底
            findByText(act.notesBox, "上锁", exact = true)?.performClick()
            idle(1)
            findByText(act.notesBox, "解锁", exact = true)?.performClick()
            idle(2)
            val dlg2 = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            val dv2 = dlg2.window!!.decorView
            capFail?.invoke(); idle(1)
            val pe = ArrayList<android.widget.EditText>()
            collectEdits(dv2, pe)
            pe.first().setText("2468")
            dlg2.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick()
            idle(2)
            println("BIO pinFallback showing=${dlg2.isShowing} unlocked=$noteUnlocked visible=${allTexts(act.notesBox).contains("今天有点累")} totalCalls=$bioCalls")
        }.onFailure { println("BIO FAIL $it") }
        NoteBio.overrideAuth = null

        // ---- 悬浮窗：同一时间多个任务都显示（纯逻辑 + 实渲染卡片） ----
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
            if (now0 - d0 > 25 * 60_000L && d0 + T.DAY - now0 > 2 * 3600_000L) {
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
                    save(cv, cv.measuredWidth, cv.measuredHeight, "21-悬浮窗-同时两个任务")
                }
                runCatching { FloatNow.hide() }
                Prefs.setFloatOn(ctx, false)
            } else {
                println("FLOATCARD skipped near boundary")
            }
        }.onFailure { println("FLOAT FAIL $it") }
    }
}
