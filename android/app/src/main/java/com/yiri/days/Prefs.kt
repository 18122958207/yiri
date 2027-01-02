package com.yiri.days

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat

/** 设置项：主题色、深浅色、提醒开关。存在 SharedPreferences 里，换版本不丢。 */
object Prefs {
    private const val NAME = "yiri_prefs"

    private fun sp(c: Context) = c.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** 0 蓝 1 紫 2 绿 3 橙 */
    fun accentIndex(c: Context): Int = sp(c).getInt("accent", 0)

    fun setAccent(c: Context, i: Int) {
        sp(c).edit().putInt("accent", i).apply()
    }

    /** v3.17：旧的「分组任务」是否已经搬成任务页的分级任务 */
    fun memoMigrated(c: Context): Boolean = sp(c).getBoolean("memo_migrated_317", false)

    fun setMemoMigrated(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("memo_migrated_317", v).apply()
    }

    /** 已安排区是否按标签分类显示（true = 分类，false = 按时间） */
    fun planGrouped(c: Context): Boolean = sp(c).getBoolean("plan_grouped", false)

    fun setPlanGrouped(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("plan_grouped", v).apply()
    }

    /** 复制任务时是否在标题后加「（副本）」，默认不加 */
    fun copySuffix(c: Context): Boolean = sp(c).getBoolean("copy_suffix", false)

    fun setCopySuffix(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("copy_suffix", v).apply()
    }

    fun accentColor(c: Context, index: Int = accentIndex(c)): Int = ThemeKit.color(
        c,
        when (index) {
            1 -> R.color.accent1
            2 -> R.color.accent2
            3 -> R.color.accent3
            else -> R.color.accent0
        }
    )

    val accentNames = arrayOf("蓝", "紫", "绿", "橙")

    /** 0 跟随系统 1 浅色 2 深色 */
    fun nightMode(c: Context): Int = sp(c).getInt("night", 0)

