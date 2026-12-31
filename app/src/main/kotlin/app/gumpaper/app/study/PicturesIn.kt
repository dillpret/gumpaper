package app.gumpaper.app.study

import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout.LayoutParams
import android.widget.Toast
import app.gumpaper.app.bag.PictureDesk
import app.gumpaper.app.bible.MarginView
import app.gumpaper.app.data.refusal
import app.gumpaper.app.graph.BagStorage
import app.gumpaper.app.pictures.PictureStore
import app.gumpaper.app.pictures.PlaceBar
import app.gumpaper.app.surface.ClipGestures
import app.gumpaper.app.surface.LyingLayer
import app.gumpaper.app.ui.HoldMenu
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Overhang
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.PictureSizes
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.store.PendingWrite
import java.util.concurrent.Executors

/**
 * Bringing in pictures (IMPORT-01, WU-26), and anything new held over the page until it is placed
 * (OBJECT-16).
 */
internal class PicturesIn(table: StudyTable, private val held: Held, private val button: () -> RectF?) : StudyPart(table) {
    /** What the placing card says, or null when it is away (test hook). */
    val placeBarText: String? get() = placeBar?.text

    /** Asks Android's file picker for a picture; it comes back through [takePicture]. Set by the activity. */
    var onPickPicture: (() -> Unit)? = null

    /** The picture on the clipboard, or null when what was copied is not one. */
    fun copiedPicture(): Uri? {
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val uri = clip.getItemAt(0).uri ?: return null
        val types = (0 until clip.description.mimeTypeCount).map { clip.description.getMimeType(it) } + listOfNotNull(runCatching { context.contentResolver.getType(uri) }.getOrNull())
        return uri.takeIf { types.any { it.startsWith("image/") } }
    }

    /** The picture button: straight to the tablet's files. A copied picture comes in with Paste. */
    fun addPicture() {
        // Choosing one leaves GumPaper for a moment, which ends the writing in a note (ANNO-16): it is kept in mind for the picture.
        noteWaiting = notes.focused
        fun pick() { pictureWanted = null; onPickPicture?.invoke() }
        // The Bible has no Paste button (words go in notebooks), so a copied picture is offered here.
        val copied = if (notebook == null) copiedPicture() else null
        if (copied == null) { pick(); return }
        HoldMenu.show(screen, button() ?: return pick(), "Add a picture", listOf(
            HoldMenu.Item(IconDrawable.Icon.PASTE, "Paste the copied one") { takePicture(copied) },
            HoldMenu.Item(IconDrawable.Icon.PICTURE, "Choose from the tablet") { pick() },
        ), sides = listOf(HoldMenu.Side.BELOW, HoldMenu.Side.LEFT))
    }

    /** The note that was being written in when a picture was asked for. */
    private var noteWaiting: Id? = null

    /** Who asked for the picture being picked; null means it goes on the page. */
    private var pictureWanted: ((Picture) -> Unit)? = null

    private fun refusal(e: Throwable) =
        if ((e as? PictureStore.ImportFailed)?.noRoom == true) "There is no room on the tablet for that picture. Free some space, then try again."
        else "That file could not be read as a picture."

    /** Makes a stored picture off the UI thread and lists it in the bag. */
    private fun bringPicture(make: () -> Picture, got: (Picture) -> Unit) {
        fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        if (graph.saves.refuseImports) { say("Storage is full, so no pictures can be added until space is freed."); return }
        importer.execute {
            val made = runCatching(make)
            screen.post {
                made.onSuccess { p -> graph.saves.submit(PendingWrite("picture") { it.insertPicture(p) }); got(p) }
                    .onFailure { e -> Log.w("GumPaper", "picture not imported", e); say(refusal(e)) }
            }
        }
    }

    /** What this bag takes on the tablet, and freeing pictures nothing uses (IMPORT-04, IMPORT-05). */
    val bagStorage by lazy {
        BagStorage(graph, bible.bag) {
            // Still in the hand: not on a page yet, so nothing in the store says it is used.
            listOfNotNull(page.layer, margin.layer, notebook?.view?.layer).mapNotNullTo(HashSet()) { it.pending?.look?.picture }
        }
    }

    /** Pictures for the workshop: patterns and stickers made from them (Section 9.2). */
    val pictureDesk = object : PictureDesk {
        override val bag: Id get() = bible.bag
        override val art get() = graph.objectArt
        override val starting get() = graph.starting
        override fun pick(got: (Picture) -> Unit) { pictureWanted = got; onPickPicture?.invoke() }
        override fun copied(): (((Picture) -> Unit) -> Unit)? = copiedPicture()?.let { uri -> { got -> bringPicture({ graph.pictures.import(bag, uri, System.currentTimeMillis()) }, got) } }
        override fun keep(drawn: Bitmap, got: (Picture) -> Unit) = bringPicture({ graph.pictures.keepBitmap(bag, drawn, System.currentTimeMillis()) }, got)
        override fun outline(picture: Picture, got: (List<DoubleArray>) -> Unit) {
            importer.execute { val rings = runCatching { graph.pictures.outline(bag, picture.hash) }.onFailure { Log.w("GumPaper", "a picture's edge was not found", it) }.getOrDefault(emptyList()); screen.post { got(rings) } }
        }
    }

