package com.yiri.days

import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * 统一同步调度：
 * - 设置页只有一个「同步」总开关（同时控制 autoSync + lanSync）
 * - 每次同步按「省电优先」自动选通道：小数据 / 无附件优先经典蓝牙；首次整库、大数据或带附件优先 WiFi
 * - 一条通道连不上 / 不可用时自动切换到另一条；版本不兼容则直接拦截，不在两条通道间来回重试
 */
object SyncRouter {
    private const val DB_WIFI_BYTES = 1_500_000L   // 数据库超过约 1.5MB 视为大数据，优先 WiFi
    private const val FALLBACK_COOLDOWN = 45_000L
    private const val PEER_NUDGE_COOLDOWN = 25_000L

    @Volatile var lastMode: String = ""       // 最近一次成功用的通道："蓝牙" / "WiFi"
    @Volatile var lastStatus: String = ""
    var onStatus: ((String) -> Unit)? = null   // 由 MainActivity 设置，更新设置页状态

    private val main = Handler(Looper.getMainLooper())
    private var busy = false
    @Volatile private var pending = false
    private var pendingFull = false
    private var pendingCtx: Context? = null
    private var pendingStore: Store? = null

    private var queued = false
    private var queuedCtx: Context? = null
    private var queuedStore: Store? = null
    private var queuedFull = false

    private var lastFallbackAt = 0L
    private var lastPeerAt = 0L

    fun isEnabled(c: Context): Boolean = Prefs.autoSync(c) || Prefs.lanSync(c)

    /** 设置页唯一开关：同时打开/关闭蓝牙同步与 WiFi 同步 */
    fun setEnabled(c: Context, on: Boolean) {
        Prefs.setAutoSync(c, on)
        Prefs.setLanSync(c, on)
        if (on) {
            SyncService.apply(c)
        } else {
            pending = false
            lastMode = ""
            runCatching { WifiSync.stop() }
            SyncService.apply(c)
        }
    }

    /**
     * 是否应该优先走 WiFi：
     * - WiFi 未开启 -> 否
     * - 蓝牙不可用（未开启/未授权/没配对） -> 是
     * - 首次整库、缺少笔记附件、数据库较大 -> 是
     * - 其余小数据场景 -> 否（蓝牙更省电）
     */
    fun preferWifi(c: Context, st: Store): Boolean {
        if (!Prefs.lanSync(c)) return false
        if (!BtSync.canUse(c)) return true
        if (Prefs.lastFullSync(c) <= 0L || Prefs.syncMark(c) <= 0L) return true
        // 如果「我的设备」里有一台只能走 WiFi 的设备（如电脑端没有蓝牙），必须用 WiFi 才能把改动送到它
        val btTag = Prefs.btPeerTag(c)
        val hasWifiOnlyPeer = SyncDevices.list(c).any { d ->
            d.id.startsWith("dev:") && d.kind.contains("WiFi") && !d.kind.contains("蓝牙") &&
                (btTag.isBlank() || d.id.removePrefix("dev:") != btTag)
        }
        if (hasWifiOnlyPeer) return true
        val missing = runCatching { st.missingNoteFiles() }.getOrDefault(emptyList())
        if (missing.isNotEmpty()) return true
        val dbBytes = runCatching { c.getDatabasePath("yiri.db").length() }.getOrDefault(0L)
        if (dbBytes > DB_WIFI_BYTES) return true
        return false
    }

    /** 设置页展示当前策略/优先方式 */
    fun policyText(c: Context, st: Store?): String {
        if (!isEnabled(c)) return "已关闭"
        val wifi = Prefs.lanSync(c)
        val bt = BtSync.canUse(c)
        if (!wifi && !bt) {
            return if (Prefs.autoSync(c)) "等待蓝牙配对，或打开 WiFi 同步" else "已关闭"
        }
        if (!bt && wifi) return "优先 WiFi（未配对蓝牙）"
        if (bt && !wifi) return "优先蓝牙（省电）"
        if (st == null) return "自动选择（小数据蓝牙优先）"
        return if (preferWifi(c, st)) "优先 WiFi（首次/大文件/附件），失败自动切蓝牙"
        else "优先蓝牙（省电），失败自动切 WiFi"
    }

    /** 数据改动后调用：防抖 600ms，再自动选省电通道同步 */
    fun request(c: Context, st: Store) {
        if (!isEnabled(c)) return
        queuedCtx = c.applicationContext
        queuedStore = st
        queuedFull = false
        if (queued) return
        queued = true
        main.postDelayed({
            queued = false
            val cc = queuedCtx
            val ss = queuedStore
            val ff = queuedFull
            queuedCtx = null
            queuedStore = null
            queuedFull = false
            if (cc != null && ss != null) runRequest(cc, ss, ff)
        }, 600L)
    }

    /** 手动点「立即同步」：跳过防抖并整库对拉；按同样省电策略自动选通道/回退 */
    fun syncNow(c: Context, st: Store) {
        queued = false
        main.removeCallbacksAndMessages(null)
        runRequest(c.applicationContext, st, true)
    }

