package com.yiri.days.control

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * 使用情况仓库：按天 / 小时 / 应用 / 打开次数统计，另存「使用区间」给时间轴用。
 * 区间由 ScGuard 每秒采样维护：同一个应用连续使用合并成一段，切换应用或中断超过 5 秒就另起一段。
 */
object ScUsage {

    data class Seg(val pkg: String, val start: Long, val end: Long)

    private const val GAP = 5000L
    private const val MAX_SEG = 1500

    private lateinit var prefs: SharedPreferences
    private val days = HashMap<String, MutableMap<String, Long>>()
    private val hours = HashMap<String, MutableMap<Int, Long>>()
    private val opens = HashMap<String, MutableMap<String, Int>>()
    private val segs = HashMap<String, MutableList<Seg>>()
    private var dirty = false
    private var lastFlush = 0L

    fun init(ctx: Context) {
        init(ctx, false)
    }

    fun init(ctx: Context, force: Boolean) {
        if (::prefs.isInitialized && !force) return
        prefs = ctx.applicationContext.getSharedPreferences("usage", Context.MODE_PRIVATE)
        // 重新绑定存储时清掉内存缓存，避免读到上一个实例的数据
        days.clear()
        hours.clear()
        opens.clear()
        segs.clear()
        dirty = false
    }

    private fun dayMap(key: String): MutableMap<String, Long> = days.getOrPut(key) {
        val map = HashMap<String, Long>()
        val raw = prefs.getString("d_$key", null)
        if (!raw.isNullOrEmpty()) {
            try {
                val o = JSONObject(raw)
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = o.optLong(k, 0)
                }
            } catch (e: Exception) {
            }
        }
        map
    }

    private fun hourMap(key: String): MutableMap<Int, Long> = hours.getOrPut(key) {
        val map = HashMap<Int, Long>()
        val raw = prefs.getString("h_$key", null)
        if (!raw.isNullOrEmpty()) {
            try {
                val o = JSONObject(raw)
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k.toIntOrNull() ?: -1] = o.optLong(k, 0)
                }
            } catch (e: Exception) {
            }
        }
        map
    }

    private fun openMap(key: String): MutableMap<String, Int> = opens.getOrPut(key) {
        val map = HashMap<String, Int>()
        val raw = prefs.getString("o_$key", null)
        if (!raw.isNullOrEmpty()) {
            try {
                val o = JSONObject(raw)
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = o.optInt(k, 0)
                }
            } catch (e: Exception) {
            }
        }
        map
    }

    private fun segList(key: String): MutableList<Seg> = segs.getOrPut(key) {
        val list = ArrayList<Seg>()
        val raw = prefs.getString("s_$key", null)
        if (!raw.isNullOrEmpty()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val a = arr.optJSONArray(i) ?: continue
                    val pkg = a.optString(0, "")
                    if (pkg.isEmpty()) continue
                    list.add(Seg(pkg, a.optLong(1, 0), a.optLong(2, 0)))
                }
            } catch (e: Exception) {
            }
        }
        list
    }

    fun add(pkg: String, sec: Long, now: Long = System.currentTimeMillis()) {
        if (pkg.isEmpty() || sec <= 0) return
        val key = ScTime.dayKey(now)
        val map = dayMap(key)
        map[pkg] = (map[pkg] ?: 0L) + sec
        val hm = hourMap(key)
        val h = ScTime.hour(now)
        hm[h] = (hm[h] ?: 0L) + sec
        dirty = true
        if (System.currentTimeMillis() - lastFlush > 8000) flush()
    }

    fun addOpen(pkg: String, now: Long = System.currentTimeMillis()) {
        if (pkg.isEmpty()) return
        val map = openMap(ScTime.dayKey(now))
        map[pkg] = (map[pkg] ?: 0) + 1
        dirty = true
    }

    /** 每秒采样：把当前前台应用写成时间轴区间。 */
    fun track(pkg: String, now: Long = System.currentTimeMillis()) {
        if (pkg.isEmpty()) return
        val list = segList(ScTime.dayKey(now))
        val last = list.lastOrNull()
        if (last != null && last.pkg == pkg && now - last.end <= GAP) {
            list[list.size - 1] = last.copy(end = now)
        } else {
            list.add(Seg(pkg, now, now))
        }
        while (list.size > MAX_SEG) list.removeAt(0)
        dirty = true
    }

    fun flush() {
        if (!dirty) return
        val e = prefs.edit()
        days.forEach { (k, v) ->
            val o = JSONObject()
            v.forEach { (pkg, sec) -> o.put(pkg, sec) }
            e.putString("d_$k", o.toString())
        }
        hours.forEach { (k, v) ->
            val o = JSONObject()
            v.forEach { (h, sec) -> o.put(h.toString(), sec) }
            e.putString("h_$k", o.toString())
        }
        opens.forEach { (k, v) ->
            val o = JSONObject()
            v.forEach { (pkg, c) -> o.put(pkg, c) }
            e.putString("o_$k", o.toString())
        }
        segs.forEach { (k, v) ->
            val arr = JSONArray()
            v.forEach { s ->
                arr.put(JSONArray().apply {
                    put(s.pkg); put(s.start); put(s.end)
                })
            }
            e.putString("s_$k", arr.toString())
        }
        e.apply()
        dirty = false
        lastFlush = System.currentTimeMillis()
    }

    fun appSec(pkg: String, key: String = ScTime.today()): Long = dayMap(key)[pkg] ?: 0L

    fun totalSec(key: String = ScTime.today()): Long = dayMap(key).values.sum()

    fun openCount(pkg: String, key: String = ScTime.today()): Int = openMap(key)[pkg] ?: 0

    fun openTotal(key: String = ScTime.today()): Int = openMap(key).values.sum()

    fun ranking(key: String = ScTime.today(), limit: Int = 12): List<Pair<String, Long>> =
        dayMap(key).entries.filter { it.value >= 1 }
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key to it.value }

    fun hourly(key: String = ScTime.today()): List<Long> {
        val map = hourMap(key)
        return (0..23).map { map[it] ?: 0L }
    }

    fun segments(key: String = ScTime.today()): List<Seg> = segList(key).toList()

    /** 某个应用在一天里的使用区间 */
    fun segmentsOf(pkg: String, key: String = ScTime.today()): List<Seg> =
        segList(key).filter { it.pkg == pkg }

    /** 最近 n 天（含今天）：时间戳、秒数 */
    fun recentDays(n: Int): List<Pair<Long, Long>> {
        val today = ScTime.dayStart(System.currentTimeMillis())
        return (n - 1 downTo 0).map { i ->
            val ts = today - i * ScTime.DAY
            ts to totalSec(ScTime.dayKey(ts))
        }
    }

    /** 已落盘的所有日期 key（同步到 app_usage 表时用） */
    fun dayKeys(): Set<String> {
        val out = LinkedHashSet<String>()
        out.addAll(days.keys)
        out.addAll(segs.keys)
        if (::prefs.isInitialized) {
            prefs.all.keys.forEach { k -> if (k.startsWith("s_")) out.add(k.removePrefix("s_")) }
        }
        return out
    }

    fun clear() {
        days.clear()
        hours.clear()
        opens.clear()
        segs.clear()
        prefs.edit().clear().apply()
        dirty = false
    }
}
