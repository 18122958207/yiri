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
        Remind.showDue(ctx, t.id, t.title)
    }
}
