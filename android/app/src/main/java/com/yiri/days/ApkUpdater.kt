package com.yiri.days

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 版本同步：版本不兼容时，旧设备从新设备的 /apk 端点取回安装包并提示安装。
 * 安装包由发送端从自身已安装 APK 提供，接收端校验包名、签名和更高版本号后才保留。
 */
object ApkUpdater {
    const val FEATURE = "apk_update"
    private const val CHANNEL = "yiri_update"
    private const val NOTIFY_ID = 1902
    private const val MAX_SIZE = 200L * 1024 * 1024
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var askedVersion = ""
    @Volatile private var notifiedVersion = ""

    class FetchResult(val ok: Boolean, val version: String = "", val message: String = "")

    fun updateDir(c: Context): File = File(c.filesDir, "updates").apply { mkdirs() }
    fun updateFile(c: Context): File = File(updateDir(c), "yiri-update.apk")

    fun currentApkFile(c: Context): File? =
        runCatching { File(c.applicationInfo.sourceDir) }.getOrNull()?.takeIf { it.exists() && it.length() > 0L }

    /** 比较点分版本号：a > b 返回正数 */
    fun compareVersion(a: String, b: String): Int {
        val x = a.trim().removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.trim().removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0)
            if (d != 0) return d
        }
        return 0
    }

    private fun sha256(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun signingDigest(c: Context, info: PackageInfo): String? {
        return runCatching {
            val sig = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val si = info.signingInfo ?: return null
                if (si.hasMultipleSigners()) si.apkContentsSigners.firstOrNull() else si.signingCertificateHistory.lastOrNull()
            } else {
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()
            } ?: return null
            sha256(sig.toByteArray())
        }.getOrNull()
    }

    private fun archiveInfo(c: Context, f: File): PackageInfo? = runCatching {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        c.packageManager.getPackageArchiveInfo(f.absolutePath, flags)
    }.getOrNull()

    /** 校验下载的 APK：同包名、同签名、版本号高于当前安装版本 */
    fun verifyApk(c: Context, f: File, expectedVersion: String = ""): Boolean {
        if (!f.exists() || f.length() <= 0L || f.length() > MAX_SIZE) return false
        val info = archiveInfo(c, f) ?: return false
        if (info.packageName != c.packageName) return false
        val newCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        val cur = runCatching {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            c.packageManager.getPackageInfo(c.packageName, flags)
        }.getOrNull() ?: return false
        val curCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) cur.longVersionCode else {
            @Suppress("DEPRECATION")
            cur.versionCode.toLong()
        }
        if (newCode <= curCode) return false
        if (expectedVersion.isNotBlank() && compareVersion(info.versionName ?: "", expectedVersion) < 0) return false
        val a = signingDigest(c, info) ?: return false
        val b = signingDigest(c, cur) ?: return false
        return a == b
    }

    /** 本机已有的待安装包是否仍是对方那个版本 */
    fun hasPendingFor(c: Context, expectedVersion: String): Boolean {
        val f = updateFile(c)
        if (!f.exists()) return false
        val info = archiveInfo(c, f) ?: return false
        if (expectedVersion.isNotBlank() && compareVersion(info.versionName ?: "", expectedVersion) < 0) return false
        return verifyApk(c, f, expectedVersion)
    }

    private fun headerValue(conn: HttpURLConnection, name: String): String =
        conn.getHeaderField(name) ?: conn.getHeaderField(name.lowercase()) ?: ""

    /** 从 ip 的 /apk 下载并校验新版安装包；同版本已下载则直接成功 */
    fun fetch(c: Context, ip: String, expectedVersion: String): FetchResult {
        if (expectedVersion.isNotBlank() && hasPendingFor(c, expectedVersion)) {
            return FetchResult(true, expectedVersion, "已下载")
        }
        val dir = updateDir(c)
        val tmp = File(dir, "yiri-update.apk.part")
        val dst = updateFile(c)
        var conn: HttpURLConnection? = null
        try {
            runCatching { tmp.delete() }
            conn = (URL("http://$ip:${WifiSync.httpPort()}/apk").openConnection() as HttpURLConnection).apply {
                connectTimeout = 4_000
                readTimeout = 120_000
                setRequestProperty("X-Yiri-Code", Prefs.pairCode(c))
            }
            val code = conn.responseCode
            if (code != 200) return FetchResult(false, message = "对方未提供安装包")
            val total = headerValue(conn, "Content-Length").toLongOrNull() ?: -1L
            if (total <= 0L || total > MAX_SIZE) return FetchResult(false, message = "安装包大小异常")
            val ver = headerValue(conn, "X-Yiri-Apk-Version").ifBlank { expectedVersion }
            conn.inputStream.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var sum = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        sum += n
                        if (sum > MAX_SIZE) return FetchResult(false, message = "安装包过大")
                        out.write(buf, 0, n)
                    }
                    if (sum != total) return FetchResult(false, message = "安装包不完整")
                }
            }
            if (!verifyApk(c, tmp, ver)) {
                runCatching { tmp.delete() }
                return FetchResult(false, message = "安装包校验失败")
            }
            runCatching { dst.delete() }
            if (!tmp.renameTo(dst)) {
                runCatching { tmp.copyTo(dst, overwrite = true) }
                runCatching { tmp.delete() }
            }
            return FetchResult(true, ver, "已下载 v$ver")
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            return FetchResult(false, message = "获取安装包失败")
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun ensureChannel(c: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, "版本更新", NotificationManager.IMPORTANCE_HIGH)
        nm.createNotificationChannel(ch)
    }

    private fun canNotify(c: Context): Boolean =
        NotificationManagerCompat.from(c).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED)

    /** 启动系统安装界面（会校验来源） */
    fun installIntent(c: Context): Intent? {
        val f = updateFile(c)
        if (!f.exists()) return null
        return runCatching {
            val uri = FileProvider.getUriForFile(c, c.packageName + ".fileprovider", f)
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }.getOrNull()
    }

    fun canInstall(c: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || c.packageManager.canRequestPackageInstalls()

    /** 取已下载 APK 的版本；文件不存在或校验不通过返回 null（校验失败会删除） */
    private fun pendingVersion(c: Context): String? {
        val f = updateFile(c)
        if (!f.exists()) return null
        val info = archiveInfo(c, f)
        if (info == null) { runCatching { f.delete() }; return null }
        val ver = info.versionName ?: ""
        if (!verifyApk(c, f, ver)) {
            runCatching { f.delete() }
            return null
        }
        return ver
    }

    private fun openUnknownSourcesSettings(c: Context, ver: String) {
        Toast.makeText(c, "已下载 v$ver，请允许安装未知应用", Toast.LENGTH_LONG).show()
        val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.packageName)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { c.startActivity(i) }
    }

    private fun notifyInstallReady(c: Context, ver: String, intent: Intent) {
        ensureChannel(c)
        if (!canNotify(c)) return
        val pi = PendingIntent.getActivity(
            c, 1902, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        )
        val n = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("新版本已下载：v$ver")
            .setContentText("点击安装")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { NotificationManagerCompat.from(c).notify(NOTIFY_ID, n) }
    }

    /**
     * 直接打开安装界面（用户主动点「更新」时用，不受自动提示去重限制）。
     * 没给「安装未知应用」权限时先跳授权页；返回 App 后由 onForeground 自动继续安装。
     */
    fun installNow(c: Context): Boolean {
        val ver = pendingVersion(c) ?: return false
        if (!canInstall(c)) {
            askedVersion = ver
            openUnknownSourcesSettings(c, ver)
            return true
        }
        val intent = installIntent(c) ?: return false
        askedVersion = ver
        notifiedVersion = ver
        val launched = runCatching { c.startActivity(intent); true }.getOrDefault(false)
        if (!launched) notifyInstallReady(c, ver, intent)
        return launched
    }

    /** 下载完成后自动提示安装：可安装时直接拉起系统安装器；没有权限先去授权页 */
    fun promptInstall(c: Context) {
        val ver = pendingVersion(c) ?: return
        if (!canInstall(c)) {
            if (askedVersion == ver) return
            askedVersion = ver
            openUnknownSourcesSettings(c, ver)
            return
        }
        if (notifiedVersion == ver) return
        notifiedVersion = ver
        installNow(c)
    }

    /** App 回到前台时检查是否有已下载的更新（例如刚从授权页返回） */
    fun onForeground(c: Context) {
        main.post {
            val f = updateFile(c)
            if (!f.exists()) return@post
            val info = archiveInfo(c, f) ?: return@post
            val ver = info.versionName ?: ""
            if (!verifyApk(c, f, ver)) {
                // 已经安装过更新版本，或文件校验不通过：清掉
                runCatching { f.delete() }
                return@post
            }
            if (canInstall(c)) promptInstall(c)
        }
    }
}