    val importer = Executors.newSingleThreadExecutor { r -> Ui.worker("gumpaper-import", r).apply { isDaemon = true } }
    /** The import running now; a newer one, or cancelling, makes it lay nothing down. */
    var importing = 0
    var placeBar: PlaceBar? = null

    /** Reads the picture at [uri] into the bag off the UI thread, then holds it over the page to be placed. */
    fun takePicture(uri: Uri) {
        pictureWanted?.let { got -> pictureWanted = null; bringPicture({ graph.pictures.import(bible.bag, uri, System.currentTimeMillis()) }, got); return }
        val n = notebook
        val note = noteWaiting ?: notes.focused; noteWaiting = null
        held.settle()
        // SAVE-06: while storage is full, new imports are refused first.
        if (graph.saves.refuseImports) { showBar().fail("Storage is full, so no pictures can be added until space is freed."); return }
        val job = ++importing
        showBar().wait("Getting the picture ready…")
        val bag = n?.book?.bag ?: bible.bag
        importer.execute {
            val got = runCatching { graph.pictures.import(bag, uri, System.currentTimeMillis()) }
            // Read its display copy now, so it shows the moment it is held.
            got.getOrNull()?.let { p -> graph.pictures.copy(bag, p.hash, PictureSizes.halving(p.widthPx, 900.0)) }
            screen.post {
                got.getOrNull()?.let { p -> graph.saves.submit(PendingWrite("picture") { it.insertPicture(p) }) }
                if (job != importing || notebook !== n) return@post
                got.onSuccess { p -> holdNew(SurfaceKind.PHOTO, graph.starting.photo(bag, ObjectLook(picture = p.hash)), photoSize(p.widthPx, p.heightPx), note = note) }
                    .onFailure { e -> Log.w("GumPaper", "picture not imported", e); showBar().fail(refusal(e)) }
            }
        }
    }

    /** A photo starts a comfortable size for its page: up to about a postcard, never wider than most of the page. */
    private fun photoSize(w: Int, h: Int): MmSize {
        val n = notebook
        val room = if (n == null) bibleRoom() else minOf(n.binding.widthMm?.let { it * 0.62 } ?: 110.0, 110.0)
        val k = room / maxOf(w, h)
        return MmSize(w * k, h * k)
    }

    /** The longest side of something new held over the Bible: small enough to leave its text in sight while it finds its place. */
    fun bibleRoom(): Double = minOf((page.layout?.widthMm ?: 110.0) * 0.4, page.width / page.pxPerMm.toDouble() * 0.6, 60.0).coerceAtLeast(20.0)

    /**
     * Holds something new over the middle of the screen, ready to be dragged, pinched and twisted
     * (OBJECT-09). It is laid down by "Place it", a tap beside it, or the pen landing; Back or the
     * cross puts it away with nothing created (NAV-11). While a [note] is being written in, it starts
     * there, under the writing; over the divider it goes from one to the other.
     */
    fun holdNew(kind: SurfaceKind, look: ObjectLook, size: MmSize, keepsake: Id? = null, note: Id? = notes.focused) {
        val n = notebook
        val now = System.currentTimeMillis()
        val layer: LyingLayer; val parent: Id; val x: Double; val y: Double
        val sec = if (n == null && margin.visibility == View.VISIBLE) margin.sections.firstOrNull { it.note.id == note } else null
        if (n != null) {
            val v = n.view; val i = v.currentPage
            parent = v.pages.getOrNull(i)?.id ?: return
            val m = v.screenToPage(i); val at = floatArrayOf(v.width / 2f, v.chromeTopPx + (v.height - v.chromeTopPx) / 2f); m.mapPoints(at)
            layer = v.layer; x = at[0].toDouble(); y = at[1].toDouble()
        } else if (sec != null) {
            parent = sec.note.section; layer = margin.layer
            val (left, top) = startIn(sec, size); x = left + size.width / 2; y = top + size.height / 2
        } else {
            parent = page.surface ?: return
            layer = page.layer
            val (cx, cy) = page.toSurface(page.width / 2f, page.chromeTopPx + (page.height - page.chromeTopPx) / 2f); x = cx; y = cy
        }
        val surface = Surface(Id.new(now), n?.book?.id ?: bible.id, kind, parent = parent, orderKey = "", size = size, createdAt = now, modifiedAt = now)
        layer.pending = PlacedObject(surface, look, x - size.width / 2, y - size.height / 2, keepsake = keepsake).looking(look)
        if (n != null) n.input.onPlace = { placeNew() }
        else {
            input.onPlace = { placeNew() }
            input.placing = { tx, ty, inMargin -> tapWhilePlacing(tx, ty, inMargin) }
            input.onCross = ::cross
        }
        if (n == null) sayHow() else showBar().ready(if (kind == SurfaceKind.STICKY_NOTE) "Drag it, pinch and twist it. It can hang off the edge" else "Drag it, pinch and twist it")
    }

