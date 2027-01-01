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

    private var server: BluetoothServerSocket? = null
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

    private fun myAddr(): String = safeAddr(adapter()) ?: ""

    /** 约定：地址小的当服务端，地址大的去连，避免两台同时连对方 */
    private fun shouldServe(): Boolean {
        val ctx = ctxRef ?: return true
        val me = myAddr()
        val peer = Prefs.peerAddr(ctx)
        if (me.isBlank() || peer.isBlank()) return true
        return me < peer
    }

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
        if (server != null) {
            onStatus("已经在等待另一台设备连接…")
            return
        }
        onStatus("正在等待另一台设备连接…")
        thread = Thread {
            try {
                server = a.listenUsingRfcommWithServiceRecord(NAME, SERVICE)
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

        try {
            Prefs.setPeerAddr(ctx, s.remoteDevice.address)
        } catch (_: Exception) {}
        Prefs.setLastSyncAt(ctx, System.currentTimeMillis())
        main.post { onDone("已同步：$result", true) }
        main.post { statusCb?.invoke("已同步：" + T.fmtTime(System.currentTimeMillis())) }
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
            val socket = device.createRfcommSocketToServiceRecord(SERVICE)
            socket.use { s ->
                try {
                    adapter()?.cancelDiscovery()
                } catch (_: Exception) {}
                s.connect()
                val out = DataOutputStream(s.outputStream)
                val inp = DataInputStream(s.inputStream)
                writeFrame(out, "HELLO:" + Prefs.pairCode(ctx))
                val reply = readFrame(inp) ?: return false
                if (reply != "OK") {
                    main.post { onStatus("配对码不一致，已拒绝（两台的配对码不同）") }
                    return false
                }
                writeFrame(out, store.exportJsonString())
                val merged = readFrame(inp) ?: return false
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
                if (remember) {
                    try {
                        Prefs.setPeerAddr(ctx, s.remoteDevice.address)
                    } catch (_: Exception) {}
                }
                Prefs.setLastSyncAt(ctx, System.currentTimeMillis())
                main.post { onDone("已同步：$result", true) }
                true
            }
        } catch (e: Exception) {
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

    private fun step(ctx: Context, store: Store) {
        val a = adapter()
        if (a == null) {
            statusCb?.invoke("本机没有蓝牙")
            return
        }
        if (!hasPermissions(ctx)) {
            statusCb?.invoke("自动同步需要「附近的设备」权限")
            return
        }
        if (!safeEnabled(a)) {
            statusCb?.invoke("蓝牙没开，自动同步暂停")
            return
        }
        val peer = Prefs.peerAddr(ctx)
        if (peer.isBlank()) {
            statusCb?.invoke("还没配对过对方：手动连一次后就会自动同步")
            return
        }
        if (shouldServe()) {
            if (server == null) {
                statusCb?.invoke("自动同步中 · 配对码 ${Prefs.pairCode(ctx)}")
                listen(store, { m -> statusCb?.invoke(m) }, { m, _ -> doneCb?.invoke(m) })
            }
        } else {
            tryConnectPeer(a, store, peer)
        }
    }

    private fun tryConnectPeer(a: BluetoothAdapter, store: Store, addr: String) {
        val now = System.currentTimeMillis()
        if (busy || now - lastTry < MIN_GAP) return
        lastTry = now
        busy = true
        val t = Thread {
            try {
                val dev = a.getRemoteDevice(addr)
                doConnect(
                    store, dev,
                    { m -> statusCb?.invoke(m) },
                    { m, ok ->
                        doneCb?.invoke(m)
                        if (!ok) statusCb?.invoke(
                            if (m.startsWith("版本不兼容")) m else "暂时连不上对方，稍后自动重试"
                        )
                    },
                    remember = false
                )
            } catch (e: Exception) {
                statusCb?.invoke("自动同步失败：${e.message}")
            } finally {
                busy = false
            }
        }
        t.isDaemon = true
        t.start()
    }

    /** 数据一有改动就戳一下，3 秒后立刻同步（有节流） */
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
            if (Prefs.autoSync(c) && hasPermissions(c) && safeEnabled(a) && !shouldServe()) {
                tryConnectPeer(a, s, Prefs.peerAddr(c))
            }
        }, 3000L)
    }

    fun stop() {
        try { server?.close() } catch (_: Exception) {}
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
