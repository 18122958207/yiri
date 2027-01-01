package com.yiri.days

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream

class Store private constructor(ctx: Context) {

    private val helper = Db(ctx.applicationContext)
    private val read: SQLiteDatabase get() = helper.readableDatabase
    private val write: SQLiteDatabase get() = helper.writableDatabase

    companion object {
        @Volatile
        private var inst: Store? = null

        fun of(c: Context): Store = inst ?: synchronized(this) {
            inst ?: Store(c).also { inst = it }
        }
    }

    // ---------------- 任务 ----------------

    private fun taskOf(c: Cursor) = Task(
        id = c.getLong(c.getColumnIndexOrThrow("_id")),
        title = c.getString(c.getColumnIndexOrThrow("title")) ?: "",
        note = c.getString(c.getColumnIndexOrThrow("note")),
        prio = c.getInt(c.getColumnIndexOrThrow("prio")),
        startMs = c.getLong(c.getColumnIndexOrThrow("start_ms")).takeIf {
            !c.isNull(c.getColumnIndexOrThrow("start_ms"))
        },
        durMin = c.getInt(c.getColumnIndexOrThrow("dur_min")),
        done = c.getInt(c.getColumnIndexOrThrow("done")) == 1,
        doneAt = c.getLong(c.getColumnIndexOrThrow("done_at")).takeIf {
            !c.isNull(c.getColumnIndexOrThrow("done_at"))
        },
        createdMs = c.getLong(c.getColumnIndexOrThrow("created_ms")),
        flag = c.getInt(c.getColumnIndexOrThrow("flag")),
        srcId = c.getLong(c.getColumnIndexOrThrow("src_id"))
    )

    private fun query(sql: String, args: Array<String>): List<Task> {
        val list = ArrayList<Task>()
        read.rawQuery(sql, args).use { c -> while (c.moveToNext()) list.add(taskOf(c)) }
        return list
    }

    fun tasksOfDay(dayStart: Long): List<Task> =
        query("SELECT * FROM tasks WHERE start_ms IS NOT NULL AND start_ms >= ? AND start_ms < ? ORDER BY start_ms ASC",
            arrayOf(dayStart.toString(), (dayStart + T.DAY).toString()))

    fun pendingTasks(): List<Task> =
        query(
            "SELECT * FROM tasks WHERE start_ms IS NULL AND done = 0 " +
                "ORDER BY flag DESC, prio DESC, created_ms ASC", emptyArray()
        )

    /** 逾期未完成、需要标红提醒的项（flag=1，且还在待办区未完成） */
    fun overduePending(): List<Task> =
        query("SELECT * FROM tasks WHERE start_ms IS NULL AND done = 0 AND flag = 1 ORDER BY created_ms ASC", emptyArray())

    fun doneTasksOfDay(dayStart: Long): List<Task> =
        query("SELECT * FROM tasks WHERE done = 1 AND done_at IS NOT NULL AND done_at >= ? AND done_at < ? ORDER BY done_at ASC",
            arrayOf(dayStart.toString(), (dayStart + T.DAY).toString()))

    fun upcomingTasks(from: Long, to: Long): List<Task> =
        query(
            "SELECT * FROM tasks WHERE start_ms IS NOT NULL AND done = 0 AND start_ms > ? AND start_ms <= ? " +
                "ORDER BY start_ms ASC",
            arrayOf(from.toString(), to.toString())
        )

    fun getTask(id: Long): Task? {
        read.rawQuery("SELECT * FROM tasks WHERE _id = ?", arrayOf(id.toString())).use { c ->
            return if (c.moveToFirst()) taskOf(c) else null
        }
    }

    fun allTasks(): List<Task> = query("SELECT * FROM tasks ORDER BY _id ASC", emptyArray())

