package app.gumpaper.app.study

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.res.Configuration
import android.graphics.Rect
import android.view.View
import android.view.View.MeasureSpec
import android.view.animation.PathInterpolator
import app.gumpaper.app.bible.Divider
import app.gumpaper.core.finiteDouble
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.Settings

/**
 * How the magic margin shares the screen with the Bible (WU-13, MARGIN-02): the divider between
 * them, opening and closing, and where all three lie. [onPlaced] follows every new place.
 */
internal class MarginPanel(table: StudyTable, private val onPlaced: () -> Unit) : StudyPart(table) {
    /** The divider and its handle. */
    val divider = Divider(context).apply {
        paperArgb = table.look.paperArgb
        onDrag = { x -> setSplit(shareAt(x), collapsed = false, drag = true) }
        onRelease = { x ->
            val share = shareAt(x)
            if (share < COLLAPSE_SHARE) glide(collapsed = true) else setSplit(share, collapsed = false)
        }
        onTap = { if (this@MarginPanel.collapsed) open() else close() }
    }
    private var split = 1.0 / 3
    /** The margin's share when it was last left open: a drag nearly closed does not forget it (MARGIN-02). */
    var openSplit = 1.0 / 3
        private set
    var collapsed = true
        private set

    private val portrait get() = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    fun load() {
        val saved = graph.reader.meta(Settings.split(portrait))?.split(',')
        split = saved?.getOrNull(0)?.finiteDouble()?.takeIf { it in COLLAPSE_SHARE..MAX_SPLIT } ?: if (portrait) 0.5 else 2.0 / 3
        // Collapsed until the first note opens it, then remembered (MARGIN-02).
        collapsed = saved?.getOrNull(1)?.toBooleanStrictOrNull() ?: true
        openSplit = split
        screen.requestLayout()
    }

    /** [share] is the margin's share of the width. Collapsing clears focus (ANNO-13, AC-40). */
    fun setSplit(share: Double, collapsed: Boolean, drag: Boolean = false) {
        val wasCollapsed = this.collapsed
        split = share.coerceIn(0.05, MAX_SPLIT)
        if (!drag && !collapsed) openSplit = split
        this.collapsed = collapsed
        gliding?.cancel()
        if (collapsed && !wasCollapsed) notes.clear(NoteFocus.Reason.MARGIN_COLLAPSED)
        if (!collapsed) margin.ensureZoom(page.pxPerMm)
        place(sliding = drag)
        if (!drag) graph.saves.submit(PendingWrite("split") { it.setMeta(Settings.split(portrait), "$split,$collapsed") })
    }

    fun open() { if (collapsed) glide(collapsed = false) }
    fun close() { if (!collapsed) glide(collapsed = true) }

    /** The margin sliding open or closed, and how wide it shows while it does. */
    private var gliding: ValueAnimator? = null
    private var glideW = 0

