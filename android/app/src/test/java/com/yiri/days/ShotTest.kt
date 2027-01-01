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

    private val outDir = File("/home/user/Doubao/chats/38460874547251970/效果图-v3.18.0")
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

        // ---- 任务页两列 ----
        act.reviewWeek = false
        act.switchPage(MainActivity.Page.TREE)
        idle(2)
        val rows = taskRowViews
        println("TASK rows=${rows.size} rowChildren=${rows.values.firstOrNull()?.let { (it as LinearLayout).childCount }}")
        // 找两个列的列宽
        runCatching {
            val wrap = (rows.values.first().parent as LinearLayout)
            val cols = (wrap.parent as LinearLayout)
            println("COLS ${cols.childCount} w0=${cols.getChildAt(0).width} w1=${cols.getChildAt(1).width} rows0=${(cols.getChildAt(0) as LinearLayout).childCount} rows1=${(cols.getChildAt(1) as LinearLayout).childCount}")
        }.onFailure { println("COLS FAIL $it") }
        shotScreen(act.window.decorView, "4-任务页-两列")

        // 点第一行的「+」：应弹出新建子任务
        runCatching {
            val row = rows.values.first() as LinearLayout
            val plus = row.getChildAt(3)
            val id = rows.keys.first()
            plus.performClick()
            idle(1)
            val dlg = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            println("PLUS click taskId=$id dialogShowing=${dlg?.isShowing}")
            if (dlg != null && dlg.isShowing) {
                shotDialogCenter(act.window.decorView, dlg.window!!.decorView, "5-任务页-点加号添加子任务")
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
    }
}
