package com.yiri.days

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * 蓝牙近场同步（不需要联网）。
 *
 * 配对码：两台设备把配对码设成一样（4 位数字）才会同步，防止误连到别人的手机。
 *
 * 自动：配对码一致时不用点按钮 —— 地址小的那台「等着被连」，地址大的那台主动去连；
 * 连上就交换全量数据并按 uuid + 更新时间合并。
 * 数据一改动会「戳」一下，3 秒后立刻同步；平时每 45 秒兜底一次。
 */
object BtSync {

    private val SERVICE: UUID = UUID.fromString("8f1c9c4e-3f2b-4a56-9a1e-6d2f4b8c7a10")
    private const val NAME = "YiRiSync"

    @Volatile private var server: BluetoothServerSocket? = null
    @Volatile private var serverStarting = false
    private var thread: Thread? = null
    private val main = Handler(Looper.getMainLooper())

    private const val MIN_GAP = 15_000L
    private var lastTry = 0L
    private var busy = false
    private var autoRunning = false
    private var nudgePending = false
    private var ctxRef: Context? = null
    private var storeRef: Store? = null
    private var statusCb: ((String) -> Unit)? = null
    private var doneCb: ((String) -> Unit)? = null
    @Volatile private var lastFailureMsg: String? = null

    fun adapter(): BluetoothAdapter? = try {
        BluetoothAdapter.getDefaultAdapter()
    } catch (e: Exception) {
        null
    }

    /**
     * Android 12 起，读 isEnabled / name 也要 BLUETOOTH_CONNECT 权限，
     * 没授权时系统会抛 SecurityException。这里统一兜住，绝不能让它把界面点崩。
     */
    fun safeEnabled(a: BluetoothAdapter?): Boolean = try {
        a?.isEnabled == true
    } catch (e: SecurityException) {
        false
    } catch (e: Exception) {
        false
    }

    fun safeName(a: BluetoothAdapter?): String? = try {
        a?.name
    } catch (e: SecurityException) {
        null
    } catch (e: Exception) {
        null
    }

    fun safeAddr(a: BluetoothAdapter?): String? = try {
        @Suppress("DEPRECATION")
        a?.address
    } catch (e: SecurityException) {
        null
    } catch (e: Exception) {
        null
    }

    fun stateText(ctx: Context): String {
        val a = adapter() ?: return "本机没有蓝牙"
        if (!hasPermissions(ctx)) return "未授权 · 点这里给权限"
        if (!safeEnabled(a)) return "蓝牙未开启"
        return safeName(a) ?: "已开启"
    }

