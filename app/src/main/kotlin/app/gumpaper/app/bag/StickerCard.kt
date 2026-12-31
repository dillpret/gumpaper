package app.gumpaper.app.bag

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.Laid
import app.gumpaper.core.model.Contour
import app.gumpaper.core.model.Inside
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.StickerStart
import app.gumpaper.ink.TileContent
import app.gumpaper.ink.TileRenderer
import app.gumpaper.ink.toPath
import app.gumpaper.text.decor.Decor
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.floor

/** What is chosen for a sticker beside its drawing (TOOL-15). */
internal data class StickerPlan(
    /** The shape it starts from, or null for a bare card. */
    val start: StickerStart? = null, val startArgb: Int = 0xFFE8B4A0.toInt(),
    val borderMm: Double = 1.5, val borderArgb: Int = ObjectLook.WHITE,
    val inside: Inside = Inside.BORDER, val insideArgb: Int = 0xFFF2D04A.toInt(),
) {
    /** What lies behind the drawing, for whatever on it shows something through. */
    val behindArgb: Int get() = if (inside == Inside.COLOUR) insideArgb else borderArgb
}

/**
 * The blank card a sticker is made on (TOOL-15), in memory until it is made: the shape it starts
 * from, what is written on it, what is stuck on it, and how it is filled and edged, all in one
 * line of undo steps. It is decorated like a cover ([DecorBoard]). Its border and its inside show
 * under the drawing as soon as the pen is up, found on another thread.
 */
internal class StickerCard(private val art: BagArt) : DecorStore {
    val id = Id.new()
    private class State(val plan: StickerPlan, val ink: LabelInk, val laid: Laid?)
    private var now = State(StickerPlan(), LabelInk.BLANK, null)
    private val before = ArrayList<State>(); private val after = ArrayList<State>()
    private val listeners = ArrayList<() -> Unit>()

    // ---- What is on it ----

    /** A plan shown while its colour or width is still being tried, or null. */
    private var trying: StickerPlan? = null
    val plan get() = trying ?: now.plan

    /** Shows [p]; [done]: it is settled on, one undo step. */
    fun plan(p: StickerPlan, done: Boolean) {
        trying = p.takeIf { !done }
        if (done) step(State(p, now.ink, now.laid)) else { trace(); listeners.toList().forEach { it() } }
    }

    private fun step(next: State) {
        if (next.plan == now.plan && next.ink === now.ink && next.laid === now.laid) { changed(); return }
        before += now; after.clear(); now = next; changed()
    }
    private fun changed() { trying = null; trace(); listeners.toList().forEach { it() } }

    override fun label(owner: Id) = now.ink
    override fun laid(owner: Id) = now.laid
    override fun setLabel(owner: Id, ink: LabelInk) = step(State(now.plan, ink, now.laid))
    override fun setDecor(owner: Id, decor: Decor, ink: LabelInk?) {
        val laid = decor.encode()?.let { b -> Laid(b, decor.pieces.filter { it.ink.hasInk }.associate { it.id to it.ink }) }
        val same = laid == null && now.laid == null || laid != null && now.laid?.sameAs(laid) == true
        step(State(now.plan, ink ?: now.ink, if (same) now.laid else laid))
    }
    override val canUndo get() = before.isNotEmpty()
    override val canRedo get() = after.isNotEmpty()
    override fun undo() { val was = before.removeLastOrNull() ?: return; after += now; now = was; changed() }
    override fun redo() { val next = after.removeLastOrNull() ?: return; before += now; now = next; changed() }
    override fun addListener(l: () -> Unit) { listeners += l }
    override fun removeListener(l: () -> Unit) { listeners -= l }

    val blank: Boolean get() = now.plan.start == null && !now.ink.hasInk && now.laid == null

    // ---- Drawing it ----

