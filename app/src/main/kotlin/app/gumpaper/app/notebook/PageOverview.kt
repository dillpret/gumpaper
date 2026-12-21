package app.gumpaper.app.notebook

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.Surface
import app.gumpaper.ink.PageDrawing
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.store.NotebookShelf
import java.util.concurrent.Executors

/**
 * The page overview of a paged notebook (NOTE-05): a sheet of page thumbnails laid out on the
 * desk, drawn by the same page code as the notebook (ENG-15). Tap a page to go to it; press and
 * hold for its menu: move earlier or later, duplicate, delete. Deleting a page with writing on it
 * asks first; every change is one undoable step. The waiting blank page is shown last, faint.
 */
class PageOverview(
    context: Context,
    private val mode: NotebookMode,
    private val onPick: (Int) -> Unit,
    private val onClose: () -> Unit,
    /** Opens the share card starting from a page index (EXPORT-01). */
    private val onShare: (Int) -> Unit = {},
) : FrameLayout(context) {
    private val gap = Ui.dp(context, 12f).toInt()
    private val grid = GridLayout(context)
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "gumpaper-thumbs").apply { priority = 4 } }
    private val renderer = TileRenderer(mode.view.meshes)
    private val art = NotebookArt(mode.binding)
    private val thumbs = HashMap<Id, Bitmap>()
    private val pagesChanged: () -> Unit = { post { rebuild() } }
    private val inkChanged = app.gumpaper.store.Document.Listener { s, _ -> post { thumbs.remove(s); rebuild() } }

    init {
        setBackgroundColor(0x66000000)
        isClickable = true
        setOnClickListener { onClose() }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 18f); setColor(Ui.palette.table) }
            setPadding(gap * 2, gap * 2, gap * 2, gap * 2)
        }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(Ui.title(context, "Pages", 22f), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(context).apply {
            typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.INK); alpha = 0.7f
            text = "Tap a page to go there. Press and hold to move, copy, delete or share it."
        })
        head.addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.SHARE, "Share") { onShare(mode.view.currentPage) },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        head.addView(Ui.pill(context, "Done") { onClose() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        card.addView(head)
        card.addView(ScrollView(context).apply { addView(grid) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = gap })
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(gap * 3, gap * 5, gap * 3, gap * 3) })
        mode.doc.addSurfaceListener(pagesChanged)
        mode.doc.addListener(inkChanged)
        post { rebuild() }
    }

    private val thumbW get() = Ui.dp(context, 120f)
    private fun thumbH(s: Surface): Float = s.size?.let { thumbW * (it.height / it.width).toFloat() } ?: thumbW

    private fun rebuild() {
        val all = mode.pages.all
        val cols = ((width - gap * 10) / (thumbW + gap * 2)).toInt().coerceAtLeast(2)
        grid.removeAllViews()
        grid.columnCount = cols
        all.forEachIndexed { i, s ->
            val waiting = s.id == mode.pages.waiting?.id
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                setPadding(gap / 2, gap / 2, gap / 2, gap / 2)
                addView(Thumb(s, waiting), LinearLayout.LayoutParams(thumbW.toInt(), thumbH(s).toInt()))
                addView(TextView(context).apply {
                    typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.INK); gravity = Gravity.CENTER
                    text = if (waiting) "Next blank page" else "${i + 1}"; alpha = if (waiting) 0.6f else 0.9f
                })
                contentDescription = if (waiting) "Next blank page" else "Page ${i + 1}"
                isClickable = true
                setOnClickListener { onPick(i) }
                if (!waiting) setOnLongClickListener { menu(this, s, i); true }
            }
            grid.addView(cell)
        }
    }

    private fun menu(anchor: View, s: Surface, i: Int) {
        val stored = mode.stored
        PopupMenu(context, anchor).apply {
            menu.add(0, 1, 0, "Move earlier").isEnabled = i > 0
            menu.add(0, 2, 1, "Move later").isEnabled = i < stored.lastIndex
            menu.add(0, 3, 2, "Duplicate page")
            menu.add(0, 4, 3, "Delete page")
            menu.add(0, 5, 4, "Share page…")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> NotebookShelf.move(mode.doc, mode.book.id, stored, s.id, stored[i - 1].id)
                    2 -> NotebookShelf.move(mode.doc, mode.book.id, stored, s.id, stored.getOrNull(i + 2)?.id)
                    3 -> NotebookShelf.duplicate(mode.doc, mode.book.id, stored, s.id, System.currentTimeMillis(), Id::new)
                    4 -> delete(s, i)
                    5 -> onShare(i)
                }
                true
            }
        }.show()
    }

    /** NOTE-05: a page with writing on it asks first; a blank one goes straight away. Both undo. */
    private fun delete(s: Surface, i: Int) {
        val go = { NotebookShelf.delete(mode.doc, mode.book.id, mode.stored, s.id) }
        if (!NotebookShelf.hasInk(mode.doc, s.id)) { go(); return }
        AlertDialog.Builder(context).setTitle("Delete page ${i + 1}?")
            .setMessage("Its writing goes with it. Undo brings the page back.")
            .setPositiveButton("Delete") { _, _ -> go() }.setNegativeButton("Keep", null).show()
    }

    /** One page thumbnail: rendered off the UI thread with the notebook's own page drawing. */
    private inner class Thumb(val s: Surface, val waiting: Boolean) : View(context) {
        private val shadow = Paint().apply { color = 0x30000000 }
        private val paper = Paint().apply { color = mode.binding.paperArgb or 0xFF000000.toInt() }
        private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var asked = false
        init { alpha = if (waiting) 0.55f else 1f }

        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(3f, 4f, width.toFloat(), height.toFloat(), shadow)
            canvas.drawRect(0f, 0f, width - 3f, height - 4f, paper)
            val b = thumbs[s.id]
            if (b != null) { canvas.drawBitmap(b, null, android.graphics.RectF(0f, 0f, width - 3f, height - 4f), bmpPaint); return }
            val size = s.size ?: return
            if (asked) return
            asked = true
            val w = (width - 3).coerceAtLeast(1); val h = (height - 4).coerceAtLeast(1)
            val id = s.id
            worker.execute {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val region = MmRect(0.0, 0.0, size.width, size.height)
                val ink = mode.doc.inkIn(id, region, withPreview = false).map { it.portion to mode.view.style(it.style) }
                PageDrawing.draw(Canvas(bmp), renderer, region, w / size.width, TileContent(art, ink))
                post { thumbs[id] = bmp; invalidate() }
            }
        }
    }

    fun release() {
        mode.doc.removeSurfaceListener(pagesChanged)
        mode.doc.removeListener(inkChanged)
        worker.shutdownNow()
    }
}
