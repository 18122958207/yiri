package com.yiri.days

import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/** 同步版本不兼容：状态栏、Toast 和弹窗都提醒「不能同步，需先更新」，同一提示 10 分钟内不重复弹窗 */
internal fun MainActivity.notifySyncBlocked(msg: String) {
    setLanStatus(msg)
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
            if (WifiSync.isRunning()) WifiSync.nudge()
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
            if (WifiSync.isRunning()) WifiSync.nudge()
            safeBuildSettings()
            Toast.makeText(this, "配对码已存为 $v，另一台也要改成一样的", Toast.LENGTH_SHORT).show()
        }
        .setNeutralButton("随机换一个") { _, _ ->
            Prefs.setPairCode(this, String.format(java.util.Locale.US, "%04d", (1000..9999).random()))
            if (WifiSync.isRunning()) WifiSync.nudge()
            safeBuildSettings()
            Toast.makeText(this, "新配对码：" + Prefs.pairCode(this), Toast.LENGTH_LONG).show()
        }
        .setNegativeButton("取消", null)
        .show()
}
