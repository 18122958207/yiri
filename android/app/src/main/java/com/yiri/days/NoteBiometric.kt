package com.yiri.days

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.fingerprint.FingerprintManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper

/**
 * 私密笔记的指纹解锁：直接用系统平台的 BiometricPrompt（Android 9+）/ FingerprintManager（8.x），
 * 不引入额外依赖。验证通过回调 onOk；取消、失败、没录指纹都回调 onFail，由弹框继续用数字密码兜底。
 *
 * 说明：指纹只用来「放行」本机的私密笔记，私密笔记密码本身不变、也不上传；换一台设备仍需在那台
 * 另行设置本机密码/录入指纹。
 */
object NoteBio {

    /** 测试用：替换成假的验证流程，null 时走系统指纹 API */
    internal var overrideAuth: ((Activity, () -> Unit, () -> Unit) -> Unit)? = null

    private var promptRef: Any? = null
    private var promptSignal: CancellationSignal? = null
    private var legacySignal: CancellationSignal? = null

    /** 这台设备有没有指纹硬件 */
    fun hasHardware(c: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            c.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
        } else {
            val fm = c.getSystemService(Context.FINGERPRINT_SERVICE) as? FingerprintManager
            fm?.isHardwareDetected == true
        }
    }.getOrDefault(false)

    /** 有没有录入过指纹（同时要求设备设了锁屏密码；没锁屏时系统也不让用指纹） */
    fun hasEnrolled(c: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val km = c.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.isDeviceSecure == true
        } else {
            val fm = c.getSystemService(Context.FINGERPRINT_SERVICE) as? FingerprintManager
            fm?.hasEnrolledFingerprints() == true
        }
    }.getOrDefault(false)

    /** 当前能不能走指纹解锁（硬件 + 已录入）；不能就只用密码 */
    fun available(c: Context): Boolean = hasHardware(c) && hasEnrolled(c)

    /** 弹出系统指纹验证。回调都已切回主线程。 */
    fun authenticate(act: Activity, onOk: () -> Unit, onFail: () -> Unit) {
        val fake = overrideAuth
        if (fake != null) {
            fake(act, onOk, onFail)
            return
        }
        if (!available(act)) {
            onFail()
            return
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val prompt = android.hardware.biometrics.BiometricPrompt.Builder(act)
                    .setTitle("指纹解锁私密笔记")
                    .setSubtitle("把手指放在指纹传感器上；不想用指纹就在下方输入数字密码")
                    .setNegativeButton("用密码", act.mainExecutor) { _, _ -> runCatching { onFail() } }
                    .build()
                promptRef = prompt
                val signal = CancellationSignal()
                promptSignal = signal
                prompt.authenticate(
                    signal,
                    act.mainExecutor,
                    object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(
                            result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?
                        ) {
                            act.runOnUiThread { runCatching { onOk() } }
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            act.runOnUiThread { runCatching { onFail() } }
                        }
                    }
                )
            } else {
                @Suppress("DEPRECATION")
                val fm = act.getSystemService(Context.FINGERPRINT_SERVICE) as? FingerprintManager
                if (fm == null) {
                    onFail()
                    return
                }
                val signal = CancellationSignal()
                legacySignal = signal
                @Suppress("DEPRECATION")
                fm.authenticate(
                    null, signal, 0,
                    object : FingerprintManager.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: FingerprintManager.AuthenticationResult?) {
                            act.runOnUiThread { runCatching { onOk() } }
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            act.runOnUiThread { runCatching { onFail() } }
                        }
                    },
                    Handler(Looper.getMainLooper())
                )
            }
        }.onFailure { runCatching { onFail() } }
    }

    /** 关掉正在等待的指纹验证（解锁弹框被关掉时调用） */
    fun cancel() {
        runCatching {
            promptSignal?.cancel()
        }
        runCatching { legacySignal?.cancel() }
        promptRef = null
        promptSignal = null
        legacySignal = null
    }
}
