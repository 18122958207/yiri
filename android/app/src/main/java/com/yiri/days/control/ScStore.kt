package com.yiri.days.control

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * 配置与运行状态：配置一份 JSON、运行状态一份 JSON，全部落在本机。
 * 运行状态按天重置：连续玩机秒数、累计玩机秒数、使用次数、锁定状态都在第二天清零。
 */
object ScStore {

    private lateinit var cfgPrefs: SharedPreferences
    private lateinit var statePrefs: SharedPreferences

    lateinit var cfg: Config

    /** 当天 key，用于跨天重置 */
    var day = ""
    /** 每条监督任务的当天运行状态 */
    val runtimes = HashMap<Int, TaskRuntime>()

    /** 「按应用限制」的当日状态：key = 任务 id + "|" + 包名 */
    data class AppRuntime(
        /** 本次还剩多少秒可以玩 */
        val balanceSec: Long = 0,
        /** 本次选的额度（用于回充上限） */
        val quotaSec: Long = 0,
        val lockUntil: Long = 0,
        /** 这一轮是否已经问过时长 */
        val asked: Boolean = false
    )

    val appRuntimes = HashMap<String, AppRuntime>()

    fun appKey(taskId: Int, pkg: String) = taskId.toString() + "|" + pkg

    fun appRuntime(taskId: Int, pkg: String): AppRuntime =
        appRuntimes[appKey(taskId, pkg)] ?: AppRuntime()

    fun saveApp(taskId: Int, pkg: String, rt: AppRuntime) {
        appRuntimes[appKey(taskId, pkg)] = rt
        saveState()
    }

    /**
     * 当前应用是否被某条「按应用限制」锁住：锁到时刻、任务、该应用的参数。
     */
    fun appLock(now: Long, pkg: String): Triple<Long, SuperviseTask, AppLimit>? {
        cfg.superviseTasks.forEach { task ->
            if (!task.perAppOn) return@forEach
            val limit = task.perApp[pkg] ?: return@forEach
            val rt = appRuntime(task.id, pkg)
            if (rt.lockUntil > now) return Triple(rt.lockUntil, task, limit)
        }
        return null
    }

    /** 离开应用后把「这一轮已询问」标记清掉，下次打开重新问时长；余额保留用于回充。 */
    fun resetAskFlags(exceptPkg: String) {
        var changed = false
        appRuntimes.forEach { (key, rt) ->
            val pkg = key.substringAfter("|")
            if (pkg != exceptPkg && rt.asked) {
                appRuntimes[key] = rt.copy(asked = false)
                changed = true
            }
        }
        if (changed) saveState()
    }

    /** 清理到点的应用锁定 */
    fun clearAppLocks(now: Long) {
        var changed = false
        appRuntimes.forEach { (key, rt) ->
            if (rt.lockUntil in 1 until now) {
                appRuntimes[key] = rt.copy(lockUntil = 0)
                changed = true
            }
        }
        if (changed) saveState()
    }

    fun init(ctx: Context) {
        init(ctx, false)
    }

    /** force = true 时重新绑定存储（单元测试里每个用例都要拿到干净的实例）。 */
    fun init(ctx: Context, force: Boolean) {
        if (::cfg.isInitialized && !force) return
        cfgPrefs = ctx.applicationContext.getSharedPreferences("conf", Context.MODE_PRIVATE)
        statePrefs = ctx.applicationContext.getSharedPreferences("state", Context.MODE_PRIVATE)
        cfg = readConfig()
        readState()
    }

    // ---------------- 配置 ----------------

    fun saveConfig() {
        cfgPrefs.edit().putString("json", writeConfig().toString()).apply()
    }

    fun setMaster(on: Boolean) {
        cfg.master = on
        saveConfig()
    }

