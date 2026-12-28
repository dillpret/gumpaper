package app.gumpaper.app.guide

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.bag.MakeIcon
import app.gumpaper.app.bag.ToolArt
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * The help guide (SCOPE-12, WU-34): a folded leaflet lying over whatever was open, with a tab for
 * each thing it explains, like the dividers in the bag. It covers the screen and changes nothing
 * under it, so closing it is back where it was opened. Everything in it is in the app itself.
 */
class GuideView(context: Context, private val art: ToolArt, start: String, private val onClose: () -> Unit) : FrameLayout(context) {
    private val pictures = GuidePictures(context, Ui.palette.dark)
    private val tabs = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
    private val tabScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(tabs) }
    private val title = Ui.title(context, "", 24f).apply { gravity = Gravity.START; isAccessibilityHeading = true }
    private val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context).apply { isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(24f)); clipToPadding = false; addView(body) }

    /** The page shown, by its [GuidePages.Page.key]. */
    var page: String = GuidePages.all.firstOrNull { it.key == start }?.key ?: GuidePages.all.first().key
        private set
    private var laidFor = 0
    /** How many times a page has been laid out: pictures still on their way for an earlier one are dropped. */
    @Volatile private var turned = 0
    private val loader = Executors.newSingleThreadExecutor { Thread(it, "guide-pictures") }

    init {
        isClickable = true // nothing under the leaflet is touched
        setBackgroundColor(SHADE)
        elevation = Ui.dp(context, 46f)
        val paper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 18f); setColor(Ui.CARD) }
            elevation = Ui.dp(context, 10f); Ui.warmShadow(this)
            isClickable = true
            val p = dp(24f)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipToPadding = false
                setPadding(p, dp(14f), dp(14f), dp(6f))
                addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(12f) })
                addView(Ui.closePill(context) { onClose() })
            })
            scroll.setPadding(p, 0, p, p)
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val leaflet = object : LinearLayout(context) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(MeasureSpec.makeMeasureSpec(min(MeasureSpec.getSize(w), dp(MAX_WIDTH_DP)), MeasureSpec.EXACTLY), h)
        }.apply {
            orientation = LinearLayout.VERTICAL; clipChildren = false
            addView(tabScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(20f); rightMargin = dp(20f) })
            addView(paper, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        GuidePages.all.forEachIndexed { i, p -> tabs.addView(tab(p, TAB_COLOURS[i % TAB_COLOURS.size]), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6f) }) }
        addView(leaflet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
        // A tap on the shade beside the leaflet puts it away, as beside the open bag (BAG-08).
        setOnClickListener { onClose() }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        leaflet.accessibilityPaneTitle = "Help guide"
        setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            setPadding(insets.systemWindowInsetLeft + dp(16f), insets.systemWindowInsetTop + dp(8f), insets.systemWindowInsetRight + dp(16f), insets.systemWindowInsetBottom + dp(16f))
            insets
        }
    }

    private fun dp(v: Float) = Ui.dp(context, v).toInt()

    private fun tab(p: GuidePages.Page, argb: Int) = TextView(context).apply {
        typeface = Ui.font(context); text = p.tab; textSize = 15f; gravity = Gravity.CENTER; isSingleLine = true
        setPadding(dp(13f), 0, dp(13f), 0); minHeight = dp(48f); minWidth = dp(48f); tag = p.key
        background = GradientDrawable().apply { val r = Ui.dp(context, 14f); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f); setColor(argb) }
        setOnClickListener { show(p.key) }
        accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.className = Button::class.java.name
            }
        }
    }

    /** The page in view is laid out once the leaflet's width is known, and again if that changes. */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val w = scroll.width - scroll.paddingLeft - scroll.paddingRight
        if (w > 0 && w != laidFor) { laidFor = w; post { show(page) } }
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); turned++; loader.shutdown() }

    /** Turns to the page [key]. */
    fun show(key: String) {
        val p = GuidePages.all.first { it.key == key }
        page = key; lastPage = key; turned++
        for (i in 0 until tabs.childCount) (tabs.getChildAt(i) as TextView).let { v ->
            val on = v.tag == key
            v.isSelected = on
            // The open page's tab is the leaflet's own paper; the others are coloured card behind it.
            (v.background as GradientDrawable).setColor(if (on) Ui.CARD else TAB_COLOURS[i % TAB_COLOURS.size])
            v.setTextColor(if (on) Ui.INK else 0xFFFFFFFF.toInt())
            if (on) v.post { tabScroll.smoothScrollTo((v.left + v.width / 2 - tabScroll.width / 2).coerceAtLeast(0), 0) }
        }
        title.text = p.title
        body.removeAllViews()
        scroll.scrollTo(0, 0)
        body.addView(words(p.intro, 16f), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(16f) })
        val width = laidFor.takeIf { it > 0 } ?: return
        if (Ui.leftHanded(context) && p.panels.isNotEmpty())
            body.addView(words("The pictures show the app set for the right hand. Yours is set for the left, so things along the top have swapped sides.", 14f), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(16f) })
        when {
            p.words.isNotEmpty() -> grid(p.words.map(::wordRow), columns(width, 300f, p.words.size), width)
            p.steps -> steps(p.panels, width)
            else -> p.panels.forEachIndexed { i, panel -> drawing(panel, width, last = i == p.panels.lastIndex) }
        }
    }

    private fun words(text: String, size: Float, faint: Boolean = false) = TextView(context).apply {
        typeface = Ui.font(context); this.text = text; textSize = size; setTextColor(Ui.INK); if (faint) alpha = 0.8f
        setLineSpacing(0f, 1.12f)
    }

    /** How many columns at least [leastDp] wide (wider with bigger text) fit. */
    private fun columns(width: Int, leastDp: Float, most: Int): Int =
        (width / (Ui.dp(context, leastDp) * resources.configuration.fontScale.coerceAtLeast(1f))).toInt().coerceIn(1, most)

    /** Four things go two and two, never three and one left over. */
    private fun evenly(count: Int, cols: Int) = if (count == 4 && cols == 3) 2 else cols

    /** Things in rows of [cols], each row as tall as its tallest. */
    private fun grid(cells: List<View>, cols: Int, width: Int) {
        val gap = dp(20f); val w = (width - gap * (cols - 1)) / cols
        for (chunk in cells.chunked(cols)) body.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            chunk.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (i > 0) leftMargin = gap }) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(16f) })
    }

    /** Numbered steps side by side, with the leaflet's folds between them. */
    private fun steps(panels: List<GuidePages.Panel>, width: Int) {
        val cols = evenly(panels.size, columns(width, 225f, panels.size))
        val fold = dp(28f); val w = min((width - fold * (cols - 1)) / cols, dp(420f))
        for (row in panels.withIndex().chunked(cols)) body.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false
            row.forEachIndexed { i, (n, panel) ->
                if (i > 0) addView(View(context).apply { background = Fold() }, LinearLayout.LayoutParams(fold, LinearLayout.LayoutParams.MATCH_PARENT))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(picture(panel, w))
                    addView(line(n + 1, null, panel.caption), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) })
                }, LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(20f); gravity = Gravity.CENTER_HORIZONTAL })
    }

    /** One picture with numbers on it, and what each number is: beside it when there is room, else below. */
    private fun drawing(panel: GuidePages.Panel, width: Int, last: Boolean) {
        if (panel.caption.isNotEmpty()) body.addView(words(panel.caption, 16f), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10f) })
        val gap = dp(24f)
        val lines = panel.points.mapIndexed { i, p -> line(i + 1, p.name, p.text) }
        val column = Ui.dp(context, 260f) * resources.configuration.fontScale.coerceAtLeast(1f)
        if (width - column - gap >= Ui.dp(context, 520f)) {
            val w = min((width - column - gap).toInt(), dp(700f))
            body.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false
                addView(picture(panel, w))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    lines.forEach { addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12f) }) }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = gap })
            })
        } else {
            body.addView(picture(panel, width))
            body.addView(View(context), LinearLayout.LayoutParams(1, dp(14f)))
            grid(lines, evenly(lines.size, columns(width, 300f, lines.size)), width)
        }
        if (!last) body.addView(View(context).apply { background = Fold(across = true) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(28f)))
    }

    private fun picture(panel: GuidePages.Panel, w: Int): View {
        val info = pictures.info(panel.picture)
        val v = PictureView(context, info, panel)
        val h = (w / (info?.aspect ?: 1.6f)).toInt()
        v.layoutParams = LinearLayout.LayoutParams(w, h)
        // Read off the screen's thread, so turning a page never waits; its room is already kept.
        // One at a time, and none for a page already turned past.
        val wanted = turned
        if (!loader.isShutdown) loader.execute { if (wanted == turned) pictures.load(panel.picture, w, h)?.let { b -> post { if (wanted == turned) v.bitmap = b } } }
        return v
    }

    /** A number, then a name in full ink and what it means. */
    private fun line(n: Int, name: String?, text: String): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(TextView(context).apply {
            typeface = Ui.font(context); this.text = "$n"; textSize = 14f; gravity = Gravity.CENTER; setTextColor(Ui.CARD); includeFontPadding = false
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.INK) }
        }, (24 * resources.configuration.fontScale.coerceAtLeast(1f)).let { LinearLayout.LayoutParams(dp(it), dp(it)) }.apply { rightMargin = dp(10f) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            if (name != null) addView(words(name, 16f))
            addView(words(text, 15f, faint = name != null))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun wordRow(w: GuidePages.Word): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        val iw = dp(64f); val ih = dp(40f)
        val sign: Drawable = when (val s = w.sign) {
            is GuidePages.Drawn -> IconDrawable(s.icon, dp(30f))
            is GuidePages.Thing -> MakeIcon(art, s.what, iw - dp(8f), ih - dp(8f), badge = false)
        }
        addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER; setImageDrawable(sign)
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.cell) }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(iw, dp(48f)).apply { rightMargin = dp(12f) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(words(w.word, 16f)); addView(words(w.meaning, 15f, faint = true))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    /**
     * A crease in the leaflet: a soft shadow on one side of it and light on the other. It is a one
     * pixel strip, painted here and stretched along the fold. As a gradient drawn straight on the
     * screen, whose middle colours all but touch, it crashed the Android emulator about once in
     * seven openings (2026-12-22).
     */
    private class Fold(private val across: Boolean = false) : Drawable() {
        private val p = Paint()
        private var strip: Bitmap? = null
        override fun onBoundsChange(b: Rect) {
            val n = if (across) b.height() else b.width()
            if (n <= 0) { strip = null; return }
            val dark = if (Ui.palette.dark) 0x50000000 else 0x226B4A2A
            val light = if (Ui.palette.dark) 0x12FFFFFF else 0x66FFFFFF
            val middle = n / 2
            fun fade(c: Int, share: Float) = (((c ushr 24) * share.coerceIn(0f, 1f)).toInt() shl 24) or (c and 0xFFFFFF)
            val px = IntArray(n) { i -> if (i < middle) fade(dark, (i + 1f) / middle) else fade(light, (n - i).toFloat() / (n - middle)) }
            strip = if (across) Bitmap.createBitmap(px, 1, n, Bitmap.Config.ARGB_8888) else Bitmap.createBitmap(px, n, 1, Bitmap.Config.ARGB_8888)
        }
        override fun draw(canvas: Canvas) { strip?.let { canvas.drawBitmap(it, null, bounds, p) } }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(cf: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** A picture printed on the leaflet, with its numbers, or a ring where to touch. */
    private class PictureView(context: Context, private val info: GuidePictures.Info?, private val panel: GuidePages.Panel) : View(context) {
        var bitmap: Bitmap? = null
            set(v) { field = v; print = v?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }; invalidate() }
        private var print: BitmapShader? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textAlign = Paint.Align.CENTER; textSize = Ui.dp(context, 14f); color = Ui.CARD }
        private val frame = RectF()

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO } // its words are right beside it

        override fun onDraw(c: Canvas) {
            val r = Ui.dp(context, 14f); val hair = Ui.dp(context, 1f)
            frame.set(hair / 2, hair / 2, width - hair / 2, height - hair / 2)
            p.style = Paint.Style.FILL; p.color = Ui.palette.cell; c.drawRoundRect(frame, r, r, p)
            print?.let { s ->
                p.color = 0xFF000000.toInt(); p.shader = s; c.drawRoundRect(frame, r, r, p); p.shader = null
            }
            p.style = Paint.Style.STROKE; p.strokeWidth = hair; p.color = Ui.palette.line; c.drawRoundRect(frame, r, r, p)
            fun place(mark: String) = info?.marks?.get(mark)?.let { m -> RectF(m.left * width, m.top * height, m.right * width, m.bottom * height) }
            panel.touch?.let(::place)?.let { m ->
                // Two soft rings, like the ripple under a finger that is held on a verse.
                p.color = RING
                p.strokeWidth = Ui.dp(context, 3f); c.drawCircle(m.centerX(), m.centerY(), Ui.dp(context, 22f), p)
                p.style = Paint.Style.FILL; p.color = (RING and 0x00FFFFFF) or 0x2A000000; c.drawCircle(m.centerX(), m.centerY(), Ui.dp(context, 22f), p)
            }
            val b = Ui.dp(context, 12f)
            panel.points.forEachIndexed { i, pt ->
                val m = place(pt.mark) ?: return@forEachIndexed
                // Hung from the thing's lower edge, or standing on its upper edge near the bottom of the picture, so it never hides what it names.
                val low = m.bottom + b * 2.6f > height
                val x = m.centerX().coerceIn(b * 1.3f, width - b * 1.3f); val y = (if (low) m.top - b * 0.8f else m.bottom + b * 0.8f).coerceIn(b * 1.3f, height - b * 1.3f)
                p.style = Paint.Style.FILL; p.color = Ui.CARD; c.drawCircle(x, y, b * 1.17f, p)
                p.color = Ui.INK; c.drawCircle(x, y, b, p)
                c.drawText("${i + 1}", x, y - (text.ascent() + text.descent()) / 2, text)
            }
        }
    }

    companion object {
        /** The page last read while the app has been open: trying a step and coming back finds it again. */
        internal var lastPage: String? = null

        private const val MAX_WIDTH_DP = 1120f
        private const val SHADE = 0x99201810.toInt()
        private const val RING = 0xFFDF8E1D.toInt()
        /** The bag's own divider colours, all dark enough for white words. */
        private val TAB_COLOURS = listOf(0xFF7A5C3E, 0xFF3F5E7A, 0xFF55703F, 0xFF7A3F5E, 0xFF8A5A14, 0xFF4F4F7A, 0xFF805038, 0xFF3D6A66).map { it.toInt() }
    }
}
