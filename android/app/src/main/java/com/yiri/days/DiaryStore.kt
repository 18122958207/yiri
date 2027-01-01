package com.yiri.days

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import android.util.Base64
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.spec.SecretKeySpec as AesKeySpec

data class DiaryEntry(
    val id: Long,
    val uuid: String,
    val title: String,
    val content: String,
    val createdMs: Long,
    val updatedMs: Long,
    val readable: Boolean = true
)

/** 日记加密：密钥由日记密码经 PBKDF2 派生；落库、同步都只有 AES-GCM 密文，解锁后才在内存里持有密钥 */
object DiaryCrypto {
    private const val ITERATIONS = 120_000
    private const val SALT = "yiri.diary.enc.v1"
    private const val WRAP_ALIAS = "yiri_diary_key_wrap"
    @Volatile private var key: SecretKey? = null

    fun unlock(password: String) {
        val spec = PBEKeySpec(password.toCharArray(), SALT.toByteArray(Charsets.UTF_8), ITERATIONS, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        key = SecretKeySpec(raw, "AES")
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

    fun encrypt(plain: String): String? {
        val k = key ?: return null
        return runCatching {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(128, iv))
            val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(iv + ct, Base64.NO_WRAP)
        }.getOrNull()
    }

    fun decrypt(enc: String): String? {
        val k = key ?: return null
        return runCatching {
            val all = Base64.decode(enc, Base64.NO_WRAP)
            if (all.size <= 12) return null
            val iv = all.copyOfRange(0, 12)
            val ct = all.copyOfRange(12, all.size)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, iv))
            String(c.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }
}

/** 日记本地存储与同步原料：表在主库 diary，正文密文；删除写墓碑，同步只交换密文 */
class DiaryStore(c: Context) {
    private val ctx = c.applicationContext
    private val db = Db(ctx)
    private fun dev(): String = runCatching { Prefs.deviceTag(ctx) }.getOrDefault("dev")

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
                        c.getLong(3), c.getLong(4), readable
                    )
                )
            }
        }
        return out
    }

    fun add(title: String, content: String): Long {
        val now = System.currentTimeMillis()
        val enc = DiaryCrypto.encrypt(JSONObject().apply {
            put("title", title); put("content", content)
        }.toString()) ?: return -1L
        val cv = ContentValues().apply {
            put("uuid", T.uuid())
            put("enc", enc)
            put("created_ms", now)
            put("updated_ms", now)
            put("rev", 1)
            put("rev_dev", dev())
        }
        return db.writableDatabase.insert("diary", null, cv)
    }

    fun update(id: Long, title: String, content: String): Boolean {
        val enc = DiaryCrypto.encrypt(JSONObject().apply {
            put("title", title); put("content", content)
        }.toString()) ?: return false
        val w = db.writableDatabase
        var rev = 0L
        w.rawQuery("SELECT IFNULL(rev,0) FROM diary WHERE _id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) rev = c.getLong(0) else return false
        }
        val cv = ContentValues().apply {
            put("enc", enc)
            put("updated_ms", System.currentTimeMillis())
            put("rev", rev + 1)
            put("rev_dev", dev())
        }
        return w.update("diary", cv, "_id=?", arrayOf(id.toString())) > 0
    }

    fun delete(id: Long): Boolean {
        val w = db.writableDatabase
        var uuid = ""
        w.rawQuery("SELECT uuid FROM diary WHERE _id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) uuid = c.getString(0) ?: ""
        }
        if (uuid.isBlank()) return false
        val del = w.delete("diary", "_id=?", arrayOf(id.toString()))
        if (del > 0) {
            val cv = ContentValues().apply {
                put("uuid", uuid)
                put("kind", "diary")
                put("deleted_ms", System.currentTimeMillis())
            }
            runCatching {
                w.insertWithOnConflict("tombstones", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
        return del > 0
    }

    /** 修改日记密码：用旧密码解开全部日记，再用新密码重新加密，并更新本机密码凭据（同步后另一台自动跟随） */
    fun changePassword(oldPw: String, newPw: String): Boolean {
        if (!DiaryLock.verify(ctx, oldPw)) return false
        if (newPw.length < 4) return false
        val w = db.writableDatabase
        val rows = ArrayList<LongArray>()
        val plains = ArrayList<String>()
        DiaryCrypto.unlock(oldPw)
        w.rawQuery("SELECT _id, rev FROM diary ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) rows.add(longArrayOf(c.getLong(0), c.getLong(1)))
        }
        val encs = ArrayList<String>()
        w.rawQuery("SELECT enc FROM diary ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) encs.add(c.getString(0) ?: "")
        }
        if (rows.size != encs.size) return false
        for (enc in encs) {
            val plain = DiaryCrypto.decrypt(enc) ?: run {
                DiaryCrypto.unlock(oldPw)
                return false
            }
            plains.add(plain)
        }
        DiaryCrypto.unlock(newPw)
        val newEncs = ArrayList<String>()
        for (plain in plains) {
            val e = DiaryCrypto.encrypt(plain) ?: run {
                DiaryCrypto.unlock(oldPw)
                return false
            }
            newEncs.add(e)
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
            w.setTransactionSuccessful()
        } catch (_: Throwable) {
            w.endTransaction()
            DiaryCrypto.unlock(oldPw)
            return false
        }
        w.endTransaction()
        DiaryLock.setPassword(ctx, newPw)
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
                    val enc = DiaryCrypto.encrypt(JSONObject().apply {
                        put("title", t); put("content", body)
                    }.toString()) ?: continue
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
