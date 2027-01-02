package com.yiri.days

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * 局域网同步：两台设备连同一个 WiFi（或一台开热点、另一台连），
 * 靠「组播 + 广播 + 子网广播 + 单播回包 + 扫网段」五路找对方，配对码鉴权，走本地 HTTP 交换整库 JSON。
 *
 * 为什么不止用广播：手机热点和不少路由会丢掉 255.255.255.255 的全局广播，
 * 所以还做了子网定向广播、组播（要拿 MulticastLock）、收到招呼后单播回一句、
 * 最后用「扫本网段 254 个地址的 /ping」兜底 —— 这一条在热点场景最可靠。
 */
object WifiSync {

    private const val HTTP_PORT = 47831
    private const val UDP_PORT = 47832
    internal fun httpPort(): Int = HTTP_PORT
    private const val MAGIC = "YIRI1"      // 广播/组播打招呼
    private const val MAGIC2 = "YIRI2"     // 单播回一句
    private const val GROUP = "224.0.0.167"
    private const val PEER_TTL = 40_000L
    private const val HEARTBEAT_GAP = 25_000L
    // 连续改动合并成一次同步：改一条任务不必立刻跑一次网络往返
    private const val NUDGE_DELAY = 700L
    // 增量同步留的余量：按「上次水位往前 5 分钟」取，时钟差几秒也不会漏行
    private const val SYNC_SLACK = 5 * 60_000L
    // 每 10 分钟做一次整库对拉兜底，防止中间漏掉哪条
    private const val FULL_GAP = 10 * 60_000L

    private var ctx: Context? = null
    private var store: Store? = null

    @Volatile private var running = false
    private var server: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private var mlock: WifiManager.MulticastLock? = null
    private var acceptThread: Thread? = null
    private var udpThread: Thread? = null
    private var beatThread: Thread? = null

    private val peers = HashMap<String, Long>()   // ip -> 最后听到的时间
    private val main = Handler(Looper.getMainLooper())
    private var busy = false
    private var pending = false
    private var pendingFull = false
    private var pendingWakeReq = false
    private var nudgeQueued = false
    /** 这次同步是否主动去叫醒可能息屏的对方（只有本机真的有改动时才这么做，心跳不打扰） */
    private var wantWake = true
    private val nudgeTask = Runnable {
        nudgeQueued = false
        val w = wantWake
        wantWake = true
        startSync(false, w)
    }
    private var lastSync = 0L
    private var lastScan = 0L
    @Volatile private var scanBusy = false
    private var portBusy = false
    // 高性能 WiFi 锁只在真正传输时短暂持有，平时不再常驻（省电）
    private val perfLockSync = Any()
    private var perfRefs = 0
    private var perfLock: WifiManager.WifiLock? = null
    private var onceCb: ((Boolean, String) -> Unit)? = null

    var onStatus: ((String) -> Unit)? = null
    var onMerged: ((String) -> Unit)? = null
    /** 版本不兼容时回调（需要让用户看到「不能同步，请先更新」的明确提醒） */
    var onBlocked: ((String) -> Unit)? = null
    @Volatile private var lastCompatMsg: String? = null

    fun isRunning() = running

    // ---------------- 生命周期 ----------------

    fun start(c: Context, s: Store) {
        ctx = c.applicationContext
        store = s
        if (running) return
        running = true
        portBusy = false
        openServer()
        openUdp()
        startBeat()
        android.util.Log.d("yiri", "SYNC start gw=" + gatewayIp() + " mine=" + localIp() + " peers=" + peerCount())
        if (portBusy) emit("端口被占用，重启 App 再试")
        else emit("局域网同步已开启 · 本机 " + (localIp() ?: "?"))
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        runCatching { udp?.close() }
        runCatching { mlock?.release() }
        server = null
        udp = null
        mlock = null
        acceptThread = null
        udpThread = null
        beatThread = null
        synchronized(peers) { peers.clear() }
        emit("局域网同步已关闭")
    }

    fun peerCount(): Int = synchronized(peers) { peers.size }

