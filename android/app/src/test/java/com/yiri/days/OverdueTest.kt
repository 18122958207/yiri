package com.yiri.days

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OverdueTest {

    private fun moveToPast(store: Store, id: Long, startMs: Long, day: Long) {
        store.writeRaw("UPDATE tasks SET start_ms = ?, for_day = ? WHERE _id = ?", arrayOf(startMs.toString(), day.toString(), id.toString()))
    }

    @Test
    fun overdueOnlyUrgentAndSettingToggleWorks() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = Store.of(ctx)
        store.writeRaw("DELETE FROM tasks", emptyArray())
        store.writeRaw("DELETE FROM records", emptyArray())

        val now = System.currentTimeMillis()
        val today = T.dayStart(now)
        val future = now + 3_600_000L
        // 零点刚过时 now-2h 会落到昨天；保证「已过开始时间且仍属于今天」即可
        val past = maxOf(today + 1, now - 2 * 3_600_000L)
        check(past >= today && past < now) { "test time invalid: past=$past today=$today now=$now" }

        // 1) 普通任务：不自动进待办
        val normal = store.addTask("普通任务", null, 1, future, 30, quad = 3)
        moveToPast(store, normal, past, today)

        // 2) 高优先级（紧急）：自动进待办
        val high = store.addTask("高优先级任务", null, 2, future, 30, quad = 3)
        moveToPast(store, high, past, today)

        // 3) 紧急象限：自动进待办
        val urgent = store.addTask("紧急象限任务", null, 1, future, 30, quad = 4)
        moveToPast(store, urgent, past, today)

        // 4) 普通实例，但本体是紧急象限：也自动进待办
        val body = store.addTask("紧急本体", null, 1, null, 60, isBody = 1, quad = 4)
        val inst = store.ensureInstance(store.getTask(body)!!, today, future, 0)
        moveToPast(store, inst, past, today)

        // 零点刚过时今天内还没有「已结束 30 分钟以上」的时段；把检查时刻顺延到这些任务都结束之后
        val checkNow = maxOf(now, past + 65 * 60_000L)
        val n = store.ensureOverdue(checkNow)
        check(n == 3) { "应只生成 3 条逾期待办，实际 $n" }
        val copies = store.allTasks().filter { it.flag == 1 && it.srcId > 0 }
        val titles = copies.map { it.title }.toSet()
        check("普通任务" !in titles) { "普通任务不应生成逾期待办：$titles" }
        check(titles == setOf("高优先级任务", "紧急象限任务", "紧急本体")) { "逾期标题不符：$titles" }
        copies.forEach { c ->
            check(c.inTodo == 1 && c.forDay == 0L && c.startMs == null) { "逾期待办应落在自由区：$c" }
            check((store.uuidOfTask(c.id) ?: "").endsWith("@od")) { "逾期待办 uuid 应以 @od 结尾：${store.uuidOfTask(c.id)}" }
        }

        // 设置开关：默认开启，可关可开
        Prefs.setOverdueAuto(ctx, true)
        check(Prefs.overdueAuto(ctx)) { "逾期自动进待办默认应开启" }
        Prefs.setOverdueAuto(ctx, false)
        check(!Prefs.overdueAuto(ctx)) { "开关应可关闭" }
        Prefs.setOverdueAuto(ctx, true)
        check(Prefs.overdueAuto(ctx)) { "开关应可重新开启" }
        println("OVERDUE urgentOnly=true copies=${copies.size}")
    }
}