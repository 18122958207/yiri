package com.yiri.days

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat

/**
 * 一日的前台常驻服务，统一负责两件事：
 *
 * 1. 后台保活（默认开）：通知栏保留一条低优先级「后台运行中」，让悬浮窗、计时、到点提醒
 *    在息屏 / 切到别的 App / 划掉最近任务后继续可用；被系统杀掉后 START_STICKY 自动重建。
 * 2. 局域网同步保活（自动同步开着时）：额外持有 WiFi 锁；插电时再持 CPU 唤醒锁，
 *    息屏时也能和另一台设备同步。
 *
 * 两个开关都关掉时服务会自己退出，不白占通知和电量。
 */
class SyncService : Service() {

    companion object {
        const val CH_KEEP = "yiri_sync_keep"
        const val ID_KEEP = 1003
        const val ACTION_BOOT = "com.yiri.days.action.BOOT_KEEPALIVE"

        /** 服务进程当前是否活着（设置页用来显示状态） */
        @Volatile
        var alive = false
            private set

        fun shouldRun(ctx: Context): Boolean = Prefs.keepAlive(ctx) || Prefs.lanSync(ctx)

        fun start(ctx: Context, boot: Boolean = false) {
            if (!shouldRun(ctx)) return
            runCatching {
                val i = Intent(ctx, SyncService::class.java).apply {
                    if (boot) action = ACTION_BOOT
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
                else ctx.startService(i)
            }
        }

        /** 开关变化后调用：该运行就拉起/刷新通知，不该运行就停掉 */
        fun apply(ctx: Context) {
            if (shouldRun(ctx)) start(ctx) else stop(ctx)
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, SyncService::class.java)) }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    /** 插电且开着局域网同步时保持 CPU 不休眠；用电池时 CPU 正常休眠，靠另一台来包唤醒 */
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (Prefs.lanSync(this@SyncService)) updateWakeLock()
        }
    }

    /** 服务起来后稍等片刻再恢复悬浮窗和通知：避免 App 刚启动时和前台界面抢 */
    private val afterStart = Runnable {
        if (!shouldRun(this)) return@Runnable
        val st = runCatching { Store.of(this) }.getOrNull() ?: return@Runnable
        runCatching { NowNotify.update(this, st) }
        if (!FloatNow.appForeground && Prefs.floatOn(this) && FloatNow.canDraw(this)) {
            runCatching {
                FloatNow.sync(this, st)
                FloatNow.refresh()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        alive = true
        runCatching { T.startHour = Prefs.dayStartHour(this) }
        KeepAlive.cancelRestart(this)
        createChannel()
        startForegroundCompat(buildNotification())
        try {
            registerReceiver(powerReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            })
        } catch (_: Exception) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!shouldRun(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        KeepAlive.cancelRestart(this)
        val lan = Prefs.lanSync(this)
        if (lan) {
            if (!WifiSync.isRunning()) runCatching { WifiSync.start(this, Store.of(this)) }
            acquireWifiLock()
            updateWakeLock()
        } else {
            runCatching { WifiSync.stop() }
            releaseLocks()
        }
        updateNotification()
        if (intent?.action == ACTION_BOOT) {
            // 开机后把到点提醒（系统重启会清空闹钟）和通知栏补回来
            runCatching {
                Remind.ensureChannel(this)
                Remind.scheduleAll(this, Store.of(this))
            }
        }
        handler.removeCallbacks(afterStart)
        handler.postDelayed(afterStart, 700)
        return START_STICKY
    }

    /** 划掉最近任务：服务继续活着；再补一个 1.5 秒后的拉起闹钟，防止部分系统顺手把服务也清掉 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (shouldRun(this)) KeepAlive.scheduleRestart(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        alive = false
        handler.removeCallbacks(afterStart)
        try {
            unregisterReceiver(powerReceiver)
        } catch (_: Exception) {
        }
        releaseLocks()
        runCatching { WifiSync.stop() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat(n: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ID_KEEP, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(ID_KEEP, n)
            }
        } catch (_: Throwable) {
            runCatching { startForeground(ID_KEEP, n) }
        }
    }

    private fun isCharging(): Boolean = runCatching {
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        bm.isCharging
    }.getOrDefault(false)

    /** 只有插电且开着局域网同步时才按住 CPU 不休眠 */
    private fun updateWakeLock() {
        if (isCharging()) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                if (wake == null || wake?.isHeld != true) {
                    wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yiri:lan_sync").apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
            } catch (_: Exception) {
            }
        } else {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wake?.isHeld == true) wake?.release() }
        wake = null
    }

    /** 局域网同步开着时保留 WiFi 锁：息屏时 WiFi 不断开，别台才能通过连接把本机叫醒 */
    private fun acquireWifiLock() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wifiLock == null || wifiLock?.isHeld != true) {
                @Suppress("DEPRECATION")
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "yiri:lan_sync").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        releaseWakeLock()
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(CH_KEEP, "后台保活", NotificationManager.IMPORTANCE_MIN).apply {
            setShowBadge(false)
            description = "保持悬浮窗、计时、到点提醒和 WiFi 同步在后台运行"
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            flags
        )
        val lan = Prefs.lanSync(this)
        val keep = Prefs.keepAlive(this)
        val text = when {
            lan && keep -> "自动同步已开 · 悬浮窗、计时、提醒保持可用"
            lan -> "息屏时也会和另一台设备保持同步"
            keep -> "悬浮窗、计时、到点提醒保持可用"
            else -> "后台服务运行中"
        }
        return NotificationCompat.Builder(this, CH_KEEP)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("一日 · 后台运行中")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pi)
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(ID_KEEP, buildNotification()) }
    }
}