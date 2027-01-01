package com.yiri.days

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** v3.38：日记同步只传 AES-GCM 密文；密码凭据随同步走，改密码后另一台自动跟随 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DiarySyncTest {

    private fun rawEnc(ctx: Context, id: Long): String {
        val db = SQLiteDatabase.openDatabase(ctx.getDatabasePath("yiri.db").path, null, SQLiteDatabase.OPEN_READONLY)
        var enc = ""
        db.rawQuery("SELECT enc FROM diary WHERE _id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) enc = c.getString(0) ?: ""
        }
        db.close()
        return enc
    }

    @Test
    fun diaryEncryptedSyncChangePasswordAndCredentialSync() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = Store.of(ctx)
        store.writeRaw("DELETE FROM diary", emptyArray())
        store.writeRaw("DELETE FROM tombstones", emptyArray())
        ctx.getSharedPreferences(DiaryLock.SP, 0).edit().clear().commit()
        DiaryLock.setPassword(ctx, "1234")
        DiaryCrypto.unlock("1234")
        val ds = DiaryStore(ctx)

        // 1) 新增：库里只有密文
        val id = ds.add("秘密标题ABC", "秘密正文XYZ")
        check(id > 0)
        val enc = rawEnc(ctx, id)
        check(enc.isNotBlank())
        check(!enc.contains("秘密标题ABC") && !enc.contains("秘密正文XYZ")) { "数据库里不应存明文" }

        // 2) 导出：只带密文与加盐密码凭据，不出现明文密码/正文
        val json = store.exportJsonString()
        val root = JSONObject(json)
        val diaries = root.optJSONArray("diaries")
        check(diaries != null && diaries.length() == 1) { "导出应包含日记密文" }
        val item = diaries!!.getJSONObject(0)
        check(item.optString("enc") == enc) { "同步应传同一份密文" }
        check(root.optJSONObject("diary_auth") != null) { "导出应带日记密码凭据" }
        check(!json.contains("秘密标题ABC") && !json.contains("秘密正文XYZ") && !json.contains("\"1234\"")) {
            "同步 JSON 不应出现明文"
        }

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

        // 4) 修改密码：旧密码失效、新密码可解、密文重新加密、导出凭据版本升级
        DiaryCrypto.unlock("1234")
        val verOld = DiaryLock.version(ctx)
        check(DiaryStore(ctx).changePassword("1234", "5678")) { "修改密码应成功" }
        check(!DiaryLock.verify(ctx, "1234")) { "旧密码应失效" }
        check(DiaryLock.verify(ctx, "5678")) { "新密码应生效" }
        check(DiaryLock.version(ctx) > verOld) { "密码凭据版本应递增" }
        val curId = DiaryStore(ctx).list().first().id
        val encNew = rawEnc(ctx, curId)
        check(encNew.isNotBlank() && encNew != enc) { "改密码后日记密文应重新加密" }
        val listNew = DiaryStore(ctx).list()
        check(listNew.size == 1 && listNew[0].readable && listNew[0].content == "秘密正文XYZ") { "新密码应能解密原有日记：$listNew" }
        DiaryCrypto.unlock("1234")
        check(DiaryStore(ctx).list().none { it.readable }) { "旧密钥不能再解开新密文" }

        DiaryCrypto.unlock("5678")
        val json2 = store.exportJsonString()
        val auth2 = JSONObject(json2).optJSONObject("diary_auth")!!
        check(auth2.optLong("ver") == DiaryLock.version(ctx)) { "导出应带新密码凭据" }
        check(!json2.contains("秘密标题ABC") && !json2.contains("\"5678\"")) { "新同步包不应出现明文" }

        // 5) 第二台设备：没有设过密码，同步后直接接管密码，不用再次设置
        ctx.getSharedPreferences(DiaryLock.SP, 0).edit().clear().commit()
        store.writeRaw("DELETE FROM diary", emptyArray())
        store.writeRaw("DELETE FROM tombstones", emptyArray())
        DiaryCrypto.lock()
        check(!DiaryLock.isSetUp(ctx)) { "模拟新设备初始未设置密码" }
        val res2 = store.mergeJson(json2)
        check(res2.contains("新增 1 条")) { "新设备应收到日记密文：$res2" }
        check(DiaryLock.isSetUp(ctx)) { "同步后应自动带上密码设置" }
        check(DiaryLock.verify(ctx, "5678") && !DiaryLock.verify(ctx, "1234")) { "同步后应直接用新密码" }
        DiaryCrypto.unlock("5678")
        val remoteList = DiaryStore(ctx).list()
        check(remoteList.size == 1 && remoteList[0].readable && remoteList[0].title == "秘密标题ABC") {
            "同步后无需再设置密码即可用原密码解密：$remoteList"
        }

        // 6) 旧同步包（旧密码凭据/旧密文）不能把新密码改回去
        val resOld = store.mergeJson(json)
        check(DiaryLock.verify(ctx, "5678") && !DiaryLock.verify(ctx, "1234")) { "旧同步包不能覆盖新密码：$resOld" }
        DiaryCrypto.unlock("5678")
        check(DiaryStore(ctx).list().single().content == "秘密正文XYZ") { "旧同步包不能覆盖新密文" }

        // 7) 日记图片：本地加密存盘、同步只带元信息与密文、另一台按缺失清单取回并解密
        DiaryCrypto.unlock("5678")
        val ds3 = DiaryStore(ctx)
        val rawImg = ByteArray(256) { i -> (i % 251).toByte() }
        val imgId = ds3.saveImageBytes(rawImg) ?: error("保存图片失败")
        val imgFile = DiaryStore.mediaFile(ctx, imgId)
        check(imgFile.exists() && imgFile.length() > rawImg.size) { "图片应加密写入文件" }
        val fileBytes = imgFile.readBytes()
        check(!fileBytes.copyOfRange(0, minOf(32, fileBytes.size)).contentEquals(rawImg.copyOfRange(0, minOf(32, rawImg.size)))) {
            "图片文件不应是明文"
        }
        check(ds3.decryptMedia(imgId)?.contentEquals(rawImg) == true) { "同一密钥应能解开图片" }
        val imgDiaryId = ds3.add("带图日记", "配图文字", listOf(imgId))
        check(imgDiaryId > 0)
        val jsonMedia = store.exportJsonString()
        check(jsonMedia.contains("\"diary_media\"") && jsonMedia.contains(imgId)) { "导出应带图片元信息" }
        check(!jsonMedia.contains("带图日记") && !jsonMedia.contains("配图文字")) { "图片日记正文仍应加密" }

        // 模拟另一台设备：清掉日记、图片元信息与本地密文文件，再合并并取回图片
        store.writeRaw("DELETE FROM diary", emptyArray())
        store.writeRaw("DELETE FROM diary_media", emptyArray())
        store.writeRaw("DELETE FROM tombstones", emptyArray())
        imgFile.delete()
        DiaryCrypto.lock()
        val resMedia = store.mergeJson(jsonMedia)
        check(resMedia.contains("新增")) { "另一台应收到带图日记：$resMedia" }
        check(store.missingDiaryMedia().contains(imgId)) { "缺图片密文文件时应进入待取清单" }
        check(store.saveIncomingDiaryMedia(imgId, fileBytes)) { "应能保存取回的图片密文" }
        DiaryCrypto.unlock("5678")
        check(DiaryStore(ctx).decryptMedia(imgId)?.contentEquals(rawImg) == true) { "取回后应能用同一密码解密图片" }
        check(DiaryStore(ctx).list().any { it.title == "带图日记" && it.images == listOf(imgId) }) { "图片列表应随日记一起解密恢复" }

        // 改密码时图片也要重新加密
        val fileBefore = DiaryStore.mediaFile(ctx, imgId).readBytes()
        check(DiaryStore(ctx).changePassword("5678", "9012")) { "带图时改密码应成功" }
        check(!DiaryLock.verify(ctx, "5678") && DiaryLock.verify(ctx, "9012"))
        val fileAfter = DiaryStore.mediaFile(ctx, imgId).readBytes()
        check(!fileAfter.contentEquals(fileBefore)) { "改密码后图片密文应重新加密" }
        check(DiaryStore(ctx).decryptMedia(imgId)?.contentEquals(rawImg) == true) { "新密码应能解开图片" }
        DiaryCrypto.unlock("5678")
        check(DiaryStore(ctx).decryptMedia(imgId) == null) { "旧密钥不能解开新图片密文" }

        // 8) 删除带图日记：写日记墓碑与图片墓碑，删掉本地密文文件
        DiaryCrypto.unlock("9012")
        val delEntry = DiaryStore(ctx).list().first { it.title == "带图日记" }
        check(DiaryStore(ctx).delete(delEntry.id))
        check(!DiaryStore.mediaFile(ctx, imgId).exists()) { "删除日记应同时删掉图片文件" }
        val mediaRoot = JSONObject(store.exportJsonString())
        val mediaTombs = mediaRoot.optJSONArray("tombstones")!!
        var foundDiaryTomb = false
        var foundMediaTomb = false
        for (i in 0 until mediaTombs.length()) {
            val t = mediaTombs.getJSONObject(i)
            if (t.optString("kind") == "diary" && t.optLong("deleted_ms") > 0) foundDiaryTomb = true
            if (t.optString("kind") == "diary_media" && t.optString("uuid") == imgId) foundMediaTomb = true
        }
        check(foundDiaryTomb && foundMediaTomb) { "删除带图日记应写日记与图片墓碑" }

        // 9) 删除：写 diary 墓碑（纯文字）
        val delId = DiaryStore(ctx).list().first().id
        check(DiaryStore(ctx).delete(delId))
        val delRoot2 = JSONObject(store.exportJsonString())
        val tombs2 = delRoot2.optJSONArray("tombstones")!!
        var found = false
        for (i in 0 until tombs2.length()) {
            val t = tombs2.getJSONObject(i)
            if (t.optString("kind") == "diary" && t.optLong("deleted_ms") > 0) found = true
        }
        check(found) { "删除日记应写入 diary 墓碑" }
        println("DIARY_V340 encrypted=ok sync=ok mergeDecrypt=ok changePassword=ok credentialSync=ok oldPkgIgnored=ok media=ok deleteTomb=ok")
    }

    @Test
    fun oldPeerWithoutDiaryPasswordSyncIsBlocked() {
        val old = SyncCompat.PeerMeta(
            appVersion = "3.37.0", syncVersion = 1, syncMin = 1,
            features = setOf("base", "app_usage", "note_files", "tombstones", "diary_encrypted"),
            legacy = false
        )
        val r = SyncCompat.check(old)
        check(!r.ok && r.needUpdate == "other" && r.message.contains("更新对方")) { "旧版应提示更新对方：${r.message}" }
        val v339 = SyncCompat.PeerMeta(
            appVersion = "3.39.0", syncVersion = 1, syncMin = 1,
            features = setOf("base", "app_usage", "note_files", "tombstones", "diary_encrypted", "diary_password_sync"),
            legacy = false
        )
        check(!SyncCompat.check(v339).ok) { "不支持日记图片的 3.39.0 也提示先更新" }
        val newer = SyncCompat.localMeta("小江的手机", "tag")
        check(SyncCompat.check(newer).ok) { "同版本应能通过" }
        println("DIARY_COMPAT blockedOldPasswordSync=ok")
    }
}
