package com.yiri.days

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream

class Store private constructor(appCtx: Context) {

    /** 合并时用的「本地这一行」快照：id / 更新时间 / 修订号 / 写它的设备 */
    private class LocalRow(val id: Long, val upd: Long, val rev: Long, val dev: String)

    /** 屏幕控制应用使用区间（一条 = 某设备某应用某段起止时间） */
    data class AppUsageRow(
        val uuid: String,
        val device: String,
        val deviceName: String,
        val day: String,
        val pkg: String,
        val label: String,
        val startMs: Long,
        val endMs: Long,
        val updatedMs: Long
    )


    /** 给同步等地方取应用上下文用 */
    val ctx: Context = appCtx.applicationContext

    private val helper = Db(ctx.applicationContext)

    init {
        try { backfillUuids() } catch (e: Exception) { }
    }

    /** 老数据补 uuid，保证跨设备能对上同一条 */
    private fun backfillUuids() {
        listOf("tasks", "sessions", "records", "notes", "note_files", "diary").forEach { t ->
            val ids = ArrayList<Long>()
            read.rawQuery("SELECT _id FROM $t WHERE uuid IS NULL OR uuid = ''", null).use { c ->
                while (c.moveToNext()) ids.add(c.getLong(0))
            }
            ids.forEach { id ->
                write.execSQL("UPDATE $t SET uuid = ? WHERE _id = ?", arrayOf<Any>(T.uuid(), id))
            }
        }
    }

    // ---------------- 修订号 ----------------
    // 同步排序不再看「谁的系统时间更晚」（两台时钟差几分钟就会一边完成、一边没完成），
    // 改成每条记录带一个只增的修订号 rev + 写入它的设备号：比 (rev, 设备号) 的字典序。
    // 两边各自 +1 后又撞在一起时，设备号大的那份胜出，两台算出来的结果一定一样。

    private fun devId(): String = runCatching { Prefs.deviceTag(ctx) }.getOrDefault("dev")

    /** 本机改了一行：内容更新 + 修订号 +1（按行加，不是整批统一） */
    private fun upd(table: String, cv: ContentValues, where: String, args: Array<String>?) {
        // 计时和一日记录也维护 updated_ms：增量同步靠它筛「上次之后改过哪些行」
        if ((table == "sessions" || table == "records") && !cv.containsKey("updated_ms")) {
            cv.put("updated_ms", System.currentTimeMillis())
        }
        write.update(table, cv, where, args)
        runCatching {
            val a = ArrayList<Any?>()
            a.add(devId())
            args?.forEach { a.add(it) }
            write.execSQL("UPDATE $table SET rev = IFNULL(rev,0) + 1, rev_dev = ? WHERE $where", a.toTypedArray())
        }
    }

    /** 新插入的行：修订号从 1 起 */
    private fun seeded(cv: ContentValues): ContentValues {
        cv.put("rev", 1)
        cv.put("rev_dev", devId())
        if (!cv.containsKey("updated_ms")) cv.put("updated_ms", System.currentTimeMillis())
        return cv
    }

    private fun isNewer(
        inRev: Long, inDev: String, lRev: Long, lDev: String, inUpd: Long, lUpd: Long
    ): Boolean {
        // 「哪个最新按哪个来」：先比更新时间，差得够多就直接认时间戳（快、也符合直觉）。
        // 两台设备的时钟难免差几秒，落在 1.5 秒内时改用 (修订号, 设备号) 定胜负，
        // 这样两边算出来的结果一定一样，不会来回互相覆盖。
        if (inUpd != lUpd && Math.abs(inUpd - lUpd) > 1500L) return inUpd > lUpd
        if (inRev != lRev) return inRev > lRev
        if (inRev > 0L) return inDev > lDev
        return inUpd > lUpd
    }

    /** 记一条删除墓碑：同步时另一台才知道这是"删了"，不会当成"它没有"又补回来 */
    private fun tomb(uuid: String?) {
        if (uuid.isNullOrBlank()) return
        val cv = ContentValues().apply {
            put("uuid", uuid)
            put("kind", "task")
            put("deleted_ms", System.currentTimeMillis())
        }
        runCatching {
            write.insertWithOnConflict("tombstones", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    /** 按条件批量记墓碑（删本体时连带实例、子任务） */
    private fun tombWhere(where: String, args: Array<String>) {
        runCatching {
            read.rawQuery("SELECT uuid FROM tasks WHERE $where", args).use { c ->
                while (c.moveToNext()) tomb(c.getString(0))
            }
        }
    }

    fun uuidOfTask(id: Long): String? {
        read.rawQuery("SELECT uuid FROM tasks WHERE _id = ?", arrayOf(id.toString())).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }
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
        marked = c.getColumnIndex("marked").let { if (it >= 0) c.getInt(it) == 1 else false },
        doneAt = c.getLong(c.getColumnIndexOrThrow("done_at")).takeIf {
            !c.isNull(c.getColumnIndexOrThrow("done_at"))
        },
        createdMs = c.getLong(c.getColumnIndexOrThrow("created_ms")),
        flag = c.getInt(c.getColumnIndexOrThrow("flag")),
        srcId = c.getLong(c.getColumnIndexOrThrow("src_id")),
        resched = c.getInt(c.getColumnIndexOrThrow("resched")),
        backdated = c.getInt(c.getColumnIndexOrThrow("backdated")),
        parentId = c.getLong(c.getColumnIndexOrThrow("parent_id")),
        inTodo = c.getInt(c.getColumnIndexOrThrow("in_todo")),
        treeRoot = c.getInt(c.getColumnIndexOrThrow("tree_root")),
        isBody = c.getInt(c.getColumnIndexOrThrow("is_body")),
        originId = c.getLong(c.getColumnIndexOrThrow("origin_id")),
        quad = c.getInt(c.getColumnIndexOrThrow("quad")),
        cycle = c.getInt(c.getColumnIndexOrThrow("cycle")),
        cycleDays = c.getString(c.getColumnIndexOrThrow("cycle_days")),
        cycleN = c.getInt(c.getColumnIndexOrThrow("cycle_n")),
        bodyTime = c.getInt(c.getColumnIndexOrThrow("body_time")),
        forDay = c.getLong(c.getColumnIndexOrThrow("for_day")),
        lastDoneMs = c.getLong(c.getColumnIndexOrThrow("last_done_ms")),
        tag = c.getString(c.getColumnIndexOrThrow("tag")),
        memoId = c.getLong(c.getColumnIndexOrThrow("memo_id")),
        ord = c.getColumnIndex("ord").let { if (it >= 0) c.getInt(it) else 0 },
        cycInto = c.getColumnIndex("cyc_into").let { if (it >= 0) c.getInt(it) else 0 }
    )

    private fun query(sql: String, args: Array<String>): List<Task> {
        val list = ArrayList<Task>()
        read.rawQuery(sql, args).use { c -> while (c.moveToNext()) list.add(taskOf(c)) }
        return list
    }

    fun tasksOfDay(dayStart: Long): List<Task> =
        query("SELECT * FROM tasks WHERE start_ms IS NOT NULL AND is_body = 0 AND start_ms >= ? AND start_ms < ? ORDER BY start_ms ASC",
            arrayOf(dayStart.toString(), (dayStart + T.DAY).toString()))

    /** 待办区·自由区（自由轴）：没排时间、也没指定哪天的活 */
    fun pendingTasks(day: Long): List<Task> =
        query(
            "SELECT * FROM tasks WHERE start_ms IS NULL AND done = 0 AND in_todo = 1 AND is_body = 0 " +
                "AND for_day = 0 " +
                "ORDER BY flag DESC, prio DESC, ord ASC, created_ms ASC", emptyArray()
        )

    /** 今日待办：被安排在今天、但还没定具体时间点的活（周期任务也会落这儿） */
    fun todayTodo(day: Long): List<Task> =
        query(
            "SELECT * FROM tasks WHERE start_ms IS NULL AND done = 0 AND in_todo = 1 AND is_body = 0 " +
                "AND for_day = ? ORDER BY flag DESC, prio DESC, ord ASC, created_ms ASC",
            arrayOf(day.toString())
        )

    /** 逾期未完成、需要标红提醒的项（flag=1，且还在待办区未完成） */
    fun overduePending(day: Long): List<Task> =
        query(
            "SELECT * FROM tasks WHERE start_ms IS NULL AND done = 0 AND flag = 1 AND is_body = 0 " +
                "AND for_day = 0 ORDER BY created_ms ASC", emptyArray()
        )

    /** 当天已安排时间轴的任务，按开始时间排 */
    fun scheduledOfDay(dayStart: Long): List<Task> =
        query("SELECT * FROM tasks WHERE start_ms IS NOT NULL AND is_body = 0 AND start_ms >= ? AND start_ms < ? ORDER BY start_ms ASC",
            arrayOf(dayStart.toString(), (dayStart + T.DAY).toString()))

    /** 用过的标签及条数（用得多的在前），新建任务时的快捷芯片就用它 */
    fun tagStats(): List<Pair<String, Int>> {
        val list = ArrayList<Pair<String, Int>>()
        runCatching {
            read.rawQuery(
                "SELECT tag, COUNT(*) c FROM tasks WHERE tag IS NOT NULL AND tag <> '' " +
                    "GROUP BY tag ORDER BY c DESC, MAX(updated_ms) DESC LIMIT 12", null
            ).use { c ->
                while (c.moveToNext()) list.add((c.getString(0) ?: "") to c.getInt(1))
            }
        }
        return list
    }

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
        srcId: Long = 0,
        resched: Int = 0,
        parentId: Long = 0,
        inTodo: Int = 1,
        treeRoot: Int = 0,
        isBody: Int = 0,
        quad: Int = 3,
        cycle: Int = 0,
        cycleDays: String? = null,
        cycleN: Int = 1,
        bodyTime: Int = -1,
        forDay: Long = 0,
        originId: Long = 0,
        uuid: String? = null,
        tag: String? = null,
        memoId: Long = 0,
        ord: Int = 0,
        cycInto: Int = 0
    ): Long {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("title", title)
            put("note", note)
            put("tag", tag?.takeIf { it.isNotBlank() })
            put("memo_id", memoId)
            put("ord", ord)
            put("cyc_into", cycInto)
            put("prio", prio)
            if (startMs == null) putNull("start_ms") else put("start_ms", startMs)
            put("dur_min", durMin)
            put("done", 0)
            putNull("done_at")
            put("marked", 0)
            put("flag", flag)
            put("src_id", srcId)
            put("resched", resched)
            put("backdated", if (startMs != null && startMs + durMin.toLong() * 60_000L <= now) 1 else 0)
            put("parent_id", parentId)
            put("in_todo", inTodo)
            put("tree_root", treeRoot)
            put("is_body", isBody)
            put("origin_id", originId)
            put("quad", quad)
            put("cycle", cycle)
            put("cycle_days", cycleDays)
            put("cycle_n", cycleN)
            put("body_time", bodyTime)
            put("for_day", forDay)
            put("last_done_ms", 0L)
            put("created_ms", now)
            put("updated_ms", now)
            put("uuid", uuid ?: T.uuid())
        }
        val id = write.insert("tasks", null, seeded(cv))
        if (flag == 0) {
            addRecord("create", id, title, now, if (startMs == null) "加入待办" else "安排在 ${T.fmtTime(startMs)}")
        }
        return id
    }

    // ---------------- 备忘录 ----------------

    fun memos(): List<Memo> {
        val list = ArrayList<Memo>()
        read.rawQuery("SELECT * FROM memos ORDER BY updated_ms DESC, _id DESC", null).use { c ->
            while (c.moveToNext()) list.add(memoOf(c))
        }
        return list
    }

    fun memoById(id: Long): Memo? {
        if (id <= 0) return null
        read.rawQuery("SELECT * FROM memos WHERE _id = ?", arrayOf(id.toString())).use { c ->
            return if (c.moveToFirst()) memoOf(c) else null
        }
    }

    private fun memoOf(c: Cursor) = Memo(
        id = c.getLong(c.getColumnIndexOrThrow("_id")),
        title = c.getString(c.getColumnIndexOrThrow("title")) ?: "",
        body = c.getString(c.getColumnIndexOrThrow("body")) ?: "",
        createdMs = c.getLong(c.getColumnIndexOrThrow("created_ms")),
        updatedMs = c.getLong(c.getColumnIndexOrThrow("updated_ms")),
        uuid = c.getString(c.getColumnIndexOrThrow("uuid"))
    )

    /** 新建（id=0）或修改一条备忘录 */
    fun saveMemo(id: Long, title: String, body: String): Long {
        val now = System.currentTimeMillis()
        return if (id <= 0) {
            val cv = ContentValues().apply {
                put("title", title)
                put("body", body)
                put("created_ms", now)
                put("updated_ms", now)
                put("uuid", T.uuid())
            }
            write.insert("memos", null, seeded(cv))
        } else {
            val cv = ContentValues().apply {
                put("title", title)
                put("body", body)
                put("updated_ms", now)
            }
            upd("memos", cv, "_id = ?", arrayOf(id.toString()))
            addRecord("memo", 0, title, now, "修改备忘录")
            id
        }
    }

