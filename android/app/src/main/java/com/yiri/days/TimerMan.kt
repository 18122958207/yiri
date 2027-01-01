package com.yiri.days

import android.content.Context

/**
 * 计时：以数据库 sessions 为唯一来源（v3.5 起支持多条并行）。
 *
 * - 不同任务可以同时各计一条；
 * - 同一条任务也可以有多条历史计时（分段），再次「开始」会新开一条；
 * - 暂停/继续直接写 sessions.paused_at，因此**同步到另一台设备后，那边看到的是同一个计时状态**；
 * - 进程被杀再回来，只要 session 还有没写 end_ms 的，就自动接着显示。
 */
object TimerMan {

    private fun store(c: Context) = Store.of(c)

    /** 所有还在跑的计时 */
    fun list(c: Context): List<Session> = store(c).openSessions()

    /** 某任务正在跑的计时（最新一条） */
    fun activeFor(c: Context, taskId: Long): Session? = store(c).openSessionOfTask(taskId)

    fun isRunning(c: Context, taskId: Long): Boolean = activeFor(c, taskId) != null

    fun isAnyRunning(c: Context): Boolean = list(c).isNotEmpty()

    fun elapsed(c: Context, s: Session): Long = s.elapsed()

    /** 开始计时：该任务已经在跑就（暂停则继续）复用那条，不再新开一条 */
    fun start(c: Context, taskId: Long, title: String): Long {
        val exist = store(c).openSessionOfTask(taskId)
        if (exist != null) {
            if (exist.pausedAt > 0L) store(c).resumeSession(exist.id)
            return exist.id
        }
        return store(c).addSession(taskId, title, System.currentTimeMillis())
    }

    fun pause(c: Context, taskId: Long) {
        val s = activeFor(c, taskId) ?: return
        store(c).pauseSession(s.id)
    }

    fun resume(c: Context, taskId: Long) {
        val s = activeFor(c, taskId) ?: return
        store(c).resumeSession(s.id)
    }

    fun togglePause(c: Context, taskId: Long) {
        val s = activeFor(c, taskId) ?: return
        if (s.pausedAt > 0L) store(c).resumeSession(s.id) else store(c).pauseSession(s.id)
    }

    /** 停掉某任务的计时，返回这条的净时长 */
    fun stop(c: Context, taskId: Long): Long {
        val s = activeFor(c, taskId) ?: return 0L
        return store(c).closeSession(s.id)
    }

    /** 停掉所有计时 */
    fun stopAll(c: Context): Long {
        var sum = 0L
        store(c).openSessions().forEach { sum += store(c).closeSession(it.id) }
        return sum
    }

    /** 清掉极早版本留在 prefs 里的计时状态，并把「起得比现在还晚」的计时拉回现在 */
    fun reconcile(c: Context) {
        runCatching {
            val sp = c.getSharedPreferences("yiri_timer", Context.MODE_PRIVATE)
            if (sp.all.isNotEmpty()) sp.edit().clear().commit()
        }
        val now = System.currentTimeMillis()
        store(c).openSessions().forEach { s ->
            if (s.startMs > now) store(c).updateSession(s.id, now, null)
        }
    }
}
