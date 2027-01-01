package com.yiri.days

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.spec.SecretKeySpec as AesKeySpec

data class DiaryEntry(
    val id: Long,
    val uuid: String,
    val title: String,
    val content: String,
    val createdMs: Long,
    val updatedMs: Long,
    val readable: Boolean = true,
    val images: List<String> = emptyList()
)

/** 日记加密：密钥由日记密码经 PBKDF2 派生；落库、同步都只有 AES-GCM 密文，解锁后才在内存里持有密钥 */
object DiaryCrypto {
    private const val ITERATIONS = 120_000
    private const val SALT = "yiri.diary.enc.v1"
    private const val WRAP_ALIAS = "yiri_diary_key_wrap"
    @Volatile private var key: SecretKey? = null

    internal fun deriveKey(password: String): SecretKey {
        val spec = PBEKeySpec(password.toCharArray(), SALT.toByteArray(Charsets.UTF_8), ITERATIONS, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(raw, "AES")
    }

    fun unlock(password: String) {
        key = deriveKey(password)
    }

    fun lock() {
        key = null
    }

    fun hasKey(): Boolean = key != null

    fun canRestoreKey(c: Context): Boolean =
        c.applicationContext.getSharedPreferences(DiaryLock.SP, Context.MODE_PRIVATE)
            .getString("wrapped_key", null) != null

    /** 用 Android Keystore 里的本地密钥把派生密钥包一份存起来，供指纹解锁时恢复（不存明文密码） */
    fun remember(c: Context) {
        val k = key ?: return
        runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!ks.containsAlias(WRAP_ALIAS)) {
                val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                gen.init(
                    KeyGenParameterSpec.Builder(
                        WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                gen.generateKey()
            }
            val wk = ks.getKey(WRAP_ALIAS, null) as SecretKey
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, wk)
            val out = cipher.iv + cipher.doFinal(k.encoded)
            c.applicationContext.getSharedPreferences(DiaryLock.SP, Context.MODE_PRIVATE).edit()
                .putString("wrapped_key", Base64.encodeToString(out, Base64.NO_WRAP)).apply()
        }
    }

    fun restoreKey(c: Context): Boolean {
        if (key != null) return true
        return runCatching {
            val b64 = c.applicationContext.getSharedPreferences(DiaryLock.SP, Context.MODE_PRIVATE)
                .getString("wrapped_key", null) ?: return false
            val all = Base64.decode(b64, Base64.NO_WRAP)
            if (all.size <= 12) return false
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val wk = ks.getKey(WRAP_ALIAS, null) as? SecretKey ?: return false
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, wk, GCMParameterSpec(128, all.copyOfRange(0, 12)))
            val raw = cipher.doFinal(all.copyOfRange(12, all.size))
            key = AesKeySpec(raw, "AES")
            true
        }.getOrDefault(false)
    }

    fun encryptBytesWith(k: SecretKey, data: ByteArray): ByteArray? {
        return runCatching {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(128, iv))
            iv + c.doFinal(data)
        }.getOrNull()
    }

    fun decryptBytesWith(k: SecretKey, all: ByteArray): ByteArray? {
        return runCatching {
            if (all.size <= 12) return null
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, all.copyOfRange(0, 12)))
            c.doFinal(all.copyOfRange(12, all.size))
        }.getOrNull()
    }

    fun encryptWith(k: SecretKey, plain: String): String? =
        encryptBytesWith(k, plain.toByteArray(Charsets.UTF_8))?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

    fun decryptWith(k: SecretKey, enc: String): String? {
        return runCatching {
            decryptBytesWith(k, Base64.decode(enc, Base64.NO_WRAP))?.toString(Charsets.UTF_8)
        }.getOrNull()
    }

    fun encrypt(plain: String): String? = key?.let { encryptWith(it, plain) }

    fun decrypt(enc: String): String? = key?.let { decryptWith(it, enc) }

    fun encryptBytes(data: ByteArray): ByteArray? = key?.let { encryptBytesWith(it, data) }

    fun decryptBytes(all: ByteArray): ByteArray? = key?.let { decryptBytesWith(it, all) }
}

/** 日记本地存储与同步原料：条目与图片都加密；删除写墓碑，同步只交换密文 */
class DiaryStore(c: Context) {
    private val ctx = c.applicationContext
    private val db = Db(ctx)
    private fun dev(): String = runCatching { Prefs.deviceTag(ctx) }.getOrDefault("dev")

    companion object {
        fun mediaFile(c: Context, uuid: String): File =
            File(File(c.applicationContext.filesDir, "diary_media"), uuid + ".bin")

        internal fun parseImages(plain: String?): List<String> {
            if (plain == null) return emptyList()
            val out = ArrayList<String>()
            runCatching {
                val a = JSONObject(plain).optJSONArray("images") ?: return@runCatching
                for (i in 0 until a.length()) {
                    val u = a.optString(i, "")
                    if (u.isNotBlank()) out.add(u)
                }
            }
            return out
        }
    }

