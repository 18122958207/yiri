package com.yiri.days

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** v3.29.0：同步前先鉴别版本 / 能力；不兼容不合并，并给出「需先更新」提示。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SyncCompatTest {

    private fun export(store: Store): JSONObject {
        val baos = java.io.ByteArrayOutputStream()
        store.exportJsonSince(baos, 0)
        return JSONObject(baos.toString("UTF-8"))
    }

    @Test
    fun exportCarriesLocalSyncMeta() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = Store.of(ctx)
        store.writeRaw("DELETE FROM tasks", emptyArray())
        store.writeRaw("DELETE FROM records", emptyArray())
        store.addTask("版本检测测试任务", null, 1, null, 0)

        val root = export(store)
        check(root.optString("app_version") == BuildConfig.VERSION_NAME) { "app_version 应为 ${BuildConfig.VERSION_NAME}" }
        check(root.optInt("sync_version") == SyncCompat.PROTOCOL_VERSION)
        check(root.optInt("sync_min") == SyncCompat.MIN_PEER_VERSION)
        val features = root.optJSONArray("sync_features")
        check(features != null && features.length() > 0)
        val requires = root.optJSONArray("sync_requires")
        check(requires != null && requires.length() > 0)
        val reqList = (0 until requires.length()).map { requires.optString(it) }
        check(reqList.contains("diary_encrypted")) { "日记加密同步应要求对方也支持：$reqList" }
        check(reqList.contains("diary_password_sync")) { "日记密码同步应要求对方也支持：$reqList" }
        check(reqList.contains("diary_media")) { "日记图片同步应要求对方也支持：$reqList" }
        check(SyncCompat.checkJson(root).ok) { "本机导出的数据应能通过自己的校验" }
        println("SYNC_COMPAT local version=${BuildConfig.VERSION_NAME} sync=${SyncCompat.PROTOCOL_VERSION} features=$features")
    }

    @Test
    fun legacyPeerStillWorksAndFuturePeerIsBlockedBeforeMerge() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = Store.of(ctx)
        store.writeRaw("DELETE FROM tasks", emptyArray())
        store.writeRaw("DELETE FROM records", emptyArray())
        store.addTask("本机已有任务", null, 1, null, 0)

        // 1) 老版本（没有版本字段、不支持日记加密同步）应被拦住并要求更新对方
        val legacy = "{\"app\":\"一日\",\"schema\":18,\"tasks\":[]}"
        val legacyRes = SyncCompat.checkText(legacy)
        check(!legacyRes.ok && legacyRes.needUpdate == "other") { "旧版缺少日记加密能力应提示更新对方：${legacyRes.message}" }
        val oldWithAll = SyncCompat.PeerMeta(
            legacy = true, features = SyncCompat.FEATURES.toSet().minus("diary_encrypted")
        )
        check(!SyncCompat.check(oldWithAll).ok) { "不支持日记加密的旧版不能同步" }

        // 2) 对方更新，带本机不认识的新能力 → 拦住且不写库
        val future = export(store)
        future.put("app_version", "9.9.9")
        future.put("sync_version", 9)
        future.put("sync_min", 9)
        future.put("sync_requires", JSONArray(listOf("future_sync_feature")))
        future.put("tasks", JSONArray().put(JSONObject().apply {
            put("uuid", "future-only-task")
            put("title", "新版才有的任务")
            put("updated_ms", System.currentTimeMillis())
            put("rev", 1)
            put("rev_dev", "future-phone")
        }))
        val direct = SyncCompat.checkJson(future)
        check(!direct.ok) { "sync_min=9 应判为不兼容" }
        check(direct.needUpdate == "self") { "应提示更新本机，实际 ${direct.needUpdate}" }
        check(direct.message.contains("更新本机")) { "提示语应明确要求更新本机：${direct.message}" }
        val err = SyncCompat.errorJson(direct)
        val errMsg = SyncCompat.errorMessageOf(err)
        check(errMsg != null && errMsg.contains("更新") && errMsg.contains("不能同步")) { "收到对方错误时应明确提示不能同步、需先更新：$errMsg" }

        var thrown: SyncCompat.VersionBlockedException? = null
        try {
            store.mergeJson(future.toString())
        } catch (e: SyncCompat.VersionBlockedException) {
            thrown = e
        }
        check(thrown != null) { "mergeJson 遇到不兼容版本应抛出 VersionBlockedException" }
        check(store.allTasks().none { it.title == "新版才有的任务" }) { "不兼容时不应写入任何数据" }

        // 3) 对方太旧（低于最低协议版本）
        val old = SyncCompat.PeerMeta(appVersion = "2.0.0", syncVersion = 0, syncMin = 0, legacy = false)
        val oldRes = SyncCompat.check(old)
        check(!oldRes.ok && oldRes.needUpdate == "other") { "过旧版本应提示更新对方" }
        check(oldRes.message.contains("更新对方")) { "提示语应明确要求更新对方：${oldRes.message}" }

        // 4) 对方 requires 里有本机没有的能力
        val need = SyncCompat.PeerMeta(
            appVersion = "9.9.9", syncVersion = 1, syncMin = 1,
            features = setOf("base"), requires = setOf("future_sync_feature"), legacy = false
        )
        val needRes = SyncCompat.check(need)
        check(!needRes.ok && needRes.needUpdate == "self")
        println("SYNC_COMPAT blocked=${direct.message}")
    }
}
