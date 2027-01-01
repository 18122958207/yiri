package com.yiri.days

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 连接过的设备（我的设备）：用于设置页展示设备名、连接方式和上次连接时间。 */
data class SyncDevice(
    val id: String,
    val name: String,
    val kind: String,       // 蓝牙 / WiFi
    val lastAt: Long,       // 上次同步成功时间
    val lastMode: String = "",
    val detail: String = ""
)

object SyncDevices {
    private const val KEY = "sync_devices_v1"
    private const val MAX = 24

    private fun sp(c: Context) = c.getSharedPreferences("yiri_prefs", Context.MODE_PRIVATE)

    fun list(c: Context): List<SyncDevice> {
        val raw = sp(c).getString(KEY, "") ?: ""
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<SyncDevice>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "")
            if (id.isBlank()) continue
            out.add(
                SyncDevice(
                    id = id,
                    name = o.optString("name", "未知设备").ifBlank { "未知设备" },
                    kind = o.optString("kind", "蓝牙").ifBlank { "蓝牙" },
                    lastAt = o.optLong("last_at", 0L),
                    lastMode = o.optString("last_mode", ""),
                    detail = o.optString("detail", "")
                )
            )
        }
        return out.sortedByDescending { it.lastAt }
    }

    /** 同步成功 / 连接成功后记录设备；同 id 更新名字和上次连接时间 */
    fun touch(c: Context, id: String, name: String, kind: String, at: Long = System.currentTimeMillis(), detail: String = "") {
        if (id.isBlank()) return
        val cleanName = name.trim().ifBlank { if (kind == "WiFi") "局域网设备" else "蓝牙设备" }.take(32)
        val all = list(c).toMutableList()
        val old = all.firstOrNull { it.id == id }
        all.removeAll { it.id == id }
        val kinds = LinkedHashSet<String>()
        old?.kind?.split(" / ")?.forEach { if (it.isNotBlank()) kinds.add(it.trim()) }
        kinds.add(kind)
        val mergedKind = kinds.joinToString(" / ")
        val mergedName = when {
            old == null -> cleanName
            cleanName == "蓝牙设备" || cleanName.startsWith("局域网设备") -> old.name
            else -> cleanName
        }
        all.add(
            SyncDevice(
                id = id,
                name = mergedName,
                kind = mergedKind,
                lastAt = maxOf(at, old?.lastAt ?: 0L),
                lastMode = kind,
                detail = detail.ifBlank { old?.detail ?: "" }
            )
        )
        val trimmed = all.sortedByDescending { it.lastAt }.take(MAX)
        val arr = JSONArray()
        for (d in trimmed) {
            arr.put(JSONObject().apply {
                put("id", d.id)
                put("name", d.name)
                put("kind", d.kind)
                put("last_at", d.lastAt)
                put("last_mode", d.lastMode)
                put("detail", d.detail)
            })
        }
        sp(c).edit().putString(KEY, arr.toString()).apply()
    }

    fun remove(c: Context, id: String) {
        val all = list(c).filter { it.id != id }
        val arr = JSONArray()
        for (d in all) {
            arr.put(JSONObject().apply {
                put("id", d.id); put("name", d.name); put("kind", d.kind)
                put("last_at", d.lastAt); put("last_mode", d.lastMode); put("detail", d.detail)
            })
        }
        sp(c).edit().putString(KEY, arr.toString()).apply()
    }

    fun clear(c: Context) {
        sp(c).edit().remove(KEY).apply()
    }

    fun timeText(ms: Long): String =
        if (ms <= 0L) "还没连接过" else T.fmtDateOnly(ms) + " " + T.fmtTime(ms)
}