    /** The paper something new is still being placed on, or null. */
    fun placingLayer(): LyingLayer? =
        listOfNotNull(notebook?.view?.layer, page.layer, margin.layer).firstOrNull { it.pending != null }

    /**
     * A tap beside something still being placed over the Bible or its margin: on the other side of
     * the divider it comes over to the finger, still in the hand; on its own side it is laid down
     * where it is, as in a notebook.
     */
    private fun tapWhilePlacing(x: Float, y: Float, inMargin: Boolean): Boolean {
        val from = placingLayer() ?: return false
        if (from === (if (inMargin) margin.layer else page.layer)) return placeNew()
        val to = spotAt(x, y, inMargin) ?: return false
        val o = from.pending!!
        val scale = to.scaleOf(o)
        val w = o.visible.width * scale / 2; val h = o.visible.height * scale / 2
        bringOver(from, to, scale, maxOf(to.x, w + 1), maxOf(to.y, h + 1))
        return true
    }

    /** Carried over the divider with the finger still down: it hops over and stays in the hand, held where it was. */
    private fun cross(fromX: Float, toX: Float, y: Float, inMargin: Boolean): Boolean {
        val from = placingLayer() ?: return false
        val to = spotAt(toX, y, inMargin) ?: return false
        val o = from.pending!!
        val (fx, fy) = if (inMargin) page.toSurface(fromX, y) else margin.sectionOf(o)?.let { margin.toSection(it, fromX, y) } ?: return false
        val scale = to.scaleOf(o); val k = scale / o.scale
        bringOver(from, to, scale, to.x + (o.centre.x - fx) * k, to.y + (o.centre.y - fy) * k)
        return true
    }

    /** A place on the Bible page or in a note's section, in its millimetres, with the width there is for something new. */
    private inner class Spot(val parent: Id, val x: Double, val y: Double, val room: Double, val inMargin: Boolean) {
        /** Something keeps its size unless there is less room than that. */
        fun scaleOf(o: PlacedObject) = minOf(o.scale.toDouble(), room / o.visible.width).toFloat().coerceAtLeast(0.1f)
    }

    private fun spotAt(x: Float, y: Float, inMargin: Boolean): Spot? {
        if (inMargin) {
            val sec = sectionNear(y) ?: return null
            val (lx, ly) = margin.toSection(sec, x, y)
            return Spot(sec.note.section, lx, ly, roomIn(sec), true)
        }
        val (lx, ly) = page.toSurface(x, y)
        return Spot(page.surface ?: return null, lx, ly, page.layout?.widthMm ?: return null, false)
    }

    /** The note at view height [y] of the margin, or the nearest: it takes what is laid on any part of it, its clipping too. Null without notes. */
    private fun sectionNear(y: Float): MarginView.Section? =
        margin.sections.firstOrNull { y < margin.screenY(it.placed.bottom) } ?: margin.sections.lastOrNull()

    private fun roomIn(sec: MarginView.Section) = margin.widthFrom(sec, 0.0) - 4.0

    /** What is being placed on [from] goes over to [to], its middle at ([x], [y]) there. */
    private fun bringOver(from: LyingLayer, to: Spot, scale: Float, x: Double, y: Double) {
        val o = from.pending!!
        val moved = o.withSurface(o.surface.copy(parent = to.parent)).placedAt(scale = scale)
        from.pending = null
        (if (to.inMargin) margin.layer else page.layer).pending = moved.placedAt(xMm = moved.xMm + x - moved.centre.x, yMm = moved.yMm + y - moved.centre.y) as PlacedObject
        screen.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        sayHow()
    }

    /** What to do with something in the hand over the Bible or its margin. */
    private fun sayHow() {
        val inNote = margin.layer.pending != null
        val beside = margin.visibility == View.VISIBLE && margin.width > 0 && margin.sections.isNotEmpty()
        showBar().ready(if (inNote) "Drag it, pinch and twist it, or take it across to the Bible"
            else if (beside) "Drag it, pinch and twist it, or take it across into a note"
            else if (page.layer.pending?.surface?.kind == SurfaceKind.STICKY_NOTE) "Drag it, pinch and twist it. It can hang off the edge" else "Drag it, pinch and twist it")
    }

