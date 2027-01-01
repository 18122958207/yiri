package com.yiri.days

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 闹钟响了：复查任务是否已完成，没完成就发通知（计时中也不算完成）。 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getLongExtra("id", 0L)
        if (id == 0L) return
        if (!Prefs.remindOn(ctx)) return
        val t = Store.of(ctx).getTask(id) ?: return
        if (t.done || t.startMs == null) return
        // 已经在计时就别打扰（提前提醒同理）
        if (TimerMan.isRunning(ctx, t.id)) return
        val lead = intent.getIntExtra("lead", 0)
        if (lead > 0) {
            val left = (((t.startMs!! - System.currentTimeMillis()) + 59_999L) / 60_000L).toInt()
            if (left > lead + 1) return   // 任务被往后挪了，这条提前提醒已经过期
            Remind.showLead(ctx, t.id, t.title, left.coerceAtLeast(0))
        } else {
            Remind.showDue(ctx, t.id, t.title)
        }
    }
}
