package com.yiri.days

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast

/**
 * 自启动与后台保活的小工具：
 * - 电池优化白名单状态 / 申请
 * - 各品牌「自启动管理」入口（找不到就退回应用详情）
 * - 被划掉最近任务后，安排一次短暂的拉起闹钟
 */
object KeepAlive {

    const val ACTION_RESTART = "com.yiri.days.action.RESTART_KEEPALIVE"
    private const val REQ_RESTART = 0x4b1

    private fun restartPi(c: Context): PendingIntent {
        val i = Intent(c, AutoStartReceiver::class.java).setAction(ACTION_RESTART)
        return PendingIntent.getBroadcast(c, REQ_RESTART, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** 系统是否已经把「一日」放进电池优化白名单 */
    fun isIgnoringBattery(c: Context): Boolean = runCatching {
        val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(c.packageName)
    }.getOrDefault(false)

    /** 弹出系统「是否允许一日在后台运行」的电池优化豁免框；个别系统不认就退回电池优化列表 */
    fun requestIgnoreBattery(act: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || isIgnoringBattery(act)) {
            Toast.makeText(act, "已经允许后台运行，不需要再设置", Toast.LENGTH_SHORT).show()
            return
        }
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:" + act.packageName)
        )
        val ok = runCatching {
            act.startActivity(direct)
            true
        }.getOrDefault(false)
        if (!ok) {
            runCatching { act.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure {
                    Toast.makeText(act, "没有找到电池优化设置，请到系统设置 → 电池里把一日设为不优化", Toast.LENGTH_LONG).show()
                }
        }
    }

    /** 打开各品牌的自启动管理（ColorOS / 澎湃 / EMUI / OriginOS 等），找不到就打开应用详情 */
    fun openAutoStartSettings(act: Activity) {
        val list = listOf(
            // 一加 / OPPO ColorOS
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"),
            // 小米
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            // 华为 / 荣耀
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            // vivo / iQOO
            ComponentName("com.iqoo.secure", "com.iqoo.secure.safeguard.PurviewTabActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            // 三星
            ComponentName("com.samsung.android.lool", "com.samsung.android.lool.activity.BatteryActivity")
        )
        val pm = act.packageManager
        for (comp in list) {
            val i = Intent().setComponent(comp).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val can = runCatching { pm.resolveActivity(i, 0) != null }.getOrDefault(false)
            if (can) {
                val ok = runCatching { act.startActivity(i); true }.getOrDefault(false)
                if (ok) {
                    Toast.makeText(act, "请在系统里允许一日「自启动 / 后台运行」", Toast.LENGTH_LONG).show()
                    return
                }
            }
        }
        openAppDetails(act)
    }

    fun openAppDetails(act: Activity) {
        runCatching {
            val i = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + act.packageName)
            )
            act.startActivity(i)
            Toast.makeText(act, "请在系统里找到「自启动 / 后台运行」，允许一日", Toast.LENGTH_LONG).show()
        }.onFailure {
            Toast.makeText(act, "请到系统设置 → 应用 → 一日 → 允许自启动和后台运行", Toast.LENGTH_LONG).show()
        }
    }

    internal fun scheduleRestart(c: Context) {
        val am = runCatching { c.getSystemService(Context.ALARM_SERVICE) as AlarmManager }.getOrNull() ?: return
        val pi = restartPi(c)
        val at = System.currentTimeMillis() + 1500L
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.set(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }.onFailure {
            runCatching { am.set(AlarmManager.RTC_WAKEUP, at, pi) }
        }
    }

    internal fun cancelRestart(c: Context) {
        val am = runCatching { c.getSystemService(Context.ALARM_SERVICE) as AlarmManager }.getOrNull() ?: return
        runCatching { am.cancel(restartPi(c)) }
    }
}

/**
 * 开机 / 升级 / 被划掉最近任务后的拉起入口。
 * 开机恢复：到点提醒的闹钟（系统重启会清空）→ 拉起前景服务（提醒、悬浮窗、常驻通知由服务恢复）。
 */
class AutoStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == KeepAlive.ACTION_RESTART) {
            if (SyncService.shouldRun(context)) SyncService.start(context)
            return
        }
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            if (!Prefs.autoStart(context)) return
            // 进程刚起来时 T 还是默认 0 点，先按用户设置恢复「一天的起始时间」
            runCatching { T.startHour = Prefs.dayStartHour(context) }
            // 先登记到点提醒（重启后闹钟会被清空）
            runCatching {
                Remind.ensureChannel(context)
                Remind.scheduleAll(context, Store.of(context))
            }
            if (SyncService.shouldRun(context)) {
                SyncService.start(context, boot = true)
            } else {
                // 保活和 WiFi 同步都关了，只恢复通知栏的「现在该做什么」
                runCatching { NowNotify.update(context, Store.of(context)) }
            }
        }
    }
}