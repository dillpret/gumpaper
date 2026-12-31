package app.gumpaper.app.create

import android.content.res.Resources
import app.gumpaper.core.MmSize
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.PageSize
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The tablet's landscape screen in millimetres, for the "Screen" page size (NOTE-04). */
internal fun screenMm(r: Resources): MmSize = r.displayMetrics.let { m ->
    val w = m.widthPixels / (m.xdpi / 25.4); val h = m.heightPixels / (m.ydpi / 25.4)
    MmSize(maxOf(w, h).roundToInt().toDouble(), minOf(w, h).roundToInt().toDouble())
}

/**
 * Sizes of notebook pages (NOTE-03, NOTE-04), never smaller than [least]: what is on the pages of
 * a notebook that is bound already (CREATE-12).
 */
internal class PageSizes(private val screen: MmSize, private val least: MmSize = MmSize(0.0, 0.0)) {
    /** The paper sizes that hold everything, upright or sideways. */
    val offered: List<PageSize> = PageSize.entries.filter { s ->
        when (s) {
            PageSize.CUSTOM -> true
            PageSize.SCREEN -> holds(screen.width, screen.height)
            else -> holds(s.widthMm, s.heightMm) || holds(s.heightMm, s.widthMm)
        }
    }

    private fun holds(w: Double?, h: Double?) = (w ?: least.width) >= least.width && (h ?: least.height) >= least.height

    val widths = custom(least.width, 600.0)
    val heights = custom(least.height, 900.0)
    private fun custom(least: Double, most: Double) = maxOf(50.0, up(least)).let { OptionRows.Range(it, maxOf(most, it), STEP) { v -> "${v.roundToInt()} mm" } }
    private fun up(mm: Double) = ceil(mm / STEP) * STEP

    fun ofSize(b: NotebookBinding, code: String) = resized(b) { it.withSize(PageSize.entries.first { s -> s.code == code }, screen) }

    /** Turned upright or [sideways], or null where something would no longer fit. */
    fun turned(b: NotebookBinding, sideways: Boolean): NotebookBinding? = resized(b, fit = false) { it.withLandscape(sideways) }.takeIf { holds(it.widthMm, it.heightMm) }

    fun endlessHeight(b: NotebookBinding, on: Boolean) = fitted(b.copy(heightMm = if (on) null else sized(b).heightMm))
    fun endlessWidth(b: NotebookBinding, on: Boolean) = fitted(b.copy(widthMm = if (on) null else sized(b).widthMm))

    /** [b], turned or made larger if something on its pages needs that. */
    private fun fitted(b: NotebookBinding): NotebookBinding {
        if (holds(b.widthMm, b.heightMm)) return b
        if (b.widthMm != null && b.heightMm != null && b.sizeCode != PageSize.SCREEN.code) b.withLandscape(!b.landscape).let { if (holds(it.widthMm, it.heightMm)) return it }
        return b.copy(sizeCode = PageSize.CUSTOM.code, widthMm = b.widthMm?.coerceAtLeast(up(least.width)), heightMm = b.heightMm?.coerceAtLeast(up(least.height)))
    }

    /** [b] with [to] done to its size; a side that is endless stays so. */
    private fun resized(b: NotebookBinding, fit: Boolean = true, to: (NotebookBinding) -> NotebookBinding): NotebookBinding {
        val n = finite(to(sized(b)))
        return n.copy(widthMm = n.widthMm.takeIf { b.widthMm != null }, heightMm = n.heightMm.takeIf { b.heightMm != null }).let { if (fit) fitted(it) else it }
    }

    /** [b]'s size code as a finite page, for giving an endless side an end again. */
    private fun sized(b: NotebookBinding): NotebookBinding {
        if (b.widthMm != null && b.heightMm != null) return b
        return PageSize.entries.firstOrNull { it.code == b.sizeCode && it != PageSize.CUSTOM }?.let { finite(b).withSize(it, screen) } ?: finite(b)
    }

    /** An endless side of [b] ends, where an A5 page does. */
    private fun finite(b: NotebookBinding) = b.copy(widthMm = b.widthMm ?: PageSize.A5.widthMm, heightMm = b.heightMm ?: PageSize.A5.heightMm)

    private companion object { const val STEP = 5.0 }
}

/** How large the pages are and how they are gone through; [note] is said above it all. */
internal fun OptionRows<NotebookBinding>.pages(sizes: PageSizes, note: String? = null) = group("Pages") {
    note?.let(::explain)
    endlessSides(sizes)
    goingThrough()
    paperSize(sizes)
    pageNumbers()
}

private fun OptionRows<NotebookBinding>.endlessSides(sizes: PageSizes) {
    choice("endless", "Page height", "Every page can end at a set height or go on downwards for ever, so that nothing you write runs out of room. Endless pages are shown one at a time and turned with the arrows at the top.",
        listOf("tall finite" to "Fixed", "tall infinite" to "Endless"), { if (it.heightMm == null) "tall infinite" else "tall finite" }) { b, v -> sizes.endlessHeight(b, v == "tall infinite") }
    choice("endless", "Page width", "Every page can end at a set width or go on to the right for ever.",
        listOf("wide finite" to "Fixed", "wide infinite" to "Endless"), { if (it.widthMm == null) "wide infinite" else "wide finite" }) { b, v -> sizes.endlessWidth(b, v == "wide infinite") }
}

private fun OptionRows<NotebookBinding>.paperSize(sizes: PageSizes) {
    choice("size", "Page size", "Paper sizes as in a stationery shop. Screen matches this tablet held sideways.",
        sizes.offered.map { it.code to it.label }, { it.sizeCode }, enabled = { it.widthMm != null || it.heightMm != null }) { b, v -> sizes.ofSize(b, v) }
    choice("turn", "Orientation", "Upright (portrait) or sideways (landscape) pages.",
        listOf("portrait" to "Upright", "landscape" to "Sideways"), { if (it.landscape) "landscape" else "portrait" },
        enabled = { it.sizeCode != PageSize.SCREEN.code && (it.widthMm != null || it.heightMm != null) && sizes.turned(it, !it.landscape) != null }) { b, v -> sizes.turned(b, v == "landscape") ?: b }
    slider("Custom width", "Any width in millimetres.", sizes.widths, { it.widthMm ?: 0.0 },
        enabled = { it.sizeCode == PageSize.CUSTOM.code && it.widthMm != null }, hides = true) { b, v -> b.copy(widthMm = v) }
    slider("Custom height", "Any height in millimetres.", sizes.heights, { it.heightMm ?: 0.0 },
        enabled = { it.sizeCode == PageSize.CUSTOM.code && it.heightMm != null }, hides = true) { b, v -> b.copy(heightMm = v) }
}
