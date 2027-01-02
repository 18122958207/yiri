package com.yiri.days.control

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat

/** 配色：白底、墨色文字、一个绿色主色。 */
object C {
    private fun n(navy: Int, light: Int) = if (com.yiri.days.ThemeKit.isNavy()) navy else light
    val bg get() = n(Color.parseColor("#0A1020"), Color.parseColor("#F3F5FA"))
    val card get() = n(Color.parseColor("#111A2E"), Color.WHITE)
    val ink get() = n(Color.parseColor("#EAF0FF"), Color.parseColor("#161A33"))
    val muted get() = n(Color.parseColor("#8293B0"), Color.parseColor("#7A8095"))
    val line get() = n(Color.parseColor("#22304A"), Color.parseColor("#E8EBF3"))
    val green get() = n(Color.parseColor("#4CC9F0"), Color.parseColor("#12B886"))
    val greenDark get() = n(Color.parseColor("#7FDDF8"), Color.parseColor("#0B8F69"))
    val greenSoft get() = n(Color.parseColor("#173247"), Color.parseColor("#E4F7F0"))
    val onGreen get() = n(Color.parseColor("#07111F"), Color.WHITE)
    val amber get() = n(Color.parseColor("#FFB86B"), Color.parseColor("#E8A317"))
    val amberSoft get() = n(Color.parseColor("#2E2417"), Color.parseColor("#FDF3DD"))
    val red get() = n(Color.parseColor("#FF7B7B"), Color.parseColor("#DE3B3B"))
    val redSoft get() = n(Color.parseColor("#2A1822"), Color.parseColor("#FCEBEB"))
    val violet get() = n(Color.parseColor("#9AA6FF"), Color.parseColor("#6C63D9"))
    val violetSoft get() = n(Color.parseColor("#1E2947"), Color.parseColor("#EDEBFB"))
    val night get() = n(Color.parseColor("#0A1020"), Color.parseColor("#10132A"))
    val soft get() = n(Color.parseColor("#1B2940"), Color.parseColor("#EDF0F7"))
    val trackBg get() = n(Color.parseColor("#16223A"), Color.parseColor("#F1F4FA"))
    val meterBg get() = n(Color.parseColor("#22304A"), Color.parseColor("#EEF1F7"))
    val barDim get() = n(Color.parseColor("#2C3D58"), Color.parseColor("#DCE3F0"))
}

fun Context.dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()

/** 界面构件。所有页面都用它拼，不写 XML。 */
object V {

    fun round(color: Int, radius: Float, ctx: Context, stroke: Int? = null, strokeW: Float = 0f): GradientDrawable {
        val d = GradientDrawable()
        d.cornerRadius = ctx.dp(radius).toFloat()
        d.setColor(color)
        if (stroke != null) d.setStroke(ctx.dp(strokeW), stroke)
        return d
    }

    fun text(ctx: Context, s: CharSequence, size: Float, color: Int = C.ink, bold: Boolean = false): TextView {
        val t = TextView(ctx)
        t.text = s
        t.setTextSize(size)
        t.setTextColor(color)
        if (bold) t.typeface = Typeface.DEFAULT_BOLD
        t.setLineSpacing(ctx.dp(3f).toFloat(), 1f)
        return t
    }

    fun page(a: AppCompatActivity, paddingBottom: Float = 26f): LinearLayout {
        val scroll = ScrollView(a)
        scroll.setBackgroundColor(C.bg)
        scroll.isFillViewport = true
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        val col = LinearLayout(a)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(a.dp(18f), a.dp(16f), a.dp(18f), a.dp(paddingBottom))
        scroll.addView(col, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        a.setContentView(scroll)
        return col
    }

    fun card(ctx: Context, pad: Float = 18f): LinearLayout {
        val c = LinearLayout(ctx)
        c.orientation = LinearLayout.VERTICAL
        c.background = round(C.card, 20f, ctx, C.line, 1f)
        c.setPadding(ctx.dp(pad), ctx.dp(pad), ctx.dp(pad), ctx.dp(pad))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = ctx.dp(12f)
        c.layoutParams = lp
        return c
    }

    fun divider(ctx: Context): View {
        val v = View(ctx)
        v.setBackgroundColor(C.line)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(1f))
        lp.topMargin = ctx.dp(10f)
        lp.bottomMargin = ctx.dp(10f)
        v.layoutParams = lp
        return v
    }

