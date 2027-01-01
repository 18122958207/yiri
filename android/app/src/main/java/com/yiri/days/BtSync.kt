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
import java.util.UUID

/**
 * 蓝牙近场同步：两台设备都不需要联网。
 * 流程：一台「等待另一台来连」（服务端），另一台「搜索并同步」（客户端）。
 * 交换各自的全量数据，按 uuid + updated_ms 合并，两边结果一致。
 */
object BtSync {

    private val SERVICE: UUID = UUID.fromString("8f1c9c4e-3f2b-4a56-9a1e-6d2f4b8c7a10")
    private const val NAME = "YiRiSync"

    private var server: BluetoothServerSocket? = null
    private var thread: Thread? = null
    private val main = Handler(Looper.getMainLooper())

    fun adapter(): BluetoothAdapter? = try {
        BluetoothAdapter.getDefaultAdapter()
    } catch (e: Exception) {
        null
    }

    fun stateText(): String {
        val a = adapter() ?: return "本机没有蓝牙"
        return when {
            !a.isEnabled -> "蓝牙未开启"
            else -> a.name ?: "已开启"
        }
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

    /** 服务端：等对方来连，收到数据后合并，再把合并结果发回去 */
    fun listen(
        store: Store,
        onStatus: (String) -> Unit,
        onDone: (String, Boolean) -> Unit
    ) {
        val a = adapter() ?: run {
            onDone("本机没有蓝牙，无法同步", false); return
        }
        if (!a.isEnabled) {
            onDone("请先开启蓝牙", false); return
        }
        stop()
        onStatus("正在等待另一台设备连接…")
        thread = Thread {
            try {
                server = a.listenUsingRfcommWithServiceRecord(NAME, SERVICE)
                val socket = server?.accept()
                server?.close()
                socket?.use { s ->
                    val text = readFrame(s)
                    val result = store.mergeJson(text)
                    val back = store.exportJsonString()
                    writeFrame(s, back)
                    post(onDone, "已同步：$result", true)
                }
            } catch (e: Exception) {
                post(onDone, "同步失败：${e.message}", false)
            } finally {
                try { server?.close() } catch (_: Exception) {}
            }
        }.also {
            it.isDaemon = true
            it.start()
        }
    }

    /** 客户端：连到对方，把自己的数据发过去，再收合并后的结果 */
    fun connect(
        store: Store,
        device: BluetoothDevice,
        onStatus: (String) -> Unit,
        onDone: (String, Boolean) -> Unit
    ) {
        stop()
        onStatus("正在连接 ${try { device.name } catch (e: Exception) { "设备" }}…")
        thread = Thread {
            try {
                val socket = device.createRfcommSocketToServiceRecord(SERVICE)
                socket.use { s ->
                    s.connect()
                    writeFrame(s, store.exportJsonString())
                    val text = readFrame(s)
                    val result = store.mergeJson(text)
                    post(onDone, "已同步：$result", true)
                }
            } catch (e: Exception) {
                post(onDone, "同步失败：${e.message}", false)
            }
        }.also {
            it.isDaemon = true
            it.start()
        }
    }

    fun stop() {
        try { server?.close() } catch (_: Exception) {}
        server = null
        thread?.interrupt()
        thread = null
    }

    private fun post(cb: (String, Boolean) -> Unit, msg: String, ok: Boolean) {
        main.post { cb(msg, ok) }
    }

    private fun writeFrame(s: BluetoothSocket, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = DataOutputStream(s.outputStream)
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    private fun readFrame(s: BluetoothSocket): String {
        val inp = DataInputStream(s.inputStream)
        val len = inp.readInt()
        require(len in 1..20_000_000) { "数据长度异常" }
        val bytes = ByteArray(len)
        inp.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }
}
