package app.gumpaper.app.create

import app.gumpaper.app.surface.CoverPeek
import app.gumpaper.core.model.Legible
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.store.Reach
import app.gumpaper.store.Rebinding
import app.gumpaper.text.layout.BibleBinding
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * The choices of a Bible that are offered both when it is bound and afterwards (CREATE-08,
 * CREATE-12): none of them moves a letter of its text or anything written beside it.
 */

internal fun OptionRows<BibleBinding>.bibleCover() = group("Cover") {
    swatches("Cover colour", "The colour of the book in your bag, and the thin edge of cover that peeks out behind the pages while you read. Covers can still be decorated after binding.", CoverPeek.COLOURS, { it.coverArgb }) { b, c -> b.copy(coverArgb = c) }
    choice("material", "Cover material", "What the cover is made of. It changes the cover's grain in your bag and behind the pages.", COVER_MATERIALS, { it.coverMaterial }) { b, v -> b.copy(coverMaterial = v) }
}

/** The paper of the pages; [from] is how a [bound] Bible is now. */
internal fun OptionRows<BibleBinding>.biblePaper(from: BibleBinding, bound: Boolean = false) = group("Paper") {
    swatches("Paper colour", "The colour of every page. Picking a dark paper switches the print to light ink so it stays readable.", BindingWorkshop.PAPER_COLOURS, { it.paperArgb }) { b, c -> if (bound) b.onPaper(c, from) else b.copy(paperArgb = c).readableOnPaper() }
    if (bound) keepReadable({ it.inkReads }) { b, v -> b.copy(inkReads = v) }
    choice("texture", "Paper texture", "A faint grain in the paper, like real paper stock. Smooth has none.",
        PaperTexture.KINDS, { it.paperTexture }) { b, v -> b.copy(paperTexture = v) }
}

internal fun OptionRows<BibleBinding>.printColours() = group("Ink colours") {
    swatches("Text", "The colour of the Bible text.", BindingWorkshop.TEXT_COLOURS, { it.bodyArgb }) { b, c -> b.copy(bodyArgb = c) }
    swatches("Verse numbers", "The colour of verse numbers.", BindingWorkshop.ACCENT_COLOURS, { it.verseNumberArgb }) { b, c -> b.copy(verseNumberArgb = c) }
    swatches("Headings", "The colour of section headings and Psalm titles.", BindingWorkshop.TEXT_COLOURS + BindingWorkshop.ACCENT_COLOURS.take(4), { it.headingArgb }) { b, c -> b.copy(headingArgb = c) }
    swatches("Words of Christ", "The colour used when words of Christ are printed in red.", BindingWorkshop.RED_COLOURS, { it.christArgb }, enabled = { it.redLetters }) { b, c -> b.copy(christArgb = c) }
    swatches("Chapter numbers", "The colour of chapter numbers.", BindingWorkshop.ACCENT_COLOURS, { it.chapterNumberArgb }) { b, c -> b.copy(chapterNumberArgb = c) }
}

/** Blank paper beside the text of a bound Bible: narrower only as far as nothing lies there ([least]), and [from] is how it is now. */
internal fun OptionRows<BibleBinding>.sideMargins(least: Reach.Margins, from: BibleBinding) = group("Page margins") {
    fun range(least: Double, now: Double) = ceil(min(least, now)).let { OptionRows.Range(it, max(50.0, ceil(now)), 1.0) { v -> "${v.roundToInt()} mm" } }
    explain("The blank paper beside the text can be wider, or narrower as far as nothing is written or placed on it.")
    slider("Left margin", "Blank paper to the left of the text, on the page itself. The text and everything on the page stay where they are.", range(least.left, Rebinding.blankLeft(from)), Rebinding::blankLeft) { b, v -> b.copy(pageLeftMm = v.takeIf { it != b.marginLeftMm }) }
    slider("Right margin", "Blank paper to the right of the text, on the page itself. The magic margin beside the page is separate.", range(least.right, Rebinding.blankRight(from)), Rebinding::blankRight) { b, v -> b.copy(pageRightMm = v.takeIf { it != b.marginRightMm }) }
}