    fun header(a: AppCompatActivity, title: String, sub: String? = null, back: (() -> Unit)? = null, action: View? = null): LinearLayout {
        val row = LinearLayout(a)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, a.dp(4f), 0, a.dp(12f))

        if (back != null) {
            val b = text(a, "←", 20f, C.ink)
            b.gravity = Gravity.CENTER
            b.setPadding(0, 0, a.dp(12f), 0)
            b.setOnClickListener { back() }
            row.addView(b)
        }
        val box = LinearLayout(a)
        box.orientation = LinearLayout.VERTICAL
        box.addView(text(a, title, 22f, C.ink, true))
        if (!sub.isNullOrEmpty()) {
            val s = text(a, sub, 12f, C.muted)
            s.setPadding(0, a.dp(4f), 0, 0)
            box.addView(s)
        }
        row.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (action != null) row.addView(action)
        return row
    }

    fun chip(a: AppCompatActivity, glyph: String, onClick: (() -> Unit)? = null): TextView {
        val t = text(a, glyph, 16f, C.ink)
        t.gravity = Gravity.CENTER
        t.background = round(C.card, 14f, a, C.line, 1f)
        t.layoutParams = LinearLayout.LayoutParams(a.dp(40f), a.dp(40f))
        if (onClick != null) t.setOnClickListener { onClick() }
        return t
    }

    fun section(ctx: Context, s: String): TextView {
        val t = text(ctx, s, 13f, C.muted, true)
        t.setPadding(ctx.dp(4f), ctx.dp(4f), 0, ctx.dp(8f))
        return t
    }

    fun row(ctx: Context, title: String, value: String? = null, sub: String? = null, onClick: (() -> Unit)? = null): LinearLayout {
        val r = LinearLayout(ctx)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPadding(0, ctx.dp(11f), 0, ctx.dp(11f))
        val texts = LinearLayout(ctx)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(text(ctx, title, 15f, C.ink))
        if (!sub.isNullOrEmpty()) {
            val s = text(ctx, sub, 11f, C.muted)
            s.setPadding(0, ctx.dp(3f), 0, 0)
            s.maxLines = 3
            s.ellipsize = TextUtils.TruncateAt.END
            texts.addView(s)
        }
        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (!value.isNullOrEmpty()) {
            val v = text(ctx, value, 14f, C.muted)
            v.setPadding(ctx.dp(8f), 0, 0, 0)
            r.addView(v)
        }
        if (onClick != null) {
            val arrow = text(ctx, "›", 18f, C.muted)
            arrow.setPadding(ctx.dp(8f), 0, 0, 0)
            r.addView(arrow)
            r.isClickable = true
            r.setOnClickListener { onClick() }
        }
        return r
    }

    fun switchRow(ctx: Context, title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val r = LinearLayout(ctx)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPadding(0, ctx.dp(6f), 0, ctx.dp(6f))
        val texts = LinearLayout(ctx)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(text(ctx, title, 15f, C.ink, true))
        if (!sub.isNullOrEmpty()) {
            val s = text(ctx, sub, 11f, C.muted)
            s.setPadding(0, ctx.dp(4f), 0, 0)
            s.maxLines = 3
            s.ellipsize = TextUtils.TruncateAt.END
            texts.addView(s)
        }
        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = SwitchCompat(ctx)
        sw.isChecked = checked
        sw.setOnCheckedChangeListener { _, on -> onChange(on) }
        r.addView(sw)
        return r
    }

    fun primary(ctx: Context, label: String): TextView {
        val b = text(ctx, label, 15f, C.onGreen, true)
        b.gravity = Gravity.CENTER
        b.background = round(C.green, 14f, ctx)
        b.setPadding(ctx.dp(16f), ctx.dp(13f), ctx.dp(16f), ctx.dp(13f))
        return b
    }

    fun ghost(ctx: Context, label: String): TextView {
        val b = text(ctx, label, 15f, C.ink, true)
        b.gravity = Gravity.CENTER
        b.background = round(C.soft, 14f, ctx)
        b.setPadding(ctx.dp(16f), ctx.dp(13f), ctx.dp(16f), ctx.dp(13f))
        return b
    }

    fun pill(ctx: Context, label: String, on: Boolean, onClick: () -> Unit): TextView {
        val t = text(ctx, label, 13f, if (on) C.onGreen else C.muted, on)
        t.gravity = Gravity.CENTER
        t.background = round(if (on) C.ink else C.soft, 12f, ctx)
        t.setPadding(0, ctx.dp(8f), 0, ctx.dp(8f))
        t.setOnClickListener { onClick() }
        return t
    }

    fun stat(ctx: Context, value: String, label: String): LinearLayout {
        val box = LinearLayout(ctx)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER
        val v = text(ctx, value, 17f, C.ink, true)
        v.gravity = Gravity.CENTER
        box.addView(v)
        val l = text(ctx, label, 11f, C.muted)
        l.gravity = Gravity.CENTER
        l.setPadding(0, ctx.dp(3f), 0, 0)
        box.addView(l)
        return box
    }

    fun toast(ctx: Context, msg: String) {
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    fun iconBadge(ctx: Context, glyph: String, tint: Int, size: Float = 34f): LinearLayout {
        val box = LinearLayout(ctx)
        box.gravity = Gravity.CENTER
        box.background = round(tint, 12f, ctx)
        val t = text(ctx, glyph, 15f, C.ink)
        t.gravity = Gravity.CENTER
        box.addView(t, LinearLayout.LayoutParams(ctx.dp(size), ctx.dp(size)))
        return box
    }
}