    fun deleteMemo(id: Long, title: String) {
        trashAdd("memo", "memos", "_id = ?", arrayOf(id.toString()))
        val uuid = runCatching {
            var u = ""
            read.rawQuery("SELECT uuid FROM memos WHERE _id = ?", arrayOf(id.toString())).use { c ->
                if (c.moveToFirst()) u = c.getString(0) ?: ""
            }
            u
        }.getOrDefault("")
        write.delete("memos", "_id = ?", arrayOf(id.toString()))
        if (uuid.isNotBlank()) {
            val cv = ContentValues().apply {
                put("uuid", uuid)
                put("kind", "memo")
                put("deleted_ms", System.currentTimeMillis())
            }
            write.insertWithOnConflict("tombstones", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
        // 由它生成的任务不动（任务已经是独立的一条），只是以后点不到原备忘
        addRecord("memo", 0, title, System.currentTimeMillis(), "删除备忘录")
    }

    // ---------------- 笔记 ----------------

    /** 附件二进制目录：filesDir/notes/<uuid>，文件名就是附件 uuid，扩展名看 mime */
    fun noteDir(): java.io.File = java.io.File(ctx.filesDir, "notes").apply { runCatching { if (!exists()) mkdirs() } }

    fun noteFileOf(uuid: String): java.io.File = java.io.File(noteDir(), uuid)

    fun hasNoteFile(uuid: String): Boolean =
        uuid.isNotBlank() && runCatching { noteFileOf(uuid).let { it.exists() && it.length() > 0 } }.getOrDefault(false)

    fun notes(): List<Note> {
        val counts = HashMap<String, Int>()
        runCatching {
            read.rawQuery("SELECT note_uuid, COUNT(*) FROM note_files GROUP BY note_uuid", null).use { c ->
                while (c.moveToNext()) counts[c.getString(0) ?: ""] = c.getInt(1)
            }
        }
        val list = ArrayList<Note>()
        read.rawQuery("SELECT * FROM notes ORDER BY updated_ms DESC, _id DESC", null).use { c ->
            while (c.moveToNext()) {
                val u = c.getString(c.getColumnIndexOrThrow("uuid")) ?: ""
                list.add(noteOf(c, counts[u] ?: 0))
            }
        }
        return list
    }

    fun noteById(id: Long): Note? {
        if (id <= 0) return null
        read.rawQuery("SELECT * FROM notes WHERE _id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) return noteOf(c, noteFiles(c.getString(c.getColumnIndexOrThrow("uuid")) ?: "").size)
        }
        return null
    }

    fun noteByUuid(uuid: String): Note? {
        if (uuid.isBlank()) return null
        read.rawQuery("SELECT * FROM notes WHERE uuid = ?", arrayOf(uuid)).use { c ->
            if (c.moveToFirst()) return noteOf(c, noteFiles(uuid).size)
        }
        return null
    }

    private fun noteOf(c: Cursor, fileCount: Int = 0) = Note(
        id = c.getLong(c.getColumnIndexOrThrow("_id")),
        title = c.getString(c.getColumnIndexOrThrow("title")) ?: "",
        body = c.getString(c.getColumnIndexOrThrow("body")) ?: "",
        createdMs = c.getLong(c.getColumnIndexOrThrow("created_ms")),
        updatedMs = c.getLong(c.getColumnIndexOrThrow("updated_ms")),
        uuid = c.getString(c.getColumnIndexOrThrow("uuid")),
        fileCount = fileCount
    )

    /** 新建（id=0）或修改一条笔记，返回 id */
    fun saveNote(id: Long, title: String, body: String): Long {
        val now = System.currentTimeMillis()
        return if (id <= 0) {
            val cv = ContentValues().apply {
                put("title", title)
                put("body", body)
                put("created_ms", now)
                put("updated_ms", now)
                put("uuid", T.uuid())
            }
            write.insert("notes", null, seeded(cv))
        } else {
            val cv = ContentValues().apply {
                put("title", title)
                put("body", body)
                put("updated_ms", now)
            }
            upd("notes", cv, "_id = ?", arrayOf(id.toString()))
            id
        }
    }

    /** 只挪时间戳：改附件时让这条笔记的 updated_ms 变新，同步顺序才对得上 */
    fun touchNote(noteId: Long) {
        runCatching {
            val cv = ContentValues().apply { put("updated_ms", System.currentTimeMillis()) }
            upd("notes", cv, "_id = ?", arrayOf(noteId.toString()))
        }
    }

    fun noteFiles(noteUuid: String): List<NoteFile> {
        val list = ArrayList<NoteFile>()
        if (noteUuid.isBlank()) return list
        runCatching {
            read.rawQuery("SELECT * FROM note_files WHERE note_uuid = ? ORDER BY _id ASC", arrayOf(noteUuid)).use { c ->
                while (c.moveToNext()) list.add(noteFileOf(c))
            }
        }
        return list
    }

    private fun noteFileOf(c: Cursor) = NoteFile(
        id = c.getLong(c.getColumnIndexOrThrow("_id")),
        uuid = c.getString(c.getColumnIndexOrThrow("uuid")) ?: "",
        noteUuid = c.getString(c.getColumnIndexOrThrow("note_uuid")) ?: "",
        name = c.getString(c.getColumnIndexOrThrow("name")) ?: "",
        mime = c.getString(c.getColumnIndexOrThrow("mime")) ?: "",
        size = c.getLong(c.getColumnIndexOrThrow("size")),
        createdMs = c.getLong(c.getColumnIndexOrThrow("created_ms")),
        updatedMs = c.getLong(c.getColumnIndexOrThrow("updated_ms"))
    )

    /**
     * 给笔记挂一个附件：二进制落到 filesDir/notes/<uuid>，表里只记元信息。
     * 返回附件 uuid，写失败返回 null。
     */
    fun addNoteFile(noteId: Long, name: String, mime: String, bytes: ByteArray): String? {
        val note = noteById(noteId) ?: return null
        val uuid = T.uuid()
        return runCatching {
            noteFileOf(uuid).outputStream().use { it.write(bytes) }
            val now = System.currentTimeMillis()
            val cv = ContentValues().apply {
                put("uuid", uuid)
                put("note_uuid", note.uuid ?: "")
                put("name", name)
                put("mime", mime)
                put("size", bytes.size.toLong())
                put("created_ms", now)
                put("updated_ms", now)
            }
            val rowId = write.insert("note_files", null, seeded(cv))
            touchNote(noteId)
            if (rowId > 0) uuid else null
        }.getOrNull()
    }

    fun deleteNoteFile(fileId: Long) {
        var uuid = ""
        var noteUuid = ""
        read.rawQuery("SELECT uuid, note_uuid FROM note_files WHERE _id = ?", arrayOf(fileId.toString())).use { c ->
            if (c.moveToFirst()) {
                uuid = c.getString(0) ?: ""
                noteUuid = c.getString(1) ?: ""
            }
        }
        if (uuid.isBlank()) return
        write.delete("note_files", "_id = ?", arrayOf(fileId.toString()))
        runCatching { noteFileOf(uuid).delete() }
        val cv = ContentValues().apply {
            put("uuid", uuid)
            put("kind", "note_file")
            put("deleted_ms", System.currentTimeMillis())
        }
        write.insertWithOnConflict("tombstones", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        runCatching {
            noteByUuid(noteUuid)?.let { touchNote(it.id) }
        }
    }

    /** 删笔记：进垃圾桶，附件行与文件一起清掉（会在确认框里说明） */
    fun deleteNote(id: Long, title: String) {
        val note = noteById(id) ?: return
        trashAdd("note", "notes", "_id = ?", arrayOf(id.toString()))
        val files = noteFiles(note.uuid ?: "")
        files.forEach { f ->
            runCatching { noteFileOf(f.uuid).delete() }
            val cv = ContentValues().apply {
                put("uuid", f.uuid)
                put("kind", "note_file")
                put("deleted_ms", System.currentTimeMillis())
            }
            write.insertWithOnConflict("tombstones", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            write.delete("note_files", "_id = ?", arrayOf(f.id.toString()))
        }
        write.delete("notes", "_id = ?", arrayOf(id.toString()))
        val u = note.uuid ?: ""
        if (u.isNotBlank()) {
            val cv = ContentValues().apply {
                put("uuid", u)
                put("kind", "note")
                put("deleted_ms", System.currentTimeMillis())
            }
            write.insertWithOnConflict("tombstones", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    /** 同步用：附件行在、但本机没有这份二进制 → 需要向对方要 */
    fun missingNoteFiles(): List<String> {
        val list = ArrayList<String>()
        runCatching {
            read.rawQuery("SELECT uuid FROM note_files", null).use { c ->
                while (c.moveToNext()) {
                    val u = c.getString(0) ?: ""
                    if (u.isNotBlank() && !hasNoteFile(u)) list.add(u)
                }
            }
        }
        return list
    }

    /** 同步收到附件二进制后落盘并更新大小 */
    fun saveIncomingNoteFile(uuid: String, bytes: ByteArray): Boolean {
        if (uuid.isBlank()) return false
        return runCatching {
            noteFileOf(uuid).outputStream().use { it.write(bytes) }
            val cv = ContentValues().apply { put("size", bytes.size.toLong()) }
            write.update("note_files", cv, "uuid = ?", arrayOf(uuid))
            true
        }.getOrDefault(false)
    }

    /**
     * 是否属于「紧急任务」：高优先级（prio=2），或任务象限为紧急（quad=4）。
     * 由本体任务派生出来的实例没有单独设置象限，因此还要沿 origin_id 查回本体。
     */
    private fun urgentTask(t: Task): Boolean {
        if (t.prio >= 2 || t.quad == 4) return true
        if (t.originId == 0L) return false
        val src = getTask(t.originId) ?: return false
        return src.prio >= 2 || src.quad == 4
    }

    /**
     * 到点之后再过完预计时长还没完成，就在待办区生成一份同名红色项。
     * 只看 done（是否完成），计过时但没完成也算逾期。
     * 仅对紧急任务生效；是否开启由设置页「逾期自动进待办（仅紧急任务）」控制。
     */
    fun ensureOverdue(now: Long = System.currentTimeMillis()): Int {
        val today = T.dayStart(now)
        val list = query(
            "SELECT * FROM tasks WHERE start_ms IS NOT NULL AND done = 0 AND start_ms >= ? AND start_ms <= ?",
            arrayOf(today.toString(), now.toString())
        )
        var n = 0
        list.forEach { t ->
            if (!urgentTask(t)) return@forEach  // 只有紧急任务才自动进待办
            val end = t.startMs!! + t.durMin.toLong() * 60_000L
            if (end > now) return@forEach
            if (t.resched == 1) return@forEach          // 已经重排过，不再骚扰
            if (t.backdated == 1) return@forEach        // 事后补排的，不按逾期处理
            var copies = 0
            read.rawQuery(
                "SELECT count(*) FROM tasks WHERE src_id = ?",
                arrayOf(t.id.toString())
            ).use { c -> if (c.moveToNext()) copies = c.getInt(0) }
            if (copies > 0) return@forEach              // 已经生成过（不论它现在在待办还是已排/已完成）
            // 派生项的 uuid 用「源任务 uuid + @od」，两台各自生成时才会合并成同一条
            addTask(
                t.title, t.note, t.prio, null, t.durMin, flag = 1, srcId = t.id,
                uuid = uuidOfTask(t.id)?.let { "$it@od" }, tag = t.tag
            )
            addRecord(
                "overdue", t.id, t.title, now,
                "超过 ${T.fmtTime(t.startMs!!)} 的计划时间仍未完成，已自动加入待办"
            )
            n++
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
            put("tag", t.tag?.takeIf { it.isNotBlank() })
            put("prio", t.prio)
            if (t.startMs == null) putNull("start_ms") else put("start_ms", t.startMs)
            put("dur_min", t.durMin)
            put("updated_ms", System.currentTimeMillis())
        }
        upd("tasks", cv, "_id = ?", arrayOf(t.id.toString()))
        addRecord("edit", t.id, t.title, System.currentTimeMillis(), "修改为 " + (t.startMs?.let { T.fmtDate(it) + " " + T.fmtTime(it) } ?: "未安排"))
    }

    fun schedule(id: Long, startMs: Long, durMin: Int, title: String) {
        val t = getTask(id)
        if (t != null && t.srcId > 0) {
            // 这条是逾期派生项，被重新排上时间轴：原任务记为「已重排」，以后不再生成红色待办
            write.execSQL(
                "UPDATE tasks SET resched = 1, updated_ms = ? WHERE _id = ?",
                arrayOf<Any>(System.currentTimeMillis(), t.srcId)
            )
        }
        // 排到一个已经过完的时段 = 事后补记，之后不按逾期处理
        val backdated = if (startMs + durMin.toLong() * 60_000L <= System.currentTimeMillis()) 1 else 0
        val cv = ContentValues().apply {
            put("start_ms", startMs)
            put("dur_min", durMin)
            put("flag", 0) // 重新排上时间轴就不再是"逾期块"
            put("backdated", backdated)
            put("updated_ms", System.currentTimeMillis())
        }
        upd("tasks", cv, "_id = ?", arrayOf(id.toString()))
        addRecord("schedule", id, title, startMs, "安排到时间轴 ${T.fmtTime(startMs)}")
    }

    fun markResched(srcId: Long) {
        write.execSQL(
            "UPDATE tasks SET resched = 1, updated_ms = ? WHERE _id = ?",
            arrayOf<Any>(System.currentTimeMillis(), srcId)
        )
    }

    /** 待办页：把一条待办指定到某一天（「今日待办」），forDay = 0 表示回自由区 */
    fun setForDay(id: Long, forDay: Long, title: String) {
        write.execSQL(
            "UPDATE tasks SET for_day = ?, start_ms = NULL, updated_ms = ? WHERE _id = ?",
            arrayOf<Any>(forDay, System.currentTimeMillis(), id)
        )
        addRecord("schedule", id, title, System.currentTimeMillis(),
            if (forDay != 0L) "移到今日待办（${T.fmtDateOnly(forDay)}）" else "移回自由区")
    }

    fun moveToPending(id: Long, title: String) {
        // 从时间轴挪回待办的，默认落自由区（for_day 清零）；
        // 周期任务生成的实例保留 for_day，免得当天再被补生成一张重复的
        write.execSQL(
            "UPDATE tasks SET start_ms = NULL, " +
                "for_day = CASE WHEN origin_id > 0 AND origin_id IN (SELECT _id FROM tasks WHERE cycle > 0) " +
                "THEN for_day ELSE 0 END, updated_ms = ? WHERE _id = ?",
            arrayOf<Any>(System.currentTimeMillis(), id)
        )
        addRecord("schedule", id, title, System.currentTimeMillis(), "移回待办区")
    }

    /** 批量打标签（多选后一次标记）；tag 传 null 或空白表示清掉标签 */
    fun tagTasks(ids: List<Long>, tag: String?) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        val name = tag?.trim()?.takeIf { it.isNotEmpty() }
        val cv = ContentValues().apply {
            if (name == null) putNull("tag") else put("tag", name)
            put("updated_ms", now)
        }
        val holders = ids.joinToString(",") { "?" }
        val args = ids.map { it.toString() }.toTypedArray()
        upd("tasks", cv, "_id IN ($holders)", args)
        addRecord("tag", ids.first(), "批量标记", now, (name?.let { "#$it" } ?: "清除标签") + " · ${ids.size} 条")
    }

    fun setDone(id: Long, done: Boolean, title: String, syncBody: Boolean = true) {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("done", if (done) 1 else 0)
            if (done) put("done_at", now) else putNull("done_at")
            put("updated_ms", now)
        }
        upd("tasks", cv, "_id = ?", arrayOf(id.toString()))
        addRecord(if (done) "done" else "undone", id, title, now, if (done) "完成" else "取消完成")
        // 衍生的待办任务完成 / 取消完成 → 对应本体任务标记 / 取消标记（周期本体同时记本轮完成时刻）
        if (syncBody) syncBodyMarkedByInstance(id, done)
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

    /** 撤销用：把一条任务的时间/完成状态等整体写回快照 */
    fun restoreSnapshot(t: Task) {
        val cv = ContentValues().apply {
            put("title", t.title)
            put("note", t.note)
            put("prio", t.prio)
            if (t.startMs == null) putNull("start_ms") else put("start_ms", t.startMs)
            put("dur_min", t.durMin)
            put("done", if (t.done) 1 else 0)
            if (t.doneAt == null) putNull("done_at") else put("done_at", t.doneAt)
            put("marked", if (t.marked) 1 else 0)
            put("flag", t.flag)
            put("src_id", t.srcId)
            put("resched", t.resched)
            put("backdated", t.backdated)
            put("updated_ms", System.currentTimeMillis())
        }
        upd("tasks", cv, "_id = ?", arrayOf(t.id.toString()))
        // 撤销衍生待办的完成时，本体标记也跟着回退
        syncBodyMarkedByInstance(t.id, t.done)
        addRecord("undo", t.id, t.title, System.currentTimeMillis(), "撤销回原样")
    }

    /** 撤销删除：把整条任务按原 id 塞回去（id 被占用就换新 id） */
    fun insertSnapshot(t: Task): Long {
        val now = System.currentTimeMillis()
        fun cv(withId: Boolean) = ContentValues().apply {
            if (withId) put("_id", t.id)
            put("title", t.title)
            put("note", t.note)
            put("prio", t.prio)
            if (t.startMs == null) putNull("start_ms") else put("start_ms", t.startMs)
            put("dur_min", t.durMin)
            put("done", if (t.done) 1 else 0)
            if (t.doneAt == null) putNull("done_at") else put("done_at", t.doneAt)
            put("marked", if (t.marked) 1 else 0)
            put("flag", t.flag)
            put("src_id", t.srcId)
            put("resched", t.resched)
            put("backdated", t.backdated)
            put("created_ms", t.createdMs)
            put("updated_ms", now)
            put("uuid", T.uuid())
        }
        var id = write.insert("tasks", null, seeded(cv(true)))
        if (id < 0) id = write.insert("tasks", null, seeded(cv(false)))
        if (id < 0) id = write.insert("tasks", null, seeded(cv(false)))
        addRecord("undo", id, t.title, now, "撤销删除")
        return id
    }


    /** 分级页用：所有非逾期派生项 */
    fun treeTasks(): List<Task> =
        query("SELECT * FROM tasks WHERE flag = 0 ORDER BY done ASC, created_ms ASC", emptyArray())

    fun setTodoFlag(id: Long, inTodo: Int) {
        write.execSQL(
            "UPDATE tasks SET in_todo = ?, updated_ms = ? WHERE _id = ?",
            arrayOf(inTodo.toString(), System.currentTimeMillis().toString(), id.toString())
        )
    }

    /** 勾选完成；若带级联，子孙一并同步 */
    /**
     * 衍生待办完成同步到本体：本体写 marked（连同子任务一起），不写 done / done_at，
     * 也不产生 kind="done" 记录，所以不会出现在一日时间轴上。
     */
    private fun syncBodyMarkedByInstance(instId: Long, done: Boolean) {
        val inst = getTask(instId) ?: return
        if (inst.isBody == 1 || inst.originId <= 0L) return
        val b = getTask(inst.originId) ?: return
        if (b.isBody != 1) return
        setMarked(b.id, done, true)
        if (b.cycle > 0) {
            val now = System.currentTimeMillis()
            val cv = ContentValues().apply {
                put("last_done_ms", if (done) now else 0L)
                put("updated_ms", now)
            }
            upd("tasks", cv, "_id = ?", arrayOf(b.id.toString()))
        }
    }

    /** 本体任务的「标记」：cascade=true 时连同所有子孙一起标记 / 取消标记，返回涉及条数 */
    fun setMarked(id: Long, marked: Boolean, cascade: Boolean = true): Int {
        val root = getTask(id) ?: return 0
        val now = System.currentTimeMillis()
        var count = 0
        fun apply(x: Task) {
            val cv = ContentValues().apply {
                put("marked", if (marked) 1 else 0)
                put("updated_ms", now)
            }
            upd("tasks", cv, "_id = ?", arrayOf(x.id.toString()))
            count++
            if (cascade) childrenOf(x.id).forEach { apply(it) }
        }
        apply(root)
        return count
    }

    fun setDoneCascade(id: Long, done: Boolean, cascade: Boolean) {
        val now = System.currentTimeMillis()
        val v = if (done) 1 else 0
        val cv = ContentValues().apply {
            put("done", v)
            if (done) put("done_at", now) else putNull("done_at")
            put("updated_ms", now)
        }
        upd("tasks", cv, "_id = ?", arrayOf(id.toString()))
        if (cascade) {
            val kids = childrenOf(id)
            kids.forEach { setDoneCascade(it.id, done, true) }
        }
    }

    fun childrenOf(parentId: Long): List<Task> =
        query("SELECT * FROM tasks WHERE parent_id = ? AND flag = 0 ORDER BY done ASC, created_ms ASC",
            arrayOf(parentId.toString()))

    /** 删除任务及其所有子孙 */
    fun deleteTaskTree(t: Task) {
        childrenOf(t.id).forEach { deleteTaskTree(it) }
        trashAdd("task", "tasks", "_id = ?", arrayOf(t.id.toString()))
        tombWhere("_id = ?", arrayOf(t.id.toString()))
        write.delete("tasks", "_id = ?", arrayOf(t.id.toString()))
        addRecord("delete", t.id, t.title, System.currentTimeMillis(), "删除任务")
    }


    // ---------------- 本体任务 / 待办实例 ----------------

    /** 任务页四象限用的本体列表（含已完成的） */
    fun bodies(): List<Task> =
        query("SELECT * FROM tasks WHERE is_body = 1 ORDER BY done ASC, created_ms ASC", emptyArray())

    fun bodiesOfQuad(quad: Int): List<Task> =
        query("SELECT * FROM tasks WHERE is_body = 1 AND quad = ? ORDER BY done ASC, created_ms ASC",
            arrayOf(quad.toString()))

    fun instancesOf(bodyId: Long): List<Task> =
        query("SELECT * FROM tasks WHERE origin_id = ? ORDER BY _id ASC", arrayOf(bodyId.toString()))

    /** 本体在某一天有没有生成过实例 */
    fun instanceOfDay(bodyId: Long, day: Long): Task? {
        val l = query("SELECT * FROM tasks WHERE origin_id = ? AND for_day = ? LIMIT 1",
            arrayOf(bodyId.toString(), day.toString()))
        return l.firstOrNull()
    }

    /** 周期本体在 day 这天是否已经生成过实例（即使那张实例后来被挪到自由区、for_day 变成 0，uuid 里仍记着生成日） */
    fun hasCycleInstanceForDay(bodyId: Long, day: Long): Boolean {
        val ou = uuidOfTask(bodyId)
        if (ou.isNullOrBlank()) return false
        read.rawQuery(
            "SELECT _id FROM tasks WHERE origin_id = ? AND uuid = ? LIMIT 1",
            arrayOf(bodyId.toString(), "$ou@$day")
        ).use { c -> return c.moveToFirst() }
    }

    /** 任务页新列表：所有本体（含子任务），按父 + 排序号 */
    fun bodiesOrdered(): List<Task> =
        query("SELECT * FROM tasks WHERE is_body = 1 AND flag = 0 ORDER BY parent_id ASC, ord ASC, created_ms ASC",
            emptyArray())

    /** 同一父任务下一个新的排序号（排到末尾） */
    fun nextOrd(parentId: Long): Int {
        read.rawQuery("SELECT IFNULL(MAX(ord),0) FROM tasks WHERE is_body = 1 AND parent_id = ?",
            arrayOf(parentId.toString())).use { c ->
            return if (c.moveToFirst()) c.getInt(0) + 10 else 10
        }
    }

    fun setParentOrd(id: Long, parentId: Long, ord: Int) {
        write.execSQL(
            "UPDATE tasks SET parent_id = ?, ord = ?, updated_ms = ? WHERE _id = ?",
            arrayOf(parentId.toString(), ord.toString(), System.currentTimeMillis().toString(), id.toString())
        )
    }

    /** 重写一批本体的父与序号：pairs = (id, parentId, ord) */
    fun rewriteTree(pairs: List<Triple<Long, Long, Int>>) {
        val now = System.currentTimeMillis()
        write.beginTransaction()
        runCatching {
            pairs.forEach { (id, parent, ord) ->
                write.execSQL(
                    "UPDATE tasks SET parent_id = ?, ord = ?, updated_ms = ? WHERE _id = ?",
                    arrayOf(parent.toString(), ord.toString(), now.toString(), id.toString())
                )
            }
            write.setTransactionSuccessful()
        }
        write.endTransaction()
    }

    /** 编辑本体任务的设置（任务页新建/修改都走这里） */
    fun updateBody(
        id: Long,
        title: String,
        note: String?,
        prio: Int,
        quad: Int,
        cycle: Int,
        cycleDays: String?,
        cycleN: Int,
        bodyTime: Int,
        cycInto: Int
    ) {
        write.execSQL(
            "UPDATE tasks SET title = ?, note = ?, prio = ?, quad = ?, cycle = ?, cycle_days = ?, " +
                "cycle_n = ?, body_time = ?, cyc_into = ?, updated_ms = ? WHERE _id = ?",
            arrayOf(
                title, note, prio.toString(), quad.toString(), cycle.toString(), cycleDays,
                cycleN.toString(), bodyTime.toString(), cycInto.toString(),
                System.currentTimeMillis().toString(), id.toString()
            )
        )
    }

    /** 本体「待」：给它生成一张今天的待办（已有就不重复） */
    fun ensureInstance(b: Task, day: Long, startMs: Long?, into: Int): Long {
        val exist = query(
            "SELECT * FROM tasks WHERE origin_id = ? AND for_day = ? AND done = 0 LIMIT 1",
            arrayOf(b.id.toString(), day.toString())
        ).firstOrNull()
        val ou = uuidOfTask(b.id)
        if (exist != null) {
            // 已有实例：更新它的时间与归属，别生成第二张
            write.execSQL(
                "UPDATE tasks SET start_ms = ?, in_todo = 1, updated_ms = ? WHERE _id = ?",
                arrayOf(
                    if (startMs == null) null else startMs.toString(),
                    System.currentTimeMillis().toString(), exist.id.toString()
                )
            )
            return exist.id
        }
        return addTask(
            b.title, b.note, b.prio, startMs, b.durMin,
            inTodo = 1, isBody = 0, originId = b.id, forDay = day,
            uuid = if (ou.isNullOrBlank()) null else "$ou@$day",
            tag = b.tag, cycInto = into
        )
    }

    /** 删本体：keepInstances = true 只删本体，待办留给用户 */
    fun deleteBody(b: Task, keepInstances: Boolean) {
        if (keepInstances) {
            // 本体 + 它的子任务本体都删掉，但待办（实例）留着，只是断掉来源
            val ids = ArrayList<Long>()
            fun collect(id: Long) {
                ids.add(id)
                childrenOf(id).forEach { collect(it.id) }
            }
            collect(b.id)
            ids.forEach { id ->
                trashAdd("task", "tasks", "_id = ?", arrayOf(id.toString()))
                tombWhere("_id = ?", arrayOf(id.toString()))
                write.delete("tasks", "_id = ?", arrayOf(id.toString()))
                write.execSQL(
                    "UPDATE tasks SET origin_id = 0, parent_id = 0 WHERE origin_id = ? OR parent_id = ?",
                    arrayOf(id.toString(), id.toString())
                )
            }
            addRecord("delete", b.id, b.title, System.currentTimeMillis(), "删除本体（保留待办）")
            return
        }
        deleteBodyAll(b)
    }

    private fun deleteBodyAll(b: Task) {
        trashAdd("task", "tasks", "origin_id = ? OR parent_id = ? OR _id = ?",
            arrayOf(b.id.toString(), b.id.toString(), b.id.toString()))
        tombWhere("origin_id = ?", arrayOf(b.id.toString()))
        tombWhere("parent_id = ?", arrayOf(b.id.toString()))
        tombWhere("_id = ?", arrayOf(b.id.toString()))
        write.delete("tasks", "origin_id = ?", arrayOf(b.id.toString()))
        write.delete("tasks", "parent_id = ?", arrayOf(b.id.toString()))
        write.delete("tasks", "_id = ?", arrayOf(b.id.toString()))
        addRecord("delete", b.id, b.title, System.currentTimeMillis(), "删除本体任务")
    }

    /** 周期本体今天该不该生成 */
    fun cycleDue(b: Task, today: Long): Boolean {
        if (b.cycle <= 0) return false
        return when (b.cycle) {
            1 -> true
            2 -> {
                val cal = java.util.Calendar.getInstance()
                cal.timeInMillis = today + 12 * 3600_000L
                val dow = cal.get(java.util.Calendar.DAY_OF_WEEK) // 1=周日
                val iso = if (dow == 1) 7 else dow - 1
                (b.cycleDays ?: "").split(",").filter { it.isNotBlank() }
                    .any { it.trim().toIntOrNull() == iso }
            }
            3 -> {
                // 每 N 天：以「上次完成那天」为锚（没完成过就用创建那天），按固定步长落点
                val n = b.cycleN.coerceAtLeast(1)
                val base = T.dayStart(if (b.lastDoneMs > 0) b.lastDoneMs else b.createdMs)
                val days = ((T.dayStart(today) - base) / T.DAY).toInt()
                days >= 0 && days % n == 0
            }
            4 -> {
                // 本次完成后 N 天：从上次完成算，隔 N 天再出现；没完成过就当立刻可以出现
                val n = b.cycleN.coerceAtLeast(1)
                if (b.lastDoneMs <= 0) true
                else (T.dayStart(today) - T.dayStart(b.lastDoneMs)) / T.DAY >= n
            }
            else -> false
        }
    }

    /** 完成记录：本体当天只记一条，避免本体和实例各记一次 */
    fun recordBodyDoneOnce(bodyId: Long, title: String, day: Long) {
        val has = runCatching {
            read.rawQuery(
                "SELECT COUNT(*) FROM records WHERE kind = 'done' AND task_id = ? AND ts_ms >= ? AND ts_ms < ?",
                arrayOf(bodyId.toString(), day.toString(), (day + T.DAY).toString())
            ).use { c -> c.moveToFirst() && c.getInt(0) > 0 }
        }.getOrDefault(false)
        if (has) return
        addRecord("done", bodyId, title, System.currentTimeMillis(), "完成任务")
    }

    /** 兜底的原生 SQL 执行（少量特殊字段用） */
    fun writeRaw(sql: String, args: Array<String>) {
        write.execSQL(sql, args as Array<Any>)
    }

    fun deleteTask(id: Long, title: String) {
        trashAdd("task", "tasks", "_id = ?", arrayOf(id.toString()))
        tombWhere("_id = ?", arrayOf(id.toString()))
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
            put("paused_at", 0)
            put("uuid", T.uuid())
        }
        return write.insert("sessions", null, seeded(cv))
    }

    fun endSession(id: Long, startMs: Long, elapsedMs: Long, pausedMs: Long) {
        val cv = ContentValues().apply {
            put("start_ms", startMs)
            put("end_ms", startMs + elapsedMs)
            put("paused_ms", pausedMs)
        }
        upd("sessions", cv, "_id = ?", arrayOf(id.toString()))
    }

    /** 所有还没收尾的计时（可以同时有多条：不同任务并行、或同一任务分多段） */
    fun openSessions(sinceMs: Long = 0L): List<Session> {
        val list = ArrayList<Session>()
        val where = if (sinceMs > 0) " AND start_ms >= ?" else ""
        val args = if (sinceMs > 0) arrayOf(sinceMs.toString()) else null
        read.rawQuery(
            "SELECT * FROM sessions WHERE (end_ms IS NULL OR end_ms <= 0)$where ORDER BY start_ms ASC",
            args
        ).use { c ->
            while (c.moveToNext()) list.add(sessionOf(c))
        }
        return list
    }

    /** 某任务正在跑的计时（可能不止一条，取最新的一条给 UI 用） */
    fun openSessionOfTask(taskId: Long): Session? =
        openSessions().lastOrNull { it.taskId == taskId }

    fun sessionElapsed(id: Long, now: Long = System.currentTimeMillis()): Long {
        read.rawQuery("SELECT * FROM sessions WHERE _id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) return sessionOf(c).elapsed(now)
        }
        return 0L
    }

    fun pauseSession(id: Long) {
        val s = sessionById(id) ?: return
        if (!s.running || s.pausedAt > 0) return
        upd(
            "sessions",
            ContentValues().apply { put("paused_at", System.currentTimeMillis()) },
            "_id = ?", arrayOf(id.toString())
        )
    }

    fun resumeSession(id: Long) {
        val s = sessionById(id) ?: return
        if (!s.running || s.pausedAt <= 0) return
        val add = (System.currentTimeMillis() - s.pausedAt).coerceAtLeast(0L)
        upd(
            "sessions",
            ContentValues().apply {
                put("paused_ms", s.pausedMs + add)
                put("paused_at", 0)
            },
            "_id = ?", arrayOf(id.toString())
        )
    }

    /** 收尾一条计时，返回净计时毫秒 */
    /** 手动补录一条已结束的计时（一日页「补录计时」用）；taskId=0 表示不对应任何任务 */
    fun addManualSession(taskId: Long, title: String, startMs: Long, endMs: Long): Long {
        val v = ContentValues().apply {
            put("task_id", taskId)
            put("title", title)
            put("start_ms", startMs)
            put("end_ms", endMs)
            put("paused_ms", 0)
            put("paused_at", 0)
            put("uuid", java.util.UUID.randomUUID().toString())
        }
        return runCatching { write.insert("sessions", null, seeded(v)) }.getOrDefault(0L)
    }

    /** 一日页右栏「调整记录」：标题、开始、结束一起改 */
    fun updateSessionFull(id: Long, title: String, startMs: Long, endMs: Long?) {
        val cv = ContentValues().apply {
            put("title", title)
            put("start_ms", startMs)
            if (endMs == null) putNull("end_ms") else put("end_ms", endMs)
        }
        runCatching { upd("sessions", cv, "_id = ?", arrayOf(id.toString())) }
    }

    /** 撤销删除记录：连 uuid 一起塞回去，同步时才不会被当成新记录 */
    fun restoreSession(s: Session): Long {
        val v = ContentValues().apply {
            put("task_id", s.taskId)
            put("title", s.title)
            put("start_ms", s.startMs)
            if (s.endMs == null) putNull("end_ms") else put("end_ms", s.endMs)
            put("paused_ms", s.pausedMs)
            put("paused_at", s.pausedAt)
            put("uuid", java.util.UUID.randomUUID().toString())
        }
        return runCatching { write.insert("sessions", null, seeded(v)) }.getOrDefault(0L)
    }

    fun closeSession(id: Long): Long {
        val s = sessionById(id) ?: return 0L
        if (!s.running) return s.elapsed()
        val now = System.currentTimeMillis()
        val paused = s.pausedMs + if (s.pausedAt > 0) (now - s.pausedAt).coerceAtLeast(0L) else 0L
        val net = (now - s.startMs - paused).coerceAtLeast(0L)
        // 跨零点：一段计时切开成两段，前一天那截留在昨天、后一截算在今天，一日页统计才不会串天
        val cut = T.dayStart(now)
        if (s.startMs < cut && now > cut) {
            val before = (cut - s.startMs).coerceAtLeast(0L)
            val p1 = paused.coerceAtMost(before)
            upd(
                "sessions",
                ContentValues().apply {
                    put("end_ms", cut)
                    put("paused_ms", p1)
                    put("paused_at", 0)
                },
                "_id = ?", arrayOf(id.toString())
            )
            val v = ContentValues().apply {
                put("task_id", s.taskId)
                put("title", s.title)
                put("start_ms", cut)
                put("end_ms", now)
                put("paused_ms", (paused - p1).coerceAtLeast(0L))
                put("paused_at", 0)
                put("uuid", T.uuid())
            }
            runCatching { write.insert("sessions", null, seeded(v)) }
            return net
        }
        upd(
            "sessions",
            ContentValues().apply {
                put("end_ms", now)
                put("paused_ms", paused)
                put("paused_at", 0)
            },
            "_id = ?", arrayOf(id.toString())
        )
        return net
    }

    fun sessionById(id: Long): Session? {
        read.rawQuery("SELECT * FROM sessions WHERE _id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) return sessionOf(c)
        }
        return null
    }

    /** 某任务累计专注（只算已收尾的） */
    fun focusOfTask(taskId: Long): Long {
        read.rawQuery(
            "SELECT IFNULL(SUM(end_ms - start_ms - paused_ms),0) FROM sessions " +
                "WHERE task_id = ? AND end_ms > start_ms",
            arrayOf(taskId.toString())
        ).use { c -> if (c.moveToFirst()) return c.getLong(0).coerceAtLeast(0L) }
        return 0L
    }

    private fun sessionOf(c: android.database.Cursor): Session {
        val endIdx = c.getColumnIndexOrThrow("end_ms")
        val endV = if (c.isNull(endIdx)) 0L else c.getLong(endIdx)
        return Session(
            id = c.getLong(c.getColumnIndexOrThrow("_id")),
            taskId = c.getLong(c.getColumnIndexOrThrow("task_id")),
            title = c.getString(c.getColumnIndexOrThrow("title")) ?: "",
            startMs = c.getLong(c.getColumnIndexOrThrow("start_ms")),
            endMs = if (endV <= 0L) null else endV,
            pausedMs = c.getLong(c.getColumnIndexOrThrow("paused_ms")),
            pausedAt = c.getColumnIndex("paused_at").let { if (it >= 0) c.getLong(it) else 0L }
        )
    }

    /** 这条计时是否已经收尾（进程被杀时用来清理残留在 SharedPreferences 的状态） */
    fun isSessionClosed(id: Long): Boolean {
        read.rawQuery("SELECT end_ms FROM sessions WHERE _id = ?", arrayOf(id.toString())).use { c ->
            // 行都不在了也当作已收尾，避免残留一个假悬浮窗；end_ms 为 0 是脏数据，当作还没结束
            return !c.moveToFirst() || (!c.isNull(0) && c.getLong(0) > 0L)
        }
    }

    fun updateSession(id: Long, startMs: Long, endMs: Long?) {
        val cv = ContentValues().apply {
            put("start_ms", startMs)
            if (endMs == null) putNull("end_ms") else put("end_ms", endMs)
        }
        upd("sessions", cv, "_id = ?", arrayOf(id.toString()))
    }

    fun deleteSession(id: Long) {
        trashAdd("session", "sessions", "_id = ?", arrayOf(id.toString()))
        var uuid = ""
        runCatching {
            read.rawQuery("SELECT uuid FROM sessions WHERE _id = ?", arrayOf(id.toString())).use { c ->
                if (c.moveToFirst()) uuid = c.getString(0) ?: ""
            }
        }
        write.delete("sessions", "_id = ?", arrayOf(id.toString()))
        tombKind(uuid, "session")
    }

    /** 记一条非任务的删除墓碑（计时 / 一日记录 / 备忘都用它），同步时对方才知道是「删了」而不是「本来没有」 */
    private fun tombKind(uuid: String?, kind: String) {
        if (uuid.isNullOrBlank()) return
        val cv = ContentValues().apply {
            put("uuid", uuid)
            put("kind", kind)
            put("deleted_ms", System.currentTimeMillis())
        }
        runCatching {
            write.insertWithOnConflict("tombstones", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    // ---------------- 垃圾桶 ----------------
    // 删东西不再直接销毁：先把整行快照塞进 trash 表，之后在设置 → 垃圾桶里可以找回。
    // 任务和备忘恢复时保留原 uuid（父子、本体关系靠它接回去），同时把墓碑撤掉，
    // 否则下一次同步会被另一台按墓碑再删一遍。计时和一日记录恢复时换新 uuid，
    // 它们没有关系依赖，换 uuid 反而能绕开对方那条旧墓碑。

    class TrashItem(
        val id: Long,
        val kind: String,
        val title: String,
        val detail: String,
        val deletedMs: Long
    )

    /** 把一个表里匹配的行整行拍成 JSON 存进垃圾桶（删除之前调用） */
    private fun trashAdd(kind: String, table: String, where: String, args: Array<String>) {
        runCatching {
            read.rawQuery("SELECT * FROM $table WHERE $where", args).use { c ->
                while (c.moveToNext()) {
                    val o = JSONObject()
                    for (i in 0 until c.columnCount) {
                        val n = c.getColumnName(i)
                        if (n == "_id") continue
                        when (c.getType(i)) {
                            Cursor.FIELD_TYPE_NULL -> o.put(n, JSONObject.NULL)
                            Cursor.FIELD_TYPE_INTEGER -> o.put(n, c.getLong(i))
                            Cursor.FIELD_TYPE_FLOAT -> o.put(n, c.getDouble(i))
                            else -> o.put(n, c.getString(i) ?: "")
                        }
                    }
                    if (table == "tasks") {
                        val pid = o.optLong("parent_id", 0L)
                        val oid = o.optLong("origin_id", 0L)
                        o.put("_parent_uuid", if (pid > 0L) (uuidOfTask(pid) ?: "") else "")
                        o.put("_origin_uuid", if (oid > 0L) (uuidOfTask(oid) ?: "") else "")
                    }
                    val cv = ContentValues().apply {
                        put("kind", kind)
                        put("uuid", o.optString("uuid", ""))
                        put("title", o.optString("title", ""))
                        put("detail", trashDetail(kind, o))
                        put("json", o.toString())
                        put("deleted_ms", System.currentTimeMillis())
                    }
                    runCatching { write.insert("trash", null, cv) }
                }
            }
        }
    }

    /** 垃圾桶里那一行的副标题：尽量让人一眼认出是哪条 */
    private fun trashDetail(kind: String, o: JSONObject): String {
        val parts = ArrayList<String>()
        when (kind) {
            "task" -> {
                val st = o.optLong("start_ms", 0L)
                val dur = o.optLong("dur_min", 60L).coerceAtLeast(1L)
                if (st > 0L) parts.add(T.fmtTime(st) + "–" + T.fmtTime(st + dur * 60000L))
                else if (o.optInt("in_todo", 1) == 1) parts.add("在待办区")
                if (o.optInt("is_body", 0) == 1) parts.add("本体任务")
                parts.add(listOf("分级", "周期", "临时", "紧急")[o.optInt("quad", 3).coerceIn(0, 3)])
                if (o.optInt("done", 0) == 1) parts.add("已完成")
                val qTag = o.optString("tag", "")
                if (qTag.isNotBlank()) parts.add("#" + qTag)
            }
            "memo" -> {
                val body = o.optString("body", "").replace("\n", " ").trim()
                if (body.isNotBlank()) parts.add(if (body.length > 40) body.take(40) + "…" else body)
            }
            "note" -> {
                val body = o.optString("body", "").replace("\n", " ").trim()
                if (body.isNotBlank()) parts.add(if (body.length > 40) body.take(40) + "…" else body)
                parts.add("笔记")
            }
            "session" -> {
                val st = o.optLong("start_ms", 0L)
                val en = o.optLong("end_ms", 0L)
                if (st > 0L) parts.add(T.fmtTime(st) + if (en > st) "–" + T.fmtTime(en) else " 起")
                if (en > st) parts.add("计时 " + T.fmtDurCn(en - st))
            }
            else -> {
                val ts = o.optLong("ts_ms", 0L)
                if (ts > 0L) parts.add(T.fmtTime(ts))
                val d = o.optString("detail", "")
                if (d.isNotBlank()) parts.add(d)
            }
        }
        return parts.joinToString(" · ")
    }

    /** 垃圾桶列表，新的在前 */
    fun trashList(): List<TrashItem> {
        val list = ArrayList<TrashItem>()
        runCatching {
            read.rawQuery(
                "SELECT _id, kind, title, detail, deleted_ms FROM trash ORDER BY deleted_ms DESC LIMIT 300",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    list.add(
                        TrashItem(
                            c.getLong(0),
                            c.getString(1) ?: "task",
                            c.getString(2) ?: "",
                            c.getString(3) ?: "",
                            c.getLong(4)
                        )
                    )
                }
            }
        }
        return list
    }

    fun trashCount(): Int = runCatching {
        var n = 0
        read.rawQuery("SELECT COUNT(*) FROM trash", null).use { c -> if (c.moveToFirst()) n = c.getInt(0) }
        n
    }.getOrDefault(0)

    private fun idOfUuid(uuid: String): Long {
        if (uuid.isBlank()) return 0L
        var id = 0L
        runCatching {
            read.rawQuery("SELECT _id FROM tasks WHERE uuid = ? LIMIT 1", arrayOf(uuid)).use { c ->
                if (c.moveToFirst()) id = c.getLong(0)
            }
        }
        return id
    }

    /** 从垃圾桶恢复一条，成功返回 true */
    fun trashRestore(id: Long): Boolean = runCatching {
        var kind = "task"
        var jsonText = ""
        read.rawQuery("SELECT kind, json FROM trash WHERE _id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) {
                kind = c.getString(0) ?: "task"
                jsonText = c.getString(1) ?: ""
            }
        }
        if (jsonText.isBlank()) return@runCatching false
        val o = JSONObject(jsonText)
        val table = when (kind) {
            "memo" -> "memos"
            "note" -> "notes"
            "session" -> "sessions"
            "record" -> "records"
            else -> "tasks"
        }
        val now = System.currentTimeMillis()
        // 计时和一日记录换新 uuid；任务和备忘保留，关系与去重都靠它
        val newUuid = if (table == "sessions" || table == "records") T.uuid() else o.optString("uuid", "")
        if (table == "tasks") {
            val pu = o.optString("_parent_uuid", "")
            val ou = o.optString("_origin_uuid", "")
            o.put("parent_id", idOfUuid(pu))
            o.put("origin_id", idOfUuid(ou))
        }
        val cv = ContentValues()
        for (k in o.keys()) {
            if (k == "uuid" || k.startsWith("_")) continue
            when (val v = o.opt(k)) {
                null, JSONObject.NULL -> cv.putNull(k)
                is Int -> cv.put(k, v.toLong())
                is Long -> cv.put(k, v)
                is Double -> cv.put(k, v)
                is Boolean -> cv.put(k, if (v) 1L else 0L)
                else -> cv.put(k, v.toString())
            }
        }
        if (newUuid.isNotBlank()) cv.put("uuid", newUuid)
        cv.put("updated_ms", now)
        cv.put("rev", o.optLong("rev", 0L) + 1L)
        cv.put("rev_dev", devId())
        write.beginTransaction()
        try {
            // 同一个 uuid 的行如果还留着（比如从别处又同步回来），先清掉再插，避免出现两条
            if (newUuid.isNotBlank()) write.delete(table, "uuid = ?", arrayOf(newUuid))
            write.insert(table, null, cv)
            // 撤墓碑：不撤的话另一台会按旧墓碑把它再删一次
            if (newUuid.isNotBlank()) write.delete("tombstones", "uuid = ?", arrayOf(newUuid))
            if (o.optString("uuid", "").isNotBlank()) write.delete("tombstones", "uuid = ?", arrayOf(o.optString("uuid", "")))
            write.delete("trash", "_id = ?", arrayOf(id.toString()))
            write.setTransactionSuccessful()
        } finally {
            write.endTransaction()
        }
        addRecord("restore", 0, o.optString("title", ""), now, "从垃圾桶恢复")
        true
    }.getOrDefault(false)

    fun trashPurge(id: Long) {
        runCatching { write.delete("trash", "_id = ?", arrayOf(id.toString())) }
    }

    fun trashClear() {
        runCatching { write.delete("trash", null, null) }
    }

    /** 垃圾桶只留最近 30 天，避免无限长 */
    fun trashPrune(days: Int = 30) {
        runCatching {
            write.delete("trash", "deleted_ms < ?", arrayOf((System.currentTimeMillis() - days * 86400_000L).toString()))
        }
    }

    fun sessionsOfDay(dayStart: Long): List<Session> {
        val list = ArrayList<Session>()
        read.rawQuery(
            "SELECT * FROM sessions WHERE start_ms >= ? AND start_ms < ? ORDER BY start_ms ASC",
            arrayOf(dayStart.toString(), (dayStart + T.DAY).toString())
        ).use { c ->
            while (c.moveToNext()) list.add(sessionOf(c))
        }
        return list
    }

    /** 同名任务的全部专注记录（统计页用） */
    fun sessionsByTitle(title: String): List<Session> {
        val list = ArrayList<Session>()
        read.rawQuery(
            "SELECT * FROM sessions WHERE title = ? ORDER BY start_ms ASC",
            arrayOf(title)
        ).use { c ->
            while (c.moveToNext()) list.add(sessionOf(c))
        }
        return list
    }

    /** 同名任务的全部完成记录（按完成时间） */
    fun doneTasksByTitle(title: String): List<Task> =
        query(
            "SELECT * FROM tasks WHERE title = ? AND done = 1 AND done_at IS NOT NULL ORDER BY done_at ASC",
            arrayOf(title)
        )

    // ---------------- 记录 ----------------

    fun addRecord(kind: String, taskId: Long, title: String, ts: Long, detail: String?) {
        val cv = ContentValues().apply {
            put("kind", kind)
            put("task_id", taskId)
            put("title", title)
            put("ts_ms", ts)
            put("detail", detail)
            put("uuid", T.uuid())
        }
        write.insert("records", null, seeded(cv))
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
        upd("records", cv, "_id = ?", arrayOf(id.toString()))
    }

    fun deleteRecord(id: Long) {
        trashAdd("record", "records", "_id = ?", arrayOf(id.toString()))
        var uuid = ""
        runCatching {
            read.rawQuery("SELECT uuid FROM records WHERE _id = ?", arrayOf(id.toString())).use { c ->
                if (c.moveToFirst()) uuid = c.getString(0) ?: ""
            }
        }
        write.delete("records", "_id = ?", arrayOf(id.toString()))
        tombKind(uuid, "record")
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
        val ids = tasksOfDay(fromDay).filter { it.startMs != null }.map { it.id }.toSet()
        return copyDaySelected(fromDay, toDay, ids)
    }

    /** 只复制选中的那些日程（v3.17.1 起「复制日程」可勾选） */
    fun copyDaySelected(fromDay: Long, toDay: Long, onlyIds: Set<Long>): Int {
        val diff = T.dateOf(toDay).toEpochDay() - T.dateOf(fromDay).toEpochDay()
        val src = tasksOfDay(fromDay).filter { it.startMs != null && (onlyIds.isEmpty() || it.id in onlyIds) }
        src.forEach { t ->
            addTask(t.title, t.note, t.prio, t.startMs!! + diff * T.DAY, t.durMin, tag = t.tag)
        }
        if (src.isNotEmpty()) {
            addRecord("copy", 0, "复制日程", System.currentTimeMillis(),
                "把 ${T.fmtDate(fromDay)} 的 ${src.size} 项日程复制到 ${T.fmtDate(toDay)}")
        }
        return src.size
    }

    // ---------------- 备份 ----------------

    /** 把游标当前行的一列原样写进 JSON（null 就写 null） */
    private fun JSONObject.putCol(c: Cursor, col: String) {
        val i = c.getColumnIndexOrThrow(col)
        if (c.isNull(i)) put(col, JSONObject.NULL)
        else when (c.getType(i)) {
            Cursor.FIELD_TYPE_INTEGER -> put(col, c.getLong(i))
            Cursor.FIELD_TYPE_FLOAT -> put(col, c.getDouble(i))
            else -> put(col, c.getString(i))
        }
    }

    /**
     * JSON 里的布尔字段：老版本导出的是数字 1/0（SQLite INTEGER 直写），
     * JSONObject.optBoolean 读数字会一律得到 false —— 这正是「完成了同步不过去」的根因。
     * 这里把 true/false、1/0、"1"/"true" 都认。
     */
    private fun jbool(o: JSONObject, key: String): Boolean {
        val v = o.opt(key)
        return when (v) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            is String -> v == "1" || v.equals("true", ignoreCase = true)
            else -> false
        }
    }

    /** JSON → 任务行的公共字段（导出/同步两边都用这套，避免漏列） */
    private fun taskCv(o: JSONObject): ContentValues = ContentValues().apply {
        put("title", o.optString("title", ""))
        put("note", if (o.isNull("note")) null else o.optString("note"))
        put("tag", if (o.isNull("tag")) null else o.optString("tag").ifBlank { null })
        put("memo_id", o.optLong("memo_id", 0))
        put("prio", o.optInt("prio", 1))
        if (o.isNull("start_ms")) putNull("start_ms") else put("start_ms", o.getLong("start_ms"))
        put("dur_min", o.optInt("dur_min", 60))
        put("done", if (jbool(o, "done")) 1 else 0)
        if (o.isNull("done_at")) putNull("done_at") else put("done_at", o.getLong("done_at"))
        put("marked", if (jbool(o, "marked")) 1 else 0)
        put("flag", o.optInt("flag", 0))
        put("resched", o.optInt("resched", 0))
        put("backdated", o.optInt("backdated", 0))
        put("in_todo", o.optInt("in_todo", 1))
        put("tree_root", o.optInt("tree_root", 0))
        put("is_body", o.optInt("is_body", 0))
        put("quad", o.optInt("quad", 3))
        put("cycle", o.optInt("cycle", 0))
        put("cycle_days", if (o.isNull("cycle_days")) null else o.optString("cycle_days"))
        put("cycle_n", o.optInt("cycle_n", 1))
        put("body_time", o.optInt("body_time", -1))
        put("for_day", o.optLong("for_day", 0))
        put("last_done_ms", o.optLong("last_done_ms", 0))
        put("created_ms", o.optLong("created_ms", System.currentTimeMillis()))
        put("updated_ms", o.optLong("updated_ms", o.optLong("created_ms", System.currentTimeMillis())))
    }

    /**
     * 数据指纹：任务改动 / 删除墓碑 / 计时 / 记录，任何一样变了它就会变。
     * 界面侧拿它比对，就能「不管从哪个入口改的数据都补推一次」，不必给每个按钮都挂同步。
     */
    // ---------------- 屏幕控制使用区间（跨设备同步） ----------------

    fun appUsageForDay(day: String): List<AppUsageRow> {
        val out = ArrayList<AppUsageRow>()
        runCatching {
            read.rawQuery(
                "SELECT uuid, device, device_name, day, pkg, label, start_ms, end_ms, IFNULL(updated_ms,0) FROM app_usage WHERE day = ? ORDER BY start_ms ASC",
                arrayOf(day)
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        AppUsageRow(
                            c.getString(0) ?: "", c.getString(1) ?: "", c.getString(2) ?: "",
                            c.getString(3) ?: day, c.getString(4) ?: "", c.getString(5) ?: "",
                            c.getLong(6), c.getLong(7), c.getLong(8)
                        )
                    )
                }
            }
        }
        return out
    }

    /** 设备改名：把这台设备已写入的使用记录里的设备名一起改掉，另一台同步后也显示新名字 */
    fun renameDevice(device: String, name: String) {
        if (device.isBlank() || name.isBlank()) return
        runCatching {
            write.execSQL(
                "UPDATE app_usage SET device_name = ?, updated_ms = ? WHERE device = ?",
                arrayOf<Any>(name, System.currentTimeMillis(), device)
            )
        }
    }

    /** 写入/延长一段本机使用区间；uuid 由 设备+日+应用+起点 决定，重复写入只更新 end_ms */
    fun upsertAppUsage(
        device: String, deviceName: String, day: String, pkg: String,
        label: String, startMs: Long, endMs: Long, now: Long = System.currentTimeMillis()
    ): Boolean {
        if (device.isBlank() || pkg.isBlank() || startMs <= 0L || endMs < startMs) return false
        val uuid = java.util.UUID.nameUUIDFromBytes("$device|$day|$pkg|$startMs".toByteArray()).toString()
        var localEnd = -1L
        read.rawQuery("SELECT end_ms FROM app_usage WHERE uuid = ?", arrayOf(uuid)).use { c ->
            if (c.moveToFirst()) localEnd = c.getLong(0)
        }
        return try {
            if (localEnd < 0L) {
                val cv = ContentValues().apply {
                    put("uuid", uuid); put("device", device); put("device_name", deviceName)
                    put("day", day); put("pkg", pkg); put("label", label)
                    put("start_ms", startMs); put("end_ms", endMs)
                    put("updated_ms", now); put("rev", 1); put("rev_dev", device)
                }
                write.insert("app_usage", null, cv) > 0L
            } else if (endMs > localEnd) {
                write.execSQL(
                    "UPDATE app_usage SET end_ms = ?, updated_ms = ?, rev = IFNULL(rev,0) + 1 WHERE uuid = ?",
                    arrayOf<Any>(endMs, now, uuid)
                )
                true
            } else false
        } catch (e: Exception) { false }
    }

    fun dataStamp(): Long {
        var s = 7L
        runCatching {
            read.rawQuery("SELECT IFNULL(MAX(updated_ms),0), COUNT(*) FROM tasks", null).use { c ->
                if (c.moveToFirst()) { s = s * 131 + c.getLong(0); s = s * 131 + c.getLong(1) }
            }
        }
        runCatching {
            read.rawQuery("SELECT IFNULL(MAX(deleted_ms),0), COUNT(*) FROM tombstones", null).use { c ->
                if (c.moveToFirst()) { s = s * 131 + c.getLong(0); s = s * 131 + c.getLong(1) }
            }
        }
        runCatching {
            read.rawQuery("SELECT COUNT(*), IFNULL(SUM(end_ms + paused_ms),0) FROM sessions", null).use { c ->
                if (c.moveToFirst()) { s = s * 131 + c.getLong(0); s = s * 131 + c.getLong(1) }
            }
        }
        runCatching {
            read.rawQuery("SELECT COUNT(*), IFNULL(MAX(ts_ms),0) FROM records", null).use { c ->
                if (c.moveToFirst()) { s = s * 131 + c.getLong(0); s = s * 131 + c.getLong(1) }
            }
        }
        // 笔记与附件（附件的增删也算数据变化，得让它进指纹）
        runCatching {
            read.rawQuery("SELECT IFNULL(MAX(updated_ms),0), COUNT(*) FROM notes", null).use { c ->
                if (c.moveToFirst()) { s = s * 131 + c.getLong(0); s = s * 131 + c.getLong(1) }
            }
        }
        runCatching {
            read.rawQuery("SELECT IFNULL(MAX(updated_ms),0), COUNT(*) FROM note_files", null).use { c ->
                if (c.moveToFirst()) { s = s * 131 + c.getLong(0); s = s * 131 + c.getLong(1) }
            }
        }
        // 屏幕控制使用区间（同步/时间轴刷新用）
        runCatching {
            read.rawQuery("SELECT IFNULL(MAX(updated_ms),0), COUNT(*) FROM app_usage", null).use { c ->
                if (c.moveToFirst()) { s = s * 131 + c.getLong(0); s = s * 131 + c.getLong(1) }
            }
        }
        // 日记（密文）与日记图片元信息
        runCatching {
            read.rawQuery("SELECT IFNULL(MAX(updated_ms),0), COUNT(*) FROM diary", null).use { c ->
                if (c.moveToFirst()) { s = s * 131 + c.getLong(0); s = s * 131 + c.getLong(1) }
            }
        }
        runCatching {
            read.rawQuery("SELECT IFNULL(MAX(updated_ms),0), COUNT(*) FROM diary_media", null).use { c ->
                if (c.moveToFirst()) { s = s * 131 + c.getLong(0); s = s * 131 + c.getLong(1) }
            }
        }
        return s
    }

    fun exportJson(out: OutputStream) {
        exportJsonSince(out, 0L)
    }

    /**
     * 导出。`since > 0` 时只带「这条之后改过的行」，用于增量同步：
     * 平时一次同步只传几条，不必每次把整库几千行序列化一遍再合并一遍。
     */
    fun exportJsonSince(out: OutputStream, since: Long) {
        runCatching { backfillUuids() }
        val root = JSONObject()
        root.put("app", "一日")
        root.put("schema", Db.VERSION)
        // 同步版本 / 能力：另一端合并前先核对，避免旧版把不认识的新数据当成空白或覆盖掉
        SyncCompat.applyMeta(root, Prefs.deviceName(ctx), Prefs.deviceTag(ctx))
        root.put("exported_at", System.currentTimeMillis())
        root.put("since", since)
        val wTask = if (since > 0L) " WHERE IFNULL(updated_ms,0) > $since" else ""
        val wSess = wTask
        val wRec = wTask
        val wMemo = wTask
        val wNote = wTask
        val wUsage = wTask
        val wDiary = wTask
        val wMedia = wTask
        val wTomb = if (since > 0L) " WHERE IFNULL(deleted_ms,0) > $since" else ""

        val uuidMap = HashMap<Long, String>()
        read.rawQuery("SELECT _id, uuid FROM tasks", null).use { c ->
            while (c.moveToNext()) uuidMap[c.getLong(0)] = c.getString(1) ?: ""
        }

        val tasks = JSONArray()
        read.rawQuery("SELECT * FROM tasks$wTask ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(c.getColumnIndexOrThrow("_id"))
                val pid = c.getLong(c.getColumnIndexOrThrow("parent_id"))
                val oid = c.getLong(c.getColumnIndexOrThrow("origin_id"))
                tasks.put(JSONObject().apply {
                    putCol(c, "uuid")
                    putCol(c, "title")
                    putCol(c, "note")
                    putCol(c, "tag")
                    putCol(c, "memo_id")
                    putCol(c, "prio")
                    putCol(c, "start_ms")
                    putCol(c, "dur_min")
                    put("done", c.getInt(c.getColumnIndexOrThrow("done")) == 1)
                    putCol(c, "done_at")
                    put("marked", c.getInt(c.getColumnIndexOrThrow("marked")) == 1)
                    putCol(c, "rev")
                    putCol(c, "rev_dev")
                    putCol(c, "flag")
                    putCol(c, "src_id")
                    putCol(c, "resched")
                    putCol(c, "backdated")
                    putCol(c, "in_todo")
                    putCol(c, "tree_root")
                    putCol(c, "is_body")
                    putCol(c, "quad")
                    putCol(c, "cycle")
                    putCol(c, "cycle_days")
                    putCol(c, "cycle_n")
                    putCol(c, "body_time")
                    putCol(c, "for_day")
                    putCol(c, "last_done_ms")
                    putCol(c, "created_ms")
                    putCol(c, "updated_ms")
                    put("parent_uuid", uuidMap[pid] ?: "")
                    put("origin_uuid", uuidMap[oid] ?: "")
                })
            }
        }
        root.put("tasks", tasks)

        val sessions = JSONArray()
        read.rawQuery("SELECT * FROM sessions$wSess ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) {
                val ei = c.getColumnIndexOrThrow("end_ms")
                sessions.put(JSONObject().apply {
                    put("id", c.getLong(c.getColumnIndexOrThrow("_id")))
                    put("task_id", c.getLong(c.getColumnIndexOrThrow("task_id")))
                    put("title", c.getString(c.getColumnIndexOrThrow("title")) ?: "")
                    put("start_ms", c.getLong(c.getColumnIndexOrThrow("start_ms")))
                    if (c.isNull(ei)) put("end_ms", JSONObject.NULL) else put("end_ms", c.getLong(ei))
                    put("paused_ms", c.getLong(c.getColumnIndexOrThrow("paused_ms")))
                    put("paused_at", c.getColumnIndex("paused_at").let { if (it >= 0) c.getLong(it) else 0L })
                    put("uuid", c.getString(c.getColumnIndexOrThrow("uuid")) ?: "")
                    put("task_uuid", uuidMap[c.getLong(c.getColumnIndexOrThrow("task_id"))] ?: "")
                    putCol(c, "rev")
                    putCol(c, "rev_dev")
                    putCol(c, "updated_ms")
                })
            }
        }
        root.put("sessions", sessions)

        val records = JSONArray()
        read.rawQuery("SELECT * FROM records$wRec ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) {
                records.put(JSONObject().apply {
                    put("id", c.getLong(c.getColumnIndexOrThrow("_id")))
                    put("kind", c.getString(c.getColumnIndexOrThrow("kind")) ?: "")
                    put("task_id", c.getLong(c.getColumnIndexOrThrow("task_id")))
                    put("title", c.getString(c.getColumnIndexOrThrow("title")) ?: "")
                    put("ts_ms", c.getLong(c.getColumnIndexOrThrow("ts_ms")))
                    put("detail", c.getString(c.getColumnIndexOrThrow("detail")) ?: JSONObject.NULL)
                    put("uuid", c.getString(c.getColumnIndexOrThrow("uuid")) ?: "")
                    put("task_uuid", uuidMap[c.getLong(c.getColumnIndexOrThrow("task_id"))] ?: "")
                    putCol(c, "rev")
                    putCol(c, "rev_dev")
                    putCol(c, "updated_ms")
                })
            }
        }
        root.put("records", records)

        // 备忘录：整条带上，另一台按 uuid + updated_ms 合并
        val memos = JSONArray()
        read.rawQuery("SELECT * FROM memos$wMemo ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) {
                memos.put(JSONObject().apply {
                    putCol(c, "uuid")
                    putCol(c, "title")
                    putCol(c, "body")
                    putCol(c, "created_ms")
                    putCol(c, "updated_ms")
                    putCol(c, "rev")
                    putCol(c, "rev_dev")
                })
            }
        }
        root.put("memos", memos)

