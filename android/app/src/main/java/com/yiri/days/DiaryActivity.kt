package com.yiri.days

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.fingerprint.FingerprintManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** 日记：进入需密码或指纹解锁，离开后自动重新锁定；数据只存本机 */
class DiaryActivity : AppCompatActivity() {

    private lateinit var store: DiaryStore
    private lateinit var topBar: LinearLayout
    private lateinit var content: FrameLayout
    private var unlocked = false
    private var pendingRelock = false
    private var authInProgress = false
    private var state = STATE_LOCK

    companion object {
        private const val STATE_SETUP = 0
        private const val STATE_LOCK = 1
        private const val STATE_LIST = 2
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun col(id: Int): Int = ContextCompat.getColor(this, id)

    private fun round(color: Int, radius: Float): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

    private fun accentBtn(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        gravity = Gravity.CENTER
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(0xFFFFFFFF.toInt())
        background = round(Prefs.accentColor(this@DiaryActivity), dp(12).toFloat())
        setPadding(dp(18), dp(10), dp(18), dp(10))
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun plainBtn(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        gravity = Gravity.CENTER
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Prefs.accentColor(this@DiaryActivity))
        setPadding(dp(18), dp(10), dp(18), dp(10))
        isClickable = true
        setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.applyNight(this)
        store = DiaryStore(this)
        window.statusBarColor = col(R.color.bg)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(R.color.bg))
            fitsSystemWindows = true
        }
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(8))
        }
        content = FrameLayout(this)
        root.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        showLockOrSetup()
    }

    override fun onResume() {
        super.onResume()
        if (pendingRelock) {
            pendingRelock = false
            showLockOrSetup()
        }
    }

    override fun onStop() {
        super.onStop()
        if (unlocked && !authInProgress) {
            unlocked = false
            pendingRelock = true
            DiaryCrypto.lock()
        }
    }

    override fun onDestroy() {
        runCatching { store.close() }
        super.onDestroy()
    }

    private fun setTop(title: String, addAction: (() -> Unit)? = null, onChangePw: (() -> Unit)? = null) {
        topBar.removeAllViews()
        val back = TextView(this).apply {
            text = "‹ 我的"
            textSize = 15f
            setTextColor(Prefs.accentColor(this@DiaryActivity))
            setPadding(0, dp(4), dp(12), dp(4))
            isClickable = true
            setOnClickListener { finish() }
        }
        topBar.addView(back)
        topBar.addView(TextView(this).apply {
            text = title
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(col(R.color.text))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (onChangePw != null) {
            topBar.addView(TextView(this).apply {
                text = "修改密码"
                textSize = 13.5f
                setTextColor(Prefs.accentColor(this@DiaryActivity))
                setPadding(dp(6), dp(5), dp(6), dp(5))
                isClickable = true
                setOnClickListener { onChangePw() }
            })
        }
        if (addAction != null) {
            topBar.addView(TextView(this).apply {
                text = "＋ 写日记"
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Prefs.accentColor(this@DiaryActivity))
                setPadding(dp(8), dp(5), dp(2), dp(5))
                isClickable = true
                setOnClickListener { addAction() }
            })
        }
    }

    private fun afterUnlock() {
        DiaryCrypto.remember(this)
        val moved = runCatching { store.migrateLegacy() }.getOrDefault(0)
        if (moved > 0) SyncRouter.request(this, Store.of(this))
        showList()
    }

    private fun afterBiometric() {
        // 指纹解锁：从本机安全存储恢复日记密钥；没有则退回密码解锁
        if (!DiaryCrypto.restoreKey(this)) {
            unlocked = false
            Toast.makeText(this, "请用新密码解锁", Toast.LENGTH_SHORT).show()
            showLock()
            return
        }
        afterUnlock()
    }

    private fun showLockOrSetup() {
        content.removeAllViews()
        if (!DiaryLock.isSetUp(this)) {
            state = STATE_SETUP
            showSetup()
        } else {
            state = STATE_LOCK
            showLock()
        }
    }

    private fun showSetup() {
        setTop("日记")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(70), dp(28), 0)
        }
        box.addView(TextView(this).apply {
            text = "设置日记密码"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(col(R.color.text))
        })
        fun pwEdit(hint: String) = EditText(this).apply {
            this.hint = hint
            textSize = 16f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.textDim))
        }
        val e1 = pwEdit("密码（至少 4 位）")
        val e2 = pwEdit("确认密码")
        box.addView(e1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22) })
        box.addView(e2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        box.addView(accentBtn("完成") {
            val p1 = e1.text.toString()
            val p2 = e2.text.toString()
            when {
                p1.length < 4 -> Toast.makeText(this, "密码至少 4 位", Toast.LENGTH_SHORT).show()
                p1 != p2 -> Toast.makeText(this, "两次密码不一致", Toast.LENGTH_SHORT).show()
                else -> {
                    DiaryLock.setPassword(this, p1)
                    DiaryCrypto.unlock(p1)
                    unlocked = true
                    afterUnlock()
                }
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        content.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun showLock() {
        setTop("日记")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(70), dp(28), 0)
        }
        box.addView(TextView(this).apply {
            text = "日记已锁定"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(col(R.color.text))
        })
        val et = EditText(this).apply {
            hint = "密码"
            textSize = 16f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.textDim))
        }
        box.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22) })
        box.addView(accentBtn("解锁") {
            val pw = et.text.toString()
            if (DiaryLock.verify(this, pw)) {
                DiaryCrypto.unlock(pw)
                unlocked = true
                afterUnlock()
            } else {
                Toast.makeText(this, "密码错误", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        if (hasFingerprint() && DiaryCrypto.canRestoreKey(this)) {
            box.addView(plainBtn("指纹解锁") { startFingerprint() })
            content.postDelayed({ if (!unlocked && state == STATE_LOCK) startFingerprint() }, 300)
        }
        content.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun showList() {
        state = STATE_LIST
        unlocked = true
        setTop("日记", { openEditor(null) }, { showChangePassword() })
        content.removeAllViews()
        val list = store.list()
        if (list.isEmpty()) {
            content.addView(TextView(this).apply {
                text = "还没有日记"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(col(R.color.textDim))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            return
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(24))
        }
        for (e in list) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@DiaryActivity, R.drawable.bg_card)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                isClickable = true
                setOnClickListener { openEditor(e) }
            }
            if (!e.readable) {
                card.addView(TextView(this).apply {
                    text = "无法解密"
                    textSize = 14f
                    setTextColor(col(R.color.textDim))
                })
            }
            if (e.title.isNotBlank()) {
                card.addView(TextView(this).apply {
                    text = e.title
                    textSize = 16f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(col(R.color.text))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            card.addView(TextView(this).apply {
                text = T.fmtDateOnly(e.createdMs) + " " + T.fmtTime(e.createdMs)
                textSize = 11.5f
                setTextColor(col(R.color.textDim))
                setPadding(0, dp(2), 0, dp(4))
            })
            if (e.content.isNotBlank()) {
                card.addView(TextView(this).apply {
                    text = e.content
                    textSize = 14f
                    setTextColor(col(R.color.text))
                    maxLines = 6
                    ellipsize = TextUtils.TruncateAt.END
                    setLineSpacing(0f, 1.2f)
                })
            }
            box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        }
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        sv.addView(box)
        content.addView(sv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun openEditor(entry: DiaryEntry?) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val titleEt = EditText(this).apply {
            hint = "标题"
            textSize = 16f
            setSingleLine(true)
            setText(entry?.title ?: "")
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.textDim))
        }
        val bodyEt = EditText(this).apply {
            hint = "正文"
            textSize = 15f
            minLines = 6
            maxLines = 12
            gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(entry?.content ?: "")
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.textDim))
        }
        box.addView(titleEt)
        box.addView(bodyEt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        val builder = AlertDialog.Builder(this)
            .setTitle(if (entry == null) "写日记" else "编辑日记")
            .setView(box)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
        if (entry != null) builder.setNeutralButton("删除", null)
        val dlg = builder.create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val t = titleEt.text.toString().trim()
            val c = bodyEt.text.toString().trim()
            if (t.isEmpty() && c.isEmpty()) {
                Toast.makeText(this, "内容为空", Toast.LENGTH_SHORT).show()
            } else {
                if (entry == null) store.add(t, c) else store.update(entry.id, t, c)
                SyncRouter.request(this, Store.of(this))
                dlg.dismiss()
                showList()
            }
        }
        if (entry != null) {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("删除这篇日记？")
                    .setPositiveButton("删除") { _, _ ->
                        store.delete(entry.id)
                        SyncRouter.request(this, Store.of(this))
                        dlg.dismiss()
                        showList()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }

    private fun showChangePassword() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun pwEdit(hint: String) = EditText(this).apply {
            this.hint = hint
            textSize = 15f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.textDim))
        }
        val oldEt = pwEdit("原密码")
        val newEt = pwEdit("新密码（至少 4 位）")
        val reEt = pwEdit("确认新密码")
        box.addView(oldEt)
        box.addView(newEt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        box.addView(reEt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        val dlg = AlertDialog.Builder(this)
            .setTitle("修改密码")
            .setView(box)
            .setPositiveButton("确定", null)
            .setNegativeButton("取消", null)
            .create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val oldPw = oldEt.text.toString()
            val newPw = newEt.text.toString()
            val rePw = reEt.text.toString()
            when {
                newPw.length < 4 -> Toast.makeText(this, "密码至少 4 位", Toast.LENGTH_SHORT).show()
                newPw != rePw -> Toast.makeText(this, "两次密码不一致", Toast.LENGTH_SHORT).show()
                newPw == oldPw -> Toast.makeText(this, "新密码不能与原密码相同", Toast.LENGTH_SHORT).show()
                !DiaryLock.verify(this, oldPw) -> Toast.makeText(this, "原密码错误", Toast.LENGTH_SHORT).show()
                store.changePassword(oldPw, newPw) -> {
                    DiaryCrypto.unlock(newPw)
                    DiaryCrypto.remember(this)
                    SyncRouter.request(this, Store.of(this))
                    Toast.makeText(this, "密码已修改", Toast.LENGTH_SHORT).show()
                    dlg.dismiss()
                    showList()
                }
                else -> Toast.makeText(this, "修改失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun hasFingerprint(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val km = getSystemService(android.app.KeyguardManager::class.java)
                km?.isDeviceSecure == true &&
                    packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
            } else {
                @Suppress("DEPRECATION")
                val fm = getSystemService(FingerprintManager::class.java)
                @Suppress("DEPRECATION")
                fm?.isHardwareDetected == true && fm.hasEnrolledFingerprints()
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun startFingerprint() {
        if (authInProgress || unlocked) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                authInProgress = true
                @Suppress("DEPRECATION")
                val prompt = android.hardware.biometrics.BiometricPrompt.Builder(this)
                    .setTitle("指纹解锁")
                    .setNegativeButton("使用密码", mainExecutor) { _, _ -> }
                    .build()
                prompt.authenticate(
                    android.os.CancellationSignal(),
                    mainExecutor,
                    object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) {
                            authInProgress = false
                            unlocked = true
                            afterBiometric()
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            authInProgress = false
                        }

                        override fun onAuthenticationFailed() {}
                    }
                )
            }.onFailure { authInProgress = false }
        } else {
            legacyFingerprint()
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun legacyFingerprint() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return
        runCatching {
            val fm = getSystemService(FingerprintManager::class.java) ?: return
            if (checkSelfPermission(Manifest.permission.USE_FINGERPRINT) != PackageManager.PERMISSION_GRANTED) return
            authInProgress = true
            fm.authenticate(null, null, 0, object : FingerprintManager.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: FingerprintManager.AuthenticationResult?) {
                    authInProgress = false
                    unlocked = true
                    afterBiometric()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    authInProgress = false
                }

                override fun onAuthenticationFailed() {}
            }, null)
        }.onFailure { authInProgress = false }
    }
}