    private fun encode(title: String, content: String, images: List<String>): String =
        JSONObject().apply {
            put("title", title)
            put("content", content)
            if (images.isNotEmpty()) put("images", JSONArray(images))
        }.toString()

    fun list(): List<DiaryEntry> {
        val out = ArrayList<DiaryEntry>()
        db.readableDatabase.rawQuery(
            "SELECT _id, uuid, enc, created_ms, updated_ms FROM diary ORDER BY created_ms DESC, _id DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val enc = c.getString(2) ?: ""
                val plain = DiaryCrypto.decrypt(enc)
                var title = ""
                var body = ""
                var readable = false
                if (plain != null) {
                    runCatching {
                        val o = JSONObject(plain)
                        title = o.optString("title", "")
                        body = o.optString("content", "")
                        readable = true
                    }
                }
                out.add(
                    DiaryEntry(
                        c.getLong(0), c.getString(1) ?: "", title, body,
                        c.getLong(3), c.getLong(4), readable, parseImages(plain)
                    )
                )
            }
        }
        return out
    }

    fun add(title: String, content: String, images: List<String> = emptyList()): Long {
        val now = System.currentTimeMillis()
        val enc = DiaryCrypto.encrypt(encode(title, content, images)) ?: return -1L
        val cv = ContentValues().apply {
            put("uuid", T.uuid())
            put("enc", enc)
            put("created_ms", now)
            put("updated_ms", now)
            put("rev", 1)
            put("rev_dev", dev())
        }
        val id = db.writableDatabase.insert("diary", null, cv)
        if (id > 0) touchMedia(images, now)
        return id
    }

    fun update(id: Long, title: String, content: String, images: List<String> = emptyList()): Boolean {
        val w = db.writableDatabase
        var rev = 0L
        var oldPlain: String? = null
        w.rawQuery("SELECT IFNULL(rev,0), enc FROM diary WHERE _id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) { rev = c.getLong(0); oldPlain = c.getString(1) } else return false
        }
        val enc = DiaryCrypto.encrypt(encode(title, content, images)) ?: return false
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("enc", enc)
            put("updated_ms", now)
            put("rev", rev + 1)
            put("rev_dev", dev())
        }
        val ok = w.update("diary", cv, "_id=?", arrayOf(id.toString())) > 0
        if (ok) {
            touchMedia(images, now)
            val oldImgs = parseImages(DiaryCrypto.decrypt(oldPlain ?: ""))
            val removed = oldImgs.filter { it !in images }
            if (removed.isNotEmpty()) removeMediaInternal(removed, true)
        }
        return ok
    }

    fun delete(id: Long): Boolean {
        val w = db.writableDatabase
        var uuid = ""
        var enc = ""
        w.rawQuery("SELECT uuid, enc FROM diary WHERE _id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) { uuid = c.getString(0) ?: ""; enc = c.getString(1) ?: "" }
        }
        if (uuid.isBlank()) return false
        val imgs = parseImages(DiaryCrypto.decrypt(enc))
        val del = w.delete("diary", "_id=?", arrayOf(id.toString()))
        if (del > 0) {
            val cv = ContentValues().apply {
                put("uuid", uuid)
                put("kind", "diary")
                put("deleted_ms", System.currentTimeMillis())
            }
            runCatching { w.insertWithOnConflict("tombstones", null, cv, SQLiteDatabase.CONFLICT_REPLACE) }
            if (imgs.isNotEmpty()) removeMediaInternal(imgs, true)
        }
        return del > 0
    }

    private fun touchMedia(uuids: List<String>, now: Long) {
        if (uuids.isEmpty()) return
        val w = db.writableDatabase
        for (u in uuids) runCatching {
            w.execSQL("UPDATE diary_media SET updated_ms = ? WHERE uuid = ?", arrayOf<Any>(now, u))
        }
    }

    private fun removeMediaInternal(uuids: List<String>, tombstone: Boolean) {
        if (uuids.isEmpty()) return
        val w = db.writableDatabase
        val now = System.currentTimeMillis()
        for (u in uuids) {
            runCatching { mediaFile(ctx, u).delete() }
            runCatching { w.delete("diary_media", "uuid = ?", arrayOf(u)) }
            if (tombstone) runCatching {
                val cv = ContentValues().apply {
                    put("uuid", u)
                    put("kind", "diary_media")
                    put("deleted_ms", now)
                }
                w.insertWithOnConflict("tombstones", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    /** 取消发表时清掉本次新选、还没保存进日记的图片 */
    fun discardMedia(uuids: List<String>) {
        removeMediaInternal(uuids, false)
    }

    /** 从相册选图：压缩到最长边 1600 内再加密存盘 */
    fun saveImage(uri: Uri): String? {
        return runCatching {
            val opts = BitmapFactory.Options()
            opts.inJustDecodeBounds = true
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            var sample = 1
            val maxSide = maxOf(opts.outWidth, opts.outHeight)
            while (maxSide / sample > 1600) sample *= 2
            val dec = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, dec) } ?: return null
            val scaled = if (maxOf(bmp.width, bmp.height) > 1600) {
                val ratio = 1600f / maxOf(bmp.width, bmp.height)
                Bitmap.createScaledBitmap(bmp, (bmp.width * ratio).toInt(), (bmp.height * ratio).toInt(), true)
            } else bmp
            val bo = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 85, bo)
            if (scaled !== bmp) scaled.recycle()
            bmp.recycle()
            saveImageBytes(bo.toByteArray())
        }.getOrNull()
    }

    fun saveImageBytes(data: ByteArray): String? {
        if (data.isEmpty()) return null
        val enc = DiaryCrypto.encryptBytes(data) ?: return null
        val uuid = T.uuid()
        return runCatching {
            val f = mediaFile(ctx, uuid)
            f.parentFile?.mkdirs()
            f.writeBytes(enc)
            val now = System.currentTimeMillis()
            val cv = ContentValues().apply {
                put("uuid", uuid)
                put("size", data.size)
                put("updated_ms", now)
            }
            db.writableDatabase.insertWithOnConflict("diary_media", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            uuid
        }.getOrNull()
    }

    fun decryptMedia(uuid: String): ByteArray? {
        val f = mediaFile(ctx, uuid)
        if (!f.exists() || f.length() <= 0L) return null
        return runCatching { DiaryCrypto.decryptBytes(f.readBytes()) }.getOrNull()
    }

    /** 修改日记密码：旧密码解开全部日记与图片，再用新密码重新加密，并更新本机密码凭据（同步后另一台自动跟随） */
    fun changePassword(oldPw: String, newPw: String): Boolean {
        if (!DiaryLock.verify(ctx, oldPw)) return false
        if (newPw.length < 4) return false
        val oldKey = runCatching { DiaryCrypto.deriveKey(oldPw) }.getOrNull() ?: return false
        val newKey = runCatching { DiaryCrypto.deriveKey(newPw) }.getOrNull() ?: return false
        val w = db.writableDatabase
        val rows = ArrayList<LongArray>()
        val plains = ArrayList<String>()
        w.rawQuery("SELECT _id, rev, enc FROM diary ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) {
                val plain = DiaryCrypto.decryptWith(oldKey, c.getString(2) ?: "") ?: return false
                rows.add(longArrayOf(c.getLong(0), c.getLong(1)))
                plains.add(plain)
            }
        }
        val newEncs = ArrayList<String>()
        for (plain in plains) newEncs.add(DiaryCrypto.encryptWith(newKey, plain) ?: return false)

        // 图片同样用新密钥重新加密
        val mediaRows = ArrayList<String>()
        w.rawQuery("SELECT uuid FROM diary_media", null).use { c ->
            while (c.moveToNext()) mediaRows.add(c.getString(0) ?: "")
        }
        val mediaNew = HashMap<String, ByteArray>()
        for (u in mediaRows) {
            if (u.isBlank()) continue
            val f = mediaFile(ctx, u)
            if (!f.exists() || f.length() <= 0L) continue
            val plain = DiaryCrypto.decryptBytesWith(oldKey, f.readBytes()) ?: return false
            val enc = DiaryCrypto.encryptBytesWith(newKey, plain) ?: return false
            mediaNew[u] = enc
        }

        val now = System.currentTimeMillis()
        w.beginTransaction()
        try {
            for (i in rows.indices) {
                val cv = ContentValues().apply {
                    put("enc", newEncs[i])
                    put("updated_ms", now + i)
                    put("rev", rows[i][1] + 1)
                    put("rev_dev", dev())
                }
                w.update("diary", cv, "_id=?", arrayOf(rows[i][0].toString()))
            }
            for ((u, enc) in mediaNew) {
                runCatching { mediaFile(ctx, u).writeBytes(enc) }
                runCatching {
                    w.execSQL("UPDATE diary_media SET updated_ms = ? WHERE uuid = ?", arrayOf<Any>(now, u))
                }
            }
            w.setTransactionSuccessful()
        } catch (_: Throwable) {
            w.endTransaction()
            return false
        }
        w.endTransaction()
        DiaryLock.setPassword(ctx, newPw)
        DiaryCrypto.unlock(newPw)
        return true
    }

    /** 把 v3.36 独立 yiri_diary.db 里的旧日记加密后迁进主库，成功后删掉旧库 */
    fun migrateLegacy(): Int {
        val oldFile = ctx.getDatabasePath("yiri_diary.db")
        if (!oldFile.exists()) return 0
        var old: SQLiteDatabase? = null
        var moved = 0
        try {
            old = SQLiteDatabase.openDatabase(oldFile.path, null, SQLiteDatabase.OPEN_READONLY)
            val rows = ArrayList<Triple<String, String, Pair<Long, Long>>>()
            old.rawQuery("SELECT title, content, created_ms, updated_ms FROM diary ORDER BY _id ASC", null).use { c ->
                while (c.moveToNext()) {
                    rows.add(Triple(c.getString(0) ?: "", c.getString(1) ?: "", c.getLong(2) to c.getLong(3)))
                }
            }
            val w = db.writableDatabase
            w.beginTransaction()
            try {
                for ((t, body, times) in rows) {
                    val enc = DiaryCrypto.encrypt(encode(t, body, emptyList())) ?: continue
                    val cv = ContentValues().apply {
                        put("uuid", T.uuid())
                        put("enc", enc)
                        put("created_ms", times.first)
                        put("updated_ms", times.second)
                        put("rev", 1)
                        put("rev_dev", dev())
                    }
                    if (w.insert("diary", null, cv) > 0) moved++
                }
                w.setTransactionSuccessful()
            } finally {
                w.endTransaction()
            }
        } catch (_: Throwable) {
            return 0
        } finally {
            runCatching { old?.close() }
        }
        runCatching { ctx.deleteDatabase("yiri_diary.db") }
        return moved
    }

    fun close() {
        runCatching { db.close() }
    }
}

