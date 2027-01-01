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
    fun deviceListMergesKindsAndKeepsLatestTime() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        SyncDevices.clear(ctx)
        val t1 = 1_700_000_000_000L
        val t2 = t1 + 60_000L
        SyncDevices.touch(ctx, "dev:111111", "小江的手机", "蓝牙", t1, "已同步")
        SyncDevices.touch(ctx, "dev:111111", "小江的手机", "WiFi", t2, "已同步")
        SyncDevices.touch(ctx, "dev:222222", "电脑", "WiFi", t1 + 30_000L, "已同步")
        val list = SyncDevices.list(ctx)
        check(list.size == 2) { "应该有两台设备: $list" }
        check(list[0].id == "dev:111111" && list[0].kind == "蓝牙 / WiFi" && list[0].lastAt == t2) { "同设备应合并方式并取最新时间: ${list[0]}" }
        check(list[1].name == "电脑" && list[1].kind == "WiFi") { "电脑应保留: ${list[1]}" }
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
    fun bluetoothInitiatorDoesNotDependOnFakeMacAddress() {
        // 两端设备标签不同：必须正好只有一端主动连，不能两端都监听或都去连
        check(!BtSync.shouldInitiateForTags("100001", "200002", true))
        check(BtSync.shouldInitiateForTags("200002", "100001", false))
        // 标签未知或相同：随机兜底，但两端常驻监听，谁连上都能同步
        check(BtSync.shouldInitiateForTags("", "200002", true))
        check(!BtSync.shouldInitiateForTags("100001", "100001", false))
        println("BT_INITIATOR tag compare ok")
    }

    @Test
    fun unifiedSwitchControlsBothChannelsAndPrefersWifiWithoutBluetooth() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        SyncRouter.setEnabled(ctx, false)
        check(!Prefs.autoSync(ctx) && !Prefs.lanSync(ctx))
        SyncRouter.setEnabled(ctx, true)
        check(Prefs.autoSync(ctx) && Prefs.lanSync(ctx)) { "总开关应同时打开蓝牙和 WiFi" }
        val st = Store.of(ctx)
        check(SyncRouter.preferWifi(ctx, st)) { "没有配对蓝牙时优先 WiFi" }
        check(SyncRouter.policyText(ctx, st).contains("WiFi")) { "策略文案应说明当前优先 WiFi" }
        val m = JSONObject()
        SyncCompat.applyMeta(m, "小江的手机", "123456")
        check(m.optString("device_name") == "小江的手机")
        SyncRouter.setEnabled(ctx, false)
        check(SyncRouter.policyText(ctx, st) == "已关闭")
        println("SYNC_ROUTER unified switch ok")
    }
}
