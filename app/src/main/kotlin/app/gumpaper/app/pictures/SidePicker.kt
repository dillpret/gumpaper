package app.gumpaper.app.pictures

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.EdgeSides
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.ObjectShape
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.Side
import app.gumpaper.ink.toPath
import kotlin.math.max
import kotlin.math.min

/**
 * The closed "Advanced" section beside an edge choice (OBJECT-32): the piece with the name of its
 * edge on each of its four sides. Tapping a side offers the edges for that side under it. A piece
 * without four sides has no such section.
 */
@SuppressLint("ViewConstructor")
internal class SidePicker(
    context: Context, private val look: () -> ObjectLook, private val size: () -> MmSize,
    private val pick: (Side, CutEdge) -> Unit,
) : LinearLayout(context) {
    /** The side being chosen for. */
    private var side = Side.TOP
    private var open = false
    private val title = Ui.pill(context, "") { open = !open; refresh() }.apply { elevation = 0f }
    private val piece = Piece(context)
    private val chips = Side.entries.associateWith { s ->
        Ui.pill(context, "") { side = s; refresh() }.apply { elevation = 0f; textSize = 13.5f; gravity = Gravity.CENTER; val p = Ui.dp(context, 10f).toInt(); setPadding(p, paddingTop, p, paddingBottom) }
    }
    private val heading = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val cells = CutEdge.entries.associateWith { e -> LookCell(context, LookCard.EDGE_NAMES.getValue(e), ObjectLook(edge = e, seed = 3), false) { pick(side, e); refresh() } }
    private val inside = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        orientation = VERTICAL
        val gap = Ui.dp(context, 8f).toInt(); val wrap = LayoutParams.WRAP_CONTENT; val fill = LayoutParams.MATCH_PARENT
        addView(title, LayoutParams(wrap, wrap).apply { topMargin = gap / 2; bottomMargin = gap / 2 })
        inside.addView(FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 12f); setColor(Ui.palette.desk) }
            val chipW = Ui.dp(context, 92f).toInt(); val chipH = Ui.dp(context, 48f).toInt(); val m = Ui.dp(context, 6f).toInt()
            addView(piece, FrameLayout.LayoutParams(fill, fill).apply { setMargins(chipW + 2 * m, chipH + 2 * m, chipW + 2 * m, chipH + 2 * m) })
            for ((s, chip) in chips) addView(chip, FrameLayout.LayoutParams(chipW, chipH, when (s) {
                Side.TOP -> Gravity.TOP or Gravity.CENTER_HORIZONTAL; Side.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                // The piece's own left and right, whichever way the language reads.
                Side.LEFT -> @Suppress("RtlHardcoded") Gravity.LEFT or Gravity.CENTER_VERTICAL; Side.RIGHT -> @Suppress("RtlHardcoded") Gravity.RIGHT or Gravity.CENTER_VERTICAL
            }).apply { setMargins(m, m, m, m) })
        }, LayoutParams(fill, Ui.dp(context, 228f).toInt()))
        inside.addView(heading, LayoutParams(fill, wrap).apply { topMargin = gap; bottomMargin = gap / 2 })
        cells.values.chunked(3).forEach { some ->
            inside.addView(LinearLayout(context).apply { some.forEachIndexed { i, c -> addView(c, LayoutParams(0, Ui.dp(context, 78f).toInt(), 1f).apply { if (i < 2) rightMargin = gap }) } }, LayoutParams(fill, wrap).apply { bottomMargin = gap })
        }
        addView(inside, LayoutParams(fill, wrap))
        // Sides that already differ are never hidden from the owner.
        open = look().cutSides != null
        refresh()
    }

    /** Opens on [s] (test hook). */
    internal fun show(s: Side) { open = true; side = s; refresh() }

    /** The look changed. */
    fun refresh() {
        val l = look(); val sides = l.sides ?: EdgeSides.of(l.edge)
        visibility = if (l.hasSides) VISIBLE else GONE
        title.text = if (open) "Advanced  \u25B4" else "Advanced  \u25BE"
        title.contentDescription = if (open) "Advanced: an edge for each side, open" else "Advanced: an edge for each side, closed"
        inside.visibility = if (open) VISIBLE else GONE
        for ((s, chip) in chips) {
            val name = LookCard.EDGE_NAMES.getValue(sides.at(s))
            chip.text = name; chip.contentDescription = "${NAMES.getValue(s)}: $name"
            Ui.selected(chip, s == side); chip.isSelected = s == side
        }
        heading.text = NAMES.getValue(side)
        for ((e, cell) in cells) cell.on(sides.at(side) == e)
        piece.of(l)
    }

    /** The piece's shape with its edges, and the side being chosen for marked beside it. */
    private inner class Piece(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var sheet = MmSize(SAMPLE_MM, SAMPLE_MM)
        private var path = Path()
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        /** A small sheet of the proportions of [l], so its edges show as large as on the other choices. */
        fun of(l: ObjectLook) {
            val whole = l.crop?.let { MmSize(it.width, it.height) } ?: size()
            val shape = (whole.width / whole.height).coerceIn(0.5, 2.0)
            val s = if (shape > 1) MmSize(SAMPLE_MM, SAMPLE_MM / shape) else MmSize(SAMPLE_MM * shape, SAMPLE_MM)
            val cut = ObjectLook(shape = l.shape, cornerMm = min(l.cornerMm, max(s.width, s.height) / 7), edge = l.edge, sides = l.sides, seed = if (l.seed == 0) 3 else l.seed)
            sheet = s; path = (ObjectShape.outline(s, cut) ?: Outline.rect(s.width, s.height)).toPath()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (width == 0 || height == 0) return
            val s = sheet; val room = Ui.dp(context, 7f)
            val k = min((width - 2 * room) / s.width, (height - 2 * room) / s.height).toFloat()
            canvas.translate(width / 2f, height / 2f); canvas.scale(k, k); canvas.translate(-s.width.toFloat() / 2, -s.height.toFloat() / 2)
            paint.style = Paint.Style.FILL; paint.color = LookCell.SAMPLE; canvas.drawPath(path, paint)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 0.4f; paint.color = (Ui.INK and 0xFFFFFF) or 0x66000000; canvas.drawPath(path, paint)
            paint.color = Ui.ACCENT; paint.strokeWidth = Ui.dp(context, 3f) / k; paint.strokeCap = Paint.Cap.ROUND
            val w = s.width.toFloat(); val h = s.height.toFloat(); val off = Ui.dp(context, 5f) / k
            when (side) {
                Side.TOP -> canvas.drawLine(0f, -off, w, -off, paint); Side.BOTTOM -> canvas.drawLine(0f, h + off, w, h + off, paint)
                Side.LEFT -> canvas.drawLine(-off, 0f, -off, h, paint); Side.RIGHT -> canvas.drawLine(w + off, 0f, w + off, h, paint)
            }
        }
    }

    private companion object {
        const val SAMPLE_MM = 34.0
        val NAMES = mapOf(Side.TOP to "Top edge", Side.RIGHT to "Right edge", Side.BOTTOM to "Bottom edge", Side.LEFT to "Left edge")
    }
}