    /** [o] in the note that lies under its middle, clear of the divider, the note's clipping and the notes after it. */
    private fun inNote(o: PlacedObject): Placed? {
        val was = margin.sectionOf(o)
        val sec = sectionNear(was?.let { margin.screenY(it.originY + o.centre.y) } ?: (margin.height / 2f)) ?: return null
        val dx = if (was == null) 0.0 else was.originX - sec.originX; val dy = if (was == null) 0.0 else was.originY - sec.originY
        val at = o.withSurface(o.surface.copy(parent = sec.note.section)).placedAt(xMm = o.xMm + dx, yMm = o.yMm + dy)
        val a = at.area(); val end = sec.placed.bottom - sec.originY
        return at.placedAt(xMm = at.xMm + maxOf(a.minX, Overhang.CLEAR_MM) - a.minX, yMm = at.yMm + a.minY.coerceIn(Overhang.CLEAR_MM, maxOf(Overhang.CLEAR_MM, end)) - a.minY)
    }

    /** Where something [size] starts in the note [sec]: under all that is there, brought into view. */
    private fun startIn(sec: MarginView.Section, size: MmSize): Pair<Double, Double> {
        val laid = margin.layer.on(sec.note.section).maxOfOrNull { it.area().maxY } ?: 0.0
        val top = maxOf(sec.ink.maxOfOrNull { it.first.bounds.maxY } ?: 0.0, laid) + 2.0
        val from = margin.screenY(sec.originY + top); val to = margin.screenY(sec.originY + top + size.height)
        if (from < page.chromeTopPx || to > margin.height * 0.8f) margin.glideTo(sec.originY + top, maxOf(page.chromeTopPx, margin.height * 0.3f))
        return 2.0 to top
    }

    /** Lays down what is being placed, on the paper under its middle: one undo step. */
    fun placeNew(): Boolean {
        val layer = placingLayer() ?: return false
        val o = layer.pending ?: return false
        val n = notebook
        // It may hang off the edge, but enough of it stays on paper however far it was dragged (OBJECT-27).
        val at: Placed = if (n != null) {
            val v = n.view
            v.restingPlace(o)?.second ?: run {
                // Beside every page: drawn in to the nearest.
                val i0 = v.indexOf(o.parent).coerceAtLeast(0); val i = v.pageIndexAt(v.pageY(i0) + o.centre.y)
                val p = v.pages.getOrNull(i) ?: return false
                Overhang.drawnIn(o.withSurface(o.surface.copy(parent = p.id)).placedAt(yMm = o.yMm + v.pageY(i0) - v.pageY(i)), v.areaOf(i))
            }
        } else if (layer === page.layer) Overhang.drawnIn(o, page.layout?.let { MmRect(0.0, 0.0, it.widthMm, it.heightMm) } ?: return false)
        else inNote(o) ?: return false
        val parent = at.parent
        val now = System.currentTimeMillis()
        val laid = ClipGestures.gentleSnap(at.withSurface(at.surface.copy(orderKey = Placed.stackKeyOf(now), createdAt = now, modifiedAt = now))) as PlacedObject
        val add = Op.AddObject(laid)
        if (n != null) n.doc.perform(Edit(Id.new(now), n.book.id, n.input.materialize(parent) + add))
        else doc.perform(Edit(Id.new(now), bible.id, listOf(add)))
        layer.land(laid); layer.tellHeld(laid)
        layer.pending = null
        input.placing = null
        hideBar(); refreshUndo()
        return true
    }

    /** Another scroll came on screen: what is still being placed comes along, to the middle of it. */
    fun carryPlacing() {
        if (notebook != null) return
        val l = placingLayer() ?: return
        val s = page.surface ?: return
        val o = l.pending!!
        val (x, y) = page.toSurface(page.width / 2f, page.height / 2f); val c = o.centre
        l.pending = null
        page.layer.pending = o.withSurface(o.surface.copy(parent = s)).placedAt(xMm = o.xMm + x - c.x, yMm = o.yMm + y - c.y) as PlacedObject
    }

    private fun showBar(): PlaceBar {
        val b = placeBar ?: PlaceBar(context, onPlace = { placeNew() }, onCancel = { held.cancel() }).also {
            placeBar = it; it.elevation = Ui.dp(context, 30f)
            screen.addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                // Clear of Android's own bar, which draws over the app.
                bottomMargin = (screen.rootWindowInsets?.let { @Suppress("DEPRECATION") it.systemWindowInsetBottom } ?: 0) + Ui.dp(context, 28f).toInt()
            })
        }
        return b
    }

    fun hideBar() { placeBar?.let { screen.removeView(it) }; placeBar = null }
}
