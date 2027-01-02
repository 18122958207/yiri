package com.yiri.days

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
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
import android.widget.ImageView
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
    private var pickingImages = false
    private val composeImages = ArrayList<String>()
    private var composeOriginalImages: List<String> = emptyList()
    private var composeGrid: LinearLayout? = null

    companion object {
        private const val STATE_SETUP = 0
        private const val STATE_LOCK = 1
        private const val STATE_LIST = 2
        private const val STATE_COMPOSE = 3
        private const val REQ_PICK_IMAGES = 1001
        private const val MAX_IMAGES = 9
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun col(id: Int): Int = ThemeKit.color(this, id)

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
        Prefs.applyNight(this)
        ThemeKit.applyApp(this)
        super.onCreate(savedInstanceState)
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
        if (unlocked && !authInProgress && !pickingImages) {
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
        setTop("日记", { openCompose(null) }, { showChangePassword() })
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
        val accent = Prefs.accentColor(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(14), dp(24))
        }
        for (e in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            // 左侧：日期 + 时间
            val date = T.dateOf(e.createdMs)
            val dateCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
                setPadding(0, dp(2), dp(8), 0)
            }
            dateCol.addView(TextView(this).apply {
                text = String.format(java.util.Locale.US, "%02d-%02d", date.monthValue, date.dayOfMonth)
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(col(R.color.textDim))
            })
            dateCol.addView(TextView(this).apply {
                text = T.fmtTime(e.createdMs)
                textSize = 11f
                setTextColor(col(R.color.textDim))
                setPadding(0, dp(1), 0, 0)
            })
            row.addView(dateCol, LinearLayout.LayoutParams(dp(50), ViewGroup.LayoutParams.WRAP_CONTENT))

            // 中间：时间轴线 + 圆点
            val axis = FrameLayout(this)
            axis.addView(View(this).apply {
                setBackgroundColor(col(R.color.line))
            }, FrameLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
            axis.addView(View(this).apply {
                background = round(accent, 100f)
            }, FrameLayout.LayoutParams(dp(9), dp(9), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(4)
            })
            row.addView(axis, LinearLayout.LayoutParams(dp(20), ViewGroup.LayoutParams.MATCH_PARENT))

            // 右侧：日记内容卡片
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@DiaryActivity, R.drawable.bg_card)
                setPadding(dp(13), dp(11), dp(13), dp(11))
                isClickable = true
                setOnClickListener { openCompose(e) }
            }
            if (!e.readable) {
                card.addView(TextView(this).apply {
                    text = "无法解密"
                    textSize = 14f
                    setTextColor(col(R.color.textDim))
                })
            } else {
                if (e.title.isNotBlank()) {
                    card.addView(TextView(this).apply {
                        text = e.title
                        textSize = 15.5f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(col(R.color.text))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
                if (e.content.isNotBlank()) {
                    card.addView(TextView(this).apply {
                        text = e.content
                        textSize = 14.5f
                        setTextColor(col(R.color.text))
                        maxLines = 5
                        ellipsize = TextUtils.TruncateAt.END
                        setLineSpacing(0f, 1.25f)
                        setPadding(0, if (e.title.isNotBlank()) dp(4) else 0, 0, 0)
                    })
                }
                if (e.images.isNotEmpty()) addThumbGrid(card, e.images)
            }
            row.addView(card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            })
        }
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        sv.addView(box)
        content.addView(sv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** 发表页：类似朋友圈，顶部「取消 / 发表」，大块文字输入，标题可选 */
    internal fun openCompose(entry: DiaryEntry?) {
        state = STATE_COMPOSE
        unlocked = true
        composeImages.clear()
        composeImages.addAll(entry?.images ?: emptyList())
        composeOriginalImages = entry?.images ?: emptyList()
        val titleEt = EditText(this).apply {
            hint = "标题（可选）"
            textSize = 18f
            setSingleLine(true)
            background = null
            setPadding(0, 0, 0, 0)
            setText(entry?.title ?: "")
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.textDim))
            setTypeface(typeface, Typeface.BOLD)
        }
        val bodyEt = EditText(this).apply {
            hint = "这一刻的想法…"
            textSize = 16f
            minLines = 8
            maxLines = 30
            gravity = Gravity.TOP
            background = null
            setPadding(0, 0, 0, 0)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(entry?.content ?: "")
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.textDim))
            setLineSpacing(0f, 1.35f)
        }
        fun publish() {
            val t = titleEt.text.toString().trim()
            val c = bodyEt.text.toString().trim()
            if (t.isEmpty() && c.isEmpty() && composeImages.isEmpty()) {
                Toast.makeText(this, "写点什么吧", Toast.LENGTH_SHORT).show()
                return
            }
            val imgs = composeImages.toList()
            val saved = if (entry == null) store.add(t, c, imgs) > 0 else store.update(entry.id, t, c, imgs)
            if (!saved) {
                Toast.makeText(this, "保存失败", Toast.LENGTH_SHORT).show()
                return
            }
            composeImages.clear()
            composeGrid = null
            SyncRouter.request(this, Store.of(this))
            showList()
        }
        topBar.removeAllViews()
        topBar.addView(TextView(this).apply {
            text = "取消"
            textSize = 15f
            setTextColor(col(R.color.textDim))
            setPadding(dp(2), dp(6), dp(14), dp(6))
            isClickable = true
            setOnClickListener { cancelCompose() }
        })
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        topBar.addView(TextView(this).apply {
            text = "发表"
            textSize = 14f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFFFFFFFF.toInt())
            background = round(Prefs.accentColor(this@DiaryActivity), dp(8).toFloat())
            setPadding(dp(16), dp(6), dp(16), dp(6))
            isClickable = true
            setOnClickListener { publish() }
        })
        content.removeAllViews()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(24))
        }
        box.addView(titleEt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(bodyEt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(14)
        })
        composeGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(composeGrid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        renderComposeGrid()
        if (entry != null) {
            val foot = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(20), 0, 0)
            }
            foot.addView(TextView(this).apply {
                text = T.fmtDateOnly(entry.createdMs) + " " + T.fmtTime(entry.createdMs)
                textSize = 12f
                setTextColor(col(R.color.textDim))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            foot.addView(TextView(this).apply {
                text = "删除"
                textSize = 13.5f
                setTextColor(col(R.color.warn))
                setPadding(dp(8), dp(4), dp(2), dp(4))
                isClickable = true
                setOnClickListener {
                    AlertDialog.Builder(this@DiaryActivity)
                        .setTitle("删除这篇日记？")
                        .setPositiveButton("删除") { _, _ ->
                            store.delete(entry.id)
                            SyncRouter.request(this@DiaryActivity, Store.of(this@DiaryActivity))
                            showList()
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            })
            box.addView(foot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        sv.addView(box)
        content.addView(sv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun cancelCompose() {
        val newOnes = composeImages.filter { it !in composeOriginalImages }
        if (newOnes.isNotEmpty()) store.discardMedia(newOnes)
        composeImages.clear()
        composeGrid = null
        showList()
    }

    private fun pickImages() {
        val remain = MAX_IMAGES - composeImages.size
        if (remain <= 0) {
            Toast.makeText(this, "最多 $MAX_IMAGES 张图片", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        pickingImages = true
        runCatching { startActivityForResult(Intent.createChooser(intent, "选择图片"), REQ_PICK_IMAGES) }
            .onFailure {
                pickingImages = false
                Toast.makeText(this, "无法打开相册", Toast.LENGTH_SHORT).show()
            }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK_IMAGES) return
        pickingImages = false
        if (resultCode != Activity.RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) runCatching { clip.getItemAt(i).uri?.let { uris.add(it) } }
        } else {
            data.data?.let { uris.add(it) }
        }
        var left = MAX_IMAGES - composeImages.size
        for (u in uris) {
            if (left <= 0) break
            val id = store.saveImage(u)
            if (id != null) {
                composeImages.add(id)
                left--
            }
        }
        if (composeImages.size >= MAX_IMAGES) Toast.makeText(this, "最多 $MAX_IMAGES 张图片", Toast.LENGTH_SHORT).show()
        renderComposeGrid()
    }

    private fun renderComposeGrid() {
        val grid = composeGrid ?: return
        grid.removeAllViews()
        val tile = ((resources.displayMetrics.widthPixels - dp(18 + 18 + 8 + 8)) / 3).coerceAtLeast(dp(72))
        val cells = ArrayList<String>(composeImages)
        if (cells.size < MAX_IMAGES) cells.add("")
        var row: LinearLayout? = null
        for ((idx, uuid) in cells.withIndex()) {
            if (idx % 3 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val cell = FrameLayout(this)
            if (uuid.isEmpty()) {
                val add = TextView(this).apply {
                    text = "＋"
                    textSize = 28f
                    gravity = Gravity.CENTER
                    setTextColor(col(R.color.textDim))
                    background = round(col(R.color.panel), dp(8).toFloat())
                    isClickable = true
                    setOnClickListener { pickImages() }
                }
                cell.addView(add, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            } else {
                val bmp = runCatching { store.decryptMedia(uuid)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
                if (bmp != null) {
                    val iv = ImageView(this).apply {
                        setImageBitmap(bmp)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                    }
                    cell.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                } else {
                    val ph = TextView(this).apply {
                        text = "图片"
                        textSize = 12f
                        gravity = Gravity.CENTER
                        setTextColor(col(R.color.textDim))
                        background = round(col(R.color.panel), dp(8).toFloat())
                    }
                    cell.addView(ph, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
                val x = TextView(this).apply {
                    text = "×"
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setTextColor(0xFFFFFFFF.toInt())
                    background = round(0x99000000.toInt(), 40f)
                    isClickable = true
                    setOnClickListener {
                        composeImages.remove(uuid)
                        if (uuid !in composeOriginalImages) store.discardMedia(listOf(uuid))
                        renderComposeGrid()
                    }
                }
                cell.addView(x, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.END))
            }
            val lp = LinearLayout.LayoutParams(tile, tile)
            lp.rightMargin = dp(8)
            row!!.addView(cell, lp)
        }
    }

    private fun addThumbGrid(card: LinearLayout, images: List<String>) {
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val tile = dp(66)
        var row: LinearLayout? = null
        val show = images.take(MAX_IMAGES)
        for ((idx, uuid) in show.withIndex()) {
            if (idx % 3 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val cell = FrameLayout(this)
            val bmp = runCatching { store.decryptMedia(uuid)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
            if (bmp != null) {
                val iv = ImageView(this).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    isClickable = true
                    setOnClickListener { showImagePreview(uuid) }
                }
                cell.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            } else {
                val ph = TextView(this).apply {
                    text = "图片"
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTextColor(col(R.color.textDim))
                    background = round(col(R.color.panel), dp(6).toFloat())
                }
                cell.addView(ph, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            val lp = LinearLayout.LayoutParams(tile, tile)
            lp.rightMargin = dp(6)
            lp.bottomMargin = dp(6)
            row!!.addView(cell, lp)
        }
        card.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun showImagePreview(uuid: String) {
        val bmp = runCatching { store.decryptMedia(uuid)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
        if (bmp == null) {
            Toast.makeText(this, "图片还未同步", Toast.LENGTH_SHORT).show()
            return
        }
        val iv = ImageView(this).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        AlertDialog.Builder(this)
            .setView(iv)
            .setPositiveButton("关闭", null)
            .show()
    }

    /** 测试用：跳过锁屏直接进列表 */
    internal fun previewUnlockedForTest() {
        unlocked = true
        afterUnlock()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (state == STATE_COMPOSE) {
            cancelCompose()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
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
