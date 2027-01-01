package com.yiri.days

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Point
import android.graphics.drawable.ColorDrawable
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.text.TextUtils
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

/**
 * 笔记里的图片查看器：双击放大到 2.5 倍（按点的位置为中心），再双击还原；
 * 放大后可以单指拖动、双指捏合缩放；单击关闭。
 */
internal class ZoomImageView(
    ctx: Context,
    private val bmp: Bitmap,
    private val onSingleTap: () -> Unit,
    private val onLongPress: (() -> Unit)? = null
) : android.view.View(ctx) {

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()

    /** 当前缩放（相对屏幕像素）与平移 */
    private var s = 1f
    private var tx = 0f
    private var ty = 0f
    private var fitS = 1f
    private var anim: ValueAnimator? = null
    private var scaleStartS = 1f

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            anim?.cancel()
            scaleStartS = s
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val target = (scaleStartS * detector.scaleFactor).coerceIn(fitS, fitS * 10f)
            val fx = detector.focusX
            val fy = detector.focusY
            val r = target / s
            s = target
            tx = fx - (fx - tx) * r
            ty = fy - (fy - ty) * r
            clamp()
            invalidate()
            return true
        }
    })

    private val gesture = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onSingleTap()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            onLongPress?.invoke()
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            toggleZoom(e.x, e.y)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (s <= fitS * 1.01f) return false
            tx -= distanceX
            ty -= distanceY
            clamp()
            invalidate()
            return true
        }
    })

    init {
        setBackgroundColor(Color.BLACK)
    }

    /** 双击：未放大时以点的位置为中心放大到 2.5 倍，已放大则还原到适配屏幕 */
    internal fun toggleZoom(px: Float, py: Float) {
        if (width <= 0 || height <= 0) return
        if (s > fitS * 1.15f) {
            animateTo(fitS, (width - bmp.width * fitS) / 2f, (height - bmp.height * fitS) / 2f)
        } else {
            val target = fitS * 2.5f
            val r = target / s
            var ntx = px - (px - tx) * r
            var nty = py - (py - ty) * r
            // 边界夹紧（目标缩放下的范围）
            val minX = minOf(0f, width - bmp.width * target)
            val minY = minOf(0f, height - bmp.height * target)
            ntx = ntx.coerceIn(minX, 0f)
            nty = nty.coerceIn(minY, 0f)
            if (bmp.width * target <= width) ntx = (width - bmp.width * target) / 2f
            if (bmp.height * target <= height) nty = (height - bmp.height * target) / 2f
            animateTo(target, ntx, nty)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) fit()
    }

    private fun fit() {
        anim?.cancel()
        fitS = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height).coerceAtLeast(0.0001f)
        s = fitS
        tx = (width - bmp.width * s) / 2f
        ty = (height - bmp.height * s) / 2f
        invalidate()
    }

    private fun clamp() {
        if (bmp.width * s <= width) tx = (width - bmp.width * s) / 2f
        else tx = tx.coerceIn(width - bmp.width * s, 0f)
        if (bmp.height * s <= height) ty = (height - bmp.height * s) / 2f
        else ty = ty.coerceIn(height - bmp.height * s, 0f)
    }

    private fun animateTo(targetS: Float, targetX: Float, targetY: Float) {
        anim?.cancel()
        val s0 = s; val x0 = tx; val y0 = ty
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                s = s0 + (targetS - s0) * f
                tx = x0 + (targetX - x0) * f
                ty = y0 + (targetY - y0) * f
                invalidate()
            }
            start()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // 双指时先交给缩放手势，避免被单击判定吃掉
        scaleDetector.onTouchEvent(event)
        if (event.pointerCount > 1) {
            gesture.onTouchEvent(event)
            invalidate()
            return true
        }
        gesture.onTouchEvent(event)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        matrix.setScale(s, s)
        matrix.postTranslate(tx, ty)
        canvas.drawBitmap(bmp, matrix, paint)
    }

    override fun onDetachedFromWindow() {
        anim?.cancel()
        super.onDetachedFromWindow()
    }
}

// ---------------- PDF 阅读器 ----------------

internal fun isPdfFile(name: String, mime: String): Boolean =
    mime.equals("application/pdf", ignoreCase = true) || name.lowercase().endsWith(".pdf")

private class PdfDoc(val file: File) {
    val pfd: ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    val renderer: PdfRenderer = PdfRenderer(pfd)
    val count: Int = renderer.pageCount
    val lock = Any()

    fun render(index: Int, targetWidth: Int): Bitmap? {
        synchronized(lock) {
            if (index < 0 || index >= count) return null
            var page: PdfRenderer.Page? = null
            try {
                page = renderer.openPage(index)
                val scale = targetWidth.toFloat() / page.width
                val w = targetWidth.coerceAtLeast(1)
                val h = (page.height * scale).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return bmp
            } catch (e: Exception) {
                return null
            } finally {
                runCatching { page?.close() }
            }
        }
    }

    fun close() {
        runCatching { renderer.close() }
        runCatching { pfd.close() }
    }
}

/**
 * 内置 PDF 阅读器：全屏深色界面，按页竖向滚动；页面按屏幕宽度渲染并缓存，
 * 顶部显示「第 x / N 页」，右上角关闭。
 */