    fun addTask(
        title: String,
        note: String?,
        prio: Int,
        startMs: Long?,
        durMin: Int,
        flag: Int = 0,
        srcId: Long = 0
    ): Long {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("title", title)
            put("note", note)
            put("prio", prio)
            if (startMs == null) putNull("start_ms") else put("start_ms", startMs)
            put("dur_min", durMin)
            put("done", 0)
            putNull("done_at")
            put("flag", flag)
            put("src_id", srcId)
            put("created_ms", now)
            put("updated_ms", now)
        }
        val id = write.insert("tasks", null, cv)
        if (flag == 0) {
            addRecord("create", id, title, now, if (startMs == null) "加入待办" else "安排在 ${T.fmtTime(startMs)}")
        }
        return id
    }

    /**
     * 到点之后再过完预计时长还没完成，就在待办区生成一份同名红色项。
     * 只看 done（是否完成），计过时但没完成也算逾期。
     */
    fun ensureOverdue(now: Long = System.currentTimeMillis()): Int {
        val list = query(
            "SELECT * FROM tasks WHERE start_ms IS NOT NULL AND done = 0 AND start_ms <= ? ORDER BY start_ms ASC",
            arrayOf(now.toString())
        )
        var n = 0
        list.forEach { t ->
            val end = t.startMs!! + t.durMin.toLong() * 60_000L
            if (end > now) return@forEach
            var dup = 0
            read.rawQuery(
                "SELECT count(*) FROM tasks WHERE src_id = ? AND start_ms IS NULL AND done = 0",
                arrayOf(t.id.toString())
            ).use { c -> if (c.moveToNext()) dup = c.getInt(0) }
            if (dup == 0) {
                addTask(t.title, t.note, t.prio, null, t.durMin, flag = 1, srcId = t.id)
                addRecord(
                    "overdue", t.id, t.title, now,
                    "超过 ${T.fmtTime(t.startMs!!)} 的计划时间仍未完成，已自动加入待办"
                )
                n++
            }
        }
        return n
    }

    /** 派生出来的红色待办 */
    fun copiesOf(srcId: Long): List<Task> =
        query("SELECT * FROM tasks WHERE src_id = ?", arrayOf(srcId.toString()))

    fun updateTask(t: Task): Unit {
        val cv = ContentValues().apply {
            put("title", t.title)
            put("note", t.note)
            put("prio", t.prio)
            if (t.startMs == null) putNull("start_ms") else put("start_ms", t.startMs)
            put("dur_min", t.durMin)
            put("updated_ms", System.currentTimeMillis())
        }
        write.update("tasks", cv, "_id = ?", arrayOf(t.id.toString()))
        addRecord("edit", t.id, t.title, System.currentTimeMillis(), "修改为 " + (t.startMs?.let { T.fmtDate(it) + " " + T.fmtTime(it) } ?: "未安排"))
    }

    fun schedule(id: Long, startMs: Long, durMin: Int, title: String) {
        val cv = ContentValues().apply {
            put("start_ms", startMs)
            put("dur_min", durMin)
            put("flag", 0) // 重新排上时间轴就不再是"逾期块"
            put("updated_ms", System.currentTimeMillis())
        }
        write.update("tasks", cv, "_id = ?", arrayOf(id.toString()))
        addRecord("schedule", id, title, startMs, "安排到时间轴 ${T.fmtTime(startMs)}")
    }

    fun moveToPending(id: Long, title: String) {
        write.execSQL("UPDATE tasks SET start_ms = NULL, updated_ms = ? WHERE _id = ?",
            arrayOf<Any>(System.currentTimeMillis(), id))
        addRecord("schedule", id, title, System.currentTimeMillis(), "移回待办区")
    }

    fun setDone(id: Long, done: Boolean, title: String) {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("done", if (done) 1 else 0)
            if (done) put("done_at", now) else putNull("done_at")
            put("updated_ms", now)
        }
        write.update("tasks", cv, "_id = ?", arrayOf(id.toString()))
        addRecord(if (done) "done" else "undone", id, title, now, if (done) "完成" else "取消完成")
        if (done) {
            // 原任务完成了，它派生出来的红色待办就没必要留着
            val copies = ArrayList<Pair<Long, String>>()
            read.rawQuery(
                "SELECT _id, title FROM tasks WHERE src_id = ? AND done = 0",
                arrayOf(id.toString())
            ).use { c ->
                while (c.moveToNext()) copies.add(c.getLong(0) to (c.getString(1) ?: ""))
            }
            copies.forEach { (cid, ctitle) ->
                write.delete("tasks", "_id = ?", arrayOf(cid.toString()))
                addRecord("delete", cid, ctitle, now, "原任务已完成，移除逾期待办")
            }
        }
    }

    fun deleteTask(id: Long, title: String) {
        write.delete("tasks", "_id = ?", arrayOf(id.toString()))
        addRecord("delete", id, title, System.currentTimeMillis(), "删除任务")
    }

    // ---------------- 计时 ----------------

    fun addSession(taskId: Long, title: String, startMs: Long): Long {
        val cv = ContentValues().apply {
            put("task_id", taskId)
            put("title", title)
            put("start_ms", startMs)
            putNull("end_ms")
            put("paused_ms", 0)
        }
        return write.insert("sessions", null, cv)
    }

    fun endSession(id: Long, startMs: Long, elapsedMs: Long, pausedMs: Long) {
        val cv = ContentValues().apply {
            put("start_ms", startMs)
            put("end_ms", startMs + elapsedMs)
            put("paused_ms", pausedMs)
        }
        write.update("sessions", cv, "_id = ?", arrayOf(id.toString()))
    }

    /** 这条计时是否已经收尾（进程被杀时用来清理残留在 SharedPreferences 的状态） */
    fun isSessionClosed(id: Long): Boolean {
        read.rawQuery("SELECT end_ms FROM sessions WHERE _id = ?", arrayOf(id.toString())).use { c ->
            return c.moveToFirst() && !c.isNull(0)
        }
    }

    fun updateSession(id: Long, startMs: Long, endMs: Long?) {
        val cv = ContentValues().apply {
            put("start_ms", startMs)
            if (endMs == null) putNull("end_ms") else put("end_ms", endMs)
        }
        write.update("sessions", cv, "_id = ?", arrayOf(id.toString()))
    }

    fun deleteSession(id: Long) {
        write.delete("sessions", "_id = ?", arrayOf(id.toString()))
    }

    fun sessionsOfDay(dayStart: Long): List<Session> {
        val list = ArrayList<Session>()
        read.rawQuery(
            "SELECT * FROM sessions WHERE start_ms >= ? AND start_ms < ? ORDER BY start_ms ASC",
            arrayOf(dayStart.toString(), (dayStart + T.DAY).toString())
        ).use { c ->
            while (c.moveToNext()) {
                val endIdx = c.getColumnIndexOrThrow("end_ms")
                list.add(
                    Session(
                        id = c.getLong(c.getColumnIndexOrThrow("_id")),
                        taskId = c.getLong(c.getColumnIndexOrThrow("task_id")),
                        title = c.getString(c.getColumnIndexOrThrow("title")) ?: "",
                        startMs = c.getLong(c.getColumnIndexOrThrow("start_ms")),
                        endMs = if (c.isNull(endIdx)) null else c.getLong(endIdx),
                        pausedMs = c.getLong(c.getColumnIndexOrThrow("paused_ms"))
                    )
                )
            }
        }
        return list
    }

    // ---------------- 记录 ----------------

    fun addRecord(kind: String, taskId: Long, title: String, ts: Long, detail: String?) {
        val cv = ContentValues().apply {
            put("kind", kind)
            put("task_id", taskId)
            put("title", title)
            put("ts_ms", ts)
            put("detail", detail)
        }
        write.insert("records", null, cv)
    }

    fun recordsOfDay(dayStart: Long): List<Rec> {
        val list = ArrayList<Rec>()
        read.rawQuery(
            "SELECT * FROM records WHERE ts_ms >= ? AND ts_ms < ? ORDER BY ts_ms ASC",
            arrayOf(dayStart.toString(), (dayStart + T.DAY).toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    Rec(
                        id = c.getLong(c.getColumnIndexOrThrow("_id")),
                        kind = c.getString(c.getColumnIndexOrThrow("kind")) ?: "",
                        taskId = c.getLong(c.getColumnIndexOrThrow("task_id")),
                        title = c.getString(c.getColumnIndexOrThrow("title")) ?: "",
                        ts = c.getLong(c.getColumnIndexOrThrow("ts_ms")),
                        detail = c.getString(c.getColumnIndexOrThrow("detail"))
                    )
                )
            }
        }
        return list
    }

    fun updateRecordTime(id: Long, ts: Long) {
        val cv = ContentValues().apply { put("ts_ms", ts) }
        write.update("records", cv, "_id = ?", arrayOf(id.toString()))
    }

    fun deleteRecord(id: Long) {
        write.delete("records", "_id = ?", arrayOf(id.toString()))
    }

    // ---------------- 日程复制 ----------------

    fun daysWithSchedule(beforeExclusive: Long, limit: Int = 40): List<Pair<Long, Int>> {
        val res = ArrayList<Pair<Long, Int>>()
        var lastDay = -1L
        var count = 0
        read.rawQuery(
            "SELECT start_ms FROM tasks WHERE start_ms IS NOT NULL AND start_ms < ? ORDER BY start_ms DESC",
            arrayOf(beforeExclusive.toString())
        ).use { c ->
            while (c.moveToNext() && res.size < limit) {
                val d = T.dayStart(c.getLong(0))
                if (d != lastDay) {
                    if (lastDay > 0) res.add(lastDay to count)
                    lastDay = d
                    count = 0
                }
                count++
            }
        }
        if (lastDay > 0 && res.size < limit) res.add(lastDay to count)
        return res
    }

    fun copyDay(fromDay: Long, toDay: Long): Int {
        val diff = T.dateOf(toDay).toEpochDay() - T.dateOf(fromDay).toEpochDay()
        val src = tasksOfDay(fromDay).filter { it.startMs != null }
        src.forEach { t ->
            addTask(t.title, t.note, t.prio, t.startMs!! + diff * T.DAY, t.durMin)
        }
        if (src.isNotEmpty()) {
            addRecord("copy", 0, "复制日程", System.currentTimeMillis(),
                "把 ${T.fmtDate(fromDay)} 的 ${src.size} 项日程复制到 ${T.fmtDate(toDay)}")
        }
        return src.size
    }

    // ---------------- 备份 ----------------

    fun exportJson(out: OutputStream) {
        val root = JSONObject()
        root.put("app", "一日")
        root.put("schema", Db.VERSION)
        root.put("exported_at", System.currentTimeMillis())

        val tasks = JSONArray()
        allTasks().forEach { t ->
            tasks.put(JSONObject().apply {
                put("id", t.id)
                put("title", t.title)
                put("note", t.note ?: JSONObject.NULL)
                put("prio", t.prio)
                put("start_ms", t.startMs ?: JSONObject.NULL)
                put("dur_min", t.durMin)
                put("done", t.done)
                put("done_at", t.doneAt ?: JSONObject.NULL)
                put("created_ms", t.createdMs)
                put("flag", t.flag)
                put("src_id", t.srcId)
            })
        }
        root.put("tasks", tasks)

        val sessions = JSONArray()
        read.rawQuery("SELECT * FROM sessions ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) {
                sessions.put(JSONObject().apply {
                    put("id", c.getLong(c.getColumnIndexOrThrow("_id")))
                    put("task_id", c.getLong(c.getColumnIndexOrThrow("task_id")))
                    put("title", c.getString(c.getColumnIndexOrThrow("title")) ?: "")
                    put("start_ms", c.getLong(c.getColumnIndexOrThrow("start_ms")))
                    put("end_ms", c.getLong(c.getColumnIndexOrThrow("end_ms")))
                    put("paused_ms", c.getLong(c.getColumnIndexOrThrow("paused_ms")))
                })
            }
        }
        root.put("sessions", sessions)

        val records = JSONArray()
        read.rawQuery("SELECT * FROM records ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) {
                records.put(JSONObject().apply {
                    put("id", c.getLong(c.getColumnIndexOrThrow("_id")))
                    put("kind", c.getString(c.getColumnIndexOrThrow("kind")) ?: "")
                    put("task_id", c.getLong(c.getColumnIndexOrThrow("task_id")))
                    put("title", c.getString(c.getColumnIndexOrThrow("title")) ?: "")
                    put("ts_ms", c.getLong(c.getColumnIndexOrThrow("ts_ms")))
                    put("detail", c.getString(c.getColumnIndexOrThrow("detail")) ?: JSONObject.NULL)
                })
            }
        }
        root.put("records", records)

        out.write(root.toString().toByteArray(Charsets.UTF_8))
        out.flush()
    }

    /** 覆盖式导入：清空三张表后按备份内容重建。 */
    fun importJson(input: InputStream): String {
        val text = input.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = JSONObject(text)
        val db = write
        db.beginTransaction()
        try {
            db.delete("tasks", null, null)
            db.delete("sessions", null, null)
            db.delete("records", null, null)

            val tasks = root.optJSONArray("tasks") ?: JSONArray()
            for (i in 0 until tasks.length()) {
                val o = tasks.getJSONObject(i)
                val cv = ContentValues().apply {
                    put("_id", o.getLong("id"))
                    put("title", o.optString("title", ""))
                    put("note", if (o.isNull("note")) null else o.optString("note"))
                    put("prio", o.optInt("prio", 1))
                    if (o.isNull("start_ms")) putNull("start_ms") else put("start_ms", o.getLong("start_ms"))
                    put("dur_min", o.optInt("dur_min", 60))
                    put("done", if (o.optBoolean("done", false)) 1 else 0)
                    if (o.isNull("done_at")) putNull("done_at") else put("done_at", o.getLong("done_at"))
                    put("created_ms", o.optLong("created_ms", System.currentTimeMillis()))
                    put("flag", o.optInt("flag", 0))
                    put("src_id", o.optLong("src_id", 0))
                }
                db.insert("tasks", null, cv)
            }

            val sessions = root.optJSONArray("sessions") ?: JSONArray()
            for (i in 0 until sessions.length()) {
                val o = sessions.getJSONObject(i)
                val cv = ContentValues().apply {
                    put("_id", o.getLong("id"))
                    put("task_id", o.optLong("task_id", 0))
                    put("title", o.optString("title", ""))
                    put("start_ms", o.optLong("start_ms", 0))
                    if (o.isNull("end_ms")) putNull("end_ms") else put("end_ms", o.getLong("end_ms"))
                    put("paused_ms", o.optLong("paused_ms", 0))
                }
                db.insert("sessions", null, cv)
            }

            val records = root.optJSONArray("records") ?: JSONArray()
            for (i in 0 until records.length()) {
                val o = records.getJSONObject(i)
                val cv = ContentValues().apply {
                    put("_id", o.getLong("id"))
                    put("kind", o.optString("kind", ""))
                    put("task_id", o.optLong("task_id", 0))
                    put("title", o.optString("title", ""))
                    put("ts_ms", o.optLong("ts_ms", 0))
                    put("detail", if (o.isNull("detail")) null else o.optString("detail"))
                }
                db.insert("records", null, cv)
            }
            db.setTransactionSuccessful()
            return "导入完成：${tasks.length()} 个任务、${sessions.length()} 条计时、${records.length()} 条记录"
        } finally {
            db.endTransaction()
        }
    }

    fun statsOfDay(dayStart: Long): Triple<Int, Int, Long> {
        val tasks = tasksOfDay(dayStart)
        val done = tasks.count { it.done }
        val focus = sessionsOfDay(dayStart).sumOf { s ->
            val end = s.endMs ?: (s.startMs + 0)
            (end - s.startMs)
        }
        return Triple(tasks.size, done, focus)
    }
}
