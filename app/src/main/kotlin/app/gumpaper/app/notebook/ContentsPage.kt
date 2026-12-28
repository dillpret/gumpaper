package app.gumpaper.app.notebook

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Heading
import app.gumpaper.core.notes.Contents
import app.gumpaper.ink.PageDrawing
import app.gumpaper.ink.TileRenderer
import app.gumpaper.store.Document
import java.util.concurrent.Executors

/**
 * The notebook's live contents (NOTE-08), the front page of the book: every heading as a
 * readable miniature of what was handwritten in it, indented by level, in reading order (page,
 * then top to bottom, then left to right, then age), with a subtle page number. It scrolls when
 * longer than the screen and follows every heading edit while open (NOTE-09). Tapping an entry
 * jumps to the heading; Back from there returns here in one press.
 *
 * It is drawn as a sheet of the notebook's own paper, so it reads as part of the book, and the
 * miniatures come from the same page drawing as the tiles (ENG-15).
 */
class ContentsPage(
    context: Context,
    private val mode: NotebookMode,
    private val onPick: (Heading) -> Unit,
    private val onPages: (() -> Unit)?,
    private val onClose: () -> Unit,
    /** Shares pages or the canvas as PDF or PNG (EXPORT-01). */
    private val onShare: (() -> Unit)? = null,
) : FrameLayout(context) {
    private val gap = Ui.dp(context, 12f).toInt()
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val worker = Executors.newSingleThreadExecutor { r -> Ui.worker("gumpaper-contents", r) }
    private val renderer = TileRenderer(mode.view.meshes)
    /** Miniatures by heading, with the heading they were drawn from. */
    private val minis = HashMap<Id, Pair<Heading, Bitmap>>()
    private val ink = mode.binding.night.let { if (it) 0xFFE8E4DA.toInt() else 0xFF2A2A2E.toInt() }
    private val headingsChanged: () -> Unit = { post { rebuild() } }
    private val inkChanged = Document.Listener { s, _ -> post { if (minis.remove(s) != null) rebuild() } }
    private val actualPxPerMm = resources.displayMetrics.xdpi / 25.4f

    init {
        setBackgroundColor(0x66000000)
        isClickable = true
        setOnClickListener { onClose() }
        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 4f); setColor(mode.binding.paperArgb or 0xFF000000.toInt()) }
            elevation = Ui.dp(context, 6f)
            setPadding(gap * 3, gap * 2, gap * 3, gap * 2)
        }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(context).apply {
            typeface = Ui.font(context); textSize = 22f; setTextColor(ink); text = "Contents"
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (onShare != null) head.addView(Ui.iconTextPill(context, IconDrawable.Icon.SHARE, "Share") { onShare.invoke() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
        if (onPages != null) head.addView(Ui.pill(context, "All pages") { onPages.invoke() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
        head.addView(Ui.closePill(context) { onClose() })
        sheet.addView(head)
        sheet.addView(View(context).apply { setBackgroundColor(HeadingArt.frameColour(mode.binding)) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 1f).toInt()).apply { topMargin = gap; bottomMargin = gap })
        sheet.addView(ScrollView(context).apply { addView(list); isVerticalFadingEdgeEnabled = true }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        // A page-shaped sheet in the middle of the desk, never wider than reads comfortably.
        val w = minOf(resources.displayMetrics.widthPixels - gap * 6, Ui.dp(context, 720f).toInt())
        addView(sheet, LayoutParams(w, LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL).apply { setMargins(0, gap * 6, 0, gap * 3) })
        mode.doc.addHeadingListener(headingsChanged)
        mode.doc.addListener(inkChanged)
        post { rebuild() }
    }

    /** The entries shown, in order (tests). */
    var entries: List<Contents.Entry> = emptyList()
        private set

    /** Taps entry [i] (tests; a tap on its row does the same). */
    internal fun pick(i: Int) = onPick(entries[i].heading)

    private fun rebuild() {
        val all = mode.pages.all
        val order = all.withIndex().associate { it.value.id to it.index }
        entries = Contents.of(mode.doc.headings(mode.book.id)) { order[it] }
        list.removeAllViews()
        if (entries.isEmpty()) {
            list.addView(TextView(context).apply {
                typeface = Ui.font(context); textSize = 15f; setTextColor(ink); alpha = 0.75f
                text = "No headings yet. Take the heading stencil from the bag's notebook divider, draw a box on a page, and write a title in it. It shows up here."
                setPadding(0, gap, 0, gap)
            })
            return
        }
        // Drop miniatures of headings that changed size or level; titles changed are dropped by inkChanged.
        val live = entries.associate { it.heading.id to it.heading }
        minis.keys.retainAll { k -> live[k]?.let { h -> minis[k]?.first?.let { it.rect.width == h.rect.width && it.rect.height == h.rect.height && it.level == h.level } } == true }
        for (e in entries) list.addView(row(e))
    }

    private fun row(e: Contents.Entry): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(gap * 2 * (e.level - 1), gap / 3, 0, gap / 3)
        addView(Mini(e.heading), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (mode.binding.paged) addView(TextView(context).apply {
            typeface = Ui.font(context); textSize = 12f; setTextColor(ink); alpha = 0.45f
            text = "${e.pageIndex + 1}"; gravity = Gravity.END
            minWidth = Ui.dp(context, 32f).toInt()
        })
        isClickable = true
        background = RippleDrawable(ColorStateList.valueOf(0x22000000), null, ColorDrawable(0xFFFFFFFF.toInt()))
        contentDescription = "Heading ${e.level}" + if (mode.binding.paged) ", page ${e.pageIndex + 1}" else ""
        setOnClickListener { onPick(e.heading) }
    }

    /** A heading's miniature: its frame and handwriting, scaled by level so H1 reads largest. */
    private inner class Mini(val h: Heading) : View(context) {
        private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var asked = false
        private val scale get() = actualPxPerMm * SCALES[h.level - 1]

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val avail = MeasureSpec.getSize(widthMeasureSpec).toFloat()
            var k = scale
            if (avail > 0 && h.widthMm * k > avail) k = (avail / h.widthMm).toFloat()
            setMeasuredDimension(avail.toInt(), (h.heightMm * k).toInt().coerceAtLeast(1))
        }

        override fun onDraw(canvas: Canvas) {
            val m = minis[h.id]
            if (m != null) {
                val b = m.second
                canvas.drawBitmap(b, null, RectF(0f, 0f, b.width.toFloat().coerceAtMost(width.toFloat()), height.toFloat()), bmpPaint)
                return
            }
            if (asked || width <= 0 || height <= 0) return
            asked = true
            val k = height / h.heightMm
            val w = (h.widthMm * k).toInt().coerceAtLeast(1); val hh = height
            worker.execute {
                val content = mode.view.headingContent(h, preview = false)
                val bmp = Bitmap.createBitmap(w, hh, Bitmap.Config.ARGB_8888)
                PageDrawing.draw(Canvas(bmp), renderer, MmRect(0.0, 0.0, h.widthMm, h.heightMm), k, content)
                post { minis[h.id] = h to bmp; invalidate() }
            }
        }
    }

    fun release() {
        mode.doc.removeHeadingListener(headingsChanged)
        mode.doc.removeListener(inkChanged)
        worker.shutdownNow()
    }

    private companion object {
        /** Miniature size against real size for H1 to H3: readable, the levels told apart. */
        val SCALES = floatArrayOf(0.75f, 0.6f, 0.5f)
    }
}