        // 笔记：正文与附件元信息。附件二进制不进 JSON（可能几 MB），
        // 另一台收到行之后按缺失清单走 /file 端点单独拉，见 WifiSync.pullNoteFiles。
        val notes = JSONArray()
        read.rawQuery("SELECT * FROM notes$wNote ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) {
                notes.put(JSONObject().apply {
                    putCol(c, "uuid")
                    putCol(c, "title")
                    putCol(c, "body")
                    putCol(c, "created_ms")
                    putCol(c, "updated_ms")
                    putCol(c, "rev")
                    putCol(c, "rev_dev")
                })
            }
        }
        root.put("notes", notes)

        val noteFiles = JSONArray()
        read.rawQuery("SELECT * FROM note_files$wNote ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) {
                noteFiles.put(JSONObject().apply {
                    putCol(c, "uuid")
                    putCol(c, "note_uuid")
                    putCol(c, "name")
                    putCol(c, "mime")
                    putCol(c, "size")
                    putCol(c, "created_ms")
                    putCol(c, "updated_ms")
                    putCol(c, "rev")
                    putCol(c, "rev_dev")
                })
            }
        }
        root.put("note_files", noteFiles)

        // 屏幕控制应用使用区间：按设备带上去，另一台合并后可在时间轴按设备颜色显示
        val appUsage = JSONArray()
        read.rawQuery("SELECT * FROM app_usage$wUsage ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) {
                appUsage.put(JSONObject().apply {
                    putCol(c, "uuid")
                    putCol(c, "device")
                    putCol(c, "device_name")
                    putCol(c, "day")
                    putCol(c, "pkg")
                    putCol(c, "label")
                    putCol(c, "start_ms")
                    putCol(c, "end_ms")
                    putCol(c, "updated_ms")
                    putCol(c, "rev")
                    putCol(c, "rev_dev")
                })
            }
        }
        root.put("app_usage", appUsage)

        // 日记：只带密文 enc（AES-GCM，密钥由日记密码派生），同步链路不接触明文
        val diaries = JSONArray()
        read.rawQuery("SELECT uuid, enc, created_ms, updated_ms, rev, rev_dev FROM diary$wDiary ORDER BY _id ASC", null).use { c ->
            while (c.moveToNext()) {
                diaries.put(JSONObject().apply {
                    put("uuid", c.getString(0) ?: "")
                    put("enc", c.getString(1) ?: "")
                    put("created_ms", c.getLong(2))
                    put("updated_ms", c.getLong(3))
                    put("rev", c.getLong(4))
                    put("rev_dev", c.getString(5) ?: "")
                })
            }
        }
        root.put("diaries", diaries)
        // 日记密码凭据（加盐校验值）：另一台收到后不用再单独设置密码；改密码后随同步更新
        runCatching { DiaryLock.credentialJson(ctx)?.let { root.put("diary_auth", it) } }

        // 日记图片元信息：二进制单独走 /file 端点取，文件本身也是密文
        val diaryMedia = JSONArray()
        read.rawQuery("SELECT uuid, size, updated_ms FROM diary_media$wMedia ORDER BY uuid ASC", null).use { c ->
            while (c.moveToNext()) {
                diaryMedia.put(JSONObject().apply {
                    put("uuid", c.getString(0) ?: "")
                    put("size", c.getLong(1))
                    put("updated_ms", c.getLong(2))
                })
            }
        }
        root.put("diary_media", diaryMedia)

        // 删除墓碑：告诉另一台「这条是被删了」，而不是「它没有」
        val tombs = JSONArray()
        read.rawQuery("SELECT uuid, kind, deleted_ms FROM tombstones$wTomb", null).use { c ->
            while (c.moveToNext()) {
                tombs.put(JSONObject().apply {
                    putCol(c, "uuid")
                    putCol(c, "kind")
                    putCol(c, "deleted_ms")
                })
            }
        }
        root.put("tombstones", tombs)

        out.write(root.toString().toByteArray(Charsets.UTF_8))
        out.flush()
    }

    /** 整库导出成字符串（带缓存：数据指纹没变就直接复用，省掉每次同步都重新序列化） */
    @Volatile private var cacheJson: String? = null
    @Volatile private var cacheStamp: Long = -1L

    fun exportJsonString(): String {
        val stamp = dataStamp()
        val hit = cacheJson
        if (hit != null && cacheStamp == stamp) return hit
        val bo = java.io.ByteArrayOutputStream()
        exportJson(bo)
        val s = bo.toString("UTF-8")
        cacheJson = s
        cacheStamp = stamp
        return s
    }

    /** 增量导出：只带 since 之后改过的行 */
    fun syncJsonSince(since: Long): String {
        val bo = java.io.ByteArrayOutputStream()
        exportJsonSince(bo, since)
        return bo.toString("UTF-8")
    }

    /** 本机最新的 updated_ms：增量同步的水位就用它 */
    fun maxUpdatedMs(): Long {
        var m = 0L
        for (q in arrayOf(
            "SELECT IFNULL(MAX(updated_ms),0) FROM tasks",
            "SELECT IFNULL(MAX(updated_ms),0) FROM sessions",
            "SELECT IFNULL(MAX(updated_ms),0) FROM records",
            "SELECT IFNULL(MAX(updated_ms),0) FROM memos",
            "SELECT IFNULL(MAX(updated_ms),0) FROM notes",
            "SELECT IFNULL(MAX(updated_ms),0) FROM note_files",
            "SELECT IFNULL(MAX(updated_ms),0) FROM app_usage",
            "SELECT IFNULL(MAX(updated_ms),0) FROM diary",
            "SELECT IFNULL(MAX(updated_ms),0) FROM diary_media"
        )) {
            runCatching {
                read.rawQuery(q, null).use { c -> if (c.moveToFirst()) m = maxOf(m, c.getLong(0)) }
            }
        }
        return m
    }

    /**
     * 与另一台设备的数据合并（局域网收到对方 JSON 后调用）。
     * 规则：同 uuid 的以 updated_ms 新的为准；没有的就插入；
     * 对方删掉的按墓碑删除（除非本地在删除之后又改过）；父子/本体关系按 uuid 重新指。
     */
    fun mergeJson(text: String): String {
        val root = JSONObject(text)
        // 凡是走「同步合并」的数据，先核对同步协议 / 能力；不兼容直接拦住，不写库
        val compat = SyncCompat.checkJson(root)
        if (!compat.ok) throw SyncCompat.VersionBlockedException(compat.message)
        // 先接住对方的日记密码凭据：新设备不用再设置密码，改密码后旧密码在这里失效
        runCatching { root.optJSONObject("diary_auth")?.let { DiaryLock.applyCredential(ctx, it) } }
        val uuidToId = HashMap<String, Long>()
        read.rawQuery("SELECT _id, uuid FROM tasks", null).use { c ->
            while (c.moveToNext()) uuidToId[c.getString(1) ?: ""] = c.getLong(0)
        }
        val localUpd = HashMap<Long, Long>()
        val localRev = HashMap<Long, Long>()
        val localDev = HashMap<Long, String>()
        val localDoneAt = HashMap<Long, Long>()
        val localLastDone = HashMap<Long, Long>()
        read.rawQuery(
            "SELECT _id, updated_ms, IFNULL(done_at,0), IFNULL(last_done_ms,0), IFNULL(rev,0), IFNULL(rev_dev,'') FROM tasks", null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                localUpd[id] = c.getLong(1)
                localDoneAt[id] = c.getLong(2)
                localLastDone[id] = c.getLong(3)
                localRev[id] = c.getLong(4)
                localDev[id] = c.getString(5) ?: ""
            }
        }
        val tombMap = HashMap<String, Long>()
        read.rawQuery("SELECT uuid, deleted_ms FROM tombstones", null).use { c ->
            while (c.moveToNext()) tombMap[c.getString(0) ?: ""] = c.getLong(1)
        }
        // 墓碑处理要判断「这条 uuid 在本机的备忘 / 计时 / 记录里有没有」。
        // 原来每条墓碑都去查三次库，墓碑一多同步就明显变慢；这里一次性把 uuid 索引读进内存。
        val memoByUuid = HashMap<String, LongArray>()   // uuid -> [_id, updated_ms]
        read.rawQuery("SELECT _id, uuid, IFNULL(updated_ms,0) FROM memos", null).use { c ->
            while (c.moveToNext()) {
                val u = c.getString(1) ?: ""
                if (u.isNotBlank()) memoByUuid[u] = longArrayOf(c.getLong(0), c.getLong(2))
            }
        }
        val sessByUuid = HashMap<String, Long>()
        read.rawQuery("SELECT uuid, IFNULL(updated_ms,0) FROM sessions", null).use { c ->
            while (c.moveToNext()) {
                val u = c.getString(0) ?: ""
                if (u.isNotBlank()) sessByUuid[u] = c.getLong(1)
            }
        }
        val recByUuid = HashMap<String, Long>()
        read.rawQuery("SELECT uuid, IFNULL(updated_ms,0) FROM records", null).use { c ->
            while (c.moveToNext()) {
                val u = c.getString(0) ?: ""
                if (u.isNotBlank()) recByUuid[u] = c.getLong(1)
            }
        }
        // 笔记 / 附件也按 uuid 建索引，墓碑一到就一起删（附件还要删磁盘上的二进制）
        val noteByUuid = HashMap<String, LongArray>()   // uuid -> [_id, updated_ms]
        read.rawQuery("SELECT _id, uuid, IFNULL(updated_ms,0) FROM notes", null).use { c ->
            while (c.moveToNext()) {
                val u = c.getString(1) ?: ""
                if (u.isNotBlank()) noteByUuid[u] = longArrayOf(c.getLong(0), c.getLong(2))
            }
        }
        val noteFileByUuid = HashMap<String, LongArray>()
        read.rawQuery("SELECT _id, uuid, IFNULL(updated_ms,0) FROM note_files", null).use { c ->
            while (c.moveToNext()) {
                val u = c.getString(1) ?: ""
                if (u.isNotBlank()) noteFileByUuid[u] = longArrayOf(c.getLong(0), c.getLong(2))
            }
        }
        val diaryByUuid = HashMap<String, LongArray>()
        read.rawQuery("SELECT _id, uuid, IFNULL(updated_ms,0) FROM diary", null).use { c ->
            while (c.moveToNext()) {
                val u = c.getString(1) ?: ""
                if (u.isNotBlank()) diaryByUuid[u] = longArrayOf(c.getLong(0), c.getLong(2))
            }
        }
        val mediaByUuid = HashMap<String, Long>()
        read.rawQuery("SELECT uuid, IFNULL(updated_ms,0) FROM diary_media", null).use { c ->
            while (c.moveToNext()) {
                val u = c.getString(0) ?: ""
                if (u.isNotBlank()) mediaByUuid[u] = c.getLong(1)
            }
        }

        var added = 0
        var updated = 0
        var removed = 0

        write.beginTransaction()
        try {
            // 1) 对方删掉的东西，本地跟着删（除非本地那次改动比删除更晚）
            val tombsIn = root.optJSONArray("tombstones")
            if (tombsIn != null) {
                for (i in 0 until tombsIn.length()) {
                    val o = tombsIn.getJSONObject(i)
                    val uuid = o.optString("uuid", "")
                    if (uuid.isBlank()) continue
                    val del = o.optLong("deleted_ms", 0)
                    if (del <= 0) continue
                    val localId = uuidToId[uuid]
                    if (localId != null) {
                        val lu = localUpd[localId] ?: 0L
                        if (del >= lu) {
                            write.delete("tasks", "_id = ?", arrayOf(localId.toString()))
                            uuidToId.remove(uuid)
                            localUpd.remove(localId)
                            removed++
                        }
                        // 本地这条改得更晚就不删，但要继续往下走（备忘与墓碑记录还要处理）
                    }

                    // 同一条墓碑也可能是「备忘被删了」：本地有这条备忘就一起删掉
                    val memoRow = memoByUuid[uuid]
                    if (memoRow != null && del >= memoRow[1]) {
                        write.delete("memos", "_id = ?", arrayOf(memoRow[0].toString()))
                        memoByUuid.remove(uuid)
                        removed++
                    }

                    // 计时与一日记录也按墓碑删掉，否则下一次同步又被对方补回来。
                    // 本机这条比删除更晚（例如刚从垃圾桶放回来）就留着。
                    val sUpd = sessByUuid[uuid]
                    if (sUpd != null && del >= sUpd) {
                        write.delete("sessions", "uuid = ?", arrayOf(uuid))
                        sessByUuid.remove(uuid)
                        removed++
                    }
                    val rUpd = recByUuid[uuid]
                    if (rUpd != null && del >= rUpd) {
                        write.delete("records", "uuid = ?", arrayOf(uuid))
                        recByUuid.remove(uuid)
                        removed++
                    }

                    // 笔记：对方删了这条笔记，本机跟着删（附件行与文件也清掉）
                    val nRow = noteByUuid[uuid]
                    if (nRow != null && del >= nRow[1]) {
                        noteFiles(uuid).forEach { f ->
                            runCatching { noteFileOf(f.uuid).delete() }
                            write.delete("note_files", "uuid = ?", arrayOf(f.uuid))
                            noteFileByUuid.remove(f.uuid)
                        }
                        write.delete("notes", "_id = ?", arrayOf(nRow[0].toString()))
                        noteByUuid.remove(uuid)
                        removed++
                    }
                    // 笔记附件单独删除
                    val nfRow = noteFileByUuid[uuid]
                    if (nfRow != null && del >= nfRow[1]) {
                        write.delete("note_files", "_id = ?", arrayOf(nfRow[0].toString()))
                        runCatching { noteFileOf(uuid).delete() }
                        noteFileByUuid.remove(uuid)
                        removed++
                    }
                    // 日记：对方删了，本机跟着删；本机改得更晚就保留
                    val dRow = diaryByUuid[uuid]
                    if (dRow != null && del >= dRow[1]) {
                        write.delete("diary", "_id = ?", arrayOf(dRow[0].toString()))
                        diaryByUuid.remove(uuid)
                        removed++
                    }
                    // 日记图片：对方删了图片，本机删元信息与密文文件
                    val mUpd = mediaByUuid[uuid]
                    if (mUpd != null && del >= mUpd) {
                        write.delete("diary_media", "uuid = ?", arrayOf(uuid))
                        runCatching { DiaryStore.mediaFile(ctx, uuid).delete() }
                        mediaByUuid.remove(uuid)
                        removed++
                    }
                    val localNewer = localId != null && del < (localUpd[localId] ?: 0L)
                    if (localNewer) {
                        // 本地这行比「对方这句删除」更晚：说明它是在删除之后被恢复（或又改过）的。
                        // 这时撤掉本机墓碑，别让一条陈旧删除反复生效，也别再往本机写回墓碑。
                        write.delete("tombstones", "uuid = ?", arrayOf(uuid))
                        tombMap.remove(uuid)
                    } else if (del > (tombMap[uuid] ?: 0L)) {
                        val cv = ContentValues().apply {
                            put("uuid", uuid)
                            put("kind", o.optString("kind", "task"))
                            put("deleted_ms", del)
                        }
                        write.insertWithOnConflict("tombstones", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                        tombMap[uuid] = del
                    }
                }
            }

            // 2) 任务：同 uuid 取更新的，没有就插
            val tasks = root.optJSONArray("tasks") ?: JSONArray()
            for (i in 0 until tasks.length()) {
                val o = tasks.getJSONObject(i)
                val uuid = o.optString("uuid", "")
                if (uuid.isBlank()) continue
                val incUpd = o.optLong("updated_ms", o.optLong("created_ms", 0))
                val tomb = tombMap[uuid] ?: 0L
                if (tomb > 0 && incUpd <= tomb) continue
                if (tomb > 0) {
                    // 这一条比本地那句删除更晚：说明对方已经把它恢复了，撤掉本机墓碑
                    write.delete("tombstones", "uuid = ?", arrayOf(uuid))
                    tombMap.remove(uuid)
                }
                val localId = uuidToId[uuid]
                val inRev = o.optLong("rev", 0L)
                val inDev = o.optString("rev_dev", "")
                if (localId == null) {
                    val cv = taskCv(o)
                    cv.put("uuid", uuid)
                    cv.put("src_id", 0)
                    cv.put("parent_id", 0)
                    cv.put("origin_id", 0)
                    cv.put("rev", inRev)
                    cv.put("rev_dev", inDev)
                    val newId = write.insert("tasks", null, cv)
                    if (newId > 0) {
                        uuidToId[uuid] = newId
                        localUpd[newId] = incUpd
                        localRev[newId] = inRev
                        localDev[newId] = inDev
                        added++
                    }
                } else if (isNewer(inRev, inDev, localRev[localId] ?: 0L, localDev[localId] ?: "", incUpd, localUpd[localId] ?: 0L)) {
                    val cv = taskCv(o).apply {
                        put("rev", inRev)
                        put("rev_dev", inDev)
                    }
                    write.update("tasks", cv, "_id = ?", arrayOf(localId.toString()))
                    localUpd[localId] = incUpd
                    localRev[localId] = inRev
                    localDev[localId] = inDev
                    localDoneAt[localId] = o.optLong("done_at", 0L)
                    localLastDone[localId] = o.optLong("last_done_ms", 0L)
                    updated++
                } else {
                    // 完成状态单独兜底：两台时钟差几秒时，updated_ms 判不出谁新，
                    // 但「谁更晚完成」是明确的，按完成时刻再把完成同步过来，避免一边完成一边没完成
                    val inDone = jbool(o, "done")
                    val inDoneAt = o.optLong("done_at", 0L)
                    val inLast = o.optLong("last_done_ms", 0L)
                    val cv = ContentValues()
                    var touched = false
                    if (inDone && inDoneAt > (localDoneAt[localId] ?: 0L)) {
                        cv.put("done", 1)
                        cv.put("done_at", inDoneAt)
                        touched = true
                    }
                    if (inLast > (localLastDone[localId] ?: 0L)) {
                        cv.put("last_done_ms", inLast)
                        touched = true
                    }
                    if (touched) {
                        cv.put("updated_ms", maxOf(incUpd, localUpd[localId] ?: 0L))
                        write.update("tasks", cv, "_id = ?", arrayOf(localId.toString()))
                        localDoneAt[localId] = maxOf(localDoneAt[localId] ?: 0L, inDoneAt)
                        localLastDone[localId] = maxOf(localLastDone[localId] ?: 0L, inLast)
                        updated++
                    }
                }
            }

            // 3) 父子 / 本体关系：两台的 _id 不同，统一按 uuid 重新指一遍
            for (i in 0 until tasks.length()) {
                val o = tasks.getJSONObject(i)
                val uuid = o.optString("uuid", "")
                val localId = uuidToId[uuid] ?: continue
                val pu = o.optString("parent_uuid", "")
                val ou = o.optString("origin_uuid", "")
                val pid = if (pu.isBlank()) 0L else (uuidToId[pu] ?: 0L)
                val oid = if (ou.isBlank()) 0L else (uuidToId[ou] ?: 0L)
                write.execSQL(
                    "UPDATE tasks SET parent_id = ?, origin_id = ? WHERE _id = ?",
                    arrayOf<Any>(pid, oid, localId)
                )
            }

            // 备忘录：同 uuid 取更新；对方删掉的按墓碑删
            val memoLocal = HashMap<String, LocalRow>()   // uuid -> 本地这条备忘
            read.rawQuery(
                "SELECT _id, uuid, IFNULL(updated_ms,0), IFNULL(rev,0), IFNULL(rev_dev,'') FROM memos", null
            ).use { c ->
                while (c.moveToNext()) {
                    val u = c.getString(1) ?: ""
                    if (u.isNotBlank()) memoLocal[u] =
                        LocalRow(c.getLong(0), c.getLong(2), c.getLong(3), c.getString(4) ?: "")
                }
            }
            val memosIn = root.optJSONArray("memos") ?: JSONArray()
            for (i in 0 until memosIn.length()) {
                val o = memosIn.getJSONObject(i)
                val uuid = o.optString("uuid", "")
                if (uuid.isBlank()) continue
                val incUpd = o.optLong("updated_ms", o.optLong("created_ms", 0))
                val tomb = tombMap[uuid] ?: 0L
                if (tomb > 0 && incUpd <= tomb) continue
                if (tomb > 0) {
                    write.delete("tombstones", "uuid = ?", arrayOf(uuid))
                    tombMap.remove(uuid)
                }
                val local = memoLocal[uuid]
                val inRev = o.optLong("rev", 0L)
                val inDev = o.optString("rev_dev", "")
                val cv = ContentValues().apply {
                    put("title", o.optString("title", ""))
                    put("body", o.optString("body", ""))
                    put("created_ms", o.optLong("created_ms", System.currentTimeMillis()))
                    put("updated_ms", incUpd)
                    put("uuid", uuid)
                    put("rev", inRev)
                    put("rev_dev", inDev)
                }
                if (local == null) {
                    write.insert("memos", null, cv)
                    added++
                } else if (isNewer(inRev, inDev, local.rev, local.dev, incUpd, local.upd)) {
                    write.update("memos", cv, "_id = ?", arrayOf(local.id.toString()))
                    updated++
                }
            }

            // 笔记：同 uuid 取更新；对方删掉的按墓碑删
            val noteLocal = HashMap<String, LocalRow>()
            read.rawQuery(
                "SELECT _id, uuid, IFNULL(updated_ms,0), IFNULL(rev,0), IFNULL(rev_dev,'') FROM notes", null
            ).use { c ->
                while (c.moveToNext()) {
                    val u = c.getString(1) ?: ""
                    if (u.isNotBlank()) noteLocal[u] =
                        LocalRow(c.getLong(0), c.getLong(2), c.getLong(3), c.getString(4) ?: "")
                }
            }
            val notesIn = root.optJSONArray("notes") ?: JSONArray()
            for (i in 0 until notesIn.length()) {
                val o = notesIn.getJSONObject(i)
                val uuid = o.optString("uuid", "")
                if (uuid.isBlank()) continue
                val incUpd = o.optLong("updated_ms", o.optLong("created_ms", 0))
                val tomb = tombMap[uuid] ?: 0L
                if (tomb > 0 && incUpd <= tomb) continue
                if (tomb > 0) {
                    write.delete("tombstones", "uuid = ?", arrayOf(uuid))
                    tombMap.remove(uuid)
                }
                val local = noteLocal[uuid]
                val inRev = o.optLong("rev", 0L)
                val inDev = o.optString("rev_dev", "")
                val cv = ContentValues().apply {
                    put("title", o.optString("title", ""))
                    put("body", o.optString("body", ""))
                    put("created_ms", o.optLong("created_ms", System.currentTimeMillis()))
                    put("updated_ms", incUpd)
                    put("uuid", uuid)
                    put("rev", inRev)
                    put("rev_dev", inDev)
                }
                if (local == null) {
                    write.insert("notes", null, cv)
                    added++
                } else if (isNewer(inRev, inDev, local.rev, local.dev, incUpd, local.upd)) {
                    write.update("notes", cv, "_id = ?", arrayOf(local.id.toString()))
                    updated++
                }
            }

            // 日记：只按密文合并，冲突规则同笔记（rev + 设备号 / updated_ms）
            val diaryLocal = HashMap<String, LocalRow>()
            read.rawQuery(
                "SELECT _id, uuid, IFNULL(updated_ms,0), IFNULL(rev,0), IFNULL(rev_dev,'') FROM diary", null
            ).use { c ->
                while (c.moveToNext()) {
                    val u = c.getString(1) ?: ""
                    if (u.isNotBlank()) diaryLocal[u] =
                        LocalRow(c.getLong(0), c.getLong(2), c.getLong(3), c.getString(4) ?: "")
                }
            }
            val diariesIn = root.optJSONArray("diaries") ?: JSONArray()
            for (i in 0 until diariesIn.length()) {
                val o = diariesIn.getJSONObject(i)
                val uuid = o.optString("uuid", "")
                val enc = o.optString("enc", "")
                if (uuid.isBlank() || enc.isBlank()) continue
                val incUpd = o.optLong("updated_ms", o.optLong("created_ms", 0))
                val tomb = tombMap[uuid] ?: 0L
                if (tomb > 0 && incUpd <= tomb) continue
                if (tomb > 0) {
                    write.delete("tombstones", "uuid = ?", arrayOf(uuid))
                    tombMap.remove(uuid)
                }
                val local = diaryLocal[uuid]
                val inRev = o.optLong("rev", 0L)
                val inDev = o.optString("rev_dev", "")
                val cv = ContentValues().apply {
                    put("uuid", uuid)
                    put("enc", enc)
                    put("created_ms", o.optLong("created_ms", System.currentTimeMillis()))
                    put("updated_ms", incUpd)
                    put("rev", inRev)
                    put("rev_dev", inDev)
                }
                if (local == null) {
                    write.insert("diary", null, cv)
                    added++
                } else if (isNewer(inRev, inDev, local.rev, local.dev, incUpd, local.upd)) {
                    write.update("diary", cv, "_id = ?", arrayOf(local.id.toString()))
                    updated++
                }
            }

            // 日记图片：只同步元信息，密文文件缺了由 WifiSync 按清单去 /file 取
            val mediaIn = root.optJSONArray("diary_media") ?: JSONArray()
            for (i in 0 until mediaIn.length()) {
                val o = mediaIn.getJSONObject(i)
                val uuid = o.optString("uuid", "")
                if (uuid.isBlank()) continue
                val incUpd = o.optLong("updated_ms", 0L)
                val tomb = tombMap[uuid] ?: 0L
                if (tomb > 0 && incUpd <= tomb) continue
                if (tomb > 0) {
                    write.delete("tombstones", "uuid = ?", arrayOf(uuid))
                    tombMap.remove(uuid)
                }
                var exists = false
                var localUpd = 0L
                write.rawQuery("SELECT updated_ms FROM diary_media WHERE uuid = ?", arrayOf(uuid)).use { c ->
                    if (c.moveToFirst()) { exists = true; localUpd = c.getLong(0) }
                }
                if (!exists) {
                    val cv = ContentValues().apply {
                        put("uuid", uuid)
                        put("size", o.optLong("size", 0L))
                        put("updated_ms", incUpd)
                    }
                    write.insert("diary_media", null, cv)
                    added++
                } else if (incUpd > localUpd) {
                    val cv = ContentValues().apply {
                        put("size", o.optLong("size", 0L))
                        put("updated_ms", incUpd)
                    }
                    write.update("diary_media", cv, "uuid = ?", arrayOf(uuid))
                    updated++
                }
            }

            // 笔记附件：只有元信息，二进制缺了之后再由 WifiSync 按清单来拉
            val nfLocal = HashMap<String, LocalRow>()
            read.rawQuery(
                "SELECT _id, uuid, IFNULL(updated_ms,0), IFNULL(rev,0), IFNULL(rev_dev,'') FROM note_files", null
            ).use { c ->
                while (c.moveToNext()) {
                    val u = c.getString(1) ?: ""
                    if (u.isNotBlank()) nfLocal[u] =
                        LocalRow(c.getLong(0), c.getLong(2), c.getLong(3), c.getString(4) ?: "")
                }
            }
            val nfIn = root.optJSONArray("note_files") ?: JSONArray()
            for (i in 0 until nfIn.length()) {
                val o = nfIn.getJSONObject(i)
                val uuid = o.optString("uuid", "")
                if (uuid.isBlank()) continue
                val incUpd = o.optLong("updated_ms", o.optLong("created_ms", 0))
                val tomb = tombMap[uuid] ?: 0L
                if (tomb > 0 && incUpd <= tomb) continue
                if (tomb > 0) {
                    write.delete("tombstones", "uuid = ?", arrayOf(uuid))
                    tombMap.remove(uuid)
                }
                val local = nfLocal[uuid]
                val inRev = o.optLong("rev", 0L)
                val inDev = o.optString("rev_dev", "")
                val cv = ContentValues().apply {
                    put("uuid", uuid)
                    put("note_uuid", o.optString("note_uuid", ""))
                    put("name", o.optString("name", ""))
                    put("mime", o.optString("mime", ""))
                    put("size", o.optLong("size", 0L))
                    put("created_ms", o.optLong("created_ms", System.currentTimeMillis()))
                    put("updated_ms", incUpd)
                    put("rev", inRev)
                    put("rev_dev", inDev)
                }
                if (local == null) {
                    write.insert("note_files", null, cv)
                    added++
                } else if (isNewer(inRev, inDev, local.rev, local.dev, incUpd, local.upd)) {
                    write.update("note_files", cv, "_id = ?", arrayOf(local.id.toString()))
                    updated++
                }
            }

            val sessions = root.optJSONArray("sessions") ?: JSONArray()
            for (i in 0 until sessions.length()) {
                val o = sessions.getJSONObject(i)
                val uuid = o.optString("uuid", "")
                if (uuid.isBlank()) continue
                if ((tombMap[uuid] ?: 0L) > 0L) continue   // 删过的别再补回来
                val tid = uuidToId[o.optString("task_uuid", "")] ?: 0L
                val inRev = o.optLong("rev", 0L)
                val inDev = o.optString("rev_dev", "")
                // 0 不是合法时间戳：老版本导出的进行中计时会写成 0，这里当「未结束」
                val incEnd = if (o.isNull("end_ms")) null else o.optLong("end_ms", 0L).takeIf { it > 0L }
                val incPausedAt = o.optLong("paused_at", 0)
                val incPausedMs = o.optLong("paused_ms", 0)
                val incStart = o.optLong("start_ms", 0)
                var exists = false
                var lRev = 0L
                var lDev = ""
                var localEnd: Long? = null
                var localPausedAt = 0L
                read.rawQuery(
                    "SELECT end_ms, IFNULL(paused_at,0), IFNULL(rev,0), IFNULL(rev_dev,'') FROM sessions WHERE uuid = ?",
                    arrayOf(uuid)
                ).use { c ->
                    if (c.moveToFirst()) {
                        exists = true
                        if (!c.isNull(0)) localEnd = c.getLong(0).takeIf { it > 0L }
                        localPausedAt = c.getLong(1)
                        lRev = c.getLong(2)
                        lDev = c.getString(3) ?: ""
                    }
                }
                if (!exists) {
                    val cv = ContentValues().apply {
                        put("task_id", tid)
                        put("title", o.optString("title", ""))
                        put("start_ms", incStart)
                        if (incEnd == null) putNull("end_ms") else put("end_ms", incEnd)
                        put("paused_ms", incPausedMs)
                        put("paused_at", incPausedAt)
                        put("uuid", uuid)
                        put("rev", inRev)
                        put("rev_dev", inDev)
                        put("updated_ms", o.optLong("updated_ms", System.currentTimeMillis()))
                    }
                    write.insert("sessions", null, cv)
                    added++
                    continue
                }
                // 谁新以 (rev, 设备号) 为准；两边都还没有修订号（老数据）时才用原来的推断
                val apply = when {
                    inRev != lRev -> inRev > lRev
                    inRev > 0L -> inDev > lDev
                    inRev == 0L && lRev == 0L ->
                        (localEnd == null && incEnd != null) ||
                            (localEnd == null && incEnd == null &&
                                incPausedAt != localPausedAt &&
                                (incPausedAt > localPausedAt || (incPausedAt == 0L && incPausedMs == 0L)))
                    else -> false
                }
                if (apply) {
                    val cv = ContentValues().apply {
                        put("task_id", tid)
                        put("title", o.optString("title", ""))
                        put("start_ms", incStart)
                        if (incEnd == null) putNull("end_ms") else put("end_ms", incEnd)
                        put("paused_ms", incPausedMs)
                        put("paused_at", incPausedAt)
                        put("rev", inRev)
                        put("rev_dev", inDev)
                    }
                    write.update("sessions", cv, "uuid = ?", arrayOf(uuid))
                    updated++
                }
            }

            val records = root.optJSONArray("records") ?: JSONArray()
            for (i in 0 until records.length()) {
                val o = records.getJSONObject(i)
                val uuid = o.optString("uuid", "")
                if (uuid.isBlank()) continue
                if ((tombMap[uuid] ?: 0L) > 0L) continue
                var exists = false
                read.rawQuery("SELECT 1 FROM records WHERE uuid = ?", arrayOf(uuid)).use { c ->
                    exists = c.moveToFirst()
                }
                if (!exists) {
                    val cv = ContentValues().apply {
                        put("kind", o.optString("kind", ""))
                        put("task_id", uuidToId[o.optString("task_uuid", "")] ?: 0L)
                        put("title", o.optString("title", ""))
                        put("ts_ms", o.optLong("ts_ms", 0))
                        put("detail", if (o.isNull("detail")) null else o.optString("detail"))
                        put("uuid", uuid)
                        put("rev", o.optLong("rev", 0L))
                        put("rev_dev", o.optString("rev_dev", ""))
                        put("updated_ms", o.optLong("updated_ms", System.currentTimeMillis()))
                    }
                    write.insert("records", null, cv)
                    added++
                }
            }
            // 屏幕控制应用使用区间：同 uuid 没有就插入，已有则 end_ms 更大的覆盖
            val usageIn = root.optJSONArray("app_usage") ?: JSONArray()
            for (i in 0 until usageIn.length()) {
                val o = usageIn.getJSONObject(i)
                val uuid = o.optString("uuid", "")
                if (uuid.isBlank()) continue
                val inEnd = o.optLong("end_ms", 0L)
                var exists = false
                var localEnd = 0L
                read.rawQuery("SELECT end_ms FROM app_usage WHERE uuid = ?", arrayOf(uuid)).use { c ->
                    if (c.moveToFirst()) { exists = true; localEnd = c.getLong(0) }
                }
                if (!exists) {
                    val cv = ContentValues().apply {
                        put("uuid", uuid)
                        put("device", o.optString("device", ""))
                        put("device_name", o.optString("device_name", ""))
                        put("day", o.optString("day", ""))
                        put("pkg", o.optString("pkg", ""))
                        put("label", o.optString("label", ""))
                        put("start_ms", o.optLong("start_ms", 0L))
                        put("end_ms", inEnd)
                        put("updated_ms", o.optLong("updated_ms", System.currentTimeMillis()))
                        put("rev", o.optLong("rev", 0L))
                        put("rev_dev", o.optString("rev_dev", ""))
                    }
                    write.insert("app_usage", null, cv)
                    added++
                } else if (inEnd > localEnd) {
                    write.execSQL(
                        "UPDATE app_usage SET end_ms = ?, updated_ms = ?, rev = ?, rev_dev = ? WHERE uuid = ?",
                        arrayOf<Any>(inEnd, o.optLong("updated_ms", System.currentTimeMillis()),
                            o.optLong("rev", 0L), o.optString("rev_dev", ""), uuid)
                    )
                    updated++
                }
            }

            write.setTransactionSuccessful()
        } finally {
            write.endTransaction()
        }
        return "同步完成：新增 $added 条，更新 $updated 条" + if (removed > 0) "，删除 $removed 条" else ""
    }

    /** 本机缺的日记图片密文清单（同步完元信息后去对方 /file 取） */
    fun missingDiaryMedia(): List<String> {
        val out = ArrayList<String>()
        read.rawQuery("SELECT uuid FROM diary_media", null).use { c ->
            while (c.moveToNext()) {
                val u = c.getString(0) ?: ""
                if (u.isBlank()) continue
                val f = DiaryStore.mediaFile(ctx, u)
                if (!f.exists() || f.length() <= 0L) out.add(u)
            }
        }
        return out
    }

    fun saveIncomingDiaryMedia(uuid: String, bytes: ByteArray): Boolean {
        if (uuid.isBlank() || bytes.isEmpty()) return false
        return runCatching {
            val f = DiaryStore.mediaFile(ctx, uuid)
            f.parentFile?.mkdirs()
            val tmp = java.io.File(f.parentFile, f.name + ".part")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) {
                tmp.copyTo(f, overwrite = true)
                tmp.delete()
            }
            val exists = read.rawQuery("SELECT 1 FROM diary_media WHERE uuid = ?", arrayOf(uuid)).use { it.moveToFirst() }
            if (!exists) {
                val cv = ContentValues().apply {
                    put("uuid", uuid)
                    put("size", bytes.size)
                    put("updated_ms", System.currentTimeMillis())
                }
                write.insertWithOnConflict("diary_media", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            true
        }.getOrDefault(false)
    }

    // ---------------- 本机自动备份 ----------------

    /** 备份放在应用私有目录，最多留 7 天，每天一份 */
    fun backupDir(): java.io.File = java.io.File(ctx.filesDir, "backup").apply { mkdirs() }

    private fun backupName(day: Long): String = "yiri-" + T.dateOf(day).toString() + ".json"

    fun backups(): List<java.io.File> {
        val dir = backupDir()
        val arr = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        return arr.sortedByDescending { it.name }
    }

    /** 今天还没备份过就写一份，并把超过 7 份的老备份删掉；返回写了没有 */
    fun autoBackup(): Boolean {
        val day = T.dayStart(System.currentTimeMillis())
        val f = java.io.File(backupDir(), backupName(day))
        if (f.exists() && f.length() > 0) return false
        runCatching {
            val tmp = java.io.File(backupDir(), f.name + ".part")
            java.io.FileOutputStream(tmp).use { out -> exportJson(out); out.flush() }
            if (!tmp.renameTo(f)) {
                tmp.copyTo(f, overwrite = true)
                tmp.delete()
            }
        }
        backups().drop(7).forEach { runCatching { it.delete() } }
        return f.exists()
    }

    fun restoreBackup(f: java.io.File): String {
        val r = f.inputStream().use { importJson(it) }
        // 恢复到某天的旧状态后，比备份更晚的墓碑会让"删掉的东西"永远补不回来，这里一并清掉，
        // 代价只是这段时间内删除的记录可能被另一台同步回来一次。
        runCatching { write.execSQL("DELETE FROM tombstones WHERE deleted_ms > ?", arrayOf<Any>(f.lastModified())) }
        return r
    }

    fun importJson(input: InputStream): String {
        val text = input.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = JSONObject(text)
        val db = write
        db.beginTransaction()
        try {
            db.delete("tasks", null, null)
            db.delete("sessions", null, null)
            db.delete("records", null, null)
            db.delete("memos", null, null)
            db.delete("notes", null, null)
            db.delete("note_files", null, null)
            db.delete("app_usage", null, null)
            db.delete("diary", null, null)
            db.delete("diary_media", null, null)

            val tasks = root.optJSONArray("tasks") ?: JSONArray()
            for (i in 0 until tasks.length()) {
                val o = tasks.getJSONObject(i)
                val cv = taskCv(o)
                if (o.has("id")) cv.put("_id", o.getLong("id"))
                cv.put("uuid", o.optString("uuid", "").ifBlank { T.uuid() })
                cv.put("src_id", o.optLong("src_id", 0))
                cv.put("parent_id", o.optLong("parent_id", 0))
                cv.put("origin_id", o.optLong("origin_id", 0))
                db.insert("tasks", null, cv)
            }

            val memos = root.optJSONArray("memos") ?: JSONArray()
            for (i in 0 until memos.length()) {
                val o = memos.getJSONObject(i)
                val cv = ContentValues().apply {
                    put("title", o.optString("title", ""))
                    put("body", o.optString("body", ""))
                    put("created_ms", o.optLong("created_ms", System.currentTimeMillis()))
                    put("updated_ms", o.optLong("updated_ms", System.currentTimeMillis()))
                    put("uuid", o.optString("uuid", "").ifBlank { T.uuid() })
                }
                db.insert("memos", null, cv)
            }

            val notesIn = root.optJSONArray("notes") ?: JSONArray()
            for (i in 0 until notesIn.length()) {
                val o = notesIn.getJSONObject(i)
                val cv = ContentValues().apply {
                    put("title", o.optString("title", ""))
                    put("body", o.optString("body", ""))
                    put("created_ms", o.optLong("created_ms", System.currentTimeMillis()))
                    put("updated_ms", o.optLong("updated_ms", System.currentTimeMillis()))
                    put("uuid", o.optString("uuid", "").ifBlank { T.uuid() })
                }
                db.insert("notes", null, cv)
            }
            val diariesIn = root.optJSONArray("diaries") ?: JSONArray()
            for (i in 0 until diariesIn.length()) {
                val o = diariesIn.getJSONObject(i)
                val enc = o.optString("enc", "")
                if (enc.isBlank()) continue
                val cv = ContentValues().apply {
                    put("uuid", o.optString("uuid", "").ifBlank { T.uuid() })
                    put("enc", enc)
                    put("created_ms", o.optLong("created_ms", System.currentTimeMillis()))
                    put("updated_ms", o.optLong("updated_ms", System.currentTimeMillis()))
                    put("rev", o.optLong("rev", 0L))
                    put("rev_dev", o.optString("rev_dev", ""))
                }
                db.insert("diary", null, cv)
            }

            val mediaIn = root.optJSONArray("diary_media") ?: JSONArray()
            for (i in 0 until mediaIn.length()) {
                val o = mediaIn.getJSONObject(i)
                val cv = ContentValues().apply {
                    put("uuid", o.optString("uuid", ""))
                    put("size", o.optLong("size", 0L))
                    put("updated_ms", o.optLong("updated_ms", System.currentTimeMillis()))
                }
                db.insertWithOnConflict("diary_media", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }

            val nfIn = root.optJSONArray("note_files") ?: JSONArray()
            for (i in 0 until nfIn.length()) {
                val o = nfIn.getJSONObject(i)
                val cv = ContentValues().apply {
                    put("uuid", o.optString("uuid", "").ifBlank { T.uuid() })
                    put("note_uuid", o.optString("note_uuid", ""))
                    put("name", o.optString("name", ""))
                    put("mime", o.optString("mime", ""))
                    put("size", o.optLong("size", 0L))
                    put("created_ms", o.optLong("created_ms", System.currentTimeMillis()))
                    put("updated_ms", o.optLong("updated_ms", System.currentTimeMillis()))
                }
                db.insert("note_files", null, cv)
            }
            val usageIn = root.optJSONArray("app_usage") ?: JSONArray()
            for (i in 0 until usageIn.length()) {
                val o = usageIn.getJSONObject(i)
                val cv = ContentValues().apply {
                    put("uuid", o.optString("uuid", "").ifBlank { T.uuid() })
                    put("device", o.optString("device", ""))
                    put("device_name", o.optString("device_name", ""))
                    put("day", o.optString("day", ""))
                    put("pkg", o.optString("pkg", ""))
                    put("label", o.optString("label", ""))
                    put("start_ms", o.optLong("start_ms", 0L))
                    put("end_ms", o.optLong("end_ms", 0L))
                    put("updated_ms", o.optLong("updated_ms", System.currentTimeMillis()))
                    put("rev", o.optLong("rev", 0L))
                    put("rev_dev", o.optString("rev_dev", ""))
                }
                db.insert("app_usage", null, cv)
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
                    put("paused_at", o.optLong("paused_at", 0))
                    put("uuid", o.optString("uuid", "").ifBlank { T.uuid() })
                    put("rev", o.optLong("rev", 0L))
                    put("rev_dev", o.optString("rev_dev", ""))
                    put("updated_ms", o.optLong("updated_ms", System.currentTimeMillis()))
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
                    put("uuid", o.optString("uuid", "").ifBlank { T.uuid() })
                    put("rev", o.optLong("rev", 0L))
                    put("rev_dev", o.optString("rev_dev", ""))
                    put("updated_ms", o.optLong("updated_ms", System.currentTimeMillis()))
                }
                db.insert("records", null, cv)
            }
            db.setTransactionSuccessful()
            return "导入完成：${tasks.length()} 个任务、${sessions.length()} 条计时、${records.length()} 条记录、${notesIn.length()} 条笔记"
        } finally {
            db.endTransaction()
        }
    }

    /** 今天那条还没完成的「临时」任务（悬浮窗空档计时用） */
    fun findTempTask(dayStart: Long, title: String): Task? =
        query(
            "SELECT * FROM tasks WHERE title = ? AND quad = 3 AND done = 0 AND start_ms IS NULL AND created_ms >= ? ORDER BY _id DESC LIMIT 1",
            arrayOf(title, dayStart.toString())
        ).firstOrNull()

    fun statsOfDay(dayStart: Long): Triple<Int, Int, Long> {
        val tasks = tasksOfDay(dayStart)
        val done = tasks.count { it.done }
        val now = System.currentTimeMillis()
        val focus = sessionsOfDay(dayStart).sumOf { s ->
            val end = s.endMs ?: now
            (end - s.startMs - s.pausedMs).coerceAtLeast(0L)
        }
        return Triple(tasks.size, done, focus)
    }
}
