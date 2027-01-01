package com.yiri.days

import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * 同步入口：只保留同一 WiFi 下的局域网同步。
 * 设置页一个「同步」开关控制 WiFi 自动同步；数据改动后防抖触发 WifiSync 增量同步。
 */
object SyncRouter {
    @Volatile var lastStatus: String = ""
    var onStatus: ((String) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private var queued = false
    private var queuedCtx: Context? = null
    private var queuedStore: Store? = null

    fun isEnabled(c: Context): Boolean = Prefs.lanSync(c)

    fun setEnabled(c: Context, on: Boolean) {
        Prefs.setLanSync(c, on)
        if (!on) {
            queued = false
            runCatching { WifiSync.stop() }
        }
    }

    fun policyText(c: Context, st: Store?): String {
        if (!isEnabled(c)) return "已关闭"
        return "同一 WiFi 自动同步"
    }

    /** 数据改动后防抖 600ms，再触发一次 WiFi 增量同步 */
    fun request(c: Context, st: Store) {
        if (!isEnabled(c)) return
        queuedCtx = c.applicationContext
        queuedStore = st
        if (queued) return
        queued = true
        main.postDelayed({
            queued = false
            val cc = queuedCtx
            val ss = queuedStore
            queuedCtx = null
            queuedStore = null
            if (cc == null || ss == null || !isEnabled(cc)) return@postDelayed
            if (!WifiSync.isRunning()) runCatching { WifiSync.start(cc, ss) }
            if (WifiSync.isRunning()) runCatching { WifiSync.nudge() }
        }, 600L)
    }

    /** 手动点「立即同步」：跳过防抖，扫描并整库对拉 */
    fun syncNow(c: Context, st: Store) {
        if (!isEnabled(c)) {
            emit("同步已关闭")
            return
        }
        if (!WifiSync.isRunning()) runCatching { WifiSync.start(c.applicationContext, st) }
        if (!WifiSync.isRunning()) {
            emit("无法启动局域网同步")
            return
        }
        runCatching { WifiSync.scanNow() }
        WifiSync.syncNow()
    }

    private fun emit(msg: String) {
        lastStatus = msg
        val sink = onStatus ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) sink(msg)
        else main.post { sink(msg) }
    }
}