internal fun MainActivity.showPdfNote(f: File, name: String, mime: String = "application/pdf") {
    val doc = try {
        PdfDoc(f)
    } catch (e: Exception) {
        Toast.makeText(this, "这个 PDF 打不开（文件可能损坏或加密）", Toast.LENGTH_LONG).show()
        return
    }
    if (doc.count <= 0) {
        doc.close()
        Toast.makeText(this, "这个 PDF 没有页面", Toast.LENGTH_SHORT).show()
        return
    }

    val barH = p(48)
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.parseColor("#17181C"))
        setPadding(0, statusBarHeight(), 0, 0)
    }

    // 顶部栏：文件名 + 页码 + 关闭
    val top = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Color.parseColor("#17181C"))
        setPadding(p(14), 0, p(6), 0)
    }
    top.addView(TextView(this).apply {
        text = name
        textSize = 13f
        setTextColor(Color.WHITE)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val indicator = TextView(this).apply {
        text = "第 1 / ${doc.count} 页"
        textSize = 11.5f
        setTextColor(Color.parseColor("#B8BCC6"))
        setPadding(p(8), 0, p(8), 0)
    }
    top.addView(indicator, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    top.addView(TextView(this).apply {
        text = "⋯"
        textSize = 15f
        setTextColor(Color.WHITE)
        setPadding(p(12), p(10), p(12), p(10))
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    top.addView(TextView(this).apply {
        text = "关闭"
        textSize = 13f
        setTextColor(Color.WHITE)
        setPadding(p(14), p(10), p(14), p(10))
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, barH))

    val rv = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(this@showPdfNote)
        setBackgroundColor(Color.parseColor("#17181C"))
        itemAnimator = null
        overScrollMode = android.view.View.OVER_SCROLL_NEVER
    }
    root.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

    val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
    val pageW = (screenW - p(16)).coerceAtLeast(p(120))
    val adapter = PdfAdapter(doc, pageW, p(10))
    rv.adapter = adapter
    rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            val pos = (rv.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition() ?: 0
            indicator.text = "第 ${(pos + 1).coerceIn(1, doc.count)} / ${doc.count} 页"
        }
    })

    val dlg = Dialog(this)
    dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    dlg.setContentView(root)
    dlg.setCanceledOnTouchOutside(false)
    // 顶栏右侧：「⋯」更多方式打开、「关闭」
    val moreBtn = top.getChildAt(2) as TextView
    val closeBtn = top.getChildAt(3) as TextView
    closeBtn.setOnClickListener { dlg.dismiss() }
    val moreMenu = {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(arrayOf("用其他应用打开", "取消")) { _, which ->
                if (which == 0) openNoteExternally(f, mime.ifBlank { "application/pdf" })
            }
            .show()
    }
    moreBtn.setOnClickListener { moreMenu() }
    moreBtn.setOnLongClickListener { moreMenu(); true }
    dlg.window?.let { w ->
        w.setBackgroundDrawable(ColorDrawable(Color.parseColor("#17181C")))
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    dlg.setOnDismissListener { adapter.release() }
    dlg.show()
}

private class PdfAdapter(
    private val doc: PdfDoc,
    private val pageW: Int,
    private val gap: Int
) : RecyclerView.Adapter<PdfAdapter.VH>() {

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val cache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt().coerceAtLeast(8 * 1024)) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount / 1024
    }
    @Volatile
    private var cancelled = false

    class VH(val iv: ImageView, val box: FrameLayout) : RecyclerView.ViewHolder(box)

    override fun getItemCount(): Int = doc.count

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val box = FrameLayout(ctx).apply {
            setBackgroundColor(Color.parseColor("#17181C"))
            setPadding(0, gap / 2, 0, gap / 2)
        }
        val iv = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
        }
        box.addView(iv, FrameLayout.LayoutParams(pageW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        // 未渲染前先按 A4 比例占位，滚动条长度不会乱跳
        iv.layoutParams = (iv.layoutParams as FrameLayout.LayoutParams).apply { height = (pageW * 1.414f).toInt() }
        return VH(iv, box)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.iv.tag = position
        val cached = cache.get(position)
        if (cached != null && !cached.isRecycled) {
            holder.iv.setImageBitmap(cached)
            holder.iv.layoutParams = holder.iv.layoutParams.apply { height = cached.height }
            return
        }
        holder.iv.setImageDrawable(null)
        val reqW = pageW
        io.execute {
            if (cancelled) return@execute
            val bmp = doc.render(position, reqW)
            if (bmp != null) cache.put(position, bmp)
            main.post {
                if (cancelled || bmp == null) return@post
                if ((holder.iv.tag as? Int) == position) {
                    holder.iv.setImageBitmap(bmp)
                    holder.iv.layoutParams = holder.iv.layoutParams.apply { height = bmp.height }
                }
            }
        }
    }

    override fun onViewRecycled(holder: VH) {
        holder.iv.tag = -1
        holder.iv.setImageDrawable(null)
        super.onViewRecycled(holder)
    }

    fun release() {
        cancelled = true
        cache.evictAll()
        io.execute {
            runCatching { doc.close() }
        }
        io.shutdown()
    }
}

/** 仅调试包自动化用：记录最近一次打开的图片缩放视图，方便脚本触发双击验证 */
@Volatile
internal var debugLastZoomView: ZoomImageView? = null
