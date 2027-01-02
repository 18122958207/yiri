package com.yiri.days

import org.json.JSONArray
import org.json.JSONObject

/**
 * 同步版本 / 能力鉴别。
 *
 * 目的：版本更新后，如果新功能改变了同步数据结构、或新版本依赖对方还不认识的数据，
 * 在真正合并之前就拦住，避免两端互相覆盖或把数据弄乱。
 *
 * 规则：
 *  - sync_version：本机当前使用的同步协议版本。结构有不兼容变化时 +1。
 *  - sync_min：本机最低能正常同步的对方协议版本。低于它 → 对方需先更新。
 *  - sync_requires：本机要求对方必须也支持的「功能标记」。对方没有 → 对方需先更新。
 *  - 对方 sync_min 高于本机 sync_version，或对方 requires 里有本机没有的功能 → 本机需先更新。
 *  - 旧版本（3.29.0 之前）导出里没有这些字段，按「协议 1、无额外功能」对待；
 *    只有等到以后真的出现不兼容改动时，才把 sync_min / requires 提高，从而阻止旧版继续同步。
 */
object SyncCompat {
    const val PROTOCOL_VERSION = 1
    const val MIN_PEER_VERSION = 1
    const val APP_VERSION = BuildConfig.VERSION_NAME

    /** 本机已支持的同步能力；以后新增会改变数据含义的功能时在这里登记，并按需放进 REQUIRES */
    val FEATURES = listOf("base", "app_usage", "note_files", "tombstones", "diary_encrypted", "diary_password_sync", "diary_media", "apk_update")

    /** 本机要求对方也必须具备的能力（新功能影响同步时加到这里） */
    val REQUIRES = listOf("diary_encrypted", "diary_password_sync", "diary_media")

    data class PeerMeta(
        val appVersion: String = "",
        val syncVersion: Int = 1,
        val syncMin: Int = 1,
        val features: Set<String> = emptySet(),
        val requires: Set<String> = emptySet(),
        val deviceName: String = "",
        val deviceTag: String = "",
        val legacy: Boolean = true
    )

    data class Result(
        val ok: Boolean,
        val message: String = "",
        val needUpdate: String = "" // self / other / ""
    )

    class VersionBlockedException(message: String) : Exception(message)

    fun localMeta(deviceName: String = "", deviceTag: String = ""): PeerMeta = PeerMeta(
        appVersion = APP_VERSION,
        syncVersion = PROTOCOL_VERSION,
        syncMin = MIN_PEER_VERSION,
        features = FEATURES.toSet(),
        requires = REQUIRES.toSet(),
        deviceName = deviceName,
        deviceTag = deviceTag,
        legacy = false
    )

    fun localMetaJson(deviceName: String = "", deviceTag: String = ""): JSONObject = JSONObject().apply {
        put("app", "一日")
        put("app_version", APP_VERSION)
        put("sync_version", PROTOCOL_VERSION)
        put("sync_min", MIN_PEER_VERSION)
        put("sync_features", JSONArray(FEATURES))
        put("sync_requires", JSONArray(REQUIRES))
        put("device_name", deviceName)
        put("device_tag", deviceTag)
        put("schema", Db.VERSION)
    }

    fun applyMeta(root: JSONObject, deviceName: String = "", deviceTag: String = "") {
        root.put("app_version", APP_VERSION)
        root.put("sync_version", PROTOCOL_VERSION)
        root.put("sync_min", MIN_PEER_VERSION)
        root.put("sync_features", JSONArray(FEATURES))
        root.put("sync_requires", JSONArray(REQUIRES))
        root.put("device_name", deviceName)
        root.put("device_tag", deviceTag)
    }

