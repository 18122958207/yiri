package com.yiri.days.control

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager

/** 应用清单、系统必备应用判定、权限检查。 */
object ScApps {

    private var cache: List<AppInfo> = emptyList()
    private val labelCache = HashMap<String, String>()

    fun list(ctx: Context, force: Boolean = false): List<AppInfo> {
        if (cache.isNotEmpty() && !force) return cache
        val pm = ctx.packageManager
        val result = mutableListOf<AppInfo>()
        val seen = HashSet<String>()
        try {
            val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(main, 0).forEach { ri ->
                val pkg = ri.activityInfo.packageName
                if (pkg == ctx.packageName || seen.contains(pkg)) return@forEach
                seen.add(pkg)
                result.add(AppInfo(pkg, ri.loadLabel(pm).toString(), isSystem(ri.activityInfo.applicationInfo)))
            }
        } catch (e: Exception) {
        }
        try {
            pm.getInstalledApplications(0).forEach { info ->
                if (info.packageName == ctx.packageName || seen.contains(info.packageName)) return@forEach
                if (pm.getLaunchIntentForPackage(info.packageName) == null) return@forEach
                seen.add(info.packageName)
                result.add(AppInfo(info.packageName, info.loadLabel(pm).toString(), isSystem(info)))
            }
        } catch (e: Exception) {
        }
        cache = result.sortedBy { it.label }
        return cache
    }

    private fun isSystem(info: ApplicationInfo): Boolean =
        (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0

    fun label(ctx: Context, pkg: String): String {
        labelCache[pkg]?.let { return it }
        val name = try {
            val pm = ctx.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Exception) {
            pkg.substringAfterLast('.')
        }
        labelCache[pkg] = name
        return name
    }

    fun icon(ctx: Context, pkg: String): Drawable? = try {
        ctx.packageManager.getApplicationIcon(pkg)
    } catch (e: Exception) {
        null
    }

    fun launcher(ctx: Context): String {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return ctx.packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName ?: ""
    }

    fun isLauncher(ctx: Context, pkg: String) = pkg.isNotEmpty() && pkg == launcher(ctx)

    fun isSystemUi(pkg: String) =
        pkg == "com.android.systemui" || pkg == "com.android.settings" || pkg.startsWith("com.android.permission")

    fun isIme(ctx: Context, pkg: String): Boolean {
        if (pkg.isEmpty()) return false
        return try {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.enabledInputMethodList.any { it.packageName == pkg }
        } catch (e: Exception) {
            false
        }
    }

    fun isDialer(ctx: Context, pkg: String): Boolean {
        if (pkg.isEmpty()) return false
        return try {
            val tm = ctx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            tm.defaultDialerPackage == pkg || pkg.contains("dialer") || pkg.contains("contacts")
        } catch (e: Exception) {
            pkg.contains("dialer")
        }
    }

    /** 硬白名单：自身、桌面、系统界面、输入法、电话永远不拦。 */
    fun hardAllowed(ctx: Context, pkg: String): Boolean =
        pkg.isEmpty() || pkg == ctx.packageName || isLauncher(ctx, pkg) || isSystemUi(pkg) ||
                isIme(ctx, pkg) || isDialer(ctx, pkg)
}

/** 权限检查与跳转：使用情况访问 + 悬浮窗（拦截页靠它弹出来）。 */
object ScPerms {

    fun usage(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val am = app.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        val mode = try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                am.unsafeCheckOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    app.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                am.checkOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    app.packageName
                )
            }
        } catch (e: Exception) {
            return false
        }
        return mode == android.app.AppOpsManager.MODE_ALLOWED
    }

    fun overlay(ctx: Context): Boolean = Settings.canDrawOverlays(ctx)

    fun coreReady(ctx: Context) = usage(ctx) && overlay(ctx)

    fun openUsage(ctx: Context) = start(ctx, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))

    fun openOverlay(ctx: Context) {
        try {
            start(ctx, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName)))
        } catch (e: Exception) {
            start(ctx, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    fun openBattery(ctx: Context) {
        try {
            start(ctx, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)))
        } catch (e: Exception) {
            start(ctx, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    fun openNotification(ctx: Context) {
        try {
            start(
                ctx,
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            )
        } catch (e: Exception) {
        }
    }

    private fun start(ctx: Context, i: Intent) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        } catch (e: Exception) {
        }
    }
}
