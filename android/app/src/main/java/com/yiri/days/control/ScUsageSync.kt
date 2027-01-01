package com.yiri.days.control

import android.content.Context
import android.os.Build
import com.yiri.days.Prefs
import com.yiri.days.Store

/**
 * 把屏幕控制记录下来的应用使用区间写到「一日」数据库的 app_usage 表，
 * 跟着「一日」的局域网同步一起传给另一台设备；时间轴按设备着色显示。
 * 写库有节流（约 12 秒一次），只更新有变化的那一段，不会每秒写盘。
 */
object ScUsageSync {

    private var lastFlush = 0L
    @Volatile private var busy = false
    /** 已经写过的区间：key|pkg|start -> end，没变的不再重复写库 */
    private val sent = HashMap<String, Long>()
    private val labels = HashMap<String, String>()

    fun deviceName(): String = runCatching {
        Build.MODEL?.trim()?.takeIf { it.isNotEmpty() } ?: "设备"
    }.getOrDefault("设备")

    private fun labelOf(ctx: Context, pkg: String): String = labels.getOrPut(pkg) {
        runCatching { ScApps.label(ctx, pkg) }.getOrDefault(pkg)
    }

    /** 节流刷新：ScGuard 每秒调用，约 45 秒才真正落库一次；写库放到后台线程，不卡主线程 */
    fun tick(ctx: Context, now: Long = System.currentTimeMillis()) {
        if (now - lastFlush < 45_000L && now >= lastFlush) return
        if (busy) return
        lastFlush = now
        busy = true
        val app = ctx.applicationContext
        // 在主线程先拷一份区间快照，后台线程只写库，不碰 ScUsage 的内存缓存
        val keys = arrayOf(ScTime.dayKey(now), ScTime.dayKey(now - ScTime.DAY)).distinct()
        val snap = keys.map { key -> key to ScUsage.segments(key) }
        Thread {
            try {
                flushInternal(app, now, snap)
            } catch (e: Exception) {
            } finally {
                busy = false
            }
        }.start()
    }

    fun flushNow(ctx: Context, now: Long = System.currentTimeMillis()) {
        lastFlush = now
        runCatching {
            val keys = arrayOf(ScTime.dayKey(now), ScTime.dayKey(now - ScTime.DAY)).distinct()
            flushInternal(ctx.applicationContext, now, keys.map { key -> key to ScUsage.segments(key) })
        }
    }

    private fun flushInternal(ctx: Context, now: Long, snap: List<Pair<String, List<ScUsage.Seg>>>) {
        val dev = Prefs.deviceTag(ctx)
        val dn = deviceName()
        val store = Store.of(ctx)
        // 只同步今天和昨天（历史记录早就写过了；进程重启后最多补两天）
        snap.forEach { (key, segs) ->
            segs.forEach { seg ->
                if (seg.end > seg.start) {
                    val u = "$key|${seg.pkg}|${seg.start}"
                    if (sent[u] == seg.end) return@forEach
                    val ok = store.upsertAppUsage(
                        dev, dn, key, seg.pkg, labelOf(ctx, seg.pkg),
                        seg.start, seg.end, now
                    )
                    sent[u] = seg.end
                }
            }
        }
    }

    /**
     * 今天所有设备（或仅本机）合计使用秒数：把各设备区间按起点合并后累加。
     * shared=false 时只算本机。
     */
    fun totalSec(ctx: Context, day: String, shared: Boolean): Long {
        val dev = Prefs.deviceTag(ctx)
        val store = Store.of(ctx)
        val spans = HashMap<String, LongArray>()   // uuid -> [start, end]
        store.appUsageForDay(day).forEach { r ->
            if (!shared && r.device != dev) return@forEach
            spans[r.uuid] = longArrayOf(r.startMs, r.endMs)
        }
        // 本机今天实时区间也并进来（还没落库的部分）
        if (day == ScTime.today()) {
            ScUsage.segments(day).forEach { seg ->
                val uuid = java.util.UUID.nameUUIDFromBytes(
                    "$dev|$day|${seg.pkg}|${seg.start}".toByteArray()
                ).toString()
                val old = spans[uuid]
                if (old == null) spans[uuid] = longArrayOf(seg.start, seg.end)
                else old[1] = maxOf(old[1], seg.end)
            }
        }
        return spans.values.sumOf { ((it[1] - it[0]) / 1000L).coerceAtLeast(0L) }
    }

    /** 每台设备今天合计使用秒数 + 设备名（全设备共用时用来列设备明细） */
    fun deviceTotals(ctx: Context, day: String, shared: Boolean): List<Triple<String, String, Long>> {
        val dev = Prefs.deviceTag(ctx)
        val store = Store.of(ctx)
        data class Span(val device: String, val name: String, val start: Long, var end: Long)
        val spans = HashMap<String, Span>()
        store.appUsageForDay(day).forEach { r ->
            if (!shared && r.device != dev) return@forEach
            val old = spans[r.uuid]
            if (old == null) spans[r.uuid] = Span(r.device, r.deviceName.ifBlank { "设备" }, r.startMs, r.endMs)
            else if (r.endMs > old.end) old.end = r.endMs
        }
        val dn = deviceName()
        if (day == ScTime.today()) {
            ScUsage.segments(day).forEach { seg ->
                val uuid = java.util.UUID.nameUUIDFromBytes(
                    "$dev|$day|${seg.pkg}|${seg.start}".toByteArray()
                ).toString()
                val old = spans[uuid]
                if (old == null) spans[uuid] = Span(dev, dn, seg.start, seg.end)
                else if (seg.end > old.end) old.end = seg.end
            }
        }
        val byDev = HashMap<String, Pair<String, Long>>()
        spans.values.forEach { sp ->
            val cur = byDev[sp.device]
            val add = ((sp.end - sp.start) / 1000L).coerceAtLeast(0L)
            byDev[sp.device] = Pair(sp.name, (cur?.second ?: 0L) + add)
        }
        return byDev.entries.map { Triple(it.key, it.value.first, it.value.second) }
            .sortedByDescending { it.third }
    }

    /** 设备固定配色（时间轴色带 / 使用页设备明细共用） */
    fun colorOf(device: String): Int {
        val palette = intArrayOf(
            0xFF3B82F6.toInt(), 0xFFF97316.toInt(), 0xFF10B981.toInt(), 0xFF8B5CF6.toInt(),
            0xFFEF4444.toInt(), 0xFF14B8A6.toInt(), 0xFFEAB308.toInt(), 0xFFEC4899.toInt()
        )
        return palette[((device.hashCode() and 0x7fffffff) % palette.size)]
    }

    /** 今天有使用记录的设备数 */
    fun deviceCount(ctx: Context, day: String, shared: Boolean): Int {
        val dev = Prefs.deviceTag(ctx)
        val set = HashSet<String>()
        Store.of(ctx).appUsageForDay(day).forEach { r ->
            if (shared || r.device == dev) set.add(r.device)
        }
        if (day == ScTime.today() && ScUsage.totalSec(day) > 0) set.add(dev)
        return set.size
    }
}
