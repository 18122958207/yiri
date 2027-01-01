package com.yiri.days

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.security.MessageDigest
import java.security.SecureRandom

data class DiaryEntry(
    val id: Long,
    val title: String,
    val content: String,
    val createdMs: Long,
    val updatedMs: Long
)

/** 日记只存在本机，不参与同步 */
class DiaryStore(c: Context) {
    private val db = DiaryDb(c.applicationContext)

    fun list(): List<DiaryEntry> {
        val out = ArrayList<DiaryEntry>()
        db.readableDatabase.rawQuery(
            "SELECT _id, title, content, created_ms, updated_ms FROM diary ORDER BY created_ms DESC, _id DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(DiaryEntry(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getLong(3), c.getLong(4)))
            }
        }
        return out
    }

    fun add(title: String, content: String): Long {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("title", title)
            put("content", content)
            put("created_ms", now)
            put("updated_ms", now)
        }
        return db.writableDatabase.insert("diary", null, cv)
    }

    fun update(id: Long, title: String, content: String): Boolean {
        val cv = ContentValues().apply {
            put("title", title)
            put("content", content)
            put("updated_ms", System.currentTimeMillis())
        }
        return db.writableDatabase.update("diary", cv, "_id=?", arrayOf(id.toString())) > 0
    }

    fun delete(id: Long): Boolean =
        db.writableDatabase.delete("diary", "_id=?", arrayOf(id.toString())) > 0

    fun close() {
        runCatching { db.close() }
    }

    private class DiaryDb(c: Context) : SQLiteOpenHelper(c, "yiri_diary.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE diary(" +
                    "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                    "title TEXT NOT NULL DEFAULT ''," +
                    "content TEXT NOT NULL DEFAULT ''," +
                    "created_ms INTEGER NOT NULL," +
                    "updated_ms INTEGER NOT NULL)"
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }
}

/** 日记密码（加盐哈希）与指纹开关状态 */
object DiaryLock {
    private const val SP = "yiri_diary_lock"
    private const val K_SALT = "salt"
    private const val K_HASH = "hash"

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)

    fun isSetUp(c: Context): Boolean = sp(c).getString(K_HASH, null) != null

    fun setPassword(c: Context, password: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        sp(c).edit().putString(K_SALT, salt).putString(K_HASH, hash(salt, password)).commit()
    }

    fun verify(c: Context, password: String): Boolean {
        val p = sp(c)
        val salt = p.getString(K_SALT, null) ?: return false
        val saved = p.getString(K_HASH, null) ?: return false
        val test = hash(salt, password)
        return MessageDigest.isEqual(saved.toByteArray(), test.toByteArray())
    }

    private fun hash(salt: String, password: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest((salt + ":" + password).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
