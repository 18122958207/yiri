package com.yiri.days

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL

/**
 * 局域网同步：两台设备连同一个 WiFi（或一台开热点），靠 UDP 广播互相发现，
 * 用配对码鉴权，走本地 HTTP 交换整库 JSON 再合并。不需要联网、不需要账号、不用点按钮。
 */
object WifiSync {

    private const val HTTP_PORT = 47831
    private const val UDP_PORT = 47832
    private const val MAGIC = "YIRI1"
    private const val PEER_TTL = 30_000L
    private const val HEARTBEAT_GAP = 25_000L

    private var ctx: Context? = null
    private var store: Store? = null

    @Volatile private var running = false
    private var server: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private var acceptThread: Thread? = null
    private var udpThread: Thread? = null
    private var beatThread: Thread? = null

    private val peers = HashMap<String, Long>()   // tag -> 最后听到的时间
    private val peerIp = HashMap<String, String>() // tag -> ip

    private val main = Handler(Looper.getMainLooper())
    private var busy = false
    private var pending = false
    private var lastSync = 0L
    private var portBusy = false

    /** 状态文字变化（设置页、同步面板显示用） */
    var onStatus: ((String) -> Unit)? = null
    /** 合并完成，界面要刷新 */
    var onMerged: ((String) -> Unit)? = null

    fun isRunning() = running

    fun start(c: Context, s: Store) {
        ctx = c.applicationContext
        store = s
        if (running) return
        running = true
        portBusy = false
        openServer()
        openUdp()
        startBeat()
        emit(if (portBusy) "端口被占用，重启 App 再试" else "局域网同步已开启")
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        runCatching { udp?.close() }
        server = null
        udp = null
        acceptThread = null
        udpThread = null
        beatThread = null
        synchronized(peers) { peers.clear(); peerIp.clear() }
        emit("局域网同步已关闭")
    }

    fun peerCount(): Int = synchronized(peers) { peers.size }

    fun statusText(c: Context): String {
        if (!running) return "未开启"
        val n = peerCount()
        val last = Prefs.lastSyncAt(c)
        val whenText = if (last == 0L) "还没同步过" else T.fmtTime(last)
        return when {
            portBusy -> "端口被占用"
            n == 0 -> "已开启，等待另一台…（上次 $whenText）"
            else -> "在线 $n 台 · 上次 $whenText"
        }
    }

