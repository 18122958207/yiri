package com.yiri.days

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** v3.30.0：统一同步开关、通道优先策略、我的设备记录。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SyncDeviceTest {
    @Test
    fun deviceListKeepsLatestWifiDevicesAndDropsLegacyBluetooth() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        SyncDevices.clear(ctx)
        val prefs = ctx.getSharedPreferences("yiri_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString(
            "sync_devices_v1",
            """[
              {"id":"dev:old-bt","name":"旧蓝牙设备","kind":"蓝牙","last_at":1700000000000,"last_mode":"蓝牙","detail":"已同步"},
              {"id":"dev:111111","name":"小江的手机","kind":"蓝牙 / WiFi","last_at":1700000060000,"last_mode":"蓝牙","detail":"已同步"},
              {"id":"dev:222222","name":"电脑","kind":"WiFi","last_at":1700000030000,"last_mode":"WiFi","detail":"已同步"}
            ]"""
        ).commit()
        val list = SyncDevices.list(ctx)
        check(list.size == 2) { "应过滤纯蓝牙旧记录: $list" }
        check(list.none { it.name == "旧蓝牙设备" }) { "纯蓝牙设备不应再显示: $list" }
        check(list.all { it.kind == "WiFi" }) { "设备方式应统一显示 WiFi: $list" }
        check(list[0].id == "dev:111111" && list[0].lastAt == 1700000060000L) { "应按上次连接时间排序: ${list[0]}" }
        check(SyncDevices.timeText(0L) == "还没连接过")
        SyncDevices.remove(ctx, "dev:111111")
        check(SyncDevices.list(ctx).size == 1)
        SyncDevices.clear(ctx)
        check(SyncDevices.list(ctx).isEmpty())
        println("SYNC_DEVICE list=$list")
    }

    @Test
    fun deviceNameHeaderRoundTripsChinese() {
        val encoded = java.net.URLEncoder.encode("小江的手机", "UTF-8")
        val headers = mapOf(
            "x-yiri-sync-version" to "1",
            "x-yiri-sync-min" to "1",
            "x-yiri-app-version" to "3.30.0",
            "x-yiri-device-name" to encoded,
            "x-yiri-device-tag" to "123456"
        )
        val meta = SyncCompat.metaFromHeaders(headers)
        check(!meta.legacy) { "带版本头不应视为旧版" }
        check(meta.deviceName == "小江的手机") { "设备名应正确解码: ${meta.deviceName}" }
        check(meta.deviceTag == "123456")
        val json = SyncCompat.localMetaJson("小江的手机", "123456")
        val fromJson = SyncCompat.metaFromJson(json)
        check(fromJson.deviceName == "小江的手机" && fromJson.deviceTag == "123456")
        println("SYNC_DEVICE header name=${meta.deviceName}")
    }

    @Test
    fun syncSwitchControlsWifiOnly() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        SyncRouter.setEnabled(ctx, false)
        check(!Prefs.lanSync(ctx))
        SyncRouter.setEnabled(ctx, true)
        check(Prefs.lanSync(ctx)) { "总开关应打开 WiFi 自动同步" }
        val st = Store.of(ctx)
        check(SyncRouter.isEnabled(ctx))
        check(SyncRouter.policyText(ctx, st).contains("WiFi")) { "策略文案应说明同一 WiFi 自动同步" }
        val m = JSONObject()
        SyncCompat.applyMeta(m, "小江的手机", "123456")
        check(m.optString("device_name") == "小江的手机")
        SyncRouter.setEnabled(ctx, false)
        check(SyncRouter.policyText(ctx, st) == "已关闭")
        println("SYNC_ROUTER wifi-only switch ok")
    }
}
