package app.gumpaper.app.create

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.TextView
import app.gumpaper.app.bag.swatchBox
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.graph.TrialDesk
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.finiteDouble
import app.gumpaper.core.model.Book
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.store.Settings
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.BundledFonts
import app.gumpaper.text.layout.FontRef
import kotlin.math.roundToInt

/**
 * The book-creation workshop for a Bible (WU-17, CREATE-01 to CREATE-08): its options, and a live
 * sample page with its magic margin that updates as each option changes and always shows every
 * toggled feature (CREATE-04). Every change is saved to the draft at once (CREATE-03); Bind asks
 * first and then freezes the layout (CREATE-05).
 */
class BindingWorkshop(
    context: Context,
    graph: AppGraph,
    draft: Book,
    tryOuts: TryOuts,
    /** First launch: there is no Bible yet, so "Not now" is not offered and one tap binds (CREATE-01). */
    private val firstLaunch: Boolean,
    private val onBound: (Book) -> Unit,
    private val onLater: () -> Unit,
) : BookWorkshop<BibleBinding>(context, graph, draft, BibleShelf.binding(graph.reader, draft.id) ?: BibleBinding(),
    if (firstLaunch) FirstSwatches(graph, draft.bag) else graph.workshop(draft.bag).swatchBox(), tryOuts) {
    private val art = SampleArt(context, graph, draft)
    override val preview = BibleSample(context, art, { binding }, savedShare())
    private var busy: TextView? = null

    /**
     * The magic margin's share of the screen in the sample (owner, 2026-12-19: show the margin at
     * the width it really takes, and let it be resized). Starts where the reader last left it.
     */
    internal var marginShare: Double by preview::marginShare

    private fun savedShare(): Double {
        val saved = graph.reader.meta(Settings.split(portrait))?.split(',')?.getOrNull(0)?.finiteDouble()
        return saved ?: if (portrait) 0.5 else 2.0 / 3
    }

    init {
        rows.face = { id -> runCatching { graph.fonts.typeface(FontRef(id)) }.onFailure { Log.w("GumPaper", "no typeface $id to show", it) }.getOrNull() }
        lay(Words(
            title = if (firstLaunch) "Your first Bible" else "Bind a Bible",
            about = "Choose how it is printed. The sample page shows every change. Once bound, the paper and layout stay as they are, so take your time; covers can still be decorated later.",
            look = if (firstLaunch) "A starting point for the paper, the print, the app's own colours and your starter pens. Every colour can still be changed, mixed and matched."
                else "A starting point for the paper and print. Every colour below can still be changed, mixed and matched.",
            bind = "Bind this Bible",
        ), later = if (firstLaunch) null else ::saveAndLeave)
        preview.retypeset()
    }

    // ---- Light or dark ----

    override fun isNight(b: BibleBinding) = b.night
    override fun withLook(night: Boolean) = binding.withLook(night)

    /** Picks the light or dark look; on first launch the app's own colours follow at once. */
    override fun chooseLook(night: Boolean) {
        super.chooseLook(night)
        if (!firstLaunch) return
        Ui.setThemeChoice(context, if (night) Ui.ThemeChoice.DARK else Ui.ThemeChoice.LIGHT)
        // Recreated once the draft is saved, so the workshop comes back as it was in the new colours.
        if (Ui.palette.dark != night) graph.saveHandler.post { post { (context as? Activity)?.recreate() } }
    }

    override fun drawLook(c: Canvas, night: Boolean, w: Float, h: Float) = LookScrap.bible(c, night, w, h)

    // ---- Options (CREATE-08) ----

    override fun options() { bookOptions(); printOptions() }

    // Owner rule (2026-12-18): words where a choice is permanent and not obvious; each option
    // has a text heading, a faint "?" that explains it, and samples or swatches to pick from.
    private fun bookOptions() {
        rows.bibleCover()
        rows.biblePaper(BibleBinding())

        rows.group("Type") {
            rows.choice("family", "Body typeface", "The typeface for the Bible text. Atkinson Hyperlegible and Lexend are designed to be easy to read, including with dyslexia.",
                FAMILIES, { it.bodyFamily }) { b, v -> b.copy(bodyFamily = v) }
            rows.choice("family", "Heading typeface", "The typeface for section headings and Psalm titles.", FAMILIES, { it.headingFamily }) { b, v -> b.copy(headingFamily = v) }
            rows.slider("Text size", "How big the Bible text is printed. You can still zoom in and out while reading; this sets the size of the print itself.", OptionRows.Range(2.6, 5.4, 0.05) { "%.1f pt".format(it / 0.3528) }, { it.bodySizeMm.toDouble() }) { b, v -> b.copy(bodySizeMm = v.toFloat()) }
            rows.slider("Line spacing", "The space between lines of text. More space leaves room to underline and write between the lines.", OptionRows.Range(1.1, 1.9, 0.02) { "%.2f".format(it) }, { it.lineSpacing }) { b, v -> b.copy(lineSpacing = v) }
        }

        rows.group("Lines and paragraphs") {
            rows.choice("lines", "Line endings", "Justified: both edges of the text are straight, as in most printed Bibles. Ragged right: words are evenly spaced and the right edge is uneven.",
                listOf("j" to "Justified", "r" to "Ragged right"), { if (it.justify) "j" else "r" }) { b, v -> b.copy(justify = v == "j") }
            rows.toggle("Hyphenation", "Breaks long words at the end of a line with a hyphen, so lines have fewer wide gaps.", { it.hyphenate }) { b, v -> b.copy(hyphenate = v) }
            rows.choice("paragraphs", "Paragraphs", "Indented: the first line of each paragraph starts a little further in. Spaced: a small gap between paragraphs instead.",
                listOf("i" to "Indented", "s" to "Spaced"), { if (it.paragraphIndent) "i" else "s" }) { b, v -> b.copy(paragraphIndent = v == "i") }
        }
    }

    private fun printOptions() {
        rows.group("Verses and chapters") {
            rows.choice("verseNumbers", "Verse numbers", "In the text: small raised numbers before each verse. In the margin: numbers sit in the page margin beside the line where the verse starts.",
                listOf("SUPERSCRIPT" to "In the text", "MARGIN" to "In the margin"), { it.verseNumbers.name }) { b, v -> b.copy(verseNumbers = BibleBinding.VerseNumbers.valueOf(v)) }
            rows.toggle("Large chapter numbers", "Starts each chapter with a big number, two lines tall, instead of a small one.", { it.dropChapterNumeral }) { b, v -> b.copy(dropChapterNumeral = v) }
            rows.choice("verseLayout", "Verse layout", "Paragraphs: verses run on as in a printed Bible. One verse per line: every verse starts on a new line, which makes verses easy to find and mark.",
                listOf("PARAGRAPHS" to "Paragraphs", "VERSE_PER_LINE" to "One per line"), { it.verseLayout.name }) { b, v -> b.copy(verseLayout = BibleBinding.VerseLayout.valueOf(v)) }
            rows.slider("Space between verses", "Extra space between verses. Used only with one verse per line.", OptionRows.Range(0.0, 5.0, 0.1) { "%.1f mm".format(it) }, { it.verseGapMm }, enabled = { it.verseLayout == BibleBinding.VerseLayout.VERSE_PER_LINE }) { b, v -> b.copy(verseGapMm = v) }
            rows.choice("chapterPages", "Scroll or pages", "One scroll: each book is one long page you scroll through. Pages: every chapter is its own page with an end, and arrows by the reference move between chapters.",
                listOf("off" to "One scroll", "on" to "Chapter pages"), { if (it.chapterPages) "on" else "off" }) { b, v -> b.copy(chapterPages = v == "on") }
        }

        rows.group("Page layout") {
            rows.slider("Text column", "How wide the column of text is. Narrower columns mean shorter lines and a longer book.", OptionRows.Range(70.0, 170.0, 1.0) { "${it.roundToInt()} mm" }, { it.columnWidthMm }) { b, v -> b.copy(columnWidthMm = v) }
            rows.slider("Left margin", "Blank paper to the left of the text, on the page itself. Handy for notes and drawings right beside the verses.", OptionRows.Range(6.0, 50.0, 1.0) { "${it.roundToInt()} mm" }, { it.marginLeftMm }) { b, v -> b.copy(marginLeftMm = v) }
            rows.slider("Right margin", "Blank paper to the right of the text, on the page itself. The magic margin beside the page is separate and always there.", OptionRows.Range(6.0, 50.0, 1.0) { "${it.roundToInt()} mm" }, { it.marginRightMm }) { b, v -> b.copy(marginRightMm = v) }
        }

        rows.group("Printed in the text") {
            rows.toggle("Section headings and Psalm titles", "Headings such as \"The Beatitudes\" and the titles above Psalms. They are not part of the original text.", { it.showHeadings }) { b, v -> b.copy(showHeadings = v) }
            rows.toggle("Small caps for LORD", "Prints LORD in small capitals where the Hebrew has God's name, as most English Bibles do.", { it.smallCapsLord }) { b, v -> b.copy(smallCapsLord = v) }
            rows.toggle("Words of Christ in red", "Prints the words Jesus speaks in red, as in a red-letter Bible.", { it.redLetters }) { b, v -> b.copy(redLetters = v) }
            rows.toggle("Footnote markers", "Small raised letters where the translation has a footnote, for example about another reading. Press and hold one with your finger to read its footnote; try it on the sample page.", { it.footnoteMarkers }) { b, v -> b.copy(footnoteMarkers = v) }
            rows.toggle("Cross-reference letters", "Small raised letters, as in a printed reference Bible, marking words where related verses are listed. Press and hold one with your finger to see its list; try it on the sample page.", { it.xrefLetters }) { b, v -> b.copy(xrefLetters = v) }
        }

        rows.printColours()
        rows.magicMargin()
    }

    internal fun nightOrDay(b: BibleBinding) = b.readableOnPaper()

    override fun paperOf(b: BibleBinding) = b.paperArgb
    override fun printed(b: BibleBinding) = printedOn(b)

    // ---- The sample ----

    override fun settled(b: BibleBinding) = b.matched()

    override fun redraw(was: BibleBinding) {
        art.dropClips(was, binding)
        // Turned to a page that shows what was just switched on (CREATE-04): Jesus speaks in Matthew, and LORD is in the Psalms.
        if (binding.redLetters && (!was.redLetters || was.christArgb != binding.christArgb)) preview.show("MAT")
        else if (binding.smallCapsLord && !was.smallCapsLord) preview.show("PSA")
        if (was.layoutOnly() != binding.layoutOnly()) preview.retypeset() else preview.invalidate()
    }

    override fun trying() = draft.textSource?.let { TrialDesk.Trying(draft.bag, it, binding, split = TrialDesk.split(portrait, marginShare), at = preview.place) }
    override fun tried(share: Double?) { if (share != null) marginShare = share }

    // ---- Leaving and binding ----

    /** Back (NAV-11 step 4): the draft is already saved, so just leave. False on first launch: there is nowhere to go. */
    fun back(): Boolean { if (backInTryOut()) return true; if (firstLaunch) return false; saveAndLeave(); return true }

    /** Saved behind with everything else, so it is kept trying while storage is full (SAVE-06). */
    override fun keep(b: BibleBinding) { graph.saves.submit(PendingWrite("a Bible's choices") { BibleShelf.saveDraft(it, draft.id, b) }) }

    private fun saveAndLeave() {
        val b = binding
        keep(b)
        onLater()
    }

    override fun confirmBind() {
        if (firstLaunch && !changed) { bind(); return }
        AlertDialog.Builder(context)
            .setMessage("Binding fixes how this Bible's text is set for good. Its colours, page margins and cover can still be changed later. Bind it now?")
            .setPositiveButton("Bind") { _, _ -> bind() }.setNegativeButton("Not yet", null).show()
    }

    private val main = Handler(Looper.getMainLooper())
    /** Why the last try to bind did not work, as it was said (tests). */
    internal var problem: String? = null
        private set

    /** Binds now; the whole text is typeset on the save thread (CREATE-05). */
    fun bind() {
        if (busy != null) return
        val b = binding
        val status = Ui.title(context, "Setting the type…", 20f).apply { setBackgroundColor(Ui.CARD and 0x00FFFFFF or 0xEE000000.toInt()); isClickable = true; elevation = Ui.dp(context, 20f) }
        busy = status
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        graph.saveHandler.post {
            val result = runCatching { BibleSetup.bind(graph, draft, b, firstLaunch) { done, total -> main.post { status.text = "Setting the type: book $done of $total" } } }
            // Not this view's own queue: that stands still once the view is gone, and the Bible is bound all the same.
            main.post {
                removeView(status); busy = null
                result.onSuccess(onBound).onFailure(::notBound)
            }
        }
    }

    private fun notBound(e: Throwable) {
        Log.w("GumPaper", "the Bible was not bound", e)
        problem = BibleSetup.notBound(e)
        if (isAttachedToWindow) AlertDialog.Builder(context).setMessage(problem).setPositiveButton("OK", null).show()
    }

    companion object {
        val FAMILIES = BundledFonts.all.map { it.id to it.displayName }
        /** Light papers, then night papers: warm and cool greys and dark blues. */
        val PAPER_COLOURS = listOf(0xFFFBF7EC, 0xFFFFFFFF, 0xFFF6F1E4, 0xFFF3EAD7, 0xFFEFE6D2, 0xFFE9DFC8, 0xFFF4EFE9, 0xFFEEF0EA, 0xFFEAF0F2, 0xFFF3ECEF, 0xFFF5EBDD, 0xFFE8E4DA, 0xFFDCD5C5,
            0xFF2E2B27, 0xFF34363C, 0xFF2A2D35, 0xFF232838, 0xFF1C2333, 0xFF26324A, 0xFF2C3A4A).map { it.toInt() }
        /** True for a paper or ink dark enough to need light marks on it. */
        fun isDark(c: Int): Boolean = (0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255)) < 110
        val TEXT_COLOURS = listOf(0xFF262320, 0xFF000000, 0xFF3A3630, 0xFF2B2F38, 0xFF2F3A48, 0xFF3B2E25, 0xFFECE6DA, 0xFFDCE3EE, 0xFFF5F2EA, 0xFFC9D1DD).map { it.toInt() }
        val ACCENT_COLOURS = listOf(0xFF8A7A62, 0xFF7A3B2E, 0xFF9E2B22, 0xFF2F3A48, 0xFF4F7CC4, 0xFF2F6B4F, 0xFFB8860B, 0xFF6A4C93, 0xFFC9B48E, 0xFFE2C28A, 0xFF9FB8D9, 0xFFB7A6E0).map { it.toInt() }
        val RED_COLOURS = listOf(0xFF9E2B22, 0xFFB22222, 0xFFC0392B, 0xFF8B1E1E, 0xFF7A3B2E, 0xFFF0938A, 0xFFE57373).map { it.toInt() }
    }
}
