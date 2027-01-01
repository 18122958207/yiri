package com.yiri.days

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager

/**
 * 通知栏常驻「现在该做什么」：
 * 正在进行的任务 → 「现在：写论文 14:00–15:00」；
 * 没有正在进行的 → 「接下来 15:00 看书」；
 * 都没有 → 「今天暂时没有安排了」。
 * 常驻、静音，点一下回到 App。
 */
object NowNotify {

    const val CHANNEL = "yiri_now"
    private const val ID = 1001

    fun ensureChannel(c: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, "现在该做什么", NotificationManager.IMPORTANCE_LOW)
        ch.description = "通知栏常驻显示当前应做的任务"
        ch.setShowBadge(false)
        ch.enableVibration(false)
        ch.setSound(null, null)
        nm.createNotificationChannel(ch)
    }

    private fun canNotify(c: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(c, "android.permission.POST_NOTIFICATIONS") !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(c).areNotificationsEnabled()
    }

    /** 按当前时间算出「现在该做什么」并刷新常驻通知 */
    fun update(c: Context, store: Store, day: Long = T.dayStart(System.currentTimeMillis())) {
        if (!Prefs.nowBar(c)) {
            cancel(c)
            return
        }
        if (!canNotify(c)) return
        ensureChannel(c)

        val now = System.currentTimeMillis()
        val plan = store.scheduledOfDay(day)
            .filter { it.startMs != null }
            .sortedBy { it.startMs }

        val running = plan.firstOrNull {
            val s = it.startMs!!
            !it.done && s <= now && now < s + it.durMin * 60000L
        }
        val next = plan.firstOrNull { it.startMs!! > now && !it.done }

        val title: String
        val text: String
        when {
            running != null -> {
                val s = running.startMs!!
                val e = s + running.durMin * 60000L
                title = "现在：${running.title}"
                text = "${T.fmtTime(s)}–${T.fmtTime(e)} · 还剩 ${((e - now) / 60000 + 1)} 分钟"
            }
            next != null -> {
                val s = next.startMs!!
                title = "接下来：${next.title}"
                text = "${T.fmtTime(s)} 开始 · 还有 ${((s - now) / 60000 + 1)} 分钟"
            }
            else -> {
                val doneCount = plan.count { it.done }
                title = "现在没有安排"
                text = if (plan.isEmpty()) "点开安排今天的任务" else "今天已完成 $doneCount 项"
            }
        }

        val open = PendingIntent.getActivity(
            c, 0,
            Intent(c, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val n: Notification = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .build()

        try {
            NotificationManagerCompat.from(c).notify(ID, n)
        } catch (_: SecurityException) {
        }
    }

    fun cancel(c: Context) {
        try {
            NotificationManagerCompat.from(c).cancel(ID)
        } catch (_: Exception) {
        }
    }
}
