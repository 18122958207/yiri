package com.yiri.days

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DbUpgradeTest {
    /** 回归：v3.25（数据库版本 17）升级上来必须自动补 tasks.marked，否则右滑标记会闪退 */
    @Test
    fun upgradeFrom17AddsMarkedColumn() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val path = ctx.getDatabasePath("yiri.db")
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        raw.execSQL(
            "CREATE TABLE tasks(" +
                "_id INTEGER PRIMARY KEY AUTOINCREMENT,title TEXT NOT NULL,note TEXT,tag TEXT," +
                "prio INTEGER DEFAULT 1,start_ms INTEGER,dur_min INTEGER DEFAULT 60," +
                "done INTEGER DEFAULT 0,done_at INTEGER,flag INTEGER DEFAULT 0,src_id INTEGER DEFAULT 0," +
                "resched INTEGER DEFAULT 0,backdated INTEGER DEFAULT 0,parent_id INTEGER DEFAULT 0," +
                "in_todo INTEGER DEFAULT 1,tree_root INTEGER DEFAULT 0,is_body INTEGER DEFAULT 0," +
                "origin_id INTEGER DEFAULT 0,quad INTEGER DEFAULT 3,cycle INTEGER DEFAULT 0," +
                "cycle_days TEXT,cycle_n INTEGER DEFAULT 1,body_time INTEGER DEFAULT -1," +
                "for_day INTEGER DEFAULT 0,last_done_ms INTEGER DEFAULT 0,memo_id INTEGER DEFAULT 0," +
                "ord INTEGER DEFAULT 0,cyc_into INTEGER DEFAULT 0,uuid TEXT,created_ms INTEGER," +
                "updated_ms INTEGER,rev INTEGER DEFAULT 0,rev_dev TEXT)"
        )
        raw.execSQL("CREATE TABLE sessions(_id INTEGER PRIMARY KEY AUTOINCREMENT)")
        raw.execSQL("CREATE TABLE records(_id INTEGER PRIMARY KEY AUTOINCREMENT)")
        raw.execSQL("INSERT INTO tasks(title,is_body,created_ms,updated_ms,uuid) VALUES('老任务',1,1,1,'u-old')")
        raw.version = 17
        raw.close()

        Db(ctx).use { db ->
            val cols = HashSet<String>()
            db.writableDatabase.rawQuery("PRAGMA table_info(tasks)", null).use { c ->
                while (c.moveToNext()) cols.add(c.getString(1))
            }
            check("marked" in cols) { "升级后缺少 tasks.marked: $cols" }
            db.writableDatabase.execSQL("UPDATE tasks SET marked = 1 WHERE title = '老任务'")
            db.writableDatabase.rawQuery("SELECT marked FROM tasks WHERE title = '老任务'", null).use { c ->
                check(c.moveToFirst() && c.getInt(0) == 1) { "老任务标记写入失败" }
            }
        }
        println("DBUPGRADE markedAdded=true")
    }
}
