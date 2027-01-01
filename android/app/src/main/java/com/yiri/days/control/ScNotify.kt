package com.yiri.days.control

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

/** 通知：常驻状态一条，提醒若干条。 */
object ScNotify {

    const val CH_RUN = "run"
    const val CH_ALERT = "alert"
    const val ID_RUN = 1002
    const val ID_ALERT = 2001

    fun channels(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val run = NotificationChannel(CH_RUN, "运行状态", NotificationManager.IMPORTANCE_MIN).apply {
            setShowBadge(false)
            description = "显示当前监督与锁定状态"
        }
        val alert = NotificationChannel(CH_ALERT, "提醒与锁定", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "锁定时间到、额度用尽时提醒"
        }
        nm.createNotificationChannel(run)
        nm.createNotificationChannel(alert)
    }

    private fun openApp(ctx: Context): PendingIntent {
        val i = Intent(ctx, ScShell::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags = flags or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(ctx, 0, i, flags)
    }

    /** 常驻通知：一眼能看到还剩多久。 */
    fun running(ctx: Context, title: String, text: String): Notification {
        val b = NotificationCompat.Builder(ctx, CH_RUN)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(openApp(ctx))
            .setPriority(NotificationCompat.PRIORITY_MIN)
        return b.build()
    }

    fun alert(ctx: Context, title: String, text: String) {
        val b = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm?.notify(ID_ALERT, b.build())
        } catch (e: Exception) {
        }
    }

    fun titleFor(leftMs: Long): String =
        if (leftMs > 0) "锁定中 · " + ScTime.countdown(leftMs) else "监督运行中"
}
