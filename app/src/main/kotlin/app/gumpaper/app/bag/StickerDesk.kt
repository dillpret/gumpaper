package app.gumpaper.app.bag

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.CoverPen
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ToolType
import app.gumpaper.ink.Strokes

/**
 * Drawing a sticker of your own (Section 9.2): a blank card under the satchel, drawn on with
 * whatever pens, pencils and markers are picked from it or from the bag behind its buckle, and
 * rubbed out with the eraser there (owner, 2026-12-23). What is drawn becomes the sticker, cut
 * round its edge; the card itself does not.
 */
@SuppressLint("ViewConstructor")
internal class StickerDesk(
    context: Context,
    private val bag: BagAtHand.Bag,
    meshes: Strokes.MeshCache,
    /** Given the drawing trimmed to its ink, and its size in millimetres. */
    onMade: (Bitmap, MmSize) -> Unit,
    onCancel: () -> Unit,
) : FrameLayout(context) {
    private fun styleOf(i: BagContents.Item) = i.stationery.style?.let(bag.art.styleOf) as? BrushStyle
    /** The pen it begins with: the first at hand that shows up on the card. */
    private val firstPen: BagContents.Item? = bag.contents().let { c -> (c.quickSlots + c.inkTools()).let { all -> all.firstOrNull { i -> styleOf(i)?.let { CoverPen.shows(it, CARD) } == true } ?: all.firstOrNull { styleOf(it) != null } } }
    private var pen: BrushStyle = firstPen?.let(::styleOf) ?: BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.6f)
    internal var inHand: BagContents.Item? = firstPen
        private set
    val scratch = ScratchSheet(context, meshes, MmSize(CARD_MM, CARD_MM)) { pen }
    private val hint = TextView(context).apply {
        typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); gravity = Gravity.CENTER; text = HOW
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.pill) }
        val p = Ui.dp(context, 8f).toInt(); setPadding(p * 2, p, p * 2, p)
    }
    internal val atHand: BagAtHand

    init {
        setBackgroundColor(Ui.palette.bench)
        isClickable = true
        val gap = Ui.dp(context, 10f).toInt(); val fill = LinearLayout.LayoutParams.MATCH_PARENT; val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            fun put(v: View, space: Int = gap) = addView(v, LinearLayout.LayoutParams(wrap, wrap).apply { if (childCount > 0) leftMargin = space })
            put(Ui.iconPill(context, IconDrawable.Icon.UNDO, "Undo") { scratch.undo() })
            put(Ui.iconTextPill(context, IconDrawable.Icon.SPONGE, "Wipe the card") { scratch.sponge() })
            put(Ui.cancelPill(context, "make no sticker") { onCancel() }, gap * 3)
            put(Ui.iconTextPill(context, IconDrawable.Icon.DONE, "Make the sticker") {
                val made = scratch.drawing(PX_PER_MM)?.let(::trim)
                if (made == null) say("Draw something first.") else onMade(made, MmSize(made.width / PX_PER_MM, made.height / PX_PER_MM))
            })
        }
        val under = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(FrameLayout(context).apply { addView(scratch, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }, LinearLayout.LayoutParams(fill, 0, 1f))
            addView(hint, LinearLayout.LayoutParams(wrap, wrap).apply { setMargins(gap * 2, gap, gap * 2, 0) })
            addView(row, LinearLayout.LayoutParams(wrap, wrap).apply { setMargins(gap, gap, gap, gap * 2) })
        }
        addView(under, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        atHand = BagAtHand(this, bag, ::pick)
        firstPen?.let(atHand::holding)
        atHand.rule(scratch, { if (scratch.erasing) null else pen }, { true }) { scratch.pxPerMm }
        scratch.eraserPx = bag.eraser.px
        scratch.onInk = { if (hint.text != HOW && scratch.strokes > 0) hint.text = HOW }
        setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION") run {
                // The satchel hangs over the top of the bench; the card lies clear below it.
                atHand.inset(insets.systemWindowInsetTop)
                under.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop + Ui.dp(context, 72f).toInt(), insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
    }

    /** Picked from the satchel or the open bag: only what draws or rubs out does anything to a sticker. */
    internal fun pick(item: BagContents.Item) {
        val style = styleOf(item)
        when {
            item.stationery.tool == ToolType.ERASER -> if (inHand?.stationery?.id == item.stationery.id) atHand.offerEraserSizes() else { scratch.erasing = true; hold(item) }
            style != null -> { pen = style; scratch.erasing = false; hold(item) }
            else -> say("A sticker is drawn with pens, pencils and markers.")
        }
    }
    private fun hold(item: BagContents.Item) { inHand = item; atHand.holding(item); hint.text = HOW }
    private fun say(words: String) { hint.text = words; hint.announceForAccessibility(words) }

    /** Back: closes the open bag, if it is open. */
    fun back() = atHand.back()

    override fun onDetachedFromWindow() { atHand.release(); super.onDetachedFromWindow() }

    companion object {
        const val CARD_MM = 60.0
        const val PX_PER_MM = 20.0
        private const val CARD = 0xFFFBF7EC.toInt()
        private const val HOW = "Draw your sticker on the card with anything from your bag. It is cut out round what you draw."

        /** [b] cut down to what is drawn on it, or null when nothing is. */
        fun trim(b: Bitmap): Bitmap? {
            val w = b.width; val row = IntArray(w)
            var x0 = w; var x1 = -1; var y0 = b.height; var y1 = -1
            for (y in 0 until b.height) {
                b.getPixels(row, 0, w, 0, y, w, 1)
                val a = row.indexOfFirst { it ushr 24 > 8 }; if (a < 0) continue
                x0 = minOf(x0, a); x1 = maxOf(x1, row.indexOfLast { it ushr 24 > 8 }); if (y < y0) y0 = y; y1 = y
            }
            return if (x1 < 0) null else Bitmap.createBitmap(b, x0, y0, x1 - x0 + 1, y1 - y0 + 1)
        }
    }
}
