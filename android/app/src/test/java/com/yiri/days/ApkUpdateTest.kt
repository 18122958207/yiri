package com.yiri.days

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** v3.41.0：版本同步（旧设备从新设备 /apk 取安装包）相关逻辑 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ApkUpdateTest {
    @Test
    fun versionCompareAndFeatureGate() {
        check(ApkUpdater.compareVersion("3.41.0", "3.40.1") > 0)
        check(ApkUpdater.compareVersion("3.40.1", "3.40.1") == 0)
        check(ApkUpdater.compareVersion("v3.42.0", "3.41.9") > 0)
        check(ApkUpdater.compareVersion("3.9.0", "3.10.0") < 0)
        val me = SyncCompat.localMeta()
        check(me.features.contains(ApkUpdater.FEATURE))
        // 旧版没有 apk_update 能力，但仍可正常同步（不被强制阻断）
        val oldPeer = SyncCompat.PeerMeta(appVersion = "3.40.1", syncVersion = 1, syncMin = 1, features = setOf("base", "app_usage", "note_files", "tombstones", "diary_encrypted", "diary_password_sync", "diary_media"))
        check(SyncCompat.check(oldPeer).ok)

        // 新版要求本机还不支持的能力：判定本机需更新，且对方支持版本同步
        val newerPeer = SyncCompat.PeerMeta(
            appVersion = "3.42.0", syncVersion = 1, syncMin = 1,
            features = me.features + "future_x", requires = me.requires + "future_x"
        )
        val r = SyncCompat.check(newerPeer)
        check(!r.ok && r.needUpdate == "self" && newerPeer.features.contains(ApkUpdater.FEATURE))

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val bad = java.io.File(ctx.cacheDir, "bad.apk").apply { writeText("not an apk") }
        check(!ApkUpdater.verifyApk(ctx, bad))
        check(ApkUpdater.compareVersion(SyncCompat.APP_VERSION, SyncCompat.APP_VERSION) == 0)
        // 下载完成后安装入口：没有待安装包/坏包时不崩溃，坏包会被清掉
        val pending = ApkUpdater.updateFile(ctx)
        runCatching { pending.delete() }
        check(!ApkUpdater.installNow(ctx))
        pending.parentFile?.mkdirs()
        pending.writeText("bad")
        check(!ApkUpdater.hasPendingFor(ctx, "99.0.0"))
        check(!ApkUpdater.installNow(ctx))
        check(!pending.exists())
        println("APK_UPDATE compare=ok feature=ok oldSync=ok selfUpdate=ok badRejected=ok installEntry=ok")
        bad.delete()
    }
}