    /** 有一处改动就调一次：立刻推给附近的设备 */
    fun nudge() {
        if (!running) return
        if (busy) { pending = true; return }
        busy = true
        Thread {
            try {
                doSync()
            } catch (e: Exception) {
                emit("同步失败：" + (e.message ?: "网络异常"))
            } finally {
                busy = false
                if (pending) { pending = false; nudge() }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    // ---------------- 服务端 ----------------

    private fun openServer() {
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(HTTP_PORT))
            server = ss
        } catch (e: Exception) {
            portBusy = true
            return
        }
        acceptThread = Thread {
            while (running) {
                val sock = try {
                    (server ?: break).accept()
                } catch (e: Exception) {
                    break
                }
                Thread { handle(sock) }.also { it.isDaemon = true; it.start() }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    private fun handle(sock: Socket) {
        runCatching {
            sock.use { s ->
                s.soTimeout = 10_000
                val inp = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()
                val reqLine = readLine(inp) ?: return
                val path = reqLine.split(" ").getOrNull(1) ?: "/"
                var len = 0
                var code = ""
                while (true) {
                    val h = readLine(inp) ?: break
                    if (h.isEmpty()) break
                    val i = h.indexOf(':')
                    if (i <= 0) continue
                    val k = h.substring(0, i).trim().lowercase()
                    val v = h.substring(i + 1).trim()
                    if (k == "content-length") len = v.toIntOrNull() ?: 0
                    if (k == "x-yiri-code") code = v
                }
                val body = if (len > 0) readN(inp, len) else ByteArray(0)
                val c = ctx
                val st = store
                if (c == null || st == null) { respond(out, 500, "no ctx"); return }
                if (code != Prefs.pairCode(c)) { respond(out, 403, "code"); return }

                when {
                    path.startsWith("/ping") -> respond(out, 200, "ok")
                    path.startsWith("/sync") -> {
                        val text = String(body, Charsets.UTF_8)
                        if (text.isNotBlank() && text.trimStart().startsWith("{")) {
                            val r = runCatching { st.mergeJson(text) }.getOrNull()
                            if (r != null) {
                                lastSync = System.currentTimeMillis()
                                Prefs.setLastSyncAt(c, lastSync)
                                main.post { onMerged?.invoke(r) }
                            }
                        }
                        respond(out, 200, st.exportJsonString())
                    }
                    else -> respond(out, 404, "no")
                }
            }
        }
    }

    private fun respond(out: OutputStream, code: Int, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code ${if (code == 200) "OK" else "ERR"}\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${b.size}\r\n" +
            "Connection: close\r\n\r\n"
        runCatching {
            out.write(head.toByteArray(Charsets.UTF_8))
            out.write(b)
            out.flush()
        }
    }

    private fun readLine(inp: InputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (true) {
            val ch = inp.read()
            if (ch == -1) return if (sb.isEmpty()) null else sb.toString()
            if (ch == '\n'.code && prev == '\r'.code) {
                sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(ch.toChar())
            prev = ch
        }
    }

    private fun readN(inp: InputStream, n: Int): ByteArray {
        val bo = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var left = n
        while (left > 0) {
            val r = inp.read(buf, 0, minOf(buf.size, left))
            if (r <= 0) break
            bo.write(buf, 0, r)
            left -= r
        }
        return bo.toByteArray()
    }

    // ---------------- 发现 ----------------

    private fun openUdp() {
        val ds = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(UDP_PORT))
                soTimeout = 1000
            }
        } catch (e: Exception) {
            return
        }
        udp = ds
        udpThread = Thread {
            val buf = ByteArray(512)
            while (running) {
                val p = DatagramPacket(buf, buf.size)
                try {
                    ds.receive(p)
                } catch (e: Exception) {
                    continue
                }
                val txt = String(p.data, 0, p.length)
                val f = txt.split("|")
                if (f.size < 4 || f[0] != MAGIC) continue
                val c = ctx ?: continue
                val tag = f[3]
                if (tag == Prefs.deviceTag(c)) continue
                if (f[2] != Prefs.pairCode(c)) continue
                val ip = p.address?.hostAddress ?: continue
                val isNew = synchronized(peers) {
                    peerIp[tag] = ip
                    val first = peers[tag] == null
                    peers[tag] = System.currentTimeMillis()
                    first
                }
                if (isNew) {
                    emit("发现设备 $ip，正在同步…")
                    nudge()
                }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    private fun startBeat() {
        beatThread = Thread {
            while (running) {
                broadcastSelf()
                val now = System.currentTimeMillis()
                synchronized(peers) {
                    val gone = peers.filterValues { now - it > PEER_TTL }.keys
                    gone.forEach { peers.remove(it); peerIp.remove(it) }
                }
                // 没人改也会定期对齐一次，避免两边长时间各改各的
                if (now - lastSync > HEARTBEAT_GAP && peerCount() > 0) nudge()
                try {
                    Thread.sleep(3000)
                } catch (e: InterruptedException) {
                }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    private fun broadcastSelf() {
        val c = ctx ?: return
        runCatching {
            val msg = "$MAGIC|$HTTP_PORT|${Prefs.pairCode(c)}|${Prefs.deviceTag(c)}"
            val data = msg.toByteArray(Charsets.UTF_8)
            DatagramSocket().use { ds ->
                ds.broadcast = true
                ds.send(
                    DatagramPacket(data, data.size, InetAddress.getByName("255.255.255.255"), UDP_PORT)
                )
            }
        }
    }

    // ---------------- 客户端 ----------------

    private fun doSync() {
        val c = ctx ?: return
        val st = store ?: return
        val targets = synchronized(peers) { peerIp.values.distinct() }
        if (targets.isEmpty()) return
        var ok = 0
        for (ip in targets) {
            var conn: HttpURLConnection? = null
            try {
                val mine = st.exportJsonString()
                conn = (URL("http://$ip:$HTTP_PORT/sync").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 4000
                    readTimeout = 10_000
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("X-Yiri-Code", Prefs.pairCode(c))
                }
                conn.outputStream.use { it.write(mine.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode == 200) {
                    val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    if (text.isNotBlank() && text.trimStart().startsWith("{")) {
                        val r = st.mergeJson(text)
                        ok++
                        lastSync = System.currentTimeMillis()
                        Prefs.setLastSyncAt(c, lastSync)
                        main.post { onMerged?.invoke(r) }
                    }
                }
            } catch (e: Exception) {
                // 这一台不通就跳过，不影响另一台
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
        if (ok > 0) emit("已同步（$ok 台）") else emit("附近的设备暂时连不上")
    }

    private fun emit(s: String) {
        main.post { onStatus?.invoke(s) }
    }
}