/** 环形进度：今日用量、倒计时都用它。 */
class Ring(ctx: Context) : View(ctx) {
    var progress: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }
    var accent: Int = C.green
        set(value) {
            field = value
            invalidate()
        }
    var centerText: String = ""
        set(value) {
            field = value
            invalidate()
        }
    var centerSub: String = ""
        set(value) {
            field = value
            invalidate()
        }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = C.meterBg
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.ink
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.muted
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val stroke = w * 0.075f
        bgPaint.strokeWidth = stroke
        arcPaint.strokeWidth = stroke
        arcPaint.color = accent
        val pad = stroke / 2 + w * 0.02f
        val rect = RectF(pad, pad, w - pad, h - pad)
        canvas.drawArc(rect, -90f, 360f, false, bgPaint)
        if (progress > 0f) canvas.drawArc(rect, -90f, 360f * progress, false, arcPaint)

        textPaint.textSize = w * 0.135f
        subPaint.textSize = w * 0.055f
        canvas.drawText(centerText, w / 2, h / 2 + w * 0.03f, textPaint)
        if (centerSub.isNotEmpty()) {
            canvas.drawText(centerSub, w / 2, h / 2 + w * 0.115f, subPaint)
        }
    }
}

/** 柱状图：按天的使用时长、24 小时时间线。 */
class Bars(ctx: Context) : View(ctx) {
    data class Bar(val label: String, val value: Long, val highlight: Boolean = false)

    private var data: List<Bar> = emptyList()
    var labelEvery: Int = 1

    fun set(list: List<Bar>) {
        data = list
        invalidate()
    }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.muted
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (data.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()
        val labelH = 34f
        val chartH = h - labelH
        val max = data.maxOf { it.value }.coerceAtLeast(60L)
        val slot = w / data.size
        val barW = (slot * 0.52f).coerceAtLeast(6f)
        labelPaint.textSize = 22f
        data.forEachIndexed { i, bar ->
            if (bar.value > 0) {
                val ratio = (bar.value.toFloat() / max).coerceIn(0.04f, 1f)
                val bh = chartH * ratio
                val left = i * slot + (slot - barW) / 2
                val top = chartH - bh
                barPaint.color = if (bar.highlight) C.green else C.barDim
                val rect = RectF(left, top, left + barW, chartH)
                canvas.drawRoundRect(rect, barW / 2.2f, barW / 2.2f, barPaint)
            }
            if (labelEvery > 0 && i % labelEvery == 0 && bar.label.isNotEmpty()) {
                canvas.drawText(bar.label, i * slot + slot / 2, h - 8f, labelPaint)
            }
        }
    }
}

