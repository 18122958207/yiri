package com.yiri.days.control

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机与升级后自动恢复屏幕控制的监控。悬浮窗已并入一日，不再单独启动。 */
class ScBoot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        ScStore.init(context)
        ScUsage.init(context)
        ScNotify.channels(context)
        if (ScStore.cfg.master) ScGuard.start(context)
        // 局域网自动同步：开机/升级后同样恢复息屏保活
        if (com.yiri.days.Prefs.lanSync(context)) com.yiri.days.SyncService.start(context)
    }
}