    private fun writeConfig(): JSONObject {
        val o = JSONObject()
        o.put("master", cfg.master)
        o.put("whitelist", JSONArray(cfg.whitelist.toList()))
        o.put("ball", cfg.ball)
        o.put("ballMode", cfg.ballMode)
        o.put("ballStyle", cfg.ballStyle)
        o.put("ballAlpha", cfg.ballAlpha)
        o.put("ballSize", cfg.ballSize)
        o.put("ballSnap", cfg.ballSnap)
        o.put("ballOnlyActive", cfg.ballOnlyActive)
        o.put("ballHideUntil", cfg.ballHideUntil)
        o.put("ballY", cfg.ballY)
        o.put("notify", cfg.notify)
        o.put("vibrate", cfg.vibrate)
        o.put("usageShared", cfg.usageShared)

        val sup = JSONArray()
        cfg.superviseTasks.forEach { t ->
            sup.put(JSONObject().apply {
                put("id", t.id); put("name", t.name); put("enabled", t.enabled); put("days", t.days)
                put("startMin", t.startMin); put("endMin", t.endMin)
                put("targets", JSONArray(t.targets.toList()))
                put("consecutiveOn", t.consecutiveOn); put("consecutiveMin", t.consecutiveMin)
                put("lockMin", t.lockMin); put("recoverPct", t.recoverPct)
                put("totalOn", t.totalOn); put("totalMin", t.totalMin)
                put("timesOn", t.timesOn); put("timesLimit", t.timesLimit)
                put("whitelist", JSONArray(t.whitelist.toList()))
                put("perAppOn", t.perAppOn)
                val per = JSONObject()
                t.perApp.forEach { (pkg, limit) ->
                    per.put(pkg, JSONObject().apply {
                        put("maxMin", limit.maxMin)
                        put("lockMin", limit.lockMin)
                        put("recoverPct", limit.recoverPct)
                        put("askOnOpen", limit.askOnOpen)
                    })
                }
                put("perApp", per)
            })
        }
        o.put("superviseTasks", sup)

        val sleep = JSONArray()
        cfg.sleepTasks.forEach { t ->
            sleep.put(JSONObject().apply {
                put("id", t.id); put("name", t.name); put("enabled", t.enabled); put("days", t.days)
                put("startMin", t.startMin); put("endMin", t.endMin)
            })
        }
        o.put("sleepTasks", sleep)
        return o
    }

    private fun readConfig(): Config {
        val raw = cfgPrefs.getString("json", null)
        if (raw.isNullOrEmpty()) return defaults()
        return try {
            val o = JSONObject(raw)
            Config(
                master = o.optBoolean("master", false),
                whitelist = o.optJSONArray("whitelist").set(),
                superviseTasks = readSupervise(o.optJSONArray("superviseTasks")),
                sleepTasks = readSleep(o.optJSONArray("sleepTasks")),
                ball = o.optBoolean("ball", true),
                ballMode = o.optString("ballMode", BallMode.TIME.name),
                ballStyle = o.optString("ballStyle", BallStyle.BAR.name),
                ballAlpha = o.optInt("ballAlpha", 90),
                ballSize = o.optInt("ballSize", 1),
                ballSnap = o.optBoolean("ballSnap", true),
                ballOnlyActive = o.optBoolean("ballOnlyActive", false),
                ballHideUntil = o.optLong("ballHideUntil", 0),
                ballY = o.optInt("ballY", 260),
                notify = o.optBoolean("notify", true),
                vibrate = o.optBoolean("vibrate", true),
                usageShared = o.optBoolean("usageShared", true)
            )
        } catch (e: Exception) {
            defaults()
        }
    }

    private fun readPerApp(o: JSONObject?): MutableMap<String, AppLimit> {
        val map = mutableMapOf<String, AppLimit>()
        if (o == null) return map
        val keys = o.keys()
        while (keys.hasNext()) {
            val pkg = keys.next()
            val item = o.optJSONObject(pkg) ?: continue
            map[pkg] = AppLimit(
                maxMin = item.optInt("maxMin", item.optInt("consecutiveMin", 30)),
                lockMin = item.optInt("lockMin", 5),
                recoverPct = item.optInt("recoverPct", 50),
                askOnOpen = item.optBoolean("askOnOpen", true)
            )
        }
        return map
    }

