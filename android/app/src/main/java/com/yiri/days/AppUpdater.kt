package com.yiri.days

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 在线检查更新：默认读取 GitHub Releases 最新 Android 安装包；
 * 可在设置里改用自定义 version.json 更新源，并可给 GitHub 下载地址加镜像前缀。
 */
object AppUpdater {
    const val GITHUB_RELEASES_API = "https://api.github.com/repos/18122958207/yiri/releases?per_page=20"
    private const val MAX_JSON = 512 * 1024
    private const val MAX_APK = 200L * 1024 * 1024
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var checking = false
    @Volatile private var downloading = false

    data class ReleaseInfo(val version: String, val apkUrl: String, val notes: String = "")
    class Result(val ok: Boolean, val info: ReleaseInfo? = null, val message: String = "")

    fun currentVersion(c: Context): String = runCatching {
        c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: BuildConfig.VERSION_NAME
    }.getOrDefault(BuildConfig.VERSION_NAME)

    fun sourceLabel(c: Context): String =
        if (Prefs.updateSource(c).isBlank()) "GitHub Releases" else "自定义地址"

    private fun readJson(url: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 8_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/json, application/vnd.github+json")
                setRequestProperty("User-Agent", "yiri-app/" + BuildConfig.VERSION_NAME)
            }
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                val sb = StringBuilder()
                val buf = CharArray(8192)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0) break
                    sb.append(buf, 0, n)
                    if (sb.length > MAX_JSON) return null
                }
                sb.toString()
            }
            text
        } catch (_: Exception) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun normVersion(s: String): String =
        s.trim().removePrefix("tag/").removePrefix("android-v").removePrefix("android-").removePrefix("v")

    internal fun parseGitHubList(text: String): ReleaseInfo? {
        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return null
        for (i in 0 until arr.length()) {
            val rel = arr.optJSONObject(i) ?: continue
            val tag = rel.optString("tag_name", "")
            if (!tag.startsWith("android-v")) continue
            val assets = rel.optJSONArray("assets") ?: continue
            var apk: String? = null
            for (j in 0 until assets.length()) {
                val a = assets.optJSONObject(j) ?: continue
                val name = a.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apk = a.optString("browser_download_url", "")
                    if (apk.isNotBlank()) break
                }
            }
            if (apk.isNullOrBlank()) continue
            return ReleaseInfo(normVersion(tag), apk, rel.optString("body", ""))
        }
        return null
    }

    internal fun parseCustom(text: String): ReleaseInfo? {
        val o = runCatching { JSONObject(text) }.getOrNull()
        if (o != null) {
            // 也兼容 GitHub 单个 release 对象
            if (o.has("assets") && o.has("tag_name")) {
                val tag = o.optString("tag_name", "")
                val assets = o.optJSONArray("assets")
                var apk = ""
                if (assets != null) for (j in 0 until assets.length()) {
                    val a = assets.optJSONObject(j) ?: continue
                    if (a.optString("name", "").endsWith(".apk", ignoreCase = true)) {
                        apk = a.optString("browser_download_url", "")
                        if (apk.isNotBlank()) break
                    }
                }
                if (apk.isNotBlank()) return ReleaseInfo(normVersion(tag), apk, o.optString("body", ""))
            }
            val ver = o.optString("version", "").ifBlank { o.optString("versionName", "") }
            val url = o.optString("url", "").ifBlank { o.optString("apk_url", "") }
                .ifBlank { o.optString("apk", "") }
            if (ver.isNotBlank() && url.isNotBlank()) {
                val notes = o.optString("notes", "").ifBlank { o.optString("changelog", "") }
                return ReleaseInfo(normVersion(ver), url, notes)
            }
        }
        // 也兼容只有一行版本号和地址的文本
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size >= 2) {
            val ver = normVersion(lines[0])
            val url = lines.firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
            if (ver.isNotBlank() && !url.isNullOrBlank()) return ReleaseInfo(ver, url, "")
        }
        return null
    }

    internal fun withMirror(c: Context, apkUrl: String): String {
        val mirror = Prefs.updateMirror(c).trim()
        if (mirror.isEmpty() || !apkUrl.startsWith("http")) return apkUrl
        if (!mirror.startsWith("http://") && !mirror.startsWith("https://")) return apkUrl
        return mirror.trimEnd('/') + "/" + apkUrl
    }

    /** 同步查询最新版本（会走网络，调用方放到后台线程） */
    fun fetchLatest(c: Context): Result {
        val custom = Prefs.updateSource(c).trim()
        val text = readJson(if (custom.isNotBlank()) custom else GITHUB_RELEASES_API)
            ?: return Result(false, message = "无法连接更新服务器")
        val info = (if (custom.isNotBlank()) parseCustom(text) else parseGitHubList(text))
            ?: return Result(false, message = "没有找到可用版本")
        if (info.apkUrl.isBlank()) return Result(false, message = "没有找到安装包")
        return Result(true, info.copy(apkUrl = withMirror(c, info.apkUrl)))
    }

    private fun isNewer(info: ReleaseInfo, current: String): Boolean =
        ApkUpdater.compareVersion(info.version, current) > 0

    private fun download(c: Context, info: ReleaseInfo, onProgress: ((Int) -> Unit)?): Result {
        val dir = ApkUpdater.updateDir(c)
        val tmp = File(dir, "yiri-update.apk.part")
        val dst = ApkUpdater.updateFile(c)
        var conn: HttpURLConnection? = null
        try {
            runCatching { tmp.delete() }
            conn = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 8_000
                readTimeout = 120_000
                setRequestProperty("User-Agent", "yiri-app/" + BuildConfig.VERSION_NAME)
                setRequestProperty("Accept", "application/octet-stream")
            }
            if (conn.responseCode != 200) return Result(false, message = "下载失败（${conn.responseCode}）")
            val total = (conn.getHeaderField("Content-Length") ?: "").trim().toLongOrNull() ?: -1L
            if (total > MAX_APK) return Result(false, message = "安装包过大")
            var lastPct = -1
            var sum = 0L
            conn.inputStream.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        sum += n
                        if (sum > MAX_APK) return Result(false, message = "安装包过大")
                        out.write(buf, 0, n)
                        if (total > 0) {
                            val pct = ((sum * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress?.invoke(pct)
                            }
                        }
                    }
                }
            }
            if (total > 0 && sum != total) return Result(false, message = "安装包不完整")
            if (!ApkUpdater.verifyApk(c, tmp, info.version)) {
                runCatching { tmp.delete() }
                return Result(false, message = "安装包校验失败")
            }
            runCatching { dst.delete() }
            if (!tmp.renameTo(dst)) {
                runCatching { tmp.copyTo(dst, overwrite = true) }
                runCatching { tmp.delete() }
            }
            return Result(true, info, "已下载")
        } catch (_: Exception) {
            runCatching { tmp.delete() }
            return Result(false, message = "下载失败，请检查网络")
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun showDownloadDialog(a: Activity, info: ReleaseInfo) {
        val app = a.applicationContext
        if (downloading) {
            Toast.makeText(app, "正在下载", Toast.LENGTH_SHORT).show()
            return
        }
        downloading = true
        val dlg = AlertDialog.Builder(a)
            .setTitle("正在下载 v${info.version}")
            .setMessage("0%")
            .setCancelable(false)
            .create()
        runCatching { dlg.show() }
        val app2 = a.applicationContext
        val alive = { !a.isFinishing && !a.isDestroyed }
        Thread {
            val r = download(app2, info) { pct ->
                main.post { if (alive()) runCatching { dlg.setMessage("$pct%") } }
            }
            main.post {
                downloading = false
                if (alive()) runCatching { dlg.dismiss() }
                if (r.ok) {
                    runCatching { ApkUpdater.promptInstall(app2) }
                    if (!ApkUpdater.canInstall(app2)) {
                        // 跳授权页需要 Activity；如果界面还在就补一下
                        if (alive()) runCatching { ApkUpdater.promptInstall(a) }
                    }
                } else {
                    Toast.makeText(app2, r.message.ifBlank { "下载失败" }, Toast.LENGTH_LONG).show()
                }
            }
        }.also { it.isDaemon = true }.start()
    }

    private fun showDialog(a: Activity, info: ReleaseInfo, current: String) {
        if (a.isFinishing || a.isDestroyed) return
        val sb = StringBuilder()
        sb.append("当前 v").append(current).append(" → 新版本 v").append(info.version)
        val notes = info.notes.trim()
        if (notes.isNotEmpty()) {
            sb.append("\n\n")
            sb.append(notes.take(800))
            if (notes.length > 800) sb.append("…")
        }
        AlertDialog.Builder(a)
            .setTitle("发现新版本")
            .setMessage(sb.toString())
            .setPositiveButton("更新") { _, _ ->
                Prefs.setSkipUpdateVersion(a, "")
                showDownloadDialog(a, info)
            }
            .setNegativeButton("取消") { _, _ -> Prefs.setSkipUpdateVersion(a, info.version) }
            .show()
    }

    /** 手动检查更新：始终给出结果 */
    fun checkManual(a: Activity) {
        if (checking) {
            Toast.makeText(a, "正在检查更新", Toast.LENGTH_SHORT).show()
            return
        }
        checking = true
        Toast.makeText(a, "正在检查更新…", Toast.LENGTH_SHORT).show()
        val app = a.applicationContext
        Thread {
            val r = fetchLatest(app)
            main.post {
                checking = false
                Prefs.setLastUpdateCheckAt(app, System.currentTimeMillis())
                if (a.isFinishing || a.isDestroyed) return@post
                val cur = currentVersion(app)
                if (!r.ok) {
                    Toast.makeText(app, r.message.ifBlank { "检查更新失败" }, Toast.LENGTH_LONG).show()
                    return@post
                }
                val info = r.info!!
                if (isNewer(info, cur)) {
                    showDialog(a, info, cur)
                } else {
                    AlertDialog.Builder(a)
                        .setTitle("已是最新版本")
                        .setMessage("当前 v$cur")
                        .setPositiveButton("知道了", null)
                        .show()
                }
            }
        }.also { it.isDaemon = true }.start()
    }

    /** 启动时自动检查：24 小时一次；发现新版且没被跳过时弹窗 */
    fun autoCheck(a: Activity) {
        val c = a.applicationContext
        val now = System.currentTimeMillis()
        val last = Prefs.lastUpdateCheckAt(c)
        if (last > 0L && now - last < 24L * 3600_000L) return
        if (checking) return
        Prefs.setLastUpdateCheckAt(c, now)
        checking = true
        Thread {
            val r = fetchLatest(c)
            main.post {
                checking = false
                if (!r.ok) return@post
                val info = r.info ?: return@post
                val cur = currentVersion(c)
                if (!isNewer(info, cur)) return@post
                if (Prefs.skipUpdateVersion(c) == info.version) return@post
                if (a.isFinishing || a.isDestroyed) return@post
                showDialog(a, info, cur)
            }
        }.also { it.isDaemon = true }.start()
    }
}
