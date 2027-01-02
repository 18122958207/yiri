package com.yiri.days

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** v3.42.0：内置检查更新（GitHub Releases / 自定义 version.json / 下载镜像） */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppUpdateTest {
    @Test
    fun parseSourcesAndMirror() {
        val gh = """[
          {"tag_name":"desktop-v1.7.0","assets":[{"name":"yiri-setup.exe","browser_download_url":"https://github.com/x/exe"}]},
          {"tag_name":"android-v3.43.0","body":"更新说明","assets":[
             {"name":"notes.txt","browser_download_url":"https://github.com/x/txt"},
             {"name":"一日-v3.43.0.apk","browser_download_url":"https://github.com/18122958207/yiri/releases/download/android-v3.43.0/yiri.apk"}
          ]}
        ]"""
        val a = AppUpdater.parseGitHubList(gh)
        check(a != null && a.version == "3.43.0" && a.apkUrl.endsWith("yiri.apk") && a.notes == "更新说明")

        val custom = """{"version":"v3.44.0","url":"https://cdn.example.com/yiri.apk","notes":"修复"}"""
        val b = AppUpdater.parseCustom(custom)
        check(b != null && b.version == "3.44.0" && b.apkUrl == "https://cdn.example.com/yiri.apk" && b.notes == "修复")

        val plain = "android-v3.45.0\nhttps://cdn.example.com/a.apk\n"
        val c = AppUpdater.parseCustom(plain)
        check(c != null && c.version == "3.45.0" && c.apkUrl == "https://cdn.example.com/a.apk")

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        Prefs.setUpdateMirror(ctx, "https://gh-proxy.com/")
        val mirrored = AppUpdater.withMirror(ctx, "https://github.com/18122958207/yiri/releases/download/a.apk")
        check(mirrored == "https://gh-proxy.com/https://github.com/18122958207/yiri/releases/download/a.apk")
        Prefs.setUpdateMirror(ctx, "")
        check(AppUpdater.withMirror(ctx, "https://github.com/a.apk") == "https://github.com/a.apk")
        // 非 Android release 不误选
        check(AppUpdater.parseGitHubList("""[{"tag_name":"desktop-v1.8.0","assets":[]}]""") == null)
        println("APP_UPDATE github=ok custom=ok plain=ok mirror=ok")
    }
}