/** 迷你进度条 */
fun Context.progressBar(value: Int, color: Int = C.green): android.widget.ProgressBar {
    val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
    bar.max = 100
    bar.progress = value.coerceIn(1, 100)
    bar.progressTintList = android.content.res.ColorStateList.valueOf(color)
    bar.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#EEF1F7"))
    return bar
}

/** 让卡片可点 */
fun LinearLayout.tap(action: () -> Unit) {
    isClickable = true
    setOnClickListener { action() }
}

/** 一列里的占位 */
fun ViewGroup.lpTop(marginTop: Float, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply { topMargin = context.dp(marginTop) }

/** FrameLayout 里铺满 */
fun FrameLayout.fill(v: View) {
    addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
}

/**
 * 使用时间轴：横轴 0–24 点，每个应用一条泳道，色块就是它被使用的时间区间。
 * labelWidth = 0 时只画一条泳道（用于应用列表里的迷你条）。
 */
class Timeline(ctx: Context) : View(ctx) {

    data class Row(val label: String, val color: Int, val spans: List<Pair<Long, Long>>)

    private var rows: List<Row> = emptyList()
    private var dayStart = 0L
    private var nowTs = 0L
    var labelWidth = 78f
    var laneHeight = 30f
    var showRuler = true

    fun set(list: List<Row>, dayStart: Long, now: Long) {
        rows = list
        this.dayStart = dayStart
        this.nowTs = now
        invalidate()
    }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.muted
        textSize = 22f
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.line
        strokeWidth = 1.5f
    }
    private val nowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.green
        strokeWidth = 2.5f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val left = context.dp(labelWidth).toFloat()
        val rulerH = if (showRuler) 26f else 4f
        val chartW = (w - left).coerceAtLeast(10f)
        val laneH = context.dp(laneHeight).toFloat()
        val barH = (laneH * 0.52f).coerceAtLeast(8f)
        val top = rulerH + 4f

        // 每 6 小时一条竖线 + 刻度
        for (hr in 0..24 step 3) {
            val x = left + chartW * hr / 24f
            canvas.drawLine(x, rulerH, x, h, linePaint)
            if (showRuler) {
                val label = hr.toString()
                val tw = textPaint.measureText(label)
                val lx = (x - tw / 2).coerceIn(left, w - tw)
                canvas.drawText(label, lx, rulerH - 8f, textPaint)
            }
        }

        // 当前时刻
        if (nowTs > dayStart) {
            val ratio = ((nowTs - dayStart).toFloat() / ScTime.DAY).coerceIn(0f, 1f)
            val x = left + chartW * ratio
            canvas.drawLine(x, rulerH, x, h, nowPaint)
        }

        rows.forEachIndexed { i, row ->
            val centerY = top + laneH * i + laneH / 2
            if (labelWidth > 0) {
                textPaint.color = C.ink
                textPaint.textSize = 22f
                val name = if (row.label.length > 6) row.label.substring(0, 6) else row.label
                canvas.drawText(name, 0f, centerY + 8f, textPaint)
                textPaint.color = C.muted
                textPaint.textSize = 22f
            }
            // 泳道底
            barPaint.color = C.trackBg
            val bgTop = centerY - barH / 2
            canvas.drawRoundRect(RectF(left, bgTop, left + chartW, bgTop + barH), barH / 2, barH / 2, barPaint)

            barPaint.color = row.color
            row.spans.forEach { (s, e) ->
                val x1 = left + chartW * (((s - dayStart).toFloat() / ScTime.DAY).coerceIn(0f, 1f))
                val x2 = left + chartW * (((e - dayStart).toFloat() / ScTime.DAY).coerceIn(0f, 1f))
                val r = RectF(x1, bgTop, (x2.coerceAtLeast(x1 + 3f)), bgTop + barH)
                canvas.drawRoundRect(r, barH / 2, barH / 2, barPaint)
            }
        }
    }

    /** 根据行数与是否显示刻度算一个合适的高度 */
    fun desiredHeight(count: Int): Int =
        context.dp((if (showRuler) 30f else 8f) + laneHeight * count + 8f)
}