    /**
     * Opens or closes the margin at the share it was last open at (MARGIN-02). It is open or closed
     * at once for everything else; only what shows slides there, the way a dragged divider does
     * (UX-05: at once with reduced motion).
     */
    private fun glide(collapsed: Boolean) {
        val from = marginW()
        setSplit(openSplit, collapsed)
        val to = marginW()
        if (from == to || screen.width == 0 || notebook != null || !screen.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) return
        glideW = from
        val glide = ValueAnimator.ofInt(from, to).apply {
            duration = GLIDE_MS; interpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
            addUpdateListener { glideW = it.animatedValue as Int; place() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) { if (gliding === a) gliding = null; place() }
            })
        }
        gliding = glide
        glide.start()
        place()
    }

    fun stopGliding() { gliding?.cancel() }

    /** How wide the margin shows now. */
    private fun marginW(): Int = if (gliding != null) glideW else if (collapsed) 0 else (screen.width * split).toInt()

    /**
     * The Bible panel, divider and margin are measured at their real widths: measured at the full
     * width, every layout pass resized the Bible panel twice and lost the reader's sideways pan.
     */
    fun measure(w: Int, h: Int) {
        if (w == 0) return
        val dw = divider.layoutParams.width
        val marginW = if (collapsed) 0 else (w * split).toInt()
        fun exact(v: Int) = MeasureSpec.makeMeasureSpec(v.coerceAtLeast(0), MeasureSpec.EXACTLY)
        page.measure(exact(w - marginW - dw), exact(h))
        divider.measure(exact(dw), exact(h))
        margin.measure(exact(marginW), exact(h))
    }

    /**
     * While the divider is dragged the margin slides instead of being resized on every move (the
     * prototype's way; owner 2026-12-20: margin resizing was especially clunky). It is laid out
     * once at its widest, then only moved (right-handed) or clipped (left-handed): both are
     * properties of its drawn picture, so it is not drawn again while the divider moves. The
     * release lays it out at its real width.
     */
    private fun slide(sliding: Boolean, w: Int, h: Int, marginW: Int, marginLeft: Int) {
        if (!sliding) {
            margin.translationX = 0f
            margin.clipBounds = null
            return
        }
        val widest = (w * MAX_SPLIT).toInt()
        if (leftHanded) {
            if (margin.left != 0 || margin.width != widest) margin.layout(0, 0, widest, h)
            margin.translationX = 0f
            margin.clipBounds = Rect(0, 0, marginW, h)
        } else {
            if (margin.right != w || margin.width != widest) margin.layout(w - widest, 0, w, h)
            margin.translationX = (marginLeft - (w - widest)).toFloat()
            margin.clipBounds = null
        }
    }

    /** Places the Bible panel, divider and margin; the Bible never rescales (MARGIN-03). The margin
     * is on the writing-hand side: right for right-handed use, left for left-handed (CTRL-02). */
    fun place(sliding: Boolean = gliding != null) {
        val w = screen.width; val h = screen.height
        if (w == 0) return
        val dw = divider.layoutParams.width
        val marginW = marginW()
        val bibleW = w - marginW - dw
        slide(sliding, w, h, marginW, bibleW + dw)
        if (leftHanded) {
            if (!sliding) margin.layout(0, 0, marginW, h)
            divider.layout(marginW, 0, marginW + dw, h)
            page.layout(marginW + dw, 0, w, h)
            input.marginLeft = if (collapsed) Float.MAX_VALUE else 0f
            input.marginRight = marginW.toFloat()
            input.dividerSpan = marginW.toFloat()..(marginW + dw).toFloat()
        } else {
            page.layout(0, 0, bibleW, h)
            divider.layout(bibleW, 0, bibleW + dw, h)
            if (!sliding) margin.layout(bibleW + dw, 0, w, h)
            input.marginLeft = if (collapsed) Float.MAX_VALUE else (bibleW + dw).toFloat()
            input.marginRight = Float.MAX_VALUE
            input.dividerSpan = bibleW.toFloat()..(bibleW + dw).toFloat()
        }
        margin.visibility = if (marginW == 0) View.INVISIBLE else View.VISIBLE
        divider.collapsed = collapsed
        onPlaced()
    }

    /** The margin's share of the width with the divider dragged to [x]. */
    private fun shareAt(x: Float): Double = if (leftHanded) x / screen.width.toDouble() else 1.0 - x / screen.width.toDouble()

    /** Whether the open margin lies at [x] across the screen. */
    fun isAt(x: Float) = !collapsed && x >= margin.left && x < margin.right

    private companion object {
        /** The widest share of the screen the margin may take. */
        const val MAX_SPLIT = 0.85
        /** How long the margin takes to slide open or closed. */
        const val GLIDE_MS = 300L
        /** Dragging the margin narrower than this share of the screen collapses it. */
        const val COLLAPSE_SHARE = 0.12
    }
}