    fun hasPermissions(ctx: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= 31) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.BLUETOOTH, Manifest.permission.ACCESS_COARSE_LOCATION)
        }

    /** 蓝牙通道现在是否可主动连接：开关开、有权限、蓝牙已开、已经和某台设备配对过 */
    fun canUse(ctx: Context): Boolean {
        if (!Prefs.autoSync(ctx)) return false
        if (Prefs.peerAddr(ctx).isBlank()) return false
        val a = adapter() ?: return false
        if (!hasPermissions(ctx)) return false
        return safeEnabled(a)
    }

    private fun metaOf(json: String, key: String): String =
        runCatching { org.json.JSONObject(json).optString(key, "") }.getOrDefault("")

    /** 主动发起一次蓝牙同步（供 SyncRouter 做「优先蓝牙，失败切 WiFi」） */
    fun syncOnce(
        ctx: Context,
        store: Store,
        onStatus: ((String) -> Unit)? = null,
        onResult: (Boolean, String) -> Unit
    ): Boolean {
        val a = adapter()
        val peer = Prefs.peerAddr(ctx)
        if (!canUse(ctx) || a == null || peer.isBlank()) {
            onResult(false, "蓝牙未开启、未授权或还没配对设备")
            return true
        }
        if (busy) {
            onResult(false, "蓝牙正在同步中")
            return true
        }
        busy = true
        lastFailureMsg = null
        val t = Thread {
            var ok = false
            var msg = ""
            try {
                val dev = a.getRemoteDevice(peer)
                ok = doConnect(
                    store, dev,
                    { m -> onStatus?.invoke(m); statusCb?.invoke(m) },
                    { _, _ -> },
                    remember = false
                )
                if (ok) msg = "已同步（蓝牙，省电通道）"
                else msg = lastFailureMsg ?: "蓝牙连接失败"
            } catch (e: Exception) {
                msg = lastFailureMsg ?: (e.message ?: "蓝牙连接失败")
            } finally {
                busy = false
            }
            val okFinal = ok
            val msgFinal = msg
            main.post {
                if (okFinal) {
                    onStatus?.invoke(msgFinal)
                    statusCb?.invoke(msgFinal)
                }
                onResult(okFinal, msgFinal)
            }
        }.also { it.isDaemon = true; it.start() }
        return true
    }

    private fun myAddr(): String = safeAddr(adapter()) ?: ""

    /**
     * 决定这一轮由谁主动连：两端都会常驻监听，只有主动方去连，避免同时互连造成数据竞争。
     * 不能用本机 MAC 比较：Android 12+ 普通应用拿到的本机地址是固定的 02:00:00:00:00:00，
     * 两端都会误判成服务端，结果谁都不主动连。改用设备标签比较；标签未知时随机尝试。
     */
    internal fun shouldInitiateForTags(myTag: String, peerTag: String, fallbackRandom: Boolean): Boolean {
        if (myTag.isBlank() || peerTag.isBlank() || myTag == peerTag) return fallbackRandom
        return myTag > peerTag
    }

    private fun shouldInitiate(): Boolean {
        val ctx = ctxRef ?: return true
        return shouldInitiateForTags(
            Prefs.deviceTag(ctx),
            Prefs.btPeerTag(ctx),
            java.util.Random().nextBoolean()
        )
    }

    fun isAutoRunning(): Boolean = autoRunning

    // ---------------- 服务端 ----------------

    fun listen(
        store: Store,
        onStatus: (String) -> Unit,
        onDone: (String, Boolean) -> Unit
    ) {
        val a = adapter() ?: run {
            onDone("本机没有蓝牙，无法同步", false); return
        }
        if (!safeEnabled(a)) {
            onDone("请先开启蓝牙（或先授予附近的设备权限）", false); return
        }
        if (server != null || serverStarting) {
            onStatus("已经在等待另一台设备连接…")
            return
        }
        serverStarting = true
        onStatus("正在等待另一台设备连接…")
        thread = Thread {
            try {
                server = a.listenUsingRfcommWithServiceRecord(NAME, SERVICE)
                serverStarting = false
                while (true) {
                    val socket: BluetoothSocket? = try {
                        server?.accept()
                    } catch (e: Exception) {
                        null
                    }
                    if (socket == null) break
                    try {
                        handleServer(store, socket, onStatus, onDone)
                    } finally {
                        try { socket.close() } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) {
                // 关闭时也会抛，忽略
            } finally {
                serverStarting = false
                try { server?.close() } catch (_: Exception) {}
                server = null
            }
        }.also {
            it.isDaemon = true
            it.start()
        }
    }

    private fun handleServer(
        store: Store,
        s: BluetoothSocket,
        onStatus: (String) -> Unit,
        onDone: (String, Boolean) -> Unit
    ) {
        val ctx = ctxRef ?: store.ctx
        val code = Prefs.pairCode(ctx)
        val inp = DataInputStream(s.inputStream)
        val out = DataOutputStream(s.outputStream)

        val hello = readFrame(inp) ?: return
        if (!hello.startsWith("HELLO:")) {
            writeFrame(out, "NO")
            return
        }
        if (hello.removePrefix("HELLO:").trim() != code) {
            writeFrame(out, "NO")
            main.post { onStatus("有设备要连，但配对码不一致，已拒绝") }
            return
        }
        writeFrame(out, "OK")

        val text = readFrame(inp) ?: return
        // 合并前先核对同步版本 / 能力：不兼容就不写库、不回传，避免数据弄乱
        val compat = SyncCompat.checkText(text)
        if (!compat.ok) {
            writeFrame(out, SyncCompat.errorJson(compat))
            main.post {
                onStatus(compat.message)
                onDone(compat.message, false)
            }
            return
        }
        val result = try {
            store.mergeJson(text)
        } catch (e: SyncCompat.VersionBlockedException) {
            writeFrame(out, SyncCompat.errorJson(SyncCompat.Result(false, e.message ?: "版本不兼容，请先更新后再同步", "self")))
            main.post { onStatus(e.message ?: "版本不兼容，请先更新后再同步") }
            return
        }
        writeFrame(out, store.exportJsonString())

        val now = System.currentTimeMillis()
        var remoteAddr = ""
        var remoteName = "蓝牙设备"
        try {
            remoteAddr = s.remoteDevice.address
            remoteName = s.remoteDevice.name?.trim().takeIf { !it.isNullOrEmpty() } ?: "蓝牙设备"
            Prefs.setPeerAddr(ctx, remoteAddr)
        } catch (_: Exception) {}
        Prefs.setLastSyncAt(ctx, now)
        Prefs.setSyncMark(ctx, store.maxUpdatedMs())
        Prefs.setLastFullSync(ctx, now)
        val peerTag = metaOf(text, "device_tag")
        val peerName = metaOf(text, "device_name")
        if (peerTag.isNotBlank()) Prefs.setBtPeerTag(ctx, peerTag)
        val devId = if (peerTag.isNotBlank()) "dev:$peerTag" else if (remoteAddr.isNotBlank()) "bt:$remoteAddr" else ""
        if (devId.isNotBlank()) {
            SyncDevices.touch(ctx, devId, peerName.ifBlank { remoteName }, "蓝牙", now, "已同步")
        }
        SyncRouter.lastMode = "蓝牙"
        main.post { onDone("已同步：$result", true) }
        main.post { statusCb?.invoke("已同步：" + T.fmtTime(now)) }
    }

    // ---------------- 客户端 ----------------

    fun connect(
        store: Store,
        device: BluetoothDevice,
        onStatus: (String) -> Unit,
        onDone: (String, Boolean) -> Unit
    ) {
        onStatus("正在连接 ${try { device.name } catch (e: Exception) { "设备" }}…")
        val t = Thread {
            val ok = doConnect(store, device, onStatus, onDone, remember = true)
            if (!ok) {
                val msg = lastFailureMsg ?: "连接失败：请确认两台配对码一致，且另一台开着本页"
                lastFailureMsg = null
                main.post { onDone(msg, false) }
            }
        }
        t.isDaemon = true
        t.start()
        thread = t
    }

    private fun doConnect(
        store: Store,
        device: BluetoothDevice,
        onStatus: (String) -> Unit,
        onDone: (String, Boolean) -> Unit,
        remember: Boolean
    ): Boolean {
        val ctx = ctxRef ?: store.ctx
        lastFailureMsg = null
        return try {
            val socket = try {
                device.createRfcommSocketToServiceRecord(SERVICE)
            } catch (e: SecurityException) {
                lastFailureMsg = "缺少「附近的设备」权限，请到设置里允许"
                return false
            } catch (e: Exception) {
                lastFailureMsg = "无法创建蓝牙连接：" + (e.message ?: "系统蓝牙不可用")
                return false
            }
            socket.use { s ->
                try {
                    adapter()?.cancelDiscovery()
                } catch (_: Exception) {}
                try {
                    s.connect()
                } catch (e: SecurityException) {
                    lastFailureMsg = "缺少「附近的设备」权限，请到设置里允许"
                    return false
                } catch (e: Exception) {
                    val bonded = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(true)
                    lastFailureMsg = when {
                        !bonded -> "系统蓝牙还没配对好：请先在系统蓝牙里和对方配对，再回来试"
                        else -> "蓝牙连不上：请确认两台都开着蓝牙、靠得近，并且对方正开着「等待另一台来连」"
                    }
                    return false
                }
                val out = DataOutputStream(s.outputStream)
                val inp = DataInputStream(s.inputStream)
                writeFrame(out, "HELLO:" + Prefs.pairCode(ctx))
                val reply = readFrame(inp)
                if (reply == null) {
                    lastFailureMsg = "连接上了但对方没有回应（对方可能切到后台或页面已关闭）"
                    return false
                }
                if (reply != "OK") {
                    val msg = "配对码不一致：两台的「本机配对码」要改成一样的 4 位数字"
                    lastFailureMsg = msg
                    main.post { onStatus(msg) }
                    return false
                }
                writeFrame(out, store.exportJsonString())
                val merged = readFrame(inp)
                if (merged == null) {
                    lastFailureMsg = "交换数据中断：蓝牙连接被断开，请靠近一点再试"
                    return false
                }
                val err = SyncCompat.errorMessageOf(merged)
                if (err != null) {
                    lastFailureMsg = err
                    main.post { onStatus(err) }
                    return false
                }
                val result = try {
                    store.mergeJson(merged)
                } catch (e: SyncCompat.VersionBlockedException) {
                    val msg = e.message ?: "版本不兼容，请先更新后再同步"
                    lastFailureMsg = msg
                    main.post { onStatus(msg) }
                    return false
                }
                val now = System.currentTimeMillis()
                if (remember) {
                    try {
                        Prefs.setPeerAddr(ctx, s.remoteDevice.address)
                    } catch (_: Exception) {}
                }
                Prefs.setLastSyncAt(ctx, now)
                Prefs.setSyncMark(ctx, store.maxUpdatedMs())
                Prefs.setLastFullSync(ctx, now)
                try {
                    val addr = s.remoteDevice.address
                    val nm = s.remoteDevice.name?.trim().takeIf { !it.isNullOrEmpty() } ?: "蓝牙设备"
                    val peerTag = metaOf(merged, "device_tag")
                    val peerName = metaOf(merged, "device_name")
                    if (peerTag.isNotBlank()) Prefs.setBtPeerTag(ctx, peerTag)
                    val devId = if (peerTag.isNotBlank()) "dev:$peerTag" else "bt:$addr"
                    SyncDevices.touch(ctx, devId, peerName.ifBlank { nm }, "蓝牙", now, "已同步")
                } catch (_: Exception) {}
                SyncRouter.lastMode = "蓝牙"
                main.post { onDone("已同步：$result", true) }
                true
            }
        } catch (e: Exception) {
            if (lastFailureMsg == null) {
                lastFailureMsg = "蓝牙同步失败：" + (e.message?.take(80) ?: "未知错误")
            }
            false
        }
    }

    // ---------------- 全自动 ----------------

    fun startAuto(ctx: Context, store: Store, onStatus: (String) -> Unit, onDone: (String) -> Unit) {
        ctxRef = ctx.applicationContext
        storeRef = store
        statusCb = onStatus
        doneCb = onDone
        autoRunning = true
        main.removeCallbacks(loop)
        main.post(loop)
    }

    private val loop = object : Runnable {
        override fun run() {
            val ctx = ctxRef
            val store = storeRef
            if (ctx == null || store == null || !autoRunning) return
            if (Prefs.autoSync(ctx)) step(ctx, store)
            main.postDelayed(this, 45_000L)
        }
    }

    /** 只要自动同步开着，蓝牙服务端就一直保持监听；即使当前策略优先 WiFi，也不影响另一台来连 */
    private fun ensureServer(ctx: Context, store: Store) {
        if (server != null || serverStarting) return
        val a = adapter() ?: return
        if (!hasPermissions(ctx) || !safeEnabled(a)) return
        listen(store, { m -> statusCb?.invoke(m) }, { m, _ -> doneCb?.invoke(m) })
    }

    private fun step(ctx: Context, store: Store) {
        val a = adapter()
        if (a == null) {
            statusCb?.invoke("本机没有蓝牙")
            SyncRouter.fallbackFromBluetooth(ctx, store, "本机没有蓝牙")
            return
        }
        if (!hasPermissions(ctx)) {
            statusCb?.invoke("自动同步需要「附近的设备」权限")
            SyncRouter.fallbackFromBluetooth(ctx, store, "蓝牙未授权")
            return
        }
        if (!safeEnabled(a)) {
            statusCb?.invoke("蓝牙没开，自动同步暂停")
            SyncRouter.fallbackFromBluetooth(ctx, store, "蓝牙没开")
            return
        }
        // 先保证服务端在监听，再看要不要由本机主动发起
        ensureServer(ctx, store)
        val peer = Prefs.peerAddr(ctx)
        if (peer.isBlank()) {
            statusCb?.invoke("等待另一台来连接（首次配对）")
            SyncRouter.fallbackFromBluetooth(ctx, store, "还没配对蓝牙设备")
            return
        }
        if (busy) return
        if (SyncRouter.preferWifi(ctx, store)) return
        if (!shouldInitiate()) return
        tryConnectPeer(a, store, peer)
    }

    private fun tryConnectPeer(a: BluetoothAdapter, store: Store, addr: String) {
        val now = System.currentTimeMillis()
        if (busy || now - lastTry < MIN_GAP) return
        lastTry = now
        busy = true
        val t = Thread {
            try {
                val dev = a.getRemoteDevice(addr)
                val ok = doConnect(
                    store, dev,
                    { m -> statusCb?.invoke(m) },
                    { m, _ -> doneCb?.invoke(m) },
                    remember = false
                )
                if (!ok) {
                    val msg = lastFailureMsg ?: "蓝牙连接失败"
                    statusCb?.invoke("蓝牙连不上：$msg")
                    if (!msg.startsWith("版本不兼容")) {
                        main.post { SyncRouter.fallbackFromBluetooth(ctxRef, storeRef, msg) }
                    }
                }
            } catch (e: Exception) {
                statusCb?.invoke("自动同步失败：${e.message}")
                main.post { SyncRouter.fallbackFromBluetooth(ctxRef, storeRef, e.message ?: "") }
            } finally {
                busy = false
            }
        }
        t.isDaemon = true
        t.start()
    }

    /** 数据一有改动就戳一下，3 秒后立刻同步（有节流）；主动连接，不再按 MAC 角色限制 */
    fun nudge() {
        val ctx = ctxRef ?: return
        if (!autoRunning) return
        if (!Prefs.autoSync(ctx)) return
        if (Prefs.peerAddr(ctx).isBlank()) return
        if (nudgePending) return
        nudgePending = true
        main.postDelayed({
            nudgePending = false
            val c = ctxRef ?: return@postDelayed
            val s = storeRef ?: return@postDelayed
            val a = adapter() ?: return@postDelayed
            if (Prefs.autoSync(c) && hasPermissions(c) && safeEnabled(a)) {
                ensureServer(c, s)
                tryConnectPeer(a, s, Prefs.peerAddr(c))
            }
        }, 3000L)
    }

    fun stop() {
        try { server?.close() } catch (_: Exception) {}
        serverStarting = false
        server = null
        thread?.interrupt()
        thread = null
        busy = false
    }

    fun stopAuto() {
        autoRunning = false
        main.removeCallbacks(loop)
        stop()
    }

    private fun writeFrame(out: DataOutputStream, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    private fun readFrame(inp: DataInputStream): String? {
        return try {
            val len = inp.readInt()
            if (len !in 1..20_000_000) return null
            val bytes = ByteArray(len)
            inp.readFully(bytes)
            String(bytes, StandardCharsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }
}
