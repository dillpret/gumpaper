package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.SatchelLook
import app.gumpaper.core.model.BrushStyle

/**
 * The satchel's cover flap with the quick slots on it (BAG-06; owner, 2026-12-20): a strip of the
 * satchel's own leather with eight stitched loops, each holding one tool upright at life size,
 * and a star tab at the start that is the bag's cover. The quick slots are real places like any
 * other in the bag, so the same flap is drawn closed at the top of the study screen, flipped up
 * above the open bag, and in the workshop, where tools are dragged in and out of the loops.
 *
 * Everything is in face millimetres with x = 0 at the flap's start (the star end) and y = 0 at
 * its lower edge, so the flap runs from y = -[H] to 0 and tool tips poke a little below it.
 */
object CoverFlap {
    /** The flap's width: the bag face's. */
    val W = BagFace.FACE_W.toFloat()
    /** The flap's height above its lower edge. */
    const val H = 40f
    /** The star tab at the start: the bag's cover (tap to open or close the bag). */
    const val STAR_W = 26f
    /** How far a held tool's tip pokes below the flap's lower edge. */
    const val POKE = 5f
    /** How much further the tool in hand is drawn raised out of its loop. */
    const val RAISE = 6f
    /** Where the slots start, after the star tab. */
    private const val SLOTS_X = STAR_W + 4f
    val PITCH = (W - SLOTS_X - 3f) / SLOTS
    const val SLOTS = 8
    /** The loop band across each slot, above the flap's lower edge. */
    private const val LOOP_TOP = -15f
    private const val LOOP_BOTTOM = -8f

    /** Slot [i]'s centre x. */
    fun slotX(i: Int) = SLOTS_X + PITCH * (i + 0.5f)

    /** Slot [i]'s cell: the whole flap height plus the poking tips, for taps and drops. */
    fun slotRect(i: Int, out: RectF = RectF()) = out.apply { set(SLOTS_X + PITCH * i, -H, SLOTS_X + PITCH * (i + 1), POKE + RAISE + 2f) }

    /** The star tab: the bag's cover. */
    fun starRect(out: RectF = RectF()) = out.apply { set(0f, -H, STAR_W, 9f) }

    /** The slot under a point, or the nearest gap to drop into: 0..[SLOTS]-1, or -1 off the flap. */
    fun slotAt(x: Float, y: Float): Int {
        if (y < -H - 4f || y > POKE + RAISE + 6f || x < SLOTS_X - 2f || x > W + 2f) return -1
        return ((x - SLOTS_X) / PITCH).toInt().coerceIn(0, SLOTS - 1)
    }

    fun onStar(x: Float, y: Float) = x in -2f..STAR_W + 2f && y in -H - 2f..11f

    /** A tool's top-left offset in the slot so its tip pokes [POKE] (plus [raise]) below the flap. */
    fun toolTop(item: BagContents.Item, raise: Float = 0f) = POKE + raise - ToolArt.size(item.stationery.tool).lengthMm

