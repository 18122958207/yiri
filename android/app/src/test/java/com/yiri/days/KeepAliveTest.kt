package com.yiri.days

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** v3.28.0：开机自启动与后台保活的开关、广播入口和常驻服务生命周期。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeepAliveTest {

    private fun app(): Application = ApplicationProvider.getApplicationContext()

    private fun reset(ctx: Context, keep: Boolean, auto: Boolean, lan: Boolean) {
        Prefs.setKeepAlive(ctx, keep)
        Prefs.setAutoStart(ctx, auto)
        Prefs.setLanSync(ctx, lan)
    }

    @Test
    fun defaultsAndServiceRunRules() {
        val ctx = app()
        ctx.getSharedPreferences("yiri_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        check(Prefs.keepAlive(ctx)) { "后台保活应默认开启" }
        check(Prefs.autoStart(ctx)) { "开机自启动应默认开启" }

        reset(ctx, false, true, false)
        check(!SyncService.shouldRun(ctx)) { "保活和 WiFi 同步都关时服务不应运行" }

        reset(ctx, true, true, false)
        check(SyncService.shouldRun(ctx)) { "后台保活开着时服务应运行" }

        reset(ctx, false, true, true)
        check(SyncService.shouldRun(ctx)) { "自动同步开着时服务应运行" }

        // 两者都关：apply 应发出 stopService，而不是 start
        reset(ctx, false, true, false)
        val application = ctx as Application
        shadowOf(application).clearStartedServices()
        SyncService.apply(ctx)
        check(shadowOf(application).nextStartedService == null) { "两个都关时不应启动服务" }
    }

    @Test
    fun bootReceiverStartsServiceOnlyWhenAutoStartOn() {
        val ctx = app()
        val application = ctx as Application
        reset(ctx, true, true, false)
        shadowOf(application).clearStartedServices()
        AutoStartReceiver().onReceive(ctx, Intent(Intent.ACTION_BOOT_COMPLETED))
        val started = shadowOf(application).nextStartedService
        check(started != null) { "开机且允许自启动时应拉起常驻服务" }
        check(started!!.component?.className == SyncService::class.java.name) { "应拉起 SyncService" }
        check(started.action == SyncService.ACTION_BOOT) { "开机拉起应带 boot 标记，便于补排提醒" }

        reset(ctx, true, false, false)
        shadowOf(application).clearStartedServices()
        AutoStartReceiver().onReceive(ctx, Intent(Intent.ACTION_BOOT_COMPLETED))
        check(shadowOf(application).nextStartedService == null) { "关闭开机自启动后不应拉起服务" }
    }

    @Test
    fun bootReceiverRestoresSyncOnlyMode() {
        val ctx = app()
        val application = ctx as Application
        reset(ctx, false, true, true)
        shadowOf(application).clearStartedServices()
        AutoStartReceiver().onReceive(ctx, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        val started = shadowOf(application).nextStartedService
        check(started != null && started.component?.className == SyncService::class.java.name) {
            "只开 WiFi 同步时，升级后也应恢复常驻服务"
        }
    }

    @Test
    fun restartAlarmReceiverRestartsServiceOnlyWhenNeeded() {
        val ctx = app()
        val application = ctx as Application
        reset(ctx, true, true, false)
        shadowOf(application).clearStartedServices()
        AutoStartReceiver().onReceive(ctx, Intent(KeepAlive.ACTION_RESTART))
        val started = shadowOf(application).nextStartedService
        check(started != null && started.component?.className == SyncService::class.java.name) {
            "被划掉最近任务后的拉起广播应重新启动服务"
        }
        check(started!!.action == null) { "拉起广播不需要 boot 标记" }

        reset(ctx, false, true, false)
        shadowOf(application).clearStartedServices()
        AutoStartReceiver().onReceive(ctx, Intent(KeepAlive.ACTION_RESTART))
        check(shadowOf(application).nextStartedService == null) { "不需要保活时不应被拉起" }
    }

    @Test
    fun serviceRunsStickyAndStopsCleanly() {
        val ctx = app()
        reset(ctx, true, true, false)
        val controller = Robolectric.buildService(SyncService::class.java).create()
        val svc = controller.get()
        check(SyncService.alive) { "服务创建后应标记为运行中" }
        val ret = svc.onStartCommand(Intent(svc, SyncService::class.java), 0, 1)
        check(ret == Service.START_STICKY) { "服务应返回 START_STICKY 以供系统杀掉后重建" }

        controller.destroy()
        check(!SyncService.alive) { "服务销毁后应标记为未运行" }
    }

    @Test
    @Config(sdk = [34])
    fun serviceStartsOnAndroid14WithSpecialUse() {
        val ctx = app()
        reset(ctx, true, true, false)
        val controller = Robolectric.buildService(SyncService::class.java).create()
        check(SyncService.alive) { "Android 14 上应能以 specialUse 前台服务启动" }
        val ret = controller.get().onStartCommand(Intent(controller.get(), SyncService::class.java), 0, 1)
        check(ret == Service.START_STICKY) { "Android 14 上服务也应返回 START_STICKY" }
        controller.destroy()
        check(!SyncService.alive)
    }
}