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
import android.os.BatteryManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

/**
 * 局域网同步保活服务：保证息屏/锁屏时也能继续和另一台设备同步。
 *
 * 原来 WifiSync 的收发线程只在 App 进程活着的时候跑，屏幕一灭：
 * 1) CPU 进入休眠，心跳、UDP 广播、服务端 accept 线程全部被冻住；
 * 2) WiFi 进入省电模式，组播/广播包被延迟甚至丢弃，另一台发来的连接也进不来。
 * 这里用前台服务 + PARTIAL_WAKE_LOCK + WiFiLock 把「CPU + WiFi」都按住，
 * 只要设置里「自动同步（WiFi）」开着就常驻（关掉同步或退出开关时立刻释放，不白耗电）。
 */
class SyncService : Service() {

    companion object {
        const val CH_KEEP = "yiri_sync_keep"
        const val ID_KEEP = 1003

        fun start(ctx: Context) {
            runCatching {
                val i = Intent(ctx, SyncService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
                else ctx.startService(i)
            }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, SyncService::class.java)) }
        }
    }

    private var wake: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    /** 插电时保持 CPU 不休眠；用电池时不占 CPU 唤醒锁，只在别台有改动发来请求时被唤醒 */
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateWakeLock()
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(ID_KEEP, buildNotification())
        acquireWifiLock()
        try {
            registerReceiver(powerReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            })
        } catch (e: Exception) {
        }
        updateWakeLock()
        if (Prefs.lanSync(this)) {
            val st = Store.of(this)
            runCatching { WifiSync.start(this, st) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Prefs.lanSync(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        acquireWifiLock()
        updateWakeLock()
        runCatching { if (!WifiSync.isRunning()) WifiSync.start(this, Store.of(this)) }
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(powerReceiver)
        } catch (e: Exception) {
        }
        releaseLocks()
        runCatching { WifiSync.stop() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun isCharging(): Boolean = runCatching {
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        bm.isCharging
    }.getOrDefault(false)

    /** 只有插电时才按住 CPU 不休眠；用电池时 CPU 正常休眠，别台一有改动就会把它叫醒 */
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
            } catch (e: Exception) {
            }
        } else {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wake?.isHeld == true) wake?.release() }
        wake = null
    }

    /** WiFi 锁始终保留：息屏时 WiFi 不断开，别台才能通过连接把本机叫醒 */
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
        } catch (e: Exception) {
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
        val ch = NotificationChannel(CH_KEEP, "局域网同步", NotificationManager.IMPORTANCE_MIN).apply {
            setShowBadge(false)
            description = "息屏时保持和另一台设备同步"
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else PendingIntent.FLAG_UPDATE_CURRENT
        val pi = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            flags
        )
        return NotificationCompat.Builder(this, CH_KEEP)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("一日 · 自动同步运行中")
            .setContentText("息屏时也会和另一台设备保持同步")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pi)
            .build()
    }
}