    private val face = BagFace(art)
    private val renderer = TileRenderer(art.meshes)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** As something to decorate up close; [redraw] when its border was found. */
    fun wearer(redraw: () -> Unit): DecorBoard.Wearer {
        var working = false
        found = redraw
        val size = CARD_MM.toFloat()
        val ink = DecorBoard.Ink(art.meshes, { _, _ -> DecorBoard.Spot(id, now.ink) { x, y -> floatArrayOf(x, y) } }) { owner, base, line, decor -> working = owner != null; face.showWorking(owner, base, line, decor) }
        return DecorBoard.Wearer(id, DecorBoard.Kind.CARD, size, size, RectF(EDGE_MM, EDGE_MM, size - EDGE_MM, size - EDGE_MM), CARD, ink = ink) { c, k, d ->
            drawCard(c)
            face.pxPerMm = k
            face.drawWorn(c, worn(), face.shown(id, now.ink), if (working) face.shown(id, now.laid) else d)
        }
    }

    private fun drawCard(c: Canvas) {
        val s = CARD_MM.toFloat(); val r = 2.5f
        paint.style = Paint.Style.FILL
        paint.color = if (Ui.palette.dark) 0x40000000 else 0x24000000; c.drawRoundRect(0.3f, 0.9f, s + 0.3f, s + 0.9f, r, r, paint)
        paint.color = CARD; c.drawRoundRect(0f, 0f, s, s, r, r, paint)
        val cut = cut; val p = plan
        if (cut != null) {
            // The sticker's paper as it will be, with the card showing where it stays see-through.
            c.save()
            if (p.inside == Inside.CLEAR) c.clipOutPath(cut.edge)
            if (p.borderMm > 0) { paint.color = p.borderArgb or OPAQUE; c.drawPath(cut.border, paint) }
            c.restore()
            // Under the drawing's own soft edge, as on the finished sticker.
            if (p.borderMm > 0 && p.inside == Inside.CLEAR) { paint.style = Paint.Style.STROKE; paint.strokeWidth = SEAM_MM; c.drawPath(cut.edge, paint); paint.style = Paint.Style.FILL }
            if (p.inside != Inside.CLEAR) { paint.color = p.behindArgb or OPAQUE; c.drawPath(cut.edge, paint) }
        }
        drawStart(c, p)
    }

    private fun drawStart(c: Canvas, p: StickerPlan) {
        val start = p.start ?: return
        paint.style = Paint.Style.FILL; paint.color = p.startArgb or OPAQUE
        c.drawPath(start.outline(CARD_MM).toPath(), paint)
    }

    private fun worn(): DecorArt.Worn = plan.let { p ->
        DecorArt.Worn(id, CARD_MM.toFloat(), CARD_MM.toFloat(), 0f, p.behindArgb or OPAQUE, DecorArt.stampOf(now.ink) * 31 + p.hashCode()) { c -> drawStart(c, p); drawInk(c, UNDER_PX) }
    }

    private fun drawInk(c: Canvas, k: Double) { if (now.ink.hasInk) renderer.draw(c, ALL, k, TileContent(null, art.decor.ink.portions(now.ink))) }

    /** All that was put on it, by itself on clear paper at [k] pixels per millimetre. */
    private fun content(k: Double): Bitmap {
        val px = (CARD_MM * k).toInt(); val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(out); c.scale(k.toFloat(), k.toFloat())
        drawStart(c, now.plan); drawInk(c, k)
        art.decor.draw(c, worn(), art.decor.decor(id, now.laid), k.toFloat())
        return out
    }

    // ---- Its edge ----