/** The margin beside the pages; [from] is how a [bound] Bible is now. */
internal fun OptionRows<BibleBinding>.magicMargin(from: BibleBinding = BibleBinding(), bound: Boolean = false) = group("Magic margin") {
    explain("The magic margin is the strip of note paper beside your Bible where notes are written; each note shows a clipping of the verses it is about.")
    // As a billing address can be "same as delivery" (Dillon, 2026-12-30).
    toggle("Same as Bible paper", "The magic margin's paper has the colour and texture of the Bible's pages, and follows them when you change those.", { it.marginLikePage }) { b, v -> b.copy(marginLikePage = v).matched().let { if (bound) it.keepingWriting(b, from) else it } }
    swatches("Margin paper", "The colour of the magic margin's paper.", BindingWorkshop.PAPER_COLOURS + listOf(0xFFF7EFD9.toInt()), { it.marginPaperArgb }, enabled = { !it.marginLikePage }, hides = true) { b, c -> b.copy(marginPaperArgb = c).let { if (bound) it.keepingWriting(b, from) else it } }
    choice("texture", "Margin texture", "A faint grain in the magic margin's paper. Smooth has none.",
        PaperTexture.KINDS, { it.marginTexture }, enabled = { !it.marginLikePage }, hides = true) { b, v -> b.copy(marginTexture = v) }
    choice("ruling", "Margin ruling", "Blank, dotted or lined note paper in the magic margin.", listOf("blank" to "Blank", "dots" to "Dots", "lines" to "Lines"), { it.marginRuling }) { b, v -> b.copy(marginRuling = v) }
}

/**
 * This Bible on paper [argb] (CREATE-14). Going from light to dark paper or back its print takes
 * readable colours, and [from]'s own again where [from] was that light or dark.
 */
internal fun BibleBinding.onPaper(argb: Int, from: BibleBinding): BibleBinding {
    val dark = BibleBinding.dark(argb); val next = copy(paperArgb = argb)
    if (dark == night) return next.matched()
    val printed = if (dark != from.night) next.readableOnPaper() else next.copy(marginPaperArgb = from.marginPaperArgb, bodyArgb = from.bodyArgb,
        verseNumberArgb = from.verseNumberArgb, headingArgb = from.headingArgb, christArgb = from.christArgb, chapterNumberArgb = from.chapterNumberArgb)
    return printed.matched().keepingWriting(this, from)
}

/** Writing done on light paper is kept readable once its paper is dark, and the other way about; [was] is this Bible before the choice just made. */
private fun BibleBinding.keepingWriting(was: BibleBinding, from: BibleBinding): BibleBinding {
    fun kinds(b: BibleBinding) = b.night to BibleBinding.dark(b.marginPaperArgb)
    return if (kinds(this) == kinds(was)) this else copy(inkReads = kinds(this) != kinds(from) || from.inkReads)
}

/**
 * Dark paper wants light print (owner, 2026-12-18: dark-mode people write light inks on greys
 * and dark blues). Switching between light and dark paper swaps any text colour that would no
 * longer read for its counterpart; colours that still read are left alone.
 */
internal fun BibleBinding.readableOnPaper(): BibleBinding {
    val dark = night
    fun fix(c: Int, light: Int, deep: Int) = if (BibleBinding.dark(c) == dark) (if (dark) light else deep) else c
    return copy(
        bodyArgb = fix(bodyArgb, 0xFFECE6DA.toInt(), 0xFF262320.toInt()),
        headingArgb = fix(headingArgb, 0xFFDCE3EE.toInt(), 0xFF2F3A48.toInt()),
        verseNumberArgb = fix(verseNumberArgb, 0xFFC9B48E.toInt(), 0xFF8A7A62.toInt()),
        chapterNumberArgb = fix(chapterNumberArgb, 0xFFE2C28A.toInt(), 0xFF7A3B2E.toInt()),
        christArgb = fix(christArgb, 0xFFF0938A.toInt(), 0xFF9E2B22.toInt()),
        marginPaperArgb = if (BibleBinding.dark(marginPaperArgb) != dark) paperArgb else marginPaperArgb,
    )
}

/** What has to be made out on the pages of [b], as far as it is printed (UX-18). */
internal fun printedOn(b: BibleBinding) = listOfNotNull(
    BookWorkshop.Printed("text", Legible.WORDS, { it.bodyArgb }) { x, c -> x.copy(bodyArgb = c) },
    BookWorkshop.Printed("verse numbers", Legible.MARKS, { it.verseNumberArgb }) { x, c -> x.copy(verseNumberArgb = c) },
    BookWorkshop.Printed<BibleBinding>("headings", Legible.MARKS, { it.headingArgb }) { x, c -> x.copy(headingArgb = c) }.takeIf { b.showHeadings },
    BookWorkshop.Printed<BibleBinding>("words of Christ", Legible.WORDS, { it.christArgb }) { x, c -> x.copy(christArgb = c) }.takeIf { b.redLetters },
    BookWorkshop.Printed("chapter numbers", Legible.MARKS, { it.chapterNumberArgb }) { x, c -> x.copy(chapterNumberArgb = c) },
)
