package com.yiri.days

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 数据库。升级策略：逐列比对并 ALTER TABLE 补列，任何版本升级都不会丢已有数据。
 */
class Db(ctx: Context) : SQLiteOpenHelper(ctx, "yiri.db", null, VERSION) {

    companion object {
        const val VERSION = 20
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS tasks(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "title TEXT NOT NULL," +
                "note TEXT," +
                "tag TEXT," +
                "prio INTEGER DEFAULT 1," +
                "start_ms INTEGER," +
                "dur_min INTEGER DEFAULT 60," +
                "done INTEGER DEFAULT 0," +
                "done_at INTEGER," +
                "marked INTEGER DEFAULT 0," +
                "flag INTEGER DEFAULT 0," +
                "src_id INTEGER DEFAULT 0," +
                "resched INTEGER DEFAULT 0," +
                "backdated INTEGER DEFAULT 0," +
                "parent_id INTEGER DEFAULT 0," +
                "in_todo INTEGER DEFAULT 1," +
                "tree_root INTEGER DEFAULT 0," +
                "is_body INTEGER DEFAULT 0," +
                "origin_id INTEGER DEFAULT 0," +
                "quad INTEGER DEFAULT 3," +
                "cycle INTEGER DEFAULT 0," +
                "cycle_days TEXT," +
                "cycle_n INTEGER DEFAULT 1," +
                "body_time INTEGER DEFAULT -1," +
                "for_day INTEGER DEFAULT 0," +
                "last_done_ms INTEGER DEFAULT 0," +
                "memo_id INTEGER DEFAULT 0," +
                "ord INTEGER DEFAULT 0," +
                "cyc_into INTEGER DEFAULT 0," +
                "uuid TEXT," +
                "created_ms INTEGER," +
                "updated_ms INTEGER," +
                "rev INTEGER DEFAULT 0," +
                "rev_dev TEXT)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS sessions(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "task_id INTEGER DEFAULT 0," +
                "title TEXT," +
                "start_ms INTEGER," +
                "end_ms INTEGER," +
                "paused_ms INTEGER DEFAULT 0," +
                "paused_at INTEGER DEFAULT 0," +
                "uuid TEXT," +
                "rev INTEGER DEFAULT 0," +
                "rev_dev TEXT," +
                "updated_ms INTEGER DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS records(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "kind TEXT," +
                "task_id INTEGER DEFAULT 0," +
                "title TEXT," +
                "ts_ms INTEGER," +
                "detail TEXT," +
                "uuid TEXT," +
                "rev INTEGER DEFAULT 0," +
                "rev_dev TEXT," +
                "updated_ms INTEGER DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS memos(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "title TEXT," +
                "body TEXT," +
                "created_ms INTEGER," +
                "updated_ms INTEGER," +
                "uuid TEXT," +
                "rev INTEGER DEFAULT 0," +
                "rev_dev TEXT)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS tombstones(" +
                "uuid TEXT PRIMARY KEY," +
                "kind TEXT," +
                "deleted_ms INTEGER)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS trash(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "kind TEXT," +
                "uuid TEXT," +
                "title TEXT," +
                "detail TEXT," +
                "json TEXT," +
                "deleted_ms INTEGER)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_trash_ms ON trash(deleted_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_start ON tasks(start_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sess_start ON sessions(start_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rec_ts ON records(ts_ms)")
        // v3.10：常用查询的索引，避免每次全表扫
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_quad ON tasks(is_body, quad)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_todo ON tasks(in_todo, done)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_done ON tasks(done)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_body ON tasks(is_body, done)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sess_task ON sessions(task_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sess_uuid ON sessions(uuid)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rec_task ON records(task_id)")
        // v3.14：增量同步按 updated_ms 取「上次同步之后改过的行」
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sess_upd ON sessions(updated_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rec_upd ON records(updated_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_memo_upd ON memos(updated_ms)")
        createNotes(db)
        createUsage(db)
        createDiary(db)
    }

    /** v3.15.5：笔记 + 附件（附件二进制放在 filesDir/notes/<uuid>，表里只存元信息） */
    private fun createNotes(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS notes(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "title TEXT," +
                "body TEXT," +
                "created_ms INTEGER," +
                "updated_ms INTEGER," +
                "uuid TEXT," +
                "rev INTEGER DEFAULT 0," +
                "rev_dev TEXT)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS note_files(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "uuid TEXT," +
                "note_uuid TEXT," +
                "name TEXT," +
                "mime TEXT," +
                "size INTEGER DEFAULT 0," +
                "created_ms INTEGER," +
                "updated_ms INTEGER," +
                "rev INTEGER DEFAULT 0," +
                "rev_dev TEXT)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_note_upd ON notes(updated_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_notefile_note ON note_files(note_uuid)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_notefile_upd ON note_files(updated_ms)")
    }

    /** v3.16.13：屏幕控制应用使用区间（带设备号），跨设备同步后在时间轴显示 */
    private fun createUsage(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS app_usage(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "uuid TEXT," +
                "device TEXT," +
                "device_name TEXT," +
                "day TEXT," +
                "pkg TEXT," +
                "label TEXT," +
                "start_ms INTEGER," +
                "end_ms INTEGER," +
                "updated_ms INTEGER," +
                "rev INTEGER DEFAULT 0," +
                "rev_dev TEXT)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_usage_day ON app_usage(day)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_usage_upd ON app_usage(updated_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_usage_uuid ON app_usage(uuid)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS memos(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "title TEXT," +
                "body TEXT," +
                "created_ms INTEGER," +
                "updated_ms INTEGER," +
                "uuid TEXT)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS tombstones(" +
                "uuid TEXT PRIMARY KEY," +
                "kind TEXT," +
                "deleted_ms INTEGER)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS trash(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "kind TEXT," +
                "uuid TEXT," +
                "title TEXT," +
                "detail TEXT," +
                "json TEXT," +
                "deleted_ms INTEGER)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_trash_ms ON trash(deleted_ms)")
        ensure(db, "tasks", mapOf(
            "title" to "TEXT", "note" to "TEXT", "tag" to "TEXT", "prio" to "INTEGER DEFAULT 1",
            "start_ms" to "INTEGER", "dur_min" to "INTEGER DEFAULT 60",
            "done" to "INTEGER DEFAULT 0", "done_at" to "INTEGER", "marked" to "INTEGER DEFAULT 0",
            "flag" to "INTEGER DEFAULT 0", "src_id" to "INTEGER DEFAULT 0", "resched" to "INTEGER DEFAULT 0",
            "backdated" to "INTEGER DEFAULT 0",
            "parent_id" to "INTEGER DEFAULT 0", "in_todo" to "INTEGER DEFAULT 1", "tree_root" to "INTEGER DEFAULT 0",
            "is_body" to "INTEGER DEFAULT 0", "origin_id" to "INTEGER DEFAULT 0", "quad" to "INTEGER DEFAULT 3",
            "cycle" to "INTEGER DEFAULT 0", "cycle_days" to "TEXT",
            "cycle_n" to "INTEGER DEFAULT 1", "body_time" to "INTEGER DEFAULT -1",
            "for_day" to "INTEGER DEFAULT 0", "last_done_ms" to "INTEGER DEFAULT 0",
            "memo_id" to "INTEGER DEFAULT 0",
            "ord" to "INTEGER DEFAULT 0", "cyc_into" to "INTEGER DEFAULT 0",
            "uuid" to "TEXT",
            "created_ms" to "INTEGER", "updated_ms" to "INTEGER",
            "rev" to "INTEGER DEFAULT 0", "rev_dev" to "TEXT"
        ))
        ensure(db, "memos", mapOf(
            "title" to "TEXT", "body" to "TEXT",
            "created_ms" to "INTEGER", "updated_ms" to "INTEGER", "uuid" to "TEXT",
            "rev" to "INTEGER DEFAULT 0", "rev_dev" to "TEXT"
        ))
        ensure(db, "sessions", mapOf(
            "task_id" to "INTEGER DEFAULT 0", "title" to "TEXT",
            "start_ms" to "INTEGER", "end_ms" to "INTEGER", "paused_ms" to "INTEGER DEFAULT 0",
            "paused_at" to "INTEGER DEFAULT 0", "uuid" to "TEXT",
            "rev" to "INTEGER DEFAULT 0", "rev_dev" to "TEXT",
            "updated_ms" to "INTEGER DEFAULT 0"
        ))
        ensure(db, "records", mapOf(
            "kind" to "TEXT", "task_id" to "INTEGER DEFAULT 0",
            "title" to "TEXT", "ts_ms" to "INTEGER", "detail" to "TEXT",
            "uuid" to "TEXT", "rev" to "INTEGER DEFAULT 0", "rev_dev" to "TEXT",
            "updated_ms" to "INTEGER DEFAULT 0"
        ))
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_start ON tasks(start_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sess_start ON sessions(start_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rec_ts ON records(ts_ms)")
        // v3.10：常用查询的索引，避免每次全表扫
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_quad ON tasks(is_body, quad)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_todo ON tasks(in_todo, done)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_done ON tasks(done)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_body ON tasks(is_body, done)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sess_task ON sessions(task_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sess_uuid ON sessions(uuid)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rec_task ON records(task_id)")
        createNotes(db)
        createUsage(db)
        createDiary(db)
    }

    /** v3.37：日记（内容用日记密码派生的密钥做 AES-GCM 加密后存库，同步也只传密文） */
    private fun createDiary(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS diary(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "uuid TEXT," +
                "enc TEXT," +
                "created_ms INTEGER," +
                "updated_ms INTEGER," +
                "rev INTEGER DEFAULT 0," +
                "rev_dev TEXT)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_diary_upd ON diary(updated_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_diary_uuid ON diary(uuid)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS diary_media(" +
                "uuid TEXT PRIMARY KEY," +
                "size INTEGER DEFAULT 0," +
                "updated_ms INTEGER DEFAULT 0)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_diary_media_upd ON diary_media(updated_ms)")
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 降级不销毁数据
    }

    private fun ensure(db: SQLiteDatabase, table: String, columns: Map<String, String>) {
        val exists = HashSet<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            while (c.moveToNext()) exists.add(c.getString(1))
        }
        columns.forEach { (name, type) ->
            if (!exists.contains(name)) db.execSQL("ALTER TABLE $table ADD COLUMN $name $type")
        }
    }
}