    private fun acquirePerf(c: Context) {
        synchronized(perfLockSync) {
            perfRefs++
            if (perfLock?.isHeld == true) return
            runCatching {
                val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                perfLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "yiri:lan_transfer").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
    }

    private fun releasePerf() {
        synchronized(perfLockSync) {
            perfRefs = (perfRefs - 1).coerceAtLeast(0)
            if (perfRefs > 0) return
            runCatching { if (perfLock?.isHeld == true) perfLock?.release() }
            perfLock = null
        }
    }

    fun localIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()

    fun statusText(c: Context): String {
        if (!running) return "未开启"
        val n = peerCount()
        val last = Prefs.lastSyncAt(c)
        val whenText = if (last == 0L) "还没同步过" else T.fmtTime(last)
        return when {
            portBusy -> "端口被占用"
            lastCompatMsg != null -> "版本不兼容 · 需先更新后再同步"
            n == 0 -> "未发现对方"
            else -> "在线 $n 台"
        }
    }

    fun detailText(c: Context): String {
        val ip = localIp() ?: "?"
        val list = synchronized(peers) { peers.keys.toList() }
        val manual = Prefs.lanPeer(c)
        val sb = StringBuilder()
        sb.append("本机地址：").append(ip).append("\n")
        sb.append("本机版本：v").append(SyncCompat.APP_VERSION)
            .append(" · 同步协议 v").append(SyncCompat.PROTOCOL_VERSION).append("\n")
        sb.append("配对码：").append(Prefs.pairCode(c)).append("\n")
        sb.append("已发现：").append(if (list.isEmpty()) "（还没有）" else list.joinToString("、"))
        if (manual.isNotBlank()) sb.append("\n手动地址：").append(manual)
        return sb.toString()
    }

    /**
     * 有一处改动就调一次：合并 0.7 秒内的连续改动，只推一次。
     * wakePeer=true 表示本机确实有改动，可以主动探测/唤醒可能正在息屏的对方。
     */
    fun nudge(wakePeer: Boolean = true) {
        if (!running) return
        if (wakePeer) wantWake = true
        if (nudgeQueued) return
        nudgeQueued = true
        main.postDelayed(nudgeTask, NUDGE_DELAY)
    }

    /** 手动点「扫描 / 同步」走这条：不等防抖、并且做一次整库对拉 */
    fun syncNow() {
        if (!running) return
        startSync(true, true)
    }

    /** 做一次可等待结果的 WiFi 同步；正在同步中则返回 false */
    fun syncOnce(forceFull: Boolean = false, cb: (Boolean, String) -> Unit): Boolean {
        if (!running || busy) return false
        onceCb = cb
        startSync(forceFull, true)
        return true
    }

    private fun startSync(forceFull: Boolean, wakePeer: Boolean = true) {
        if (!running) return
        if (busy) {
            pending = true
            pendingFull = pendingFull || forceFull
            pendingWakeReq = pendingWakeReq || wakePeer
            return
        }
        busy = true
        val cbForThread = onceCb
        onceCb = null
        Thread {
            var cbCalled = false
            try {
                doSync(forceFull, wakePeer) { ok, msg ->
                    cbCalled = true
                    cbForThread?.invoke(ok, msg)
                }
            } catch (e: Exception) {
                val msg = "同步失败：" + (e.message ?: "网络异常")
                emit(msg)
                if (!cbCalled) cbForThread?.invoke(false, msg)
            } finally {
                busy = false
                if (pending) {
                    pending = false
                    val pf = pendingFull
                    pendingFull = false
                    val pw = pendingWakeReq
                    pendingWakeReq = false
                    if (pf) startSync(true, pw) else nudge(pw)
                }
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
                var reqSince: Long? = null
                val headers = HashMap<String, String>()
                while (true) {
                    val h = readLine(inp) ?: break
                    if (h.isEmpty()) break
                    val i = h.indexOf(':')
                    if (i <= 0) continue
                    val k = h.substring(0, i).trim().lowercase()
                    val v = h.substring(i + 1).trim()
                    headers[k] = v
                    if (k == "content-length") len = v.toIntOrNull() ?: 0
                    if (k == "x-yiri-code") code = v
                    if (k == "x-yiri-since") reqSince = v.toLongOrNull()
                }
                val body = if (len > 0) readN(inp, len) else ByteArray(0)
                val c = ctx
                val st = store
                if (c == null || st == null) { respond(out, 500, "no ctx"); return }
                if (code != Prefs.pairCode(c)) { respond(out, 403, "code"); return }

                val usePerf = path.startsWith("/sync") || path.startsWith("/file") || path.startsWith("/apk")
                if (usePerf) acquirePerf(c)
                try {
                when {
                    path.startsWith("/ping") -> respond(out, 200, "ok")
                    path.startsWith("/version") -> respond(
                        out, 200,
                        SyncCompat.localMetaJson(Prefs.deviceName(c), Prefs.deviceTag(c)).toString()
                    )
                    path.startsWith("/sync") -> {
                        val text = String(body, Charsets.UTF_8)
                        // 先核对同步版本 / 能力：不兼容就不合并、不回传数据，避免把两边的数据弄乱
                        val headMeta = SyncCompat.metaFromHeaders(headers)
                        val bodyMeta = if (text.isNotBlank() && text.trimStart().startsWith("{")) {
                            runCatching { SyncCompat.metaFromJson(JSONObject(text)) }.getOrNull()
                        } else null
                        val peer = if (!headMeta.legacy) headMeta else (bodyMeta ?: SyncCompat.PeerMeta(legacy = true))
                        val compat = SyncCompat.check(peer)
                        if (!compat.ok) {
                            lastCompatMsg = compat.message
                            main.post {
                                onStatus?.invoke(compat.message)
                                onBlocked?.invoke(compat.message)
                            }
                            respond(out, 409, SyncCompat.errorJson(compat))
                            return
                        }
                        if (text.isNotBlank() && text.trimStart().startsWith("{")) {
                            val r = runCatching { st.mergeJson(text) }.getOrNull()
                            if (r != null) {
                                lastCompatMsg = null
                                lastSync = System.currentTimeMillis()
                                Prefs.setLastSyncAt(c, lastSync)
                                val remoteIp = runCatching { s.inetAddress?.hostAddress }.getOrNull() ?: ""
                                val nm = peer.deviceName.trim().ifBlank {
                                    if (remoteIp.isNotBlank()) "局域网设备（$remoteIp）" else "局域网设备"
                                }
                                val did = "dev:" + peer.deviceTag.ifBlank { "wifi:" + remoteIp.ifBlank { nm } }
                                SyncDevices.touch(c, did, nm, "WiFi", lastSync, "已同步")
                                main.post { onMerged?.invoke(r) }
                            }
                        }
                        // 按对方要的起点回：老版本没这个头就退回按自己的水位
                        val want = reqSince ?: serverSince(prefsCtx = c, st = st)
                        respond(
                            out, 200,
                            if (want <= 0L) st.exportJsonString() else st.syncJsonSince(want)
                        )
                    }
                    path.startsWith("/file") -> {
                        // 笔记附件：对方只带了元信息，二进制按 uuid 单独来取
                        val u = queryParam(path, "u")
                        val noteF = if (u.isBlank()) null else st.noteFileOf(u)
                        val f = if (noteF != null && noteF.exists()) noteF
                        else if (u.isBlank()) null else DiaryStore.mediaFile(c, u)
                        if (f != null && f.exists() && f.length() > 0L && f.length() < 64L * 1024 * 1024) {
                            respondBytes(out, 200, f.readBytes())
                        } else {
                            respond(out, 404, "no")
                        }
                    }
                    path.startsWith("/apk") -> {
                        val f = ApkUpdater.currentApkFile(c)
                        if (f != null && f.exists() && f.length() > 0L && f.length() < 200L * 1024 * 1024) {
                            respondFile(
                                out, 200, f, "application/vnd.android.package-archive",
                                mapOf("X-Yiri-Apk-Version" to SyncCompat.APP_VERSION, "X-Yiri-Apk-Code" to BuildConfig.VERSION_CODE.toString())
                            )
                        } else {
                            respond(out, 404, "no")
                        }
                    }
                    else -> respond(out, 404, "no")
                }
                } finally {
                    if (usePerf) releasePerf()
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

    private fun respondFile(out: OutputStream, code: Int, f: java.io.File, type: String, extra: Map<String, String> = emptyMap()) {
        val head = StringBuilder("HTTP/1.1 $code ${if (code == 200) "OK" else "ERR"}\r\n")
            .append("Content-Type: ").append(type).append("\r\n")
            .append("Content-Length: ").append(f.length()).append("\r\n")
            .append("Connection: close\r\n")
        for ((k, v) in extra) head.append(k).append(": ").append(v).append("\r\n")
        head.append("\r\n")
        runCatching {
            out.write(head.toString().toByteArray(Charsets.UTF_8))
            f.inputStream().use { it.copyTo(out, 64 * 1024) }
            out.flush()
        }
    }

    private fun respondBytes(out: OutputStream, code: Int, data: ByteArray) {
        val head = "HTTP/1.1 $code ${if (code == 200) "OK" else "ERR"}\r\n" +
            "Content-Type: application/octet-stream\r\n" +
            "Content-Length: ${data.size}\r\n" +
            "Connection: close\r\n\r\n"
        runCatching {
            out.write(head.toByteArray(Charsets.UTF_8))
            out.write(data)
            out.flush()
        }
    }

    /** 从 "/file?u=xxx" 里取参数 */
    private fun queryParam(path: String, key: String): String {
        val q = path.substringAfter('?', "")
        if (q.isBlank()) return ""
        q.split('&').forEach { kv ->
            val i = kv.indexOf('=')
            if (i > 0 && kv.substring(0, i) == key) {
                return runCatching { java.net.URLDecoder.decode(kv.substring(i + 1), "UTF-8") }.getOrDefault("")
            }
        }
        return ""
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

    // ---------------- 发现：组播 + 广播 + 单播回包 ----------------

    private fun openUdp() {
        val c = ctx ?: return
        runCatching {
            val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            mlock = wm.createMulticastLock("yiri_lan").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        val ds = try {
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(UDP_PORT))
                soTimeout = 1000
                runCatching { joinGroup(InetAddress.getByName(GROUP)) }
            }
        } catch (e: Exception) {
            // 组播收不了也要能收单播回包：退回普通 socket
            val fb = runCatching {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(UDP_PORT))
                    soTimeout = 1000
                }
            }.getOrNull()
            if (fb == null) {
                emit("UDP 端口被占用，重启 App 或关掉同类软件再试")
                return
            }
            udp = fb
            udpThread = Thread {
                val buf = ByteArray(512)
                while (running) {
                    val p = DatagramPacket(buf, buf.size)
                    try { fb.receive(p) } catch (e: Exception) { continue }
                    handleHello(String(p.data, 0, p.length), p.address)
                }
            }.also { it.isDaemon = true; it.start() }
            emit("组播不可用，已改用广播接收")
            broadcastSelf()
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
                handleHello(txt, p.address)
            }
        }.also { it.isDaemon = true; it.start() }

        broadcastSelf()
        Thread {
            runCatching { Thread.sleep(1500) }
            if (running && peerCount() == 0) scanNow()
            // 扫描之外也主动试一次：手填的地址 / 热点网关这条线不依赖广播
            runCatching { Thread.sleep(1200) }
            if (running) nudge()
        }.also { it.isDaemon = true; it.start() }
    }

    /** 收到别人的招呼。广播（YIRI1）收到后单播回一句，因为广播常常是单向的 */
    private fun handleHello(txt: String, from: InetAddress?) {
        val f = txt.split("|")
        if (f.size < 4) return
        val magic = f[0]
        if (magic != MAGIC && magic != MAGIC2) return
        val c = ctx ?: return
        if (f[3] == Prefs.deviceTag(c)) return          // 自己
        if (f[2] != Prefs.pairCode(c)) return           // 配对码不同，不认
        val ip = from?.hostAddress ?: return
        remember(ip)
        val isNew = synchronized(peers) {
            val first = peers[ip] == null
            peers[ip] = System.currentTimeMillis()
            first
        }
        if (magic == MAGIC) replyHello(from)
        if (isNew) {
            emit("发现设备 $ip，正在同步…")
            nudge()
        }
    }

    private fun replyHello(to: InetAddress) {
        val c = ctx ?: return
        runCatching {
            val msg = "$MAGIC2|$HTTP_PORT|${Prefs.pairCode(c)}|${Prefs.deviceTag(c)}"
            val data = msg.toByteArray(Charsets.UTF_8)
            DatagramSocket().use { ds ->
                ds.broadcast = true
                ds.send(DatagramPacket(data, data.size, to, UDP_PORT))
            }
        }
    }

    private fun startBeat() {
        beatThread = Thread {
            var lastBroadcast = 0L
            while (running) {
                val now = System.currentTimeMillis()
                // 发现广播降频到 12 秒一次，避免一直高频唤醒 WiFi
                if (now - lastBroadcast >= 12_000L) {
                    broadcastSelf()
                    lastBroadcast = now
                }
                synchronized(peers) {
                    val gone = peers.filterValues { now - it > PEER_TTL }.keys
                    gone.forEach { peers.remove(it) }
                }
                // 已经在线时按心跳对拉一次，保证没有改动也能最终一致
                if (now - lastSync > HEARTBEAT_GAP) nudge(false)
                try {
                    Thread.sleep(4000)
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
            val group = runCatching { InetAddress.getByName(GROUP) }.getOrNull()
            DatagramSocket().use { ds ->
                ds.broadcast = true
                runCatching {
                    ds.send(DatagramPacket(data, data.size, InetAddress.getByName("255.255.255.255"), UDP_PORT))
                }
                if (group != null) runCatching {
                    ds.send(DatagramPacket(data, data.size, group, UDP_PORT))
                }
                subnetBroadcasts().forEach { b ->
                    runCatching { ds.send(DatagramPacket(data, data.size, b, UDP_PORT)) }
                }
            }
        }
    }

    // ---------------- 扫网段（最后一道保险） ----------------

    fun scanNow() {
        if (!running || scanBusy) return
        scanBusy = true
        lastScan = System.currentTimeMillis()
        if (peerCount() == 0) emit("正在本网段里找对方…")
        Thread {
            try {
                val mine = localIp()
                // 先探候选地址（网关 / 各家热点固定地址 / 手填的），命中就不用扫 254 个
                val hints = LinkedHashSet<String>()
                hints.addAll(hintHosts())
                hints.addAll(knownList())
                hints.remove(mine)
                val hit = probeAll(hints.toList(), 16)
                if (hit.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    synchronized(peers) { hit.forEach { peers[it] = now } }
                    hit.forEach { remember(it) }
                    emit("找到 " + hit.size + " 台，正在同步…")
                    nudge()
                    return@Thread
                }
                // 再扫整个网段（热点/路由器挡广播时最可靠的一条路）
                val targets = if (mine != null) subnetHosts(mine).filter { it != mine } else emptyList()
                val found = probeAll(targets, 24)
                val now = System.currentTimeMillis()
                synchronized(peers) { found.forEach { peers[it] = now } }
                found.forEach { remember(it) }
                if (found.isNotEmpty()) {
                    emit("找到 " + found.size + " 台，正在同步…")
                    nudge()
                } else if (peerCount() == 0) {
                    emit("没扫到对方")
                }
            } catch (e: Exception) {
                emit("扫描失败：" + (e.message ?: "未知"))
            } finally {
                scanBusy = false
            }
        }.also { it.isDaemon = true; it.start() }
    }

    /** 并行扫一批地址，返回有回应（配对码也对）的 */
    private fun probeAll(ips: List<String>, threads: Int): List<String> {
        if (ips.isEmpty()) return emptyList()
        val found = Collections.synchronizedList(ArrayList<String>())
        val ex = Executors.newFixedThreadPool(minOf(threads, ips.size))
        val fs = ips.mapNotNull { ip ->
            runCatching { ex.submit { if (probe(ip)) found.add(ip) } }.getOrNull()
        }
        fs.forEach { runCatching { it.get(12, TimeUnit.SECONDS) } }
        ex.shutdownNow()
        return found.toList()
    }

    private fun probe(ip: String): Boolean {
        val c = ctx ?: return false
        var conn: HttpURLConnection? = null
        return runCatching {
            conn = (URL("http://$ip:$HTTP_PORT/ping").openConnection() as HttpURLConnection).apply {
                connectTimeout = 700
                readTimeout = 700
                setRequestProperty("X-Yiri-Code", Prefs.pairCode(c))
            }
            conn!!.responseCode == 200
        }.getOrDefault(false).also { runCatching { conn?.disconnect() } }
    }

    private fun subnetHosts(ip: String): List<String> {
        val p = ip.split(".")
        if (p.size != 4) return emptyList()
        val base = p[0] + "." + p[1] + "." + p[2] + "."
        return (1..254).map { base + it }
    }

    private fun subnetBroadcasts(): List<InetAddress> {
        val out = ArrayList<InetAddress>()
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().forEach { nif ->
                if (!nif.isUp || nif.isLoopback) return@forEach
                runCatching { nif.interfaceAddresses }.getOrNull()?.forEach { ia ->
                    val b = ia.broadcast
                    if (b is Inet4Address) out.add(b)
                }
            }
        }
        return out
    }

    /** 本机默认网关：连热点时这就是「开热点那台」的地址，比手填靠谱 */
    private fun gatewayIp(): String? {
        val c = ctx ?: return null
        return runCatching {
            val wm = c.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val g = wm.dhcpInfo.gateway
            if (g == 0) null
            else String.format(
                "%d.%d.%d.%d",
                g and 0xff, (g shr 8) and 0xff, (g shr 16) and 0xff, (g shr 24) and 0xff
            )
        }.getOrNull()
    }

    /** 兜底候选：网关 + 各家热点的固定地址 + 手动填的 */
    private fun hintHosts(): List<String> {
        val out = LinkedHashSet<String>()
        gatewayIp()?.let { out.add(it) }
        out.addAll(listOf("192.168.43.1", "172.20.10.1", "192.168.42.1", "192.168.137.1", "10.42.0.1"))
        out.addAll(manualList())
        return out.toList()
    }

    private fun knownList(): List<String> =
        (ctx?.let { Prefs.lanKnown(it) } ?: emptyList())
            .filter { it.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")) }

    private fun remember(ip: String) {
        if (ip.isBlank()) return
        ctx?.let { Prefs.addLanKnown(it, ip) }
    }

    private fun manualList(): List<String> =
        (ctx?.let { Prefs.lanPeer(it) } ?: "")
            .split(",", " ", ";")
            .map { it.trim() }
            .filter { it.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")) }

    // ---------------- 客户端 ----------------

    /** 这次往对方发的起点：0 表示整库 */
    private fun clientSince(c: Context, st: Store, forceFull: Boolean): Long {
        val mark = Prefs.syncMark(c)
        val now = System.currentTimeMillis()
        val empty = runCatching { st.maxUpdatedMs() <= 0L }.getOrDefault(false)
        val needFull = forceFull || mark <= 0L || empty || now - Prefs.lastFullSync(c) > FULL_GAP
        fullThisRound = needFull
        return if (needFull) 0L else (mark - SYNC_SLACK).coerceAtLeast(0L)
    }

    /** 服务端这次回给对方的内容起点 */
    private fun serverSince(prefsCtx: Context, st: Store): Long {
        val mark = Prefs.syncMark(prefsCtx)
        return if (mark <= 0L) 0L else (mark - SYNC_SLACK).coerceAtLeast(0L)
    }

    private var fullThisRound = false

    private fun doSync(forceFull: Boolean, wakePeer: Boolean = true, cb: ((Boolean, String) -> Unit)? = null) {
        val c = ctx
        val st = store
        if (c == null || st == null) {
            cb?.invoke(false, "同步服务未就绪")
            return
        }
        val since = clientSince(c, st, forceFull)
        val mine = if (since <= 0L) st.exportJsonString() else st.syncJsonSince(since)
        val targets = LinkedHashSet<String>()
        synchronized(peers) { targets.addAll(peers.keys) }
        // 本机有改动：直接向最近通信过的对方发同步请求，TCP 连接会把息屏休眠的对方唤醒
        if (wakePeer) {
            knownList().forEach { if (it !in targets) targets.add(it) }
        }
        // 网关/热点地址/已知地址快速探一下，通了才算
        val extra = hintHosts().filter { it !in targets }
        if (extra.isNotEmpty()) {
            val ex = Executors.newFixedThreadPool(4)
            val okList = Collections.synchronizedList(ArrayList<String>())
            val fs = extra.mapNotNull { ip -> runCatching { ex.submit { if (probe(ip)) okList.add(ip) } }.getOrNull() }
            fs.forEach { runCatching { it.get(2, TimeUnit.SECONDS) } }
            ex.shutdownNow()
            if (okList.isNotEmpty()) {
                val now = System.currentTimeMillis()
                synchronized(peers) { okList.forEach { peers[it] = now } }
                targets.addAll(okList)
            }
        }
        if (targets.isEmpty()) {
            val msg: String
            if (wakePeer) {
                msg = "正在本网段里找对方…"
                emit(msg)
                scanNow()
            } else {
                msg = "未发现对方"
                emit(msg)
            }
            cb?.invoke(false, msg)
            return
        }
        var ok = 0
        var versionFail = 0
        var lastBlock = ""
        for (ip in targets) {
            var conn: HttpURLConnection? = null
            try {
                // 先握手看版本：对方太旧或太新都直接拦住，连数据都不发过去
                val peer = fetchPeerMeta(c, ip)
                val compat = SyncCompat.check(peer)
                if (!compat.ok) {
                    versionFail++
                    lastBlock = compat.message
                    // 本机版本落后：若对方支持版本同步，直接从对方取新版安装包
                    if (compat.needUpdate == "self" && peer.features.contains(ApkUpdater.FEATURE) &&
                        peer.appVersion.isNotBlank() && ApkUpdater.compareVersion(peer.appVersion, SyncCompat.APP_VERSION) > 0
                    ) {
                        emit("对方版本 v${peer.appVersion} 较新，正在获取安装包…")
                        val got = ApkUpdater.fetch(c, ip, peer.appVersion)
                        if (got.ok) {
                            lastBlock = "已获取新版 v${got.version}，安装后即可继续同步"
                            main.post { ApkUpdater.promptInstall(c) }
                        } else {
                            lastBlock = compat.message + "（" + got.message + "）"
                        }
                    }
                    continue
                }
                conn = (URL("http://$ip:$HTTP_PORT/sync").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 5_000
                    readTimeout = 12_000
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("X-Yiri-Code", Prefs.pairCode(c))
                    // 告诉对方「我这边缺哪些」：0 = 我什么都没有，给我整库
                    setRequestProperty("X-Yiri-Since", since.toString())
                    setRequestProperty("X-Yiri-App-Version", SyncCompat.APP_VERSION)
                    setRequestProperty("X-Yiri-Sync-Version", SyncCompat.PROTOCOL_VERSION.toString())
                    setRequestProperty("X-Yiri-Sync-Min", SyncCompat.MIN_PEER_VERSION.toString())
                    setRequestProperty("X-Yiri-Sync-Features", SyncCompat.FEATURES.joinToString(","))
                    setRequestProperty("X-Yiri-Sync-Requires", SyncCompat.REQUIRES.joinToString(","))
                    setRequestProperty("X-Yiri-Device-Name", java.net.URLEncoder.encode(Prefs.deviceName(c), "UTF-8"))
                    setRequestProperty("X-Yiri-Device-Tag", Prefs.deviceTag(c))
                }
                conn.outputStream.use { it.write(mine.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code == 200) {
                    val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val err = SyncCompat.errorMessageOf(text)
                    if (err != null) {
                        versionFail++
                        lastBlock = err
                        continue
                    }
                    if (text.isNotBlank() && text.trimStart().startsWith("{")) {
                        val r = st.mergeJson(text)
                        ok++
                        // 元信息合并完，缺的笔记附件向这台要
                        runCatching { pullNoteFiles(st, ip, c) }
                        runCatching { ApkUpdater.onForeground(c) }
                        remember(ip)
                        lastSync = System.currentTimeMillis()
                        Prefs.setLastSyncAt(c, lastSync)
                        // 水位推进到「本机当前最新」：下次只传这之后改过的行
                        Prefs.setSyncMark(c, st.maxUpdatedMs())
                        if (fullThisRound) Prefs.setLastFullSync(c, lastSync)
                        val nm = peer.deviceName.trim().ifBlank { "局域网设备（$ip）" }
                        val did = "dev:" + peer.deviceTag.ifBlank { "wifi:" + ip }
                        SyncDevices.touch(c, did, nm, "WiFi", lastSync, "已同步")
                        main.post { onMerged?.invoke(r) }
                    }
                } else if (code == 409 || code == 426) {
                    val text = runCatching {
                        conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                    }.getOrDefault("")
                    versionFail++
                    lastBlock = SyncCompat.errorMessageOf(text) ?: "版本不兼容，请先更新后再同步"
                }
            } catch (e: SyncCompat.VersionBlockedException) {
                versionFail++
                lastBlock = e.message ?: "版本不兼容，请先更新后再同步"
            } catch (e: java.net.SocketTimeoutException) {
                // 这一台不通就跳过
            } catch (e: Exception) {
                // 这一台不通就跳过
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
        if (versionFail > 0 && lastBlock.isNotBlank()) {
            lastCompatMsg = lastBlock
            emit(lastBlock)
            main.post { onBlocked?.invoke(lastBlock) }
            if (ok == 0) {
                cb?.invoke(false, lastBlock)
                return
            }
            val msg = "已同步（$ok 台）；另有 $versionFail 台版本不兼容，需先更新后才能同步"
            emit(msg)
            cb?.invoke(true, msg)
        } else if (ok > 0) {
            lastCompatMsg = null
            val msg = "已同步（$ok 台）"
            emit(msg)
            cb?.invoke(true, msg)
        } else {
            val msg = when {
                targets.isNotEmpty() -> "找到 " + targets.size + " 台但连不上，检查是否同一网络"
                else -> "还没发现对方"
            }
            emit(msg)
            cb?.invoke(false, msg)
        }
    }

    /** 握手：GET /version 取对方的版本与同步能力；老版本没有该端点（404）按旧协议 1 处理 */
    private fun fetchPeerMeta(c: Context, ip: String): SyncCompat.PeerMeta {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("http://$ip:$HTTP_PORT/version").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3_000
                readTimeout = 3_000
                setRequestProperty("X-Yiri-Code", Prefs.pairCode(c))
            }
            val sc = conn.responseCode
            if (sc == 404) return SyncCompat.PeerMeta(legacy = true)
            if (sc == 403) throw SecurityException("配对码不一致")
            if (sc != 200) throw java.io.IOException("version http $sc")
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(text)
            return SyncCompat.metaFromJson(root)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /**
     * 笔记附件的二进制不在同步 JSON 里：合并完元信息后，按「本机缺哪些」逐台去对方 /file 端点取。
     * 一轮最多取 20 个，剩下的下一次同步继续（大文件也不至于把一次同步拖死）。
     */
    private fun pullNoteFiles(st: Store, ip: String, c: Context) {
        val missing = runCatching { st.missingNoteFiles() }.getOrDefault(emptyList())
        var got = 0
        for (u in missing) {
            var conn: HttpURLConnection? = null
            try {
                val url = "http://$ip:$HTTP_PORT/file?u=" + java.net.URLEncoder.encode(u, "UTF-8")
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3_000
                    readTimeout = 30_000
                    setRequestProperty("X-Yiri-Code", Prefs.pairCode(c))
                }
                if (conn.responseCode == 200) {
                    val bytes = conn.inputStream.use { it.readBytes() }
                    if (bytes.isNotEmpty() && st.saveIncomingNoteFile(u, bytes)) got++
                }
            } catch (_: Exception) {
                // 这一个取不到就跳过，下一轮再试
            } finally {
                runCatching { conn?.disconnect() }
            }
            if (got >= 20) break
        }
        if (got > 0) emit("已取回 $got 个笔记附件")

        // 日记图片：同样按缺失清单取密文文件
        val missingDiary = runCatching { st.missingDiaryMedia() }.getOrDefault(emptyList())
        var gotDiary = 0
        for (u in missingDiary) {
            var conn: HttpURLConnection? = null
            try {
                val url = "http://$ip:$HTTP_PORT/file?u=" + java.net.URLEncoder.encode(u, "UTF-8")
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3_000
                    readTimeout = 30_000
                    setRequestProperty("X-Yiri-Code", Prefs.pairCode(c))
                }
                if (conn.responseCode == 200) {
                    val bytes = conn.inputStream.use { it.readBytes() }
                    if (bytes.isNotEmpty() && st.saveIncomingDiaryMedia(u, bytes)) gotDiary++
                }
            } catch (_: Exception) {
                // 这一个取不到就跳过，下一轮再试
            } finally {
                runCatching { conn?.disconnect() }
            }
            if (gotDiary >= 20) break
        }
        if (gotDiary > 0) emit("已取回 $gotDiary 张日记图片")
    }

    private fun emit(s: String) {
        android.util.Log.d("yiri", "SYNC: " + s)
        main.post { onStatus?.invoke(s) }
    }
}