    private fun setFromJsonArray(a: JSONArray?): Set<String> {
        if (a == null) return emptySet()
        val out = LinkedHashSet<String>()
        for (i in 0 until a.length()) {
            val s = a.optString(i, "").trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    /** 从同步 JSON 顶层读取对方版本信息；老版本缺少字段时按协议 1 处理 */
    fun metaFromJson(root: JSONObject): PeerMeta {
        val hasAny = root.has("sync_version") || root.has("sync_min") ||
            root.has("sync_features") || root.has("sync_requires") || root.has("app_version")
        return PeerMeta(
            appVersion = root.optString("app_version", ""),
            syncVersion = if (root.has("sync_version")) root.optInt("sync_version", 1) else 1,
            syncMin = if (root.has("sync_min")) root.optInt("sync_min", 1) else 1,
            features = setFromJsonArray(root.optJSONArray("sync_features")),
            requires = setFromJsonArray(root.optJSONArray("sync_requires")),
            deviceName = root.optString("device_name", ""),
            deviceTag = root.optString("device_tag", ""),
            legacy = !hasAny
        )
    }

    /** 从 HTTP 请求头读取对方版本信息；老客户端没有这些头时返回旧版元信息 */
    fun metaFromHeaders(headers: Map<String, String>): PeerMeta {
        val hasAny = headers.containsKey("x-yiri-sync-version") || headers.containsKey("x-yiri-sync-min") ||
            headers.containsKey("x-yiri-sync-features") || headers.containsKey("x-yiri-sync-requires") ||
            headers.containsKey("x-yiri-app-version") || headers.containsKey("x-yiri-device-name") ||
            headers.containsKey("x-yiri-device-tag")
        if (!hasAny) return PeerMeta(legacy = true)
        fun csv(s: String?): Set<String> = (s ?: "").split(',', ' ', ';')
            .map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        return PeerMeta(
            appVersion = headers["x-yiri-app-version"] ?: "",
            syncVersion = headers["x-yiri-sync-version"]?.trim()?.toIntOrNull() ?: 1,
            syncMin = headers["x-yiri-sync-min"]?.trim()?.toIntOrNull() ?: 1,
            features = csv(headers["x-yiri-sync-features"]),
            requires = csv(headers["x-yiri-sync-requires"]),
            deviceName = runCatching {
                java.net.URLDecoder.decode(headers["x-yiri-device-name"] ?: "", "UTF-8")
            }.getOrDefault(headers["x-yiri-device-name"] ?: ""),
            deviceTag = headers["x-yiri-device-tag"] ?: "",
            legacy = false
        )
    }

    private fun peerLabel(meta: PeerMeta): String =
        if (meta.appVersion.isNotBlank()) "v${meta.appVersion}" else "旧版本（3.29.0 之前）"

    fun check(peer: PeerMeta): Result {
        val me = localMeta()
        // 对方太旧：对方协议版本低于本机要求的最低版本
        if (peer.syncVersion < MIN_PEER_VERSION || peer.syncMin < MIN_PEER_VERSION) {
            val msg = "版本不兼容：对方${peerLabel(peer)}较旧，本机 v$APP_VERSION 的新同步功能需要对方更新后才能同步。请先更新对方的一日 App，再重新同步。"
            return Result(false, msg, "other")
        }
        // 对方太新：本机看不懂对方的最低要求
        if (peer.syncMin > PROTOCOL_VERSION) {
            val msg = "版本不兼容：对方${peerLabel(peer)}较新，包含本机还不支持的同步功能，不能同步以免数据混乱。请先更新本机的一日 App 到最新版，再重新同步。"
            return Result(false, msg, "self")
        }
        // 对方要求的能力本机没有 → 本机更新
        val missingByMe = peer.requires - me.features
        if (missingByMe.isNotEmpty()) {
            val msg = "版本不兼容：对方${peerLabel(peer)}使用的新同步功能（${missingByMe.joinToString("、")}）本机还不支持，不能同步。请先更新本机的一日 App 到最新版，再重新同步。"
            return Result(false, msg, "self")
        }
        // 本机要求的能力对方没有 → 对方更新
        val missingByPeer = me.requires - peer.features
        if (missingByPeer.isNotEmpty()) {
            val msg = "版本不兼容：本机 v$APP_VERSION 的同步功能需要对方${peerLabel(peer)}也支持（${missingByPeer.joinToString("、")}），对方版本过旧，不能同步。请先更新对方的一日 App，再重新同步。"
            return Result(false, msg, "other")
        }
        return Result(true)
    }

    fun checkJson(root: JSONObject): Result = check(metaFromJson(root))

    fun checkText(text: String): Result {
        if (text.isBlank() || !text.trimStart().startsWith("{")) return check(PeerMeta(legacy = true))
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return check(PeerMeta(legacy = true))
        return check(metaFromJson(root))
    }

    fun errorJson(res: Result): String = JSONObject().apply {
        put("app", "一日")
        put("sync_error", "update_required")
        put("message", res.message)
        // 给收到错误的另一端看：不区分「本机/对方」，避免提示方向反了
        put("recipient_message", "版本不兼容：双方的一日 App 版本不一致，不能同步以免数据混乱。请先把两台设备都更新到最新版后再同步。")
        put("need_update", res.needUpdate)
        put("local_app_version", APP_VERSION)
        put("local_sync_version", PROTOCOL_VERSION)
    }.toString()

    /** 如果对方返回的是版本不兼容错误，返回错误消息；否则 null */
    fun errorMessageOf(text: String): String? {
        if (text.isBlank() || !text.trimStart().startsWith("{")) return null
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (root.optString("sync_error", "").isBlank()) return null
        return root.optString("recipient_message", "").ifBlank {
            root.optString("message", "").ifBlank { "版本不兼容，请先更新后再同步" }
        }
    }
}
