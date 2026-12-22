package app.gumpaper.app.bag

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.store.Workshop
import java.text.DateFormat
import java.util.Date

/**
 * The bag's wastebasket, opened from the worktable bin (WU-18, SAFE-09 to SAFE-12). Everything
 * deleted waits here until it is restored or thrown away; there is no automatic emptying. A
 * container or divider is one entry with everything that went with it. Throwing away always asks.
 */
class WastebasketView(
    context: Context,
    private val workshop: Workshop,
    private val styleOf: (Id) -> ToolLook?,
    /** The bag's Bibles; a deleted Bible waits here as one entry (BIBLE-09). */
    private val desk: BibleDesk? = null,
    private val onClose: () -> Unit,
) : FrameLayout(context) {
    private val grid = GridLayout(context)
    private val empty = Ui.title(context, "The wastebasket is empty.", 18f)
    private val gap = Ui.dp(context, 10f).toInt()
    private val listener: () -> Unit = { post { refresh() } }
    /** "Holds 1.2 MB" beside the title (SAFE-10). */
    internal val size = android.widget.TextView(context).apply { typeface = Ui.font(context); textSize = 15f; setTextColor(Ui.palette.ink); alpha = 0.7f }

    private val pictures = TakenOffPictures { t, w, h, life -> desk!!.drawTakenOff(t, w, h, life) }

    /** Photos, clippings, lettering and written-on things taken off their paper (SAFE-08), as last shown. */
    var things: List<Kept> = emptyList()
        private set

    init {
        isClickable = true
        setBackgroundColor(Ui.DESK and 0x00FFFFFF or 0xF2000000.toInt())
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(gap * 3, gap * 3, gap * 3, gap * 3) }
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Ui.title(context, "Wastebasket", 24f).apply { gravity = Gravity.START }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        // SAFE-10: how much storage emptying would free.
        top.addView(size, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = gap * 2 })
        top.addView(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.EMPTY_BIN, "Empty wastebasket") { confirmEmpty() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = gap })
        top.addView(Ui.iconPill(context, app.gumpaper.app.IconDrawable.Icon.CLOSE, "Close") { onClose() })
        col.addView(top)
        col.addView(empty, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 4 })
        grid.columnCount = 4
        col.addView(ScrollView(context).apply { addView(grid); setOnScrollChangeListener { _, _, _, _, _ -> grid.invalidateChildren() } }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = gap * 2 })
        addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        workshop.addListener(listener)
        refresh()
        setOnApplyWindowInsetsListener { v, insets -> @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom); insets }
    }

    /** Whether the cards on screen show their things (for tests). */
    internal val settled: Boolean get() = pictures.settled

    fun release() { workshop.removeListener(listener); pictures.release() }

    val entries: List<BagContents.Trashed> get() = workshop.contents.trashed()

    /** Bibles waiting in the wastebasket. */
    val bibles: List<BookCover> get() = desk?.trashed() ?: emptyList()

    /** Notes deleted from the bag's Bibles. */
    val notes: List<NoteEntry> get() = desk?.trashedNotes() ?: emptyList()

    fun refresh() {
        things = desk?.takenOff() ?: emptyList()
        grid.removeAllViews()
        val tools = entries
        val books = bibles
        val notes = notes
        empty.visibility = if (tools.isEmpty() && books.isEmpty() && notes.isEmpty() && things.isEmpty()) View.VISIBLE else View.GONE
        val bytes = desk?.wastebasketBytes() ?: 0L
        size.text = if (empty.visibility == View.VISIBLE) "" else "holds " + android.text.format.Formatter.formatShortFileSize(context, bytes.coerceAtLeast(1024))
        // Each card fits "Put back" and "Throw away" side by side on one line (2026-12-21: the button
        // wrapped on a notebook card), so the column count follows the screen width.
        val avail = resources.displayMetrics.widthPixels - gap * 10
        val cols = (avail / Ui.dp(context, 340f)).toInt().coerceIn(2, 4)
        grid.columnCount = cols
        val w = avail / cols
        val cards = books.map { (it.book.trashedAt ?: 0L) to bibleCard(it) } + tools.map { it.at to card(it) } + notes.map { it.at to noteCard(it) } + things.map { it.at to thingCard(it) }
        for ((_, v) in cards.sortedByDescending { it.first }) grid.addView(v, GridLayout.LayoutParams().apply { width = w; setMargins(gap / 2, gap / 2, gap / 2, gap / 2) })
    }

    /** Cards that scroll into view draw their pictures then. */
    private fun GridLayout.invalidateChildren() { for (i in 0 until childCount) (getChildAt(i) as? LinearLayout)?.getChildAt(0)?.invalidate() }

    private fun bibleCard(b: BookCover): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(gap, gap, gap, gap)
        background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = Ui.dp(context, 12f); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        addView(object : View(context) {
            override fun onDraw(canvas: Canvas) {
                val k = height / 120f
                canvas.save(); canvas.translate(width / 2f, 4f); canvas.scale(k, k)
                BookArt.draw(canvas, b, -BookArt.W / 2, 0f)
                canvas.restore()
            }
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 120f).toInt()))
        addView(TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context); text = if (b.isNotebook) "Notebook, with its pages and ink" else "Bible, with its notes and ink"; textSize = 14f; setTextColor(Ui.INK); gravity = Gravity.CENTER })
        addView(TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context);
            text = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(b.book.trashedAt ?: 0L)); textSize = 12f; setTextColor(0x88000000.toInt()); gravity = Gravity.CENTER
        })
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.RESTORE, "Put back") { desk?.restore(b.book.id); refresh() })
        row.addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.THROW_AWAY, "Throw away") { confirmDisposeBible(b) }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap / 2 })
        addView(row, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap / 2 })
    }

    private fun noteCard(n: NoteEntry): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(gap, gap, gap, gap)
        background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = Ui.dp(context, 12f); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        addView(object : View(context) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            private val r = RectF()
            override fun onDraw(canvas: Canvas) {
                // A ruled margin section with the note's coloured label.
                val k = height / 120f
                canvas.save(); canvas.translate(width / 2f, 0f); canvas.scale(k, k)
                p.color = 0xFFFFFDF6.toInt(); r.set(-46f, 18f, 46f, 104f); canvas.drawRect(r, p)
                p.color = 0x553A6EA5; p.strokeWidth = 0.8f
                for (y in 30..98 step 10) canvas.drawLine(-46f, y.toFloat(), 46f, y.toFloat(), p)
                p.color = n.argb; r.set(-46f, 12f, -16f, 24f); canvas.drawRoundRect(r, 3f, 3f, p)
                canvas.restore()
            }
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 120f).toInt()))
        addView(TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context); text = if (n.bookName.isEmpty()) "Note" else "Note beside ${n.bookName}"; textSize = 14f; setTextColor(Ui.INK); gravity = Gravity.CENTER })
        addView(TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context);
            text = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(n.at)); textSize = 12f; setTextColor(0x88000000.toInt()); gravity = Gravity.CENTER
        })
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.RESTORE, "Put back") { desk?.restoreNote(n); refresh() })
        row.addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.THROW_AWAY, "Throw away") {
            AlertDialog.Builder(context).setMessage("Throw this note away for good? Its writing is lost and can't be undone. The marks on the Bible stay as plain marks.")
                .setPositiveButton("Throw away") { _, _ -> desk?.disposeNote(n); refresh() }.setNegativeButton("Keep", null).show()
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap / 2 })
        addView(row, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap / 2 })
    }

    /** SAFE-16: a thing as it looked, with its ink, and where it lay. */
    private fun thingCard(t: Kept): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(gap, gap, gap, gap)
        background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = Ui.dp(context, 12f); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        addView(pictures.view(context, t), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 120f).toInt()))
        addView(TextView(context).apply { typeface = Ui.font(context); text = "${t.title} ${t.where}"; textSize = 14f; setTextColor(Ui.INK); gravity = Gravity.CENTER })
        addView(TextView(context).apply { typeface = Ui.font(context)
            // Why it can't go back matters more than when it was taken off.
            text = t.stays ?: DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(t.at)); textSize = 12f; setTextColor(Ui.INK); alpha = if (t.stays == null) 0.72f else 1f; gravity = Gravity.CENTER
        })
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.RESTORE, "Put back") { desk?.putBack(t); refresh() }.apply {
            // SAFE-16: with its page gone there is no place to go back to.
            if (t.stays != null) { isEnabled = false; alpha = 0.38f }
        })
        row.addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.THROW_AWAY, "Throw away") {
            AlertDialog.Builder(context).setMessage("Throw this ${t.name} away for good? It is lost with ${if (t is TakenOffPage) "everything" else "anything written"} on it, and can't be undone.")
                .setPositiveButton("Throw away") { _, _ -> desk?.throwAway(listOf(t)); refresh() }.setNegativeButton("Keep", null).show()
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap / 2 })
        addView(row, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap / 2 })
    }

    /** BIBLE-09: the second, stronger warning before a Bible and everything in it is gone. */
    private val BookCover.isNotebook get() = book.kind == app.gumpaper.core.model.BookKind.NOTEBOOK

    /** SAFE-18: a notebook's own deleted pages are thrown away with it. */
    private fun pagesToo(b: BookCover): String = when (val n = things.count { it is TakenOffPage && it.binned.book.id == b.book.id }) {
        0 -> ""
        1 -> ", and so will its deleted page in this wastebasket"
        else -> ", and so will its $n deleted pages in this wastebasket"
    }

    private fun confirmDisposeBible(b: BookCover) {
        if (b.isNotebook) {
            AlertDialog.Builder(context).setTitle("Throw this notebook away for good?")
                .setMessage("Every page, heading, clipping and all the ink in it will be permanently lost${pagesToo(b)}. This can't be undone.")
                .setPositiveButton("Throw it all away") { _, _ -> desk?.dispose(b.book); refresh() }.setNegativeButton("Keep", null).show()
            return
        }
        AlertDialog.Builder(context).setTitle("Throw this Bible away for good?")
            .setMessage("Every note in its magic margin, every highlight and all the ink in it will be permanently lost. This can't be undone.")
            .setPositiveButton("Throw it all away") { _, _ -> desk?.dispose(b.book); refresh() }.setNegativeButton("Keep", null).show()
    }

    private fun card(t: BagContents.Trashed): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(gap, gap, gap, gap)
        background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = Ui.dp(context, 12f); setStroke(Ui.dp(context, 1f).toInt(), Ui.palette.line) }
        addView(Art(t), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 120f).toInt()))
        addView(TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context);
            text = describe(t); textSize = 14f; setTextColor(Ui.INK); gravity = Gravity.CENTER
        })
        addView(TextView(context).apply { typeface = app.gumpaper.app.Ui.font(context);
            text = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(t.at)); textSize = 12f; setTextColor(0x88000000.toInt()); gravity = Gravity.CENTER
        })
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.RESTORE, "Put back") { workshop.restore(t.id) })
        row.addView(Ui.iconTextPill(context, app.gumpaper.app.IconDrawable.Icon.THROW_AWAY, "Throw away") { confirmDispose(t) }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap / 2 })
        addView(row, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap / 2 })
    }

    private fun describe(t: BagContents.Trashed): String = when (t) {
        is BagContents.Trashed.Tool -> t.item.stationery.tool.title()
        // SAFE-14: a Keepsake and its pocket are one entry and come back together.
        is BagContents.Trashed.Box -> if (t.holder.container.kind == ContainerKind.KEEPSAKE) (t.contents.firstOrNull()?.stationery?.tool?.keepsakeTitle() ?: "Keepsake") + " and its clipping pocket" else (when (t.holder.container.kind) { ContainerKind.PEN_ROLL -> "Pen roll"; ContainerKind.POCKET -> "Pocket"; ContainerKind.LOOP -> "Loop"; ContainerKind.STICKER_BOOK -> "Sticker book"; ContainerKind.TAPE_RING -> "Tape ring"; ContainerKind.TYPE_CASE -> "Type case"; ContainerKind.POUCH -> "Pouch"; ContainerKind.KEEPSAKE -> "Clipping pocket" }) + count(t.contents.size)
        is BagContents.Trashed.Panel -> "Divider \u201c${t.divider.icon}\u201d" + count(t.items.size + t.boxes.size)
    }

    private fun count(n: Int) = if (n == 0) "" else " and $n ${if (n == 1) "thing" else "things"} with it"

    private fun confirmDispose(t: BagContents.Trashed) {
        AlertDialog.Builder(context).setMessage("Throw away ${describe(t).replaceFirstChar { it.lowercase() }} for good? This can't be undone. " + collectionsLost(keepsakesIn(t)) + "Ink you drew with it stays.")
            .setPositiveButton("Throw away") { _, _ -> workshop.dispose(t.id) }.setNegativeButton("Keep", null).show()
    }

    /** How many Keepsakes go with [t]. */
    private fun keepsakesIn(t: BagContents.Trashed): Int = when (t) {
        is BagContents.Trashed.Tool -> 0
        is BagContents.Trashed.Box -> if (t.holder.container.kind == ContainerKind.KEEPSAKE) 1 else 0
        is BagContents.Trashed.Panel -> t.boxes.count { it.container.kind == ContainerKind.KEEPSAKE }
    }

    /** SAFE-14: a thrown-away Keepsake's collection is gone, though nothing on the pages is. */
    private fun collectionsLost(n: Int) = when (n) {
        0 -> ""
        1 -> "Its collection goes with it: you can no longer look up where that Keepsake was used. "
        else -> "The collections of its $n Keepsakes go too: you can no longer look up where they were used. "
    }

    private fun confirmEmpty() {
        val books = bibles
        val notes = notes
        val things = things
        val n = entries.size + notes.size + things.size
        if (n + books.size == 0) return
        val bibles = books.count { !it.isNotebook }; val notebooks = books.size - bibles
        val lost = (if (bibles == 0) "" else " ${if (bibles == 1) "The Bible" else "The $bibles Bibles"} in it will lose every note, highlight and all their ink.") +
            (if (notebooks == 0) "" else " ${if (notebooks == 1) "The notebook" else "The $notebooks notebooks"} in it will lose every page and all their ink.") +
            entries.sumOf(::keepsakesIn).let { k -> if (k == 0) "" else " The ${if (k == 1) "Keepsake" else "$k Keepsakes"} in it will lose ${if (k == 1) "its collection" else "their collections"}, but the ink on your pages stays." }
        AlertDialog.Builder(context).setMessage("Throw away all ${n + books.size} things in the wastebasket for good?$lost This can't be undone.")
            .setPositiveButton("Empty it") { _, _ -> workshop.emptyWastebasket(); notes.forEach { desk?.disposeNote(it) }; desk?.throwAway(things); books.forEach { desk?.dispose(it.book) }; refresh() }.setNegativeButton("Keep", null).show()
    }

    /** A small drawing of the entry, in the bag's own art. */
    private inner class Art(private val t: BagContents.Trashed) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        override fun onDraw(canvas: Canvas) {
            val k = height / 120f
            canvas.save(); canvas.translate(width / 2f, 6f); canvas.scale(k, k)
            when (t) {
                is BagContents.Trashed.Tool -> { canvas.rotate(20f, 0f, 50f); ToolArt.draw(canvas, t.item.stationery.tool, t.item.stationery.style?.let(styleOf)) }
                is BagContents.Trashed.Box -> {
                    p.color = t.holder.container.argb
                    val kept = t.contents.firstOrNull()?.stationery?.takeIf { t.holder.container.kind == ContainerKind.KEEPSAKE }
                    if (kept != null) {
                        val (w, h) = KeepsakeArt.size(kept.tool); r.set(-w / 2, 0f, w / 2, h)
                        KeepsakeArt.draw(canvas, RectF(r), t.holder.container.argb, kept.tool, 2) { ToolArt.draw(canvas, kept.tool, kept.style?.let(styleOf)); KeepsakeArt.ribbon(canvas, kept.tool) }
                    }
                    else if (t.holder.container.kind == ContainerKind.PEN_ROLL) { r.set(-14f, 10f, 14f, 106f); canvas.drawRoundRect(r, 8f, 8f, p) }
                    else { r.set(-40f, 40f, 40f, 80f); canvas.drawRoundRect(r, 7f, 7f, p) }
                }
                is BagContents.Trashed.Panel -> {
                    p.color = t.divider.argb
                    r.set(-50f, 20f, 50f, 100f); canvas.drawRoundRect(r, 5f, 5f, p)
                    r.set(-14f, 10f, 14f, 24f); canvas.drawRoundRect(r, 3f, 3f, p)
                }
            }
            canvas.restore()
        }
    }
}