/** 日记密码：PBKDF2 校验值，可随同步下发到另一台设备（不需要重新设置密码） */
object DiaryLock {
    const val SP = "yiri_diary_lock"
    private const val K_SALT = "salt"
    private const val K_HASH = "hash"
    private const val K_ALGO = "algo"
    private const val K_VER = "ver"
    private const val ITERATIONS = 100_000

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)

    fun isSetUp(c: Context): Boolean = sp(c).getString(K_HASH, null) != null

    fun version(c: Context): Long = sp(c).getLong(K_VER, 0L)

    fun setPassword(c: Context, password: String): Long {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val hash = pbkdf2(salt, password)
        val ver = maxOf(System.currentTimeMillis(), version(c) + 1)
        sp(c).edit()
            .putString(K_SALT, salt)
            .putString(K_HASH, hash)
            .putString(K_ALGO, "pbkdf2")
            .putLong(K_VER, ver)
            .remove("wrapped_key")
            .commit()
        return ver
    }

    fun verify(c: Context, password: String): Boolean {
        val p = sp(c)
        val salt = p.getString(K_SALT, null) ?: return false
        val saved = p.getString(K_HASH, null) ?: return false
        val algo = p.getString(K_ALGO, "sha256")
        val test = if (algo == "pbkdf2") pbkdf2(salt, password) else legacyHash(salt, password)
        return MessageDigest.isEqual(saved.toByteArray(), test.toByteArray())
    }

    /** 导出给同步的密码凭据：只有加盐校验值，不含明文密码 */
    fun credentialJson(c: Context): JSONObject? {
        if (!isSetUp(c)) return null
        val p = sp(c)
        return JSONObject().apply {
            put("salt", p.getString(K_SALT, "") ?: "")
            put("hash", p.getString(K_HASH, "") ?: "")
            put("algo", p.getString(K_ALGO, "sha256") ?: "sha256")
            put("ver", p.getLong(K_VER, 0L))
        }
    }

    /** 收到对方的密码凭据：比本机新就覆盖本机密码设置；新设备直接接管，不用再设置 */
    fun applyCredential(c: Context, o: JSONObject): Boolean {
        val hash = o.optString("hash", "")
        val salt = o.optString("salt", "")
        if (hash.isBlank() || salt.isBlank()) return false
        val inVer = o.optLong("ver", 0L)
        val p = sp(c)
        val localSet = p.getString(K_HASH, null) != null
        if (localSet && inVer <= p.getLong(K_VER, 0L)) return false
        p.edit()
            .putString(K_SALT, salt)
            .putString(K_HASH, hash)
            .putString(K_ALGO, o.optString("algo", "sha256"))
            .putLong(K_VER, inVer)
            .remove("wrapped_key")
            .commit()
        return true
    }

    private fun pbkdf2(salt: String, password: String): String {
        val spec = PBEKeySpec(password.toCharArray(), salt.toByteArray(Charsets.UTF_8), ITERATIONS, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return raw.joinToString("") { "%02x".format(it) }
    }

    private fun legacyHash(salt: String, password: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest((salt + ":" + password).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