    private fun runRequest(c: Context, st: Store, forceFull: Boolean) {
        if (!isEnabled(c)) {
            emit("同步已关闭")
            return
        }
        if (busy) {
            pending = true
            pendingFull = pendingFull || forceFull
            pendingCtx = c
            pendingStore = st
            return
        }
        val wifi = Prefs.lanSync(c)
        val bt = BtSync.canUse(c)
        if (!wifi && !bt) {
            emit(if (Prefs.autoSync(c)) "等待蓝牙配对，或打开 WiFi 同步" else "同步已关闭")
            return
        }
        val order = if (preferWifi(c, st)) listOf("WiFi", "蓝牙") else listOf("蓝牙", "WiFi")
        busy = true
        if (wifi && !WifiSync.isRunning()) runCatching { WifiSync.start(c, st) }
        attempt(c, st, order, 0, forceFull)
    }

    private fun attempt(c: Context, st: Store, order: List<String>, idx: Int, forceFull: Boolean) {
        if (idx >= order.size) {
            finish("暂时没有可用的同步方式，稍后会自动重试")
            return
        }
        val mode = order[idx]
        if (mode == "蓝牙") {
            if (!BtSync.canUse(c)) {
                attempt(c, st, order, idx + 1, forceFull)
                return
            }
            emit("正在用蓝牙同步（更省电）…")
            val started = BtSync.syncOnce(
                c, st,
                onStatus = { msg -> emit(msg) },
                onResult = { ok, msg ->
                    main.post {
                        if (ok) {
                            lastMode = "蓝牙"
                            finish(msg, ok = true)
                        } else if (msg.startsWith("版本不兼容")) {
                            finish(msg)
                        } else {
                            emit("蓝牙没成功（$msg），自动改用 WiFi…")
                            attempt(c, st, order, idx + 1, forceFull)
                        }
                    }
                }
            )
            if (!started) attempt(c, st, order, idx + 1, forceFull)
        } else {
            if (!Prefs.lanSync(c)) {
                attempt(c, st, order, idx + 1, forceFull)
                return
            }
            if (!WifiSync.isRunning()) runCatching { WifiSync.start(c, st) }
            if (!WifiSync.isRunning()) {
                attempt(c, st, order, idx + 1, forceFull)
                return
            }
            emit("正在用 WiFi 同步…")
            val started = WifiSync.syncOnce(forceFull) { ok, msg ->
                main.post {
                    if (ok) {
                        lastMode = "WiFi"
                        finish(msg, ok = true)
                    } else if (msg.startsWith("版本不兼容")) {
                        finish(msg)
                    } else {
                        emit("WiFi 没成功（$msg），自动改用蓝牙…")
                        attempt(c, st, order, idx + 1, forceFull)
                    }
                }
            }
            if (!started) attempt(c, st, order, idx + 1, forceFull)
        }
    }

    private fun finish(msg: String, ok: Boolean = false) {
        busy = false
        emit(msg)
        if (pending) {
            pending = false
            val pf = pendingFull
            pendingFull = false
            val cc = pendingCtx
            val ss = pendingStore
            pendingCtx = null
            pendingStore = null
            if (cc != null && ss != null) {
                main.postDelayed({ runRequest(cc, ss, pf) }, 800L)
            }
        }
    }

    /** 蓝牙自动循环连不上时调用：如果 WiFi 开着就自动切到 WiFi（带冷却，避免频繁唤醒） */
    fun fallbackFromBluetooth(c: Context?, st: Store?, why: String) {
        if (c == null || st == null) return
        main.post {
            if (busy) return@post
            if (!Prefs.lanSync(c)) return@post
            val now = System.currentTimeMillis()
            if (now - lastFallbackAt < FALLBACK_COOLDOWN) return@post
            lastFallbackAt = now
            if (!WifiSync.isRunning()) runCatching { WifiSync.start(c, st) }
            if (!WifiSync.isRunning()) return@post
            emit("蓝牙不可用（$why），自动改用 WiFi…")
            val ok = WifiSync.syncOnce(false) { ok2, msg ->
                main.post {
                    if (ok2) {
                        lastMode = "WiFi"
                        emit(msg)
                    } else {
                        emit("暂时找不到可同步的设备，稍后自动重试")
                    }
                }
            }
            if (!ok) emit("同步正在进行中…")
        }
    }

    /** WiFi 刚发现对方：若当前策略优先 WiFi 就立即同步；否则交给统一调度（优先蓝牙，失败切 WiFi） */
    fun onWifiPeerFound(c: Context, st: Store) {
        val now = System.currentTimeMillis()
        if (now - lastPeerAt < PEER_NUDGE_COOLDOWN) return
        lastPeerAt = now
        if (busy) return
        if (preferWifi(c, st)) {
            runCatching { WifiSync.nudge() }
        } else {
            request(c, st)
        }
    }

    /** 只走 WiFi 并等待结果（供兼容旧入口/调试使用） */
    fun lastErrorText(msg: String): String = if (msg.isBlank()) "尚未同步" else msg

    private fun emit(msg: String) {
        lastStatus = msg
        val sink = onStatus
        if (sink == null) return
        if (Looper.myLooper() == Looper.getMainLooper()) sink(msg)
        else main.post { sink(msg) }
    }
}
