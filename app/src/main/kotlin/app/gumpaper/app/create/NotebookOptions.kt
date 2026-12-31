package app.gumpaper.app.create

import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding
import kotlin.math.roundToInt

/*
 * The choices of a notebook that are offered both when it is bound and afterwards (CREATE-08,
 * CREATE-12): none of them moves anything written on its pages.
 */

/** The light or the dark look a notebook can start from (CREATE-09). */
internal fun notebookLook(night: Boolean) = if (night) NotebookBinding.dark() else NotebookBinding()

/**
 * This notebook on paper [argb] (CREATE-14). Going from light to dark paper or back, its ruling and
 * margin line become the other look's, and [from]'s own again where [from] was that light or dark.
 * Writing done on the other kind of paper is kept readable.
 */
internal fun NotebookBinding.onPaper(argb: Int, from: NotebookBinding): NotebookBinding {
    val night = BibleBinding.dark(argb); val next = copy(paperArgb = argb)
    if (night == this.night) return next
    val home = night == from.night; val look = if (home) from else notebookLook(night)
    return next.copy(rulingArgb = look.rulingArgb, marginLineArgb = look.marginLineArgb, inkReads = !home || from.inkReads)
}

/** Paper and ruling; [from] is how a [bound] notebook is now. */
internal fun OptionRows<NotebookBinding>.notebookPaper(from: NotebookBinding, bound: Boolean = false) = group("Paper") {
    swatches("Paper colour", if (bound) "The colour of every page. Going from light to dark paper or back, the ruling changes with it." else "The colour of every page.", NotebookWorkshop.PAPERS, { it.paperArgb }) { b, c -> if (bound) b.onPaper(c, from) else b.copy(paperArgb = c) }
    if (bound) keepReadable({ it.inkReads }) { b, v -> b.copy(inkReads = v) }
    choice("texture", "Paper texture", "A faint grain fixed to the paper.", PaperTexture.KINDS, { it.paperTexture }) { b, v -> b.copy(paperTexture = v) }
    choice("ruling", "Ruling", "Blank, lined, squared or dotted paper. Guides are lines with a broken one halfway between, to keep small letters even. Slanted dots lie in triangles, for drawing.",
        RULING_KINDS, { it.ruling }) { b, v -> b.copy(ruling = v) }
    slider("Ruling spacing", "Distance between lines, squares or dots." + if (bound) " Writing stays where it is, so on another spacing it no longer stands on the lines." else "", OptionRows.Range(4.0, 12.0, 0.5) { "%.1f mm".format(it) }, { it.rulingSpacingMm },
        enabled = { it.ruling != "blank" }) { b, v -> b.copy(rulingSpacingMm = v) }
    swatches("Ruling colour", "The colour of the lines, squares or dots.", NotebookWorkshop.RULINGS, { it.rulingArgb }, enabled = { it.ruling != "blank" }) { b, c -> b.copy(rulingArgb = NotebookWorkshop.soft(c)) }
    toggle("Two columns", "Parts the ruling down the middle of each page.", { it.twoColumns }, enabled = { it.widthMm != null }) { b, v -> b.copy(twoColumns = v) }
}

internal val RULING_KINDS = listOf("blank" to "Blank", "lines" to "Lines", "guides" to "Guides", "grid" to "Grid", "dots" to "Dots", "slanted" to "Slanted dots")