    private fun defaults(): Config {
        val cfg = Config()
        cfg.superviseTasks.add(
            SuperviseTask(
                id = 1, name = "工作日白天", enabled = true,
                days = SuperviseTask.WORKDAY, startMin = 8 * 60, endMin = 22 * 60,
                consecutiveOn = true, consecutiveMin = 20, lockMin = 10,
                totalOn = true, totalMin = 180,
                timesOn = false, timesLimit = 20
            )
        )
        cfg.sleepTasks.add(SleepTask(id = 2, name = "夜间睡眠", enabled = true, startMin = 23 * 60, endMin = 7 * 60))
        return cfg
    }

    private fun readSupervise(arr: JSONArray?): MutableList<SuperviseTask> {
        val list = mutableListOf<SuperviseTask>()
        if (arr == null) return list
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                SuperviseTask(
                    id = o.optInt("id", i + 1),
                    name = o.optString("name", "监督"),
                    enabled = o.optBoolean("enabled", false),
                    days = o.optInt("days", SuperviseTask.EVERY_DAY),
                    startMin = o.optInt("startMin", 8 * 60),
                    endMin = o.optInt("endMin", 23 * 60),
                    targets = o.optJSONArray("targets").set(),
                    consecutiveOn = o.optBoolean("consecutiveOn", true),
                    consecutiveMin = o.optInt("consecutiveMin", 15),
                    lockMin = o.optInt("lockMin", 5),
                    recoverPct = o.optInt("recoverPct", 50),
                    totalOn = o.optBoolean("totalOn", false),
                    totalMin = o.optInt("totalMin", 120),
                    timesOn = o.optBoolean("timesOn", false),
                    timesLimit = o.optInt("timesLimit", 10),
                    whitelist = o.optJSONArray("whitelist").set(),
                    perAppOn = o.optBoolean("perAppOn", false),
                    perApp = readPerApp(o.optJSONObject("perApp"))
                )
            )
        }
        return list
    }

    private fun readSleep(arr: JSONArray?): MutableList<SleepTask> {
        val list = mutableListOf<SleepTask>()
        if (arr == null) return list
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                SleepTask(
                    id = o.optInt("id", i + 1),
                    name = o.optString("name", "睡眠"),
                    enabled = o.optBoolean("enabled", true),
                    days = o.optInt("days", SuperviseTask.EVERY_DAY),
                    startMin = o.optInt("startMin", 23 * 60),
                    endMin = o.optInt("endMin", 7 * 60)
                )
            )
        }
        return list
    }

    // ---------------- 运行状态 ----------------

    fun saveState() {
        val o = JSONObject()
        o.put("day", day)
        val arr = JSONArray()
        runtimes.values.forEach { rt ->
            arr.put(JSONObject().apply {
                put("id", rt.task.id)
                put("playSec", rt.playSec)
                put("balanceSec", rt.balanceSec)
                put("opens", rt.opens)
                put("lockUntil", rt.lockUntil)
                put("lockKind", rt.lockKind.name)
            })
        }
        o.put("tasks", arr)
        val appArr = JSONArray()
        appRuntimes.forEach { (key, rt) ->
            appArr.put(JSONObject().apply {
                put("key", key)
                put("balanceSec", rt.balanceSec)
                put("quotaSec", rt.quotaSec)
                put("asked", rt.asked)
                put("lockUntil", rt.lockUntil)
            })
        }
        o.put("apps", appArr)
        statePrefs.edit().putString("json", o.toString()).apply()
    }

    private fun readState() {
        val raw = statePrefs.getString("json", null)
        day = ScTime.today()
        if (raw.isNullOrEmpty()) return
        try {
            val o = JSONObject(raw)
            val savedDay = o.optString("day", "")
            val arr = o.optJSONArray("tasks")
            if (savedDay == day && arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optInt("id", 0)
                    val task = cfg.superviseTasks.firstOrNull { it.id == id } ?: continue
                    runtimes[id] = TaskRuntime(
                        task = task,
                        playSec = item.optLong("playSec", 0),
                        balanceSec = item.optLong("balanceSec", item.optLong("consecutiveSec", 0)),
                        opens = item.optInt("opens", 0),
                        lockUntil = item.optLong("lockUntil", 0),
                        lockKind = LockKind.values().firstOrNull { it.name == item.optString("lockKind", "") }
                            ?: LockKind.NONE
                    )
                }
                val apps = o.optJSONArray("apps")
                if (apps != null) {
                    for (i in 0 until apps.length()) {
                        val item = apps.optJSONObject(i) ?: continue
                        val key = item.optString("key", "")
                        if (key.isEmpty()) continue
                        appRuntimes[key] = AppRuntime(
                            balanceSec = item.optLong("balanceSec", item.optLong("consecSec", 0)),
                            quotaSec = item.optLong("quotaSec", 0),
                            lockUntil = item.optLong("lockUntil", 0),
                            asked = item.optBoolean("asked", false)
                        )
                    }
                }
            }
        } catch (e: Exception) {
        }
    }

    /** 跨天重置：所有当日计时与锁定清零。 */
    fun rollover(now: Long) {
        val key = ScTime.dayKey(now)
        if (day == key) return
        day = key
        runtimes.clear()
        appRuntimes.clear()
        saveState()
    }

    fun runtimeOf(task: SuperviseTask): TaskRuntime {
        val rt = runtimes[task.id] ?: TaskRuntime(task = task)
        val fixed = if (rt.task !== task) rt.copy(task = task) else rt
        runtimes[task.id] = fixed
        return fixed
    }

    fun save(runtime: TaskRuntime) {
        runtimes[runtime.task.id] = runtime
        saveState()
    }

    /** 连续玩机触发锁机 */
    fun lockByConsecutive(task: SuperviseTask, now: Long): TaskRuntime {
        val rt = runtimeOf(task)
        val next = rt.copy(
            balanceSec = 0,
            lockUntil = now + task.lockMin * 60_000L,
            lockKind = LockKind.REST
        )
        save(next)
        return next
    }

    /** 解除连续锁机（到点后调用） */
    fun clearLock(task: SuperviseTask): TaskRuntime {
        val rt = runtimeOf(task)
        val next = rt.copy(lockUntil = 0, lockKind = LockKind.NONE)
        save(next)
        return next
    }

    /** 悬浮窗要显示的那条任务：优先显示正在锁定或最接近上限的一条。 */
    fun displayRuntime(now: Long): TaskRuntime? {
        val minute = ScTime.minute(now)
        val dow = ScTime.dow(now)
        val running = cfg.superviseTasks.filter { it.running(minute, dow) && it.hasMode() }
        if (running.isEmpty()) return null
        return running.map { runtimeOf(it) }.minByOrNull { score(it, now) }
    }

    private fun score(rt: TaskRuntime, now: Long): Long {
        var s = Long.MAX_VALUE
        if (rt.lockUntil > now) s = 0
        if (rt.task.consecutiveOn) {
            s = minOf(s, if (rt.balanceSec > 0) rt.balanceSec else rt.task.consecutiveMin * 60L)
        }
        if (rt.task.totalOn) s = minOf(s, (rt.task.totalMin * 60L - rt.playSec).coerceAtLeast(0))
        if (rt.task.timesOn) s = minOf(s, ((rt.task.timesLimit - rt.opens).coerceAtLeast(0)) * 60L)
        return s
    }

    // ---------------- 小工具 ----------------

    private fun JSONArray?.set(): MutableSet<String> {
        val set = mutableSetOf<String>()
        if (this == null) return set
        for (i in 0 until length()) optString(i)?.takeIf { it.isNotEmpty() }?.let { set.add(it) }
        return set
    }
}