    /** Where it will be cut: round its drawing, and round its border. */
    private class Cut(val edge: Path, val border: Path)
    private var cut: Cut? = null
    /** The state [edge] was found for. */
    private var edgeOf: State? = null
    private var edge: Outline? = null
    private var asked = 0
    private var found: () -> Unit = {}
    private val worker = Executors.newSingleThreadExecutor { Ui.worker("gumpaper-sticker", it).apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    private fun trace() {
        val mine = ++asked; val state = now; val mm = plan.borderMm
        if (blank) { cut = null; edge = null; edgeOf = null; found(); return }
        // Only the border changed: the drawing's own edge is known already.
        val known = edge.takeIf { edgeOf?.let { it.ink === state.ink && it.laid === state.laid && it.plan.start == state.plan.start } == true }
        val alpha = if (known == null) alphaOf(content(TRACE_PX)) else null
        worker.execute {
            if (mine != asked) return@execute
            val o = known ?: round(alpha!!, TRACE_PX)
            val made = o?.let { Cut(it.toPath(), (if (mm > 0) Contour.grown(it, mm) else it).toPath()) }
            main.post { if (mine == asked) { edge = o; edgeOf = state; cut = made; found() } }
        }
    }

    private class Alpha(val a: IntArray, val w: Int, val h: Int)
    private fun alphaOf(b: Bitmap): Alpha {
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        for (i in px.indices) px[i] = px[i] ushr 24
        return Alpha(px, b.width, b.height)
    }

    /** The edge of what is drawn with all it goes round, in millimetres from the corner of [a], or null when there is nothing solid. */
    private fun round(a: Alpha, k: Double): Outline? =
        Contour.around(a.a, a.w, a.h, (GAP_MM * k).toFloat()).map { Contour.simplify(it, 0.3) }.filter { it.size >= 6 }
            .map { r -> DoubleArray(r.size) { (r[it] / k).coerceIn(0.0, (if (it % 2 == 0) a.w else a.h) / k) } }.takeIf { it.isNotEmpty() }?.let(::Outline)

    // ---- Making it ----

    /** The finished drawing cut down to what is on it, the edge it is cut along (null: its own rectangle) and its size in millimetres. */
    class Made(val drawn: Bitmap, val edge: Outline?, val plan: StickerPlan) {
        val widthMm get() = drawn.width / PX_PER_MM
        val heightMm get() = drawn.height / PX_PER_MM
    }

    /** Makes the sticker and hands it over on the UI thread, or null when nothing can be seen on the card. */
    fun make(got: (Made?) -> Unit) {
        val drawn = trim(content(PX_PER_MM)); val p = now.plan
        if (drawn == null) { got(null); return }
        // Its edge is found at half the size, which is still ten points to a millimetre.
        val half = Bitmap.createScaledBitmap(drawn, (drawn.width / 2).coerceAtLeast(1), (drawn.height / 2).coerceAtLeast(1), true)
        worker.execute { val e = round(alphaOf(half), PX_PER_MM / 2); main.post { got(Made(drawn, e, p)) } }
    }

    fun release() { asked++; found = {}; worker.shutdown() }

    companion object {
        const val CARD_MM = 60.0
        const val PX_PER_MM = 20.0
        /** A little darker than white, so that a white border shows on it. */
        private const val CARD = 0xFFE4DAC4.toInt()
        private const val OPAQUE = 0xFF000000.toInt()
        private const val EDGE_MM = 1.5f
        private const val TRACE_PX = 8.0
        private const val SEAM_MM = 0.24f
        private const val UNDER_PX = 10.0
        /** Lines that end this close to each other go round what is between them. */
        private const val GAP_MM = 3.0
        /** A sticker is at least this large each way (Sheet). */
        private const val LEAST_MM = 5.2
        private val ALL = MmRect(-10.0, -10.0, CARD_MM + 10, CARD_MM + 10)

        /** [b] cut down to what is drawn on it, or null when nothing is. */
        private fun trim(b: Bitmap): Bitmap? {
            val w = b.width; val row = IntArray(w)
            var x0 = w; var x1 = -1; var y0 = b.height; var y1 = -1
            for (y in 0 until b.height) {
                b.getPixels(row, 0, w, 0, y, w, 1)
                val a = row.indexOfFirst { it ushr 24 > 8 }; if (a < 0) continue
                x0 = minOf(x0, a); x1 = maxOf(x1, row.indexOfLast { it ushr 24 > 8 }); if (y < y0) y0 = y; y1 = y
            }
            if (x1 < 0) return null
            val least = ceil(LEAST_MM * PX_PER_MM).toInt()
            fun from(a: Int, z: Int, all: Int) = if (z - a + 1 >= least) a else floor((a + z + 1 - least) / 2.0).toInt().coerceIn(0, all - least)
            val left = from(x0, x1, w); val top = from(y0, y1, b.height)
            return Bitmap.createBitmap(b, left, top, maxOf(x1 - x0 + 1, least), maxOf(y1 - y0 + 1, least))
        }
    }
}
