package com.yiri.days

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** 到点提醒：通知 + 精确闹钟。只有"完成"才会消掉提醒，开始计时不算完成。 */
object Remind {

    const val CH = "yiri_due"
    private const val REQ = 1000
    private const val LEAD_REQ = 3000

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CH) == null) {
            val ch = NotificationChannel(CH, "任务到点提醒", NotificationManager.IMPORTANCE_HIGH)
            ch.description = "到了任务计划的时间提醒你去完成"
            ch.enableVibration(true)
            nm.createNotificationChannel(ch)
        }
    }

    private fun flags(): Int =
        PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0

    fun showLead(ctx: Context, taskId: Long, title: String, minLeft: Int) {
        ensureChannel(ctx)
        val open = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("focus_task", taskId)
        }
        val pi = PendingIntent.getActivity(ctx, taskId.toInt() + 500000, open, flags())
        val n = NotificationCompat.Builder(ctx, CH)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(if (minLeft <= 0) "马上开始：$title" else "$minLeft 分钟后开始：$title")
            .setContentText("点开可以开始计时，或直接标记完成")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(taskId.toInt() + 500000, n) }
    }

    fun showDue(ctx: Context, taskId: Long, title: String) {
        ensureChannel(ctx)
        val open = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("focus_task", taskId)
        }
        val pi = PendingIntent.getActivity(ctx, taskId.toInt(), open, flags())
        val n = NotificationCompat.Builder(ctx, CH)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("到点该做了：$title")
            .setContentText("点开可以开始计时，或直接标记完成")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(taskId.toInt(), n) }
    }

    /** 把未来 3 天内未完成的任务全部登记成闹钟，先撤掉旧的。 */
    fun scheduleAll(ctx: Context, store: Store) {
        cancelAll(ctx)
        if (!Prefs.remindOn(ctx)) return
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val now = System.currentTimeMillis()
        val list = store.upcomingTasks(now, now + 7 * T.DAY)
        val ids = HashSet<String>()
        list.forEach { t ->
            val at = t.startMs ?: return@forEach
            ids.add(t.id.toString())
            val i = Intent(ctx, AlarmReceiver::class.java).apply {
                putExtra("id", t.id)
                putExtra("title", t.title)
            }
            val pi = PendingIntent.getBroadcast(ctx, REQ + t.id.toInt(), i, flags())
            runCatching {
                if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                    am.set(AlarmManager.RTC_WAKEUP, at, pi)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                }
            }
        }
        // 提前提醒：单独一批 requestCode，方便一起撤
        val lead = Prefs.remindLead(ctx)
        val leadIds = HashSet<String>()
        if (lead > 0) {
            list.forEach { t ->
                val at = t.startMs ?: return@forEach
                val leadAt = at - lead * 60_000L
                if (leadAt <= now) return@forEach
                leadIds.add(t.id.toString())
                val i = Intent(ctx, AlarmReceiver::class.java).apply {
                    putExtra("id", t.id)
                    putExtra("title", t.title)
                    putExtra("lead", lead)
                }
                val pi = PendingIntent.getBroadcast(ctx, LEAD_REQ + t.id.toInt(), i, flags())
                runCatching {
                    if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                        am.set(AlarmManager.RTC_WAKEUP, leadAt, pi)
                    } else {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, leadAt, pi)
                    }
                }
            }
        }
        val sp = ctx.getSharedPreferences("yiri_prefs", Context.MODE_PRIVATE)
        sp.edit().putStringSet("alarm_ids", ids).putStringSet("alarm_ids_lead", leadIds).apply()
    }

    fun cancelAll(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val sp = ctx.getSharedPreferences("yiri_prefs", Context.MODE_PRIVATE)
        val ids = sp.getStringSet("alarm_ids", emptySet()) ?: emptySet()
        ids.forEach { id ->
            val i = Intent(ctx, AlarmReceiver::class.java)
            val pi = PendingIntent.getBroadcast(ctx, REQ + id.toInt(), i, flags())
            runCatching { am.cancel(pi); pi.cancel() }
        }
        val leadIds = sp.getStringSet("alarm_ids_lead", emptySet()) ?: emptySet()
        leadIds.forEach { id ->
            val i = Intent(ctx, AlarmReceiver::class.java)
            val pi = PendingIntent.getBroadcast(ctx, LEAD_REQ + id.toInt(), i, flags())
            runCatching { am.cancel(pi); pi.cancel() }
        }
        sp.edit().putStringSet("alarm_ids", emptySet()).putStringSet("alarm_ids_lead", emptySet()).apply()
    }
}