/** What frames the ruling of each page (CREATE-13): the margin line, rules at head and foot, and blank sides. */
internal fun OptionRows<NotebookBinding>.pageFrame() = group("Margins") {
    toggle("Margin line", "A coloured line down the left of each page.", { it.marginLine }) { b, v -> b.copy(marginLine = v) }
    slider("Margin line from the edge", "How far in the margin line stands from the left edge of the page.", OptionRows.Range(8.0, 80.0, 1.0, ::inMm), { it.marginLineMm }, enabled = { it.marginLine }, hides = true) { b, v -> b.copy(marginLineMm = v) }
    swatches("Margin line colour", "The colour of the margin line.", NotebookWorkshop.MARGIN_LINES, { it.marginLineArgb }, enabled = { it.marginLine }, hides = true) { b, c -> b.copy(marginLineArgb = NotebookWorkshop.soft(c, NotebookWorkshop.MARGIN_LINES)) }
    toggle("Rule across the top", "A line across the head of each page, with room above it for a title or a date.", { it.headRule }) { b, v -> b.copy(headRule = v) }
    toggle("Rule across the foot", "A line across the foot of each page.", { it.footRule }, enabled = { it.heightMm != null }, hides = true) { b, v -> b.copy(footRule = v) }
    toggle("Same blank paper on every side", "Leaves the same strip of paper without ruling on all four sides. Turn it off to choose each side.", { it.blankEven }, enabled = { it.ruling != "blank" }) { b, v ->
        b.copy(blankEven = v, blankRightMm = b.blankLeftMm, blankTopMm = b.blankLeftMm, blankFootMm = b.blankLeftMm)
    }
    fun side(name: String, help: String, get: (NotebookBinding) -> Double, there: (NotebookBinding) -> Boolean, set: (NotebookBinding, Double) -> NotebookBinding) =
        slider(name, help, OptionRows.Range(0.0, 50.0, 1.0, ::inMm), get, enabled = { it.ruling != "blank" && there(it) }, hides = true, set = set)
    side("Blank sides", "How much paper is left without ruling on every side.", { it.blankLeftMm }, { it.blankEven }) { b, v -> b.copy(blankLeftMm = v) }
    side("Blank left", "Paper without ruling on the left.", { it.blankLeftMm }, { !it.blankEven }) { b, v -> b.copy(blankLeftMm = v) }
    side("Blank right", "Paper without ruling on the right.", { it.blankRightMm }, { !it.blankEven && it.widthMm != null }) { b, v -> b.copy(blankRightMm = v) }
    side("Blank top", "Paper without ruling at the top.", { it.blankTopMm }, { !it.blankEven }) { b, v -> b.copy(blankTopMm = v) }
    side("Blank foot", "Paper without ruling at the foot.", { it.blankFootMm }, { !it.blankEven && it.heightMm != null }) { b, v -> b.copy(blankFootMm = v) }
}

private fun inMm(v: Double) = "${v.roundToInt()} mm"

internal fun OptionRows<NotebookBinding>.notebookCover() = group("Cover") {
    swatches("Cover colour", "Shows in the bag and peeks out behind the pages. Can be changed after binding.", NotebookWorkshop.COVERS, { it.coverArgb }) { b, c -> b.copy(coverArgb = c) }
    choice("material", "Cover material", "Leather, cloth, linen or kraft card.", COVER_MATERIALS, { it.coverMaterial }) { b, v -> b.copy(coverMaterial = v) }
}

internal fun OptionRows<NotebookBinding>.goingThrough() =
    choice("structure", "Going through the pages", "One long scroll puts the pages one under another. One page at a time shows a single page, turned with the arrows at the top. You can switch at any time.",
        listOf("scroll" to "One long scroll", "single" to "One page at a time"), { if (it.onePage) "single" else "scroll" }, enabled = { it.heightMm != null }, hides = true) { b, v -> b.copy(onePage = v == "single") }

internal fun OptionRows<NotebookBinding>.pageNumbers() =
    toggle("Page numbers", "Small numbers at the foot of each page.", { it.pageNumbers }, enabled = { it.heightMm != null }, hides = true) { b, v -> b.copy(pageNumbers = v) }

/** Whether writing follows the paper (CREATE-14): the owner's choice for every book. */
internal fun <B : Any> OptionRows<B>.keepReadable(get: (B) -> Boolean, set: (B, Boolean) -> B) =
    toggle("Keep the writing readable", "Shows writing that would be hard to see on the paper lighter or darker, in the same colour. Your ink itself stays as you wrote it, so on its old paper it looks as it did. This goes for new writing in this book too.", get, set = set)

internal val COVER_MATERIALS = listOf("leather" to "Leather", "cloth" to "Cloth", "linen" to "Linen", "kraft" to "Kraft card")