    fun setNightMode(c: Context, mode: Int) {
        sp(c).edit().putInt("night", mode).apply()
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    fun nightLabel(c: Context): String = when (nightMode(c)) {
        1 -> "浅色"
        2 -> "深色"
        else -> "跟随系统"
    }

    /** 0 = 1:1，1 = 时间轴 2 : 待办 1，2 = 时间轴 1 : 待办 2 */
    fun ratioIndex(c: Context): Int = sp(c).getInt("ratio", 0)

    fun setRatioIndex(c: Context, i: Int) {
        sp(c).edit().putInt("ratio", i).apply()
    }

    fun ratioLabel(c: Context): String = "两区 " + when (ratioIndex(c)) {
        1 -> "时间轴 2 : 待办 1"
        2 -> "时间轴 1 : 待办 2"
        else -> "时间轴 1 : 待办 1"
    }

    fun ratioWeights(c: Context): Pair<Float, Float> = when (ratioIndex(c)) {
        1 -> 2f to 1f
        2 -> 1f to 2f
        else -> 1f to 1f
    }

    /** 待办区放在下半屏（false）还是上半屏（true） */
    fun bottomOnTop(c: Context): Boolean = sp(c).getBoolean("bottom_top", false)

    fun setBottomOnTop(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("bottom_top", v).apply()
    }

    fun positionLabel(c: Context): String = if (bottomOnTop(c)) "待办区在前" else "时间轴在前"

    /** 通用的「只弹一次」标记 */
    fun flag(c: Context, key: String): Boolean = sp(c).getBoolean(key, false)

    fun setFlag(c: Context, key: String, v: Boolean) = sp(c).edit().putBoolean(key, v).apply()

    /** 提前几分钟提醒：0 = 不提前，只到点提醒 */
    fun remindLead(c: Context): Int = sp(c).getInt("remind_lead", 5).coerceIn(0, 60)

    fun setRemindLead(c: Context, m: Int) {
        sp(c).edit().putInt("remind_lead", m.coerceIn(0, 60)).apply()
    }

    fun leadLabel(c: Context): String = remindLead(c).let { if (it <= 0) "关" else "提前 $it 分钟" }

    fun remindOn(c: Context): Boolean = sp(c).getBoolean("remind", true)

    fun setRemindOn(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("remind", on).apply()
    }

    /** 逾期任务是否自动在待办区生成红色同名项 */
    fun overdueAuto(c: Context): Boolean = sp(c).getBoolean("overdue_auto", true)

    fun setOverdueAuto(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("overdue_auto", on).apply()
    }

    /** 一天从几点开始（0–12），默认 0 点 */
    fun dayStartHour(c: Context): Int = sp(c).getInt("day_start", 0)

    fun setDayStartHour(c: Context, h: Int) {
        sp(c).edit().putInt("day_start", h).apply()
    }

    fun dayStartLabel(c: Context): String = String.format(java.util.Locale.US, "%02d:00", dayStartHour(c))

    /** 通知栏常驻：显示「现在该做什么」 */
    fun nowBar(c: Context): Boolean = sp(c).getBoolean("now_bar", true)

    fun setNowBar(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("now_bar", on).apply()
    }

    /** 局域网同步配对码（4 位数字）；两台设备一致才会同步 */
    fun pairCode(c: Context): String {
        val v = sp(c).getString("pair_code", null)
        if (!v.isNullOrBlank()) return v
        val gen = String.format(java.util.Locale.US, "%04d", (1000..9999).random())
        sp(c).edit().putString("pair_code", gen).apply()
        return gen
    }

    fun setPairCode(c: Context, code: String) {
        sp(c).edit().putString("pair_code", code).apply()
    }

    /** 局域网同步开关（手机与平板连同一个 WiFi 就自动互传） */
    /** 增量同步的水位：上次同步时本机最新的 updated_ms */
    fun syncMark(c: Context): Long = sp(c).getLong("sync_mark", 0L)

    fun setSyncMark(c: Context, v: Long) = sp(c).edit().putLong("sync_mark", v).apply()

    /** 上次做「整库对拉」的时间，用来定期兜底对齐 */
    fun lastFullSync(c: Context): Long = sp(c).getLong("full_sync_at", 0L)

    fun setLastFullSync(c: Context, v: Long) = sp(c).edit().putLong("full_sync_at", v).apply()

    fun lanSync(c: Context): Boolean = sp(c).getBoolean("lan_sync", true)

    fun setLanSync(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("lan_sync", on).apply()
    }

    /** 后台保活：前台常驻通知 + 悬浮窗/计时/提醒持续可用（默认开） */
    fun keepAlive(c: Context): Boolean = sp(c).getBoolean("keep_alive", true)

    fun setKeepAlive(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("keep_alive", on).apply()
    }

    /** 开机自启动：重启手机后自动恢复常驻服务、提醒与悬浮窗（默认开） */
    fun autoStart(c: Context): Boolean = sp(c).getBoolean("auto_start", true)

    fun setAutoStart(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("auto_start", on).apply()
    }

    // ---------- 跨应用悬浮窗 ----------

    fun floatOn(c: Context): Boolean = sp(c).getBoolean("float_on", false)

    fun setFloatOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("float_on", v).apply()

    /** 临时关闭悬浮窗：总开关保持开启，下次打开 App 自动恢复 */
    fun floatTempHidden(c: Context): Boolean = sp(c).getBoolean("float_temp_hidden", false)
    fun setFloatTempHidden(c: Context, v: Boolean) = sp(c).edit().putBoolean("float_temp_hidden", v).apply()

    /** 定时关闭悬浮窗到某个时间点，到点自动恢复 */
    fun floatHideUntil(c: Context): Long = sp(c).getLong("float_hide_until", 0L)
    fun setFloatHideUntil(c: Context, v: Long) = sp(c).edit().putLong("float_hide_until", v).apply()

    /** 透明度 30~100 */
    fun floatAlpha(c: Context): Int = sp(c).getInt("float_alpha", 90)

    fun setFloatAlpha(c: Context, v: Int) = sp(c).edit().putInt("float_alpha", v).apply()

    /** 0 小 / 1 中 / 2 大 */
    fun floatSize(c: Context): Int = sp(c).getInt("float_size", 1)

    fun setFloatSize(c: Context, v: Int) = sp(c).edit().putInt("float_size", v).apply()

    /** 胶囊（贴边小条）的宽度，dp；在设置 → 悬浮窗 → 胶囊宽度里自己调 */
    fun floatPillW(c: Context): Int = sp(c).getInt("float_pill_w", 134).coerceIn(90, 240)

    fun setFloatPillW(c: Context, v: Int) = sp(c).edit().putInt("float_pill_w", v.coerceIn(90, 240)).apply()

    /** 上次拖到的位置，-1 表示还没拖过（用默认右上角） */
    fun floatX(c: Context): Int = sp(c).getInt("float_x", -1)

    fun floatY(c: Context): Int = sp(c).getInt("float_y", -1)

    fun setFloatPos(c: Context, x: Int, y: Int) {
        sp(c).edit().putInt("float_x", x).putInt("float_y", y).apply()
    }

    /** 手动填的对方地址（热点/路由器挡了广播时兜底），可多个，逗号分隔 */
    fun lanPeer(c: Context): String = sp(c).getString("lan_peer", "") ?: ""

    fun setLanPeer(c: Context, ip: String) {
        sp(c).edit().putString("lan_peer", ip).apply()
    }

    /** 最近成功通信过的对方 IP（用于本机有改动时直接去唤醒息屏的另一台） */
    fun lanKnown(c: Context): List<String> =
        sp(c).getStringSet("lan_known", emptySet())?.toList() ?: emptyList()

    fun addLanKnown(c: Context, ip: String) {
        if (ip.isBlank()) return
        val cur = (sp(c).getStringSet("lan_known", emptySet()) ?: emptySet()).toMutableSet()
        if (cur.add(ip)) {
            val trimmed = cur.toList().takeLast(6).toSet()
            sp(c).edit().putStringSet("lan_known", trimmed).apply()
        }
    }

    /** 本机标识，局域网里用来区分「这是另一台」而不是自己 */
    /** 设备名称：默认用机型，可以在设置里改，跨设备同步的使用记录靠它区分 */
    fun deviceName(c: Context): String {
        val v = sp(c).getString("dev_name", null)
        if (!v.isNullOrBlank()) return v
        val m = runCatching { android.os.Build.MODEL?.trim() }.getOrNull().orEmpty()
        return if (m.isEmpty()) "本机" else m
    }

    fun setDeviceName(c: Context, name: String) {
        val t = name.trim().take(20)
        if (t.isEmpty()) return
        sp(c).edit().putString("dev_name", t).apply()
    }

    /** 在线更新：自定义 version.json 地址（空 = GitHub Releases） */
    fun updateSource(c: Context): String = sp(c).getString("update_source", "") ?: ""

    fun setUpdateSource(c: Context, url: String) {
        sp(c).edit().putString("update_source", url.trim()).apply()
    }

    /** 在线更新：GitHub 下载镜像前缀（空 = 直连） */
    fun updateMirror(c: Context): String = sp(c).getString("update_mirror", "") ?: ""

    fun setUpdateMirror(c: Context, url: String) {
        sp(c).edit().putString("update_mirror", url.trim()).apply()
    }

    fun lastUpdateCheckAt(c: Context): Long = sp(c).getLong("update_check_at", 0L)

    fun setLastUpdateCheckAt(c: Context, ms: Long) {
        sp(c).edit().putLong("update_check_at", ms).apply()
    }

    /** 用户跳过的版本，不再自动提示 */
    fun skipUpdateVersion(c: Context): String = sp(c).getString("update_skip_ver", "") ?: ""

    fun setSkipUpdateVersion(c: Context, ver: String) {
        sp(c).edit().putString("update_skip_ver", ver.trim()).apply()
    }

    /** 一日页时间轴三列的宽度比例（两条分隔线的位置，0..1），默认三列均分 */
    fun dayColSplit(c: Context): FloatArray {
        val v = sp(c).getString("day_col_split", null)
        if (!v.isNullOrBlank()) {
            val a = v.split(",")
            if (a.size == 2) {
                val f1 = a[0].toFloatOrNull()
                val f2 = a[1].toFloatOrNull()
                if (f1 != null && f2 != null && f1 > 0.08f && f2 < 0.92f && f2 - f1 > 0.12f) {
                    return floatArrayOf(f1, f2)
                }
            }
        }
        return floatArrayOf(1f / 3f, 2f / 3f)
    }

    fun setDayColSplit(c: Context, f1: Float, f2: Float) {
        sp(c).edit().putString("day_col_split", String.format(java.util.Locale.US, "%.4f,%.4f", f1, f2)).apply()
    }

    fun deviceTag(c: Context): String {
        val old = sp(c).getString("dev_tag", null)
        if (!old.isNullOrBlank()) return old
        val v = (100000 + (Math.random() * 899999).toInt()).toString()
        sp(c).edit().putString("dev_tag", v).apply()
        return v
    }

    fun lastSyncAt(c: Context): Long = sp(c).getLong("last_sync", 0L)

    fun setLastSyncAt(c: Context, ms: Long) {
        sp(c).edit().putLong("last_sync", ms).apply()
    }


    const val THEME_ORIGINAL = 0
    const val THEME_NAVY = 1

    fun themeIndex(c: Context): Int = sp(c).getInt("theme", THEME_NAVY)

    fun setTheme(c: Context, v: Int) {
        sp(c).edit().putInt("theme", v).apply()
        ThemeKit.setNavy(v == THEME_NAVY)
    }

    fun themeLabel(c: Context): String = if (themeIndex(c) == THEME_NAVY) "深蓝夜航" else "原主题"

    fun applyNight(c: Context) {
        if (themeIndex(c) == THEME_NAVY) {
            ThemeKit.setNavy(true)
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
            return
        }
        ThemeKit.setNavy(false)
        AppCompatDelegate.setDefaultNightMode(
            when (nightMode(c)) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }
}
