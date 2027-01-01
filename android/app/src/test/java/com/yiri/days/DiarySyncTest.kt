package com.yiri.days

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** v3.37：日记同步只传 AES-GCM 密文，落库也是密文 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DiarySyncTest {

    @Test
    fun diaryEncryptedAtRestSyncMergeAndDelete() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = Store.of(ctx)
        store.writeRaw("DELETE FROM diary", emptyArray())
        store.writeRaw("DELETE FROM tombstones", emptyArray())
        DiaryCrypto.unlock("1234")
        val ds = DiaryStore(ctx)

        // 1) 新增：库里只有密文
        val id = ds.add("秘密标题ABC", "秘密正文XYZ")
        check(id > 0)
        val db = SQLiteDatabase.openDatabase(ctx.getDatabasePath("yiri.db").path, null, SQLiteDatabase.OPEN_READONLY)
        var enc = ""
        db.rawQuery("SELECT enc FROM diary WHERE _id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) enc = c.getString(0) ?: ""
        }
        db.close()
        check(enc.isNotBlank())
        check(!enc.contains("秘密标题ABC") && !enc.contains("秘密正文XYZ")) { "数据库里不应存明文" }

        // 2) 导出：只带密文，不出现明文
        val json = store.exportJsonString()
        val root = JSONObject(json)
        val diaries = root.optJSONArray("diaries")
        check(diaries != null && diaries.length() == 1) { "导出应包含日记密文" }
        val item = diaries!!.getJSONObject(0)
        check(item.optString("enc") == enc) { "同步应传同一份密文" }
        check(!json.contains("秘密标题ABC") && !json.contains("秘密正文XYZ")) { "同步 JSON 不应出现明文" }

        // 3) 另一台设备：清掉本地日记后合并，同一密码可解密，不同密码解不开
        store.writeRaw("DELETE FROM diary", emptyArray())
        DiaryCrypto.lock()
        val res = store.mergeJson(json)
        check(res.contains("新增 1 条")) { "另一台应新增日记密文：$res" }
        DiaryCrypto.unlock("1234")
        val okList = DiaryStore(ctx).list()
        check(okList.size == 1 && okList[0].readable && okList[0].title == "秘密标题ABC" && okList[0].content == "秘密正文XYZ") {
            "同一密码应能解密同步来的日记：$okList"
        }
        DiaryCrypto.unlock("9999")
        val badList = DiaryStore(ctx).list()
        check(badList.size == 1 && !badList[0].readable) { "不同密码不能解密：$badList" }

        // 4) 删除：写 diary 墓碑并通过同步删除另一台
        DiaryCrypto.unlock("1234")
        val delId = DiaryStore(ctx).list().first().id
        check(DiaryStore(ctx).delete(delId))
        val delRoot = JSONObject(store.exportJsonString())
        val tombs = delRoot.optJSONArray("tombstones")!!
        var found = false
        for (i in 0 until tombs.length()) {
            val t = tombs.getJSONObject(i)
            if (t.optString("kind") == "diary" && t.optLong("deleted_ms") > 0) found = true
        }
        check(found) { "删除日记应写入 diary 墓碑" }
        println("DIARY_ENC_AND_SYNC atRest=ok json=ok mergeDecrypt=ok wrongPwLocked=ok deleteTomb=ok")
    }

    @Test
    fun oldPeerWithoutDiaryEncryptionIsBlocked() {
        val old = SyncCompat.PeerMeta(
            appVersion = "3.36.0", syncVersion = 1, syncMin = 1,
            features = setOf("base", "app_usage", "note_files", "tombstones"),
            legacy = false
        )
        val r = SyncCompat.check(old)
        check(!r.ok && r.needUpdate == "other" && r.message.contains("更新对方")) { "旧版应提示更新对方：${r.message}" }
        val newer = SyncCompat.localMeta("小江的手机", "tag")
        check(SyncCompat.check(newer).ok) { "同版本应能通过" }
        println("DIARY_COMPAT blockedOld=ok")
    }
}
