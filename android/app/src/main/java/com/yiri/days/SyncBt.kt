package com.yiri.days

import com.yiri.days.MainActivity.Page
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import kotlin.math.max

internal fun MainActivity.setBtStatus(msg: String) {
        btStatusView?.text = msg
    }

/** 同步版本不兼容：状态栏、Toast 和弹窗都提醒「不能同步，需先更新」，同一提示 10 分钟内不重复弹窗 */
internal fun MainActivity.notifySyncBlocked(msg: String) {
    setLanStatus(msg)
    setBtStatus(msg)
    val now = System.currentTimeMillis()
    if (msg == lastSyncBlockMsg && now - lastSyncBlockAt < 10 * 60_000L) return
    lastSyncBlockMsg = msg
    lastSyncBlockAt = now
    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    if (!isFinishing && !isDestroyed) {
        AlertDialog.Builder(this)
            .setTitle("无法同步 · 请先更新版本")
            .setMessage(msg)
            .setPositiveButton("知道了", null)
            .show()
    }
}

internal fun MainActivity.askEnableBt() {
        val a = BtSync.adapter()
        if (a == null) {
            Toast.makeText(this, "本机没有蓝牙", Toast.LENGTH_SHORT).show()
            return
        }
        if (!BtSync.safeEnabled(a)) {
            try {
                startActivity(android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (e: Exception) {
                Toast.makeText(this, "请到系统设置里打开蓝牙", Toast.LENGTH_SHORT).show()
            }
        } else {
            setBtStatus("蓝牙已开启：" + (BtSync.safeName(a) ?: ""))
        }
    }

internal fun MainActivity.ensureBt(action: () -> Unit): Boolean {
        if (BtSync.adapter() == null) {
            Toast.makeText(this, "本机没有蓝牙，无法同步", Toast.LENGTH_SHORT).show()
            return false
        }
        if (!BtSync.hasPermissions(this)) {
            btPending = action
            requestPermissions(BtSync.permissions(), 77)
            return false
        }
        return true
    }

internal fun MainActivity.lanSyncMenu() {
        if (!Prefs.lanSync(this)) {
            Toast.makeText(this, "先打开上面的「同步」开关", Toast.LENGTH_SHORT).show()
            return
        }
        startLanSync()
        AlertDialog.Builder(this)
            .setTitle("局域网同步")
            .setMessage(WifiSync.detailText(this))
            .setPositiveButton("扫描本网段") { _, _ ->
                WifiSync.scanNow()
                Toast.makeText(this, "正在扫本网段，几秒后看这一行", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("手动填 IP") { _, _ -> editLanPeer() }
            .setNegativeButton("关闭", null)
            .show()
    }

internal fun MainActivity.editLanPeer() {
    val act: MainActivity = this
        val et = android.widget.EditText(this).apply {
            setText(Prefs.lanPeer(act))
            hint = "例如 192.168.43.1"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        AlertDialog.Builder(this)
            .setTitle("对方设备的 IP")
            .setMessage("热点挡广播时用这个：开热点那台填自己的地址给另一台用（安卓热点通常是 192.168.43.1）。")
            .setView(et)
            .setPositiveButton("保存并同步") { _, _ ->
                val v = et.text.toString().trim()
                Prefs.setLanPeer(this, v)
                WifiSync.nudge()
                safeBuildSettings()
                Toast.makeText(this, if (v.isBlank()) "已清空" else "正在连 $v", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

internal fun MainActivity.editPairCode() {
    val act: MainActivity = this
        val et = android.widget.EditText(this).apply {
            setText(Prefs.pairCode(act))
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(4))
            setSelection(text.length)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        AlertDialog.Builder(this)
            .setTitle("本机配对码（4 位数字）")
            .setMessage("另一台设成同样的 4 位数字才会互相同步。")
            .setView(et)
            .setPositiveButton("保存") { _, _ ->
                val v = et.text.toString().trim()
                if (v.length != 4 || v.any { !it.isDigit() }) {
                    Toast.makeText(this, "请输入 4 位数字", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Prefs.setPairCode(this, v)
                // 换了码就等于换了配对关系，清掉记住的设备重新配
                Prefs.setPeerAddr(this, "")
                BtSync.stop()
                safeBuildSettings()
                Toast.makeText(this, "配对码已存为 $v", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("随机换一个") { _, _ ->
                Prefs.setPairCode(this, String.format(java.util.Locale.US, "%04d", (1000..9999).random()))
                Prefs.setPeerAddr(this, "")
                BtSync.stop()
                safeBuildSettings()
                Toast.makeText(this, "新配对码：" + Prefs.pairCode(this), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

internal fun MainActivity.startAutoSync() {
        SyncRouter.onStatus = { msg ->
            runOnUiThread {
                if (msg.startsWith("版本不兼容")) {
                    setLanStatus(msg)
                    setBtStatus(msg)
                    notifySyncBlocked(msg)
                } else {
                    setLanStatus(msg)
                }
            }
        }
        if (!Prefs.autoSync(this)) return
        if (BtSync.adapter() == null) return
        if (!BtSync.hasPermissions(this)) {
            btPending = { startAutoSync() }
            requestPermissions(BtSync.permissions(), 77)
            return
        }
        BtSync.startAuto(this, store,
            onStatus = { msg ->
                setBtStatus(msg)
                if (msg.startsWith("版本不兼容")) {
                    runOnUiThread { notifySyncBlocked(msg) }
                }
            },
            onDone = { msg ->
                setBtStatus(msg)
                refresh()
                syncTimerFloat()
                if (page == Page.SETTINGS) safeBuildSettings()
                if (msg.startsWith("版本不兼容")) {
                    runOnUiThread { notifySyncBlocked(msg) }
                }
            })
    }

internal fun MainActivity.startBtServer() {
        if (!ensureBt { startBtServer() }) return
        val a = BtSync.adapter() ?: return
        if (!BtSync.safeEnabled(a)) {
            askEnableBt()
            return
        }
        BtSync.listen(store,
            onStatus = { setBtStatus(it) },
            onDone = { msg, _ ->
                setBtStatus(msg)
                refresh()
                safeBuildSettings()
                AlertDialog.Builder(this).setTitle("蓝牙同步").setMessage(msg)
                    .setPositiveButton("好", null).show()
            })
    }

internal fun MainActivity.startBtScan() {
        if (!ensureBt { startBtScan() }) return
        val a = BtSync.adapter() ?: return
        if (!BtSync.safeEnabled(a)) {
            askEnableBt()
            return
        }
        btFound.clear()
        try { a.bondedDevices?.forEach { btFound[it.address] = it } } catch (_: Exception) {}
        if (btReceiver == null) {
            btReceiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: android.content.Context, intent: android.content.Intent) {
                    if (intent.action == android.bluetooth.BluetoothDevice.ACTION_FOUND) {
                        @Suppress("DEPRECATION")
                        val d = intent.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
                            as? android.bluetooth.BluetoothDevice
                        if (d != null) btFound[d.address] = d
                    }
                }
            }
            registerReceiver(btReceiver, android.content.IntentFilter(android.bluetooth.BluetoothDevice.ACTION_FOUND))
        }
        try { a.startDiscovery() } catch (_: Exception) {}
        setBtStatus("正在搜索附近设备…")
        val dlg = android.app.ProgressDialog.show(this, "", "正在搜索附近设备（约 10 秒）…", true, false)
        handler.postDelayed({
            try { a.cancelDiscovery() } catch (_: Exception) {}
            dlg.dismiss()
            showBtDevices()
        }, 10_000)
    }

internal fun MainActivity.showBtDevices() {
        val list = btFound.values.toList()
        if (list.isEmpty()) {
            setBtStatus("没发现设备。让对方先点「等待另一台来连」，再点这里重试。")
            return
        }
        val names = list.map { d ->
            val n = try { d.name } catch (e: Exception) { null }
            (n ?: "未知设备") + " · " + d.address
        }
        AlertDialog.Builder(this)
            .setTitle("选择对方设备")
            .setItems(names.toTypedArray()) { _, i -> connectBt(list[i]) }
            .setNegativeButton("取消", null)
            .show()
    }

internal fun MainActivity.connectBt(d: android.bluetooth.BluetoothDevice) {
        BtSync.connect(store, d,
            onStatus = { setBtStatus(it) },
            onDone = { msg, _ ->
                setBtStatus(msg)
                refresh()
                safeBuildSettings()
                AlertDialog.Builder(this).setTitle("蓝牙同步").setMessage(msg)
                    .setPositiveButton("好", null).show()
            })
    }
