package app.gumpaper.app.create

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import app.gumpaper.app.bag.swatchBox
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.graph.TrialDesk
import app.gumpaper.core.Id
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.Legible
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.PageSize
import kotlin.math.roundToInt

/**
 * The book-creation workshop for an extra notebook (WU-21, CREATE-02 to CREATE-06, CREATE-08
 * notebook options, NOTE-03, NOTE-04): its options, and live pages drawn by the same paper art as
 * the notebook itself. Every change is saved to the draft at once (CREATE-03); Bind asks first,
 * then freezes size and ruling.
 */
class NotebookWorkshop(
    context: Context,
    graph: AppGraph,
    draft: Book,
    tryOuts: TryOuts,
    private val onBound: (Book) -> Unit,
    private val onLater: () -> Unit,
) : BookWorkshop<NotebookBinding>(context, graph, draft, NotebookShelf.binding(graph.reader, draft.id) ?: NotebookBinding(),
    graph.workshop(draft.bag).swatchBox(), tryOuts) {
    override val preview = NotebookSample(context) { binding }

    /** The tablet's landscape screen in millimetres, for the "Screen" page size (NOTE-04). */
    private val screenMm: MmSize = resources.displayMetrics.let { m ->
        val w = m.widthPixels / (m.xdpi / 25.4); val h = m.heightPixels / (m.ydpi / 25.4)
        MmSize(maxOf(w, h).roundToInt().toDouble(), minOf(w, h).roundToInt().toDouble())
    }

    init {
        lay(Words(
            title = "Bind a notebook",
            about = "The sample shows every change. Size and ruling are fixed once it is bound; every colour can be changed later.",
            look = "Cream paper with dark ruling, or grey paper with light ruling for light inks. Every colour below can still be changed.",
            bind = "Bind notebook",
        ), later = onLater)
    }

    // ---- Light or dark ----

    override fun isNight(b: NotebookBinding) = b.night
    override fun withLook(night: Boolean) = notebookLook(night).let { binding.copy(paperArgb = it.paperArgb, rulingArgb = it.rulingArgb, marginLineArgb = it.marginLineArgb) }
    override fun drawLook(c: Canvas, night: Boolean, w: Float, h: Float) = LookScrap.notebook(c, night, w, h)

    // ---- Options (CREATE-08) ----

    override fun options() { pageOptions(); rows.notebookPaper(NotebookBinding()); rows.notebookCover() }

    private fun pageOptions() = rows.group("Pages") {
        endlessSides()
        rows.goingThrough()
        rows.choice("size", "Page size", "Paper sizes as in a stationery shop. Screen matches this tablet held sideways.",
            PageSize.entries.map { it.code to it.label }, { it.sizeCode }, enabled = { it.widthMm != null || it.heightMm != null }) { b, v ->
            resized(b) { it.withSize(PageSize.entries.first { s -> s.code == v }, screenMm) }
        }
        rows.choice("turn", "Orientation", "Upright (portrait) or sideways (landscape) pages.",
            listOf("portrait" to "Upright", "landscape" to "Sideways"), { if (it.landscape) "landscape" else "portrait" }, enabled = { it.sizeCode != PageSize.SCREEN.code && (it.widthMm != null || it.heightMm != null) }) { b, v ->
            resized(b) { it.withLandscape(v == "landscape") }
        }
        sizeInMm()
        rows.pageNumbers()
    }

    private fun sizeInMm() {
        rows.slider("Custom width", "Any width in millimetres.", OptionRows.Range(50.0, 600.0, 5.0) { "${it.roundToInt()} mm" }, { it.widthMm ?: 0.0 },
            enabled = { it.sizeCode == PageSize.CUSTOM.code && it.widthMm != null }, hides = true) { b, v -> b.copy(widthMm = v) }
        rows.slider("Custom height", "Any height in millimetres.", OptionRows.Range(50.0, 900.0, 5.0) { "${it.roundToInt()} mm" }, { it.heightMm ?: 0.0 },
            enabled = { it.sizeCode == PageSize.CUSTOM.code && it.heightMm != null }, hides = true) { b, v -> b.copy(heightMm = v) }
    }

    private fun endlessSides() {
        rows.choice("endless", "Page height", "Every page can end at a set height or go on downwards for ever, so that nothing you write runs out of room. Endless pages are shown one at a time and turned with the arrows at the top.",
            listOf("tall finite" to "Fixed", "tall infinite" to "Endless"), { if (it.heightMm == null) "tall infinite" else "tall finite" }) { b, v ->
            b.copy(heightMm = if (v == "tall infinite") null else sized(b).heightMm)
        }
        rows.choice("endless", "Page width", "Every page can end at a set width or go on to the right for ever.",
            listOf("wide finite" to "Fixed", "wide infinite" to "Endless"), { if (it.widthMm == null) "wide infinite" else "wide finite" }) { b, v ->
            b.copy(widthMm = if (v == "wide infinite") null else sized(b).widthMm)
        }
    }

    /** [b] with [to] done to its size; a side that is endless stays so. */
    private fun resized(b: NotebookBinding, to: (NotebookBinding) -> NotebookBinding): NotebookBinding {
        val n = finite(to(sized(b)))
        return n.copy(widthMm = n.widthMm.takeIf { b.widthMm != null }, heightMm = n.heightMm.takeIf { b.heightMm != null })
    }

    /** [b]'s size code as a finite page, for giving an endless side an end again. */
    private fun sized(b: NotebookBinding): NotebookBinding {
        if (b.widthMm != null && b.heightMm != null) return b
        return PageSize.entries.firstOrNull { it.code == b.sizeCode && it != PageSize.CUSTOM }?.let { finite(b).withSize(it, screenMm) } ?: finite(b)
    }

    /** An endless side of [b] ends, where an A5 page does. */
    private fun finite(b: NotebookBinding) = b.copy(widthMm = b.widthMm ?: PageSize.A5.widthMm, heightMm = b.heightMm ?: PageSize.A5.heightMm)

    override fun paperOf(b: NotebookBinding) = b.paperArgb
    override fun printed(b: NotebookBinding) = if (b.ruling == "blank") emptyList() else listOf(Printed<NotebookBinding>("ruling", Legible.RULING, { it.rulingArgb }) { x, c -> x.copy(rulingArgb = c) })

    // ---- The sample ----

    /** Another size or shape of page is looked at from its top. */
    override fun redraw(was: NotebookBinding) {
        val b = binding
        if (was.turned != b.turned || was.widthMm != b.widthMm || was.heightMm != b.heightMm) preview.toTop() else preview.invalidate()
    }

    /** The notebook lies over a Bible in the reader, so its sample lies over the one now open. */
    override fun trying(): TrialDesk.Trying? {
        val bible = BibleSetup.firstBible(graph) ?: return null
        val source = bible.textSource ?: return null
        return TrialDesk.Trying(draft.bag, source, BibleShelf.binding(graph.reader, bible.id) ?: BibleBinding(), binding)
    }

    // ---- Leaving and binding ----

    /** Back: the draft is already saved, so just leave, once the full-screen sample is closed. */
    fun back(): Boolean { if (!backInTryOut()) onLater(); return true }

    /** Saved behind with everything else, so it is kept trying while storage is full (SAVE-06). */
    override fun keep(b: NotebookBinding) { graph.saves.submit(PendingWrite("a notebook's choices") { NotebookShelf.saveDraft(it, draft.id, b) }) }

    override fun confirmBind() {
        val b = binding
        val w = b.widthMm?.roundToInt(); val h = b.heightMm?.roundToInt()
        val what = when {
            w == null && h == null -> "pages endless to the right and downwards"
            w == null -> "pages $h mm tall and endless to the right"
            h == null -> "pages $w mm wide and endless downwards"
            else -> "$w by $h mm pages"
        }
        AlertDialog.Builder(context).setTitle("Bind this notebook?")
            .setMessage("It will have $what with ${if (b.ruling == "blank") "blank paper" else "${b.ruling} ruling"}. These can't be changed once it is bound. Its colours and cover can.")
            .setPositiveButton("Bind") { _, _ -> bind() }.setNegativeButton("Not yet", null).show()
    }

    fun bind() {
        val snapshot = binding
        graph.change { NotebookShelf.saveDraft(it, draft.id, snapshot); NotebookShelf.bind(it, draft.id, System.currentTimeMillis(), Id::new) } ?: return
        onBound(draft)
    }

    companion object {
        /** A ruling in [argb]: as see-through as the ones offered, so a mixed colour never overpowers the writing. */
        internal fun soft(argb: Int): Int = RULINGS.firstOrNull { (it xor argb) and 0xFFFFFF == 0 } ?: ((argb and 0xFFFFFF) or 0x55000000)
        val PAPERS = listOf(0xFFFBF7EC, 0xFFFFFFFF, 0xFFF3EAD6, 0xFFEFE6F2, 0xFFE8F0E6, 0xFFE6EEF5, 0xFFF7E3DA, 0xFFD9C9A8, 0xFF2A2D35, 0xFF1F2A3A, 0xFF33302B).map { it.toInt() }
        val RULINGS = listOf(0x553A6EA5, 0x66888888, 0x55B0846B, 0x5582A383, 0x55C0504D, 0x55A9C2E0, 0x66E9E2D0)
        val COVERS = listOf(0xFF3A4E6B, 0xFF2D4A3E, 0xFF7A3B2E, 0xFF5A3A2A, 0xFF8C6D4F, 0xFF2B2B33, 0xFFB5838D, 0xFFD8A94A, 0xFF5D7A8C, 0xFF6B5B95).map { it.toInt() }
    }
}