    private val leather = Paint(Paint.ANTI_ALIAS_FLAG)
    private val darker = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x38000000 }
    private val stitch = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99F3E3C8.toInt(); strokeWidth = 0.5f; pathEffect = DashPathEffect(floatArrayOf(2f, 1.5f), 0f) }
    private val emptyLoop = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x55F3E3C8; strokeWidth = 0.45f; pathEffect = DashPathEffect(floatArrayOf(1.4f, 1.2f), 0f) }
    private val r = RectF()

    /**
     * Draws the flap. [visibleTop] clips it from above (the satchel shows only its lower part at
     * the screen edge). [chosen] is drawn raised; [ghost] (dragged out, or in hand elsewhere) is
     * drawn faded in its loop; [skip] is left out (lifted under a finger). [dropAt] lights a slot
     * a tool is being dragged over. Returns each filled slot's cell with its item.
     */
    fun draw(
        canvas: Canvas, slots: List<BagContents.Item>, look: SatchelLook, styleOf: (Id) -> BrushStyle?,
        visibleTop: Float = -H, chosen: Id? = null, ghost: Id? = null, skip: Id? = null, dropAt: Int = -1,
        showEmpty: Boolean = true, label: app.gumpaper.core.bag.LabelInk? = null,
    ): List<Pair<RectF, BagContents.Item>> {
        leather.color = look.argb
        darker.color = ToolArt.mix(look.argb, 0xFF000000.toInt(), 0.28f)
        val top = maxOf(-H, visibleTop)
        val right = if (showEmpty) W else (slotX(slots.size - 1) + PITCH / 2 + 3f).coerceAtLeast(STAR_W + 8f)
        // The flap itself, its lower corners rounded; it continues up past [visibleTop].
        r.set(0.6f, top - 6f, right + 0.6f, 1.4f); canvas.drawRoundRect(r, 6f, 6f, shadow)
        r.set(0f, top - 6f, right, 0f); canvas.drawRoundRect(r, 6f, 6f, leather)
        texture(canvas, r, look.material)
        r.set(2.5f, top - 6f, right - 2.5f, -2.5f); canvas.drawRoundRect(r, 4f, 4f, stitch)
        // The star tab: a strap of the same leather hanging a little lower, with a stitched star.
        r.set(3f, -14f, STAR_W - 2f, 8.5f); canvas.drawRoundRect(r.apply { offset(0.5f, 0.8f) }, 4f, 4f, shadow)
        r.set(3f, -14f, STAR_W - 2f, 8.5f); canvas.drawRoundRect(r, 4f, 4f, darker)
        r.inset(1.6f, 1.6f); canvas.drawRoundRect(r, 3f, 3f, stitch)
        TabIcons.draw(canvas, "star", STAR_W / 2f + 0.5f, -2.5f, 10f, 0xE6F6E3B4.toInt())
        // The bag's handwritten name sits on the flap above the star, where there is room.
        if (label != null && !label.isEmpty && top < -26f) LabelArt.draw(canvas, label, RectF(3f, -H + 2f, STAR_W - 2f, -16f))
        val out = ArrayList<Pair<RectF, BagContents.Item>>()
        canvas.save(); canvas.clipRect(0f, top, W + 40f, 40f)
        for (i in 0 until SLOTS) {
            val x = slotX(i)
            val it = slots.getOrNull(i)
            if (it == null) {
                if (showEmpty) { r.set(x - PITCH / 2 + 3f, LOOP_TOP, x + PITCH / 2 - 3f, LOOP_BOTTOM); canvas.drawRoundRect(r, 2f, 2f, emptyLoop) }
                if (i == dropAt) highlight(canvas, i)
                continue
            }
            val id = it.stationery.id
            if (id != skip) {
                val raise = if (id == chosen) RAISE else 0f
                val faded = id == ghost
                if (faded) canvas.saveLayerAlpha(null, 80)
                canvas.save(); canvas.translate(x, toolTop(it, raise))
                // A tool wider than the slot (the eraser) is drawn a little smaller to fit.
                val s = ToolArt.size(it.stationery.tool)
                val fit = ((PITCH - 4f) / s.widthMm).coerceAtMost(1f)
                if (fit < 1f) canvas.scale(fit, fit, 0f, s.lengthMm)
                ToolArt.draw(canvas, it.stationery.tool, it.stationery.style?.let(styleOf))
                canvas.restore()
                if (faded) canvas.restore()
            }
            // The loop over the tool's barrel holds it to the flap.
            r.set(x - PITCH / 2 + 3f, LOOP_TOP + 0.6f, x + PITCH / 2 - 3f, LOOP_BOTTOM + 0.9f); canvas.drawRoundRect(r, 2f, 2f, shadow)
            r.set(x - PITCH / 2 + 3f, LOOP_TOP, x + PITCH / 2 - 3f, LOOP_BOTTOM); canvas.drawRoundRect(r, 2f, 2f, darker)
            r.inset(1f, 1f); canvas.drawRoundRect(r, 1.5f, 1.5f, stitch)
            if (i == dropAt) highlight(canvas, i)
            out += slotRect(i) to it
        }
        canvas.restore()
        return out
    }

    private val weave = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 0.3f }

    /** BAG-17: the material's surface: canvas weave or felt fibres; leather is left smooth. */
    fun texture(canvas: Canvas, rect: RectF, material: SatchelLook.Material) {
        if (material == SatchelLook.Material.LEATHER) return
        canvas.save(); canvas.clipRect(rect)
        if (material == SatchelLook.Material.CANVAS) {
            weave.color = 0x1E000000
            var x = rect.left; while (x < rect.right) { canvas.drawLine(x, rect.top, x, rect.bottom, weave); x += 1.3f }
            weave.color = 0x16FFFFFF
            var y = rect.top; while (y < rect.bottom) { canvas.drawLine(rect.left, y, rect.right, y, weave); y += 1.3f }
        } else {
            val rnd = java.util.Random(7)
            repeat((rect.width() * rect.height() / 1.6f).toInt().coerceAtMost(3000)) { i ->
                val x = rect.left + rnd.nextFloat() * rect.width(); val y = rect.top + rnd.nextFloat() * rect.height()
                val a = rnd.nextFloat() * 6.28f
                weave.color = if (i % 2 == 0) 0x22FFFFFF else 0x1A000000
                canvas.drawLine(x, y, x + Math.cos(a.toDouble()).toFloat() * 0.8f, y + Math.sin(a.toDouble()).toFloat() * 0.8f, weave)
            }
        }
        canvas.restore()
    }

    private val drop = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f; color = 0xFFFFF3D6.toInt() }

    private fun highlight(canvas: Canvas, i: Int) {
        val x = slotX(i)
        r.set(x - PITCH / 2 + 1.5f, LOOP_TOP - 2f, x + PITCH / 2 - 1.5f, LOOP_BOTTOM + 2f); canvas.drawRoundRect(r, 3f, 3f, drop)
    }

    /**
     * The tool in hand when it is not in a quick slot, drawn just past the flap's end and raised
     * like a slotted one (owner, 2026-12-20: there was no sign of what was in use). [x] is its
     * centre; [tipY] where its tip ends.
     */
    fun drawActive(canvas: Canvas, item: BagContents.Item, styleOf: (Id) -> BrushStyle?, x: Float, tipY: Float) {
        val s = ToolArt.size(item.stationery.tool)
        val st = item.stationery.style?.let(styleOf)
        canvas.save(); canvas.translate(x, tipY - s.lengthMm)
        ToolArt.drawShadow(canvas, item.stationery.tool, st, 1.2f, 1.6f)
        ToolArt.draw(canvas, item.stationery.tool, st)
        canvas.restore()
    }

    /** Where the active tool sits past the flap's end, given how many slots are shown. */
    fun activeX(shownSlots: Int, item: BagContents.Item?): Float {
        val w = item?.let { ToolArt.size(it.stationery.tool).widthMm } ?: 12f
        val end = if (shownSlots >= SLOTS) W else slotX(shownSlots - 1) + PITCH / 2 + 3f
        return end.coerceAtLeast(STAR_W + 8f) + 5f + w / 2
    }

}
