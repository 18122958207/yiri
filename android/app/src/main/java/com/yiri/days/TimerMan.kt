package com.yiri.days

import android.content.Context

/**
 * 计时状态的唯一来源。所有时间点都存在 SharedPreferences 里，
 * 进程被杀、切后台回来后仍能算出正确时长。
 */
object TimerMan {
    private const val PREF = "yiri_timer"

    private fun sp(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun sessionId(c: Context): Long = sp(c).getLong("sid", 0L)
    fun taskId(c: Context): Long = sp(c).getLong("tid", 0L)
    fun title(c: Context): String = sp(c).getString("title", "") ?: ""
    fun startMs(c: Context): Long = sp(c).getLong("start", 0L)
    fun isActive(c: Context): Boolean = sessionId(c) != 0L
    fun isPaused(c: Context): Boolean = sp(c).getLong("pausedAt", 0L) > 0L

    /** 进程被杀后回来：如果那条计时其实已经收尾，就清掉残留状态，别留个假悬浮窗 */
    fun reconcile(c: Context) {
        val sid = sessionId(c)
        if (sid == 0L) return
        if (Store.of(c).isSessionClosed(sid)) sp(c).edit().clear().commit()
    }

    fun start(c: Context, taskId: Long, title: String) {
        if (isActive(c)) stop(c)
        val now = System.currentTimeMillis()
        val sid = Store.of(c).addSession(taskId, title, now)
        sp(c).edit()
            .putLong("sid", sid)
            .putLong("tid", taskId)
            .putString("title", title)
            .putLong("start", now)
            .putLong("seg", now)
            .putLong("accum", 0L)
            .putLong("pausedAt", 0L)
            .apply()
    }

    fun elapsed(c: Context): Long {
        val s = sp(c)
        val sid = s.getLong("sid", 0L)
        if (sid == 0L) return 0L
        val accum = s.getLong("accum", 0L)
        val pausedAt = s.getLong("pausedAt", 0L)
        return if (pausedAt > 0L) accum else accum + (System.currentTimeMillis() - s.getLong("seg", 0L))
    }

    fun pause(c: Context) {
        if (!isActive(c) || isPaused(c)) return
        sp(c).edit()
            .putLong("accum", elapsed(c))
            .putLong("pausedAt", System.currentTimeMillis())
            .apply()
    }

    fun resume(c: Context) {
        if (!isActive(c) || !isPaused(c)) return
        sp(c).edit()
            .putLong("seg", System.currentTimeMillis())
            .putLong("pausedAt", 0L)
            .apply()
    }

    /** 停止并落库，返回本次计时时长。 */
    fun stop(c: Context): Long {
        val s = sp(c)
        val sid = s.getLong("sid", 0L)
        if (sid == 0L) return 0L
        val el = elapsed(c)
        val start = s.getLong("start", System.currentTimeMillis())
        val paused = s.getLong("accum", 0L)
        Store.of(c).endSession(sid, start, el, paused)
        s.edit().clear().commit()
        return el
    }
}
