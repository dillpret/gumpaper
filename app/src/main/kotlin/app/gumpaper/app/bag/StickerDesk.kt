package app.gumpaper.app.bag

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import app.gumpaper.app.pictures.LookCell
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.Inside
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.StickerStart
import app.gumpaper.store.Workshop

/**
 * Making a sticker of your own (Section 9.2, TOOL-15): a blank card decorated just like a cover,
 * with the satchel over it and the whole bag behind its buckle, so its tools are never one long
 * list. Beside it is what only a sticker has: the shape it starts from, what fills it and its
 * border. What is on the card becomes the sticker, cut round its edge; the card itself does not.
 */
@SuppressLint("ViewConstructor")
internal class StickerDesk(
    context: Context,
    private val workshop: Workshop,
    bag: BagAtHand.Bag,
    pictures: PictureDesk?,
    private val onMade: (StickerCard.Made) -> Unit,
    onCancel: () -> Unit,
) : FrameLayout(context) {
    internal val card = StickerCard(bag.art)
    /** The card, under the satchel. */
    internal val board: DecorBoard
    private val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, Ui.dp(context, 10f).toInt(), 0) }
    private val scroll = ScrollView(context).apply { addView(controls); isScrollbarFadingEnabled = false; isVerticalFadingEdgeEnabled = true }
    private val rows = BenchRows(context, controls)
    private val box = workshop.swatchBox()

    init {
        setBackgroundColor(Ui.palette.bench)
        isClickable = true
        val gap = Ui.dp(context, 10f).toInt(); val fill = LinearLayout.LayoutParams.MATCH_PARENT; val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(gap * 3 / 2, gap, gap * 3 / 2, gap)
            addView(Ui.title(context, "Your sticker", 22f).apply { gravity = Gravity.START })
            addView(scroll, LinearLayout.LayoutParams(fill, 0, 1f).apply { topMargin = gap })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, gap, 0, 0)
                addView(Ui.cancelPill(context, "make no sticker") { onCancel() })
                addView(Ui.iconTextPill(context, IconDrawable.Icon.DONE, "Make the sticker") { make() }.apply { contentDescription = "Make the sticker" }, LinearLayout.LayoutParams(wrap, wrap).apply { leftMargin = gap })
            })
        }
        board = DecorBoard(context, workshop, card.wearer { redraw() }, bag, pictures, store = card, over = this, onClose = null)
        // The open bag takes the place of what only a sticker has (BAG-22).
        board.onBag = { open -> panel.visibility = if (open) View.GONE else View.VISIBLE }
        // The card is where the eye is, and what belongs to it on the side of the writing hand, clear of the satchel.
        val upright = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val split = LinearLayout(context).apply {
            orientation = if (upright) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (upright) { addView(board, LinearLayout.LayoutParams(fill, 0, 0.58f)); addView(panel, LinearLayout.LayoutParams(fill, 0, 0.42f)) }
            else {
                addView(board, LinearLayout.LayoutParams(0, fill, 1f))
                addView(panel, if (bag.leftHanded) 0 else 1, LinearLayout.LayoutParams(Ui.dp(context, 372f).toInt(), fill))
            }
        }
        // Under the satchel, which the board hung over all of this.
        addView(split, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        setOnApplyWindowInsetsListener { _, i ->
            @Suppress("DEPRECATION") run {
                panel.setPadding(panel.paddingLeft, gap + if (upright) 0 else i.systemWindowInsetTop, panel.paddingRight, gap + i.systemWindowInsetBottom)
                board.dispatchApplyWindowInsets(if (upright) i.replaceSystemWindowInsets(0, i.systemWindowInsetTop, 0, 0) else i)
            }
            i
        }
        build()
    }

    private fun redraw() { board.redraw() }

    // ---- What only a sticker has ----

    private var built: StickerPlan? = null
    private val changed = { if (built?.let { it.start to it.inside } != card.plan.let { it.start to it.inside }) build() else controls.invalidate() }

    private fun plan(done: Boolean = true, f: (StickerPlan) -> StickerPlan) = card.plan(f(card.plan), done)

    private fun build() {
        val at = scroll.scrollY
        built = card.plan
        rows.clear()
        rows.group("Start from") {
            rows.cells(STARTS.map { (s, name) ->
                val look = s?.let { ObjectLook(shape = CutShape.FREE, cut = small(it)) } ?: ObjectLook()
                s to LookCell(context, name, look, traced = s == null) { plan { it.copy(start = s) } }
            }, 4, { card.plan.start }) { c, on -> (c as LookCell).on(on) }
        }
        if (card.plan.start != null) rows.group("Shape colour") { rows.colours("Shape colour", box, { emptyList() }, { card.plan.startArgb }) { c, done -> plan(done) { it.copy(startArgb = c) } } }
        StickerRows.inside(context, rows, box, { card.plan.inside }, { card.plan.borderArgb }, { card.plan.insideArgb }, { i -> plan { it.copy(inside = i) } }) { c, done -> plan(done) { it.copy(insideArgb = c) } }
        StickerRows.border(rows, box, { card.plan.borderMm }, { card.plan.borderArgb }, { mm, done -> plan(done) { it.copy(borderMm = mm) } }) { c, done -> plan(done) { it.copy(borderArgb = c) } }
        scroll.post { scroll.scrollTo(0, at) }
    }

    /** [s] as large as the other little samples are. */
    private fun small(s: StickerStart): Outline = s.outline(SAMPLE_MM, SAMPLE_MM / StickerCard.CARD_MM * 1.1)

    /** Scrolls the choices by a share of their length (for checks and screenshots). */
    internal fun scrollControls(share: Float) { scroll.scrollTo(0, (controls.height * share).toInt()) }

    // ---- Making it ----

    private var making = false
    internal fun make() {
        if (making) return
        board.finishTyping()
        making = true
        card.make { made ->
            making = false
            if (made == null) board.say("Draw something first, or start from a shape.") else if (isAttachedToWindow) onMade(made)
        }
    }

    /** Back: what is open over the card first; false when the desk itself should go. */
    fun back() = board.back()

    override fun onAttachedToWindow() { super.onAttachedToWindow(); card.addListener(changed) }
    override fun onDetachedFromWindow() { card.removeListener(changed); card.release(); super.onDetachedFromWindow() }

    companion object {
        private const val SAMPLE_MM = 24.0
        private val STARTS: List<Pair<StickerStart?, String>> = listOf(null to "Nothing", StickerStart.LABEL to "Label", StickerStart.TAG to "Tag", StickerStart.CIRCLE to "Circle",
            StickerStart.STAR to "Star", StickerStart.HEART to "Heart", StickerStart.RECTANGLE to "Rectangle")

        /** The look of the sticker made of [m], its picture kept as [picture]. */
        fun lookOf(m: StickerCard.Made, picture: String) = ObjectLook(picture = picture, shape = if (m.edge == null) CutShape.RECT else CutShape.FREE, cut = m.edge,
            borderMm = m.plan.borderMm, borderArgb = m.plan.borderArgb, inside = m.plan.inside, insideArgb = m.plan.insideArgb)
    }
}
