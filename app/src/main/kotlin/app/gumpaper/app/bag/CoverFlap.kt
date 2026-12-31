package app.gumpaper.app.bag

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import app.gumpaper.app.ui.Shade
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.bag.SatchelLook
import java.util.Random

/**
 * The satchel's cover flap with the quick slots on it (BAG-06; owner, 2026-12-20): a strip of the
 * satchel's own leather with eight stitched loops, each holding one tool upright at life size,
 * and a buckled strap at the start that fastens the bag. The quick slots are real places like any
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
    /** The buckle strap at the start: the bag's fastening (tap to open or close the bag). */
    const val STAR_W = 26f
    /** How far a held tool's tip pokes below the flap's lower edge. */
    const val POKE = 5f
    /** How much further the tool in hand is drawn raised out of its loop. */
    const val RAISE = 6f
    /** Where the slots start, after the buckle strap. */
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

    /** The buckle strap: the bag's fastening. */
    fun starRect(out: RectF = RectF()) = out.apply { set(0f, -H, STAR_W, 9f) }

    /** The slot under a point, or the nearest gap to drop into: 0..[SLOTS]-1, or -1 off the flap. */
    fun slotAt(x: Float, y: Float): Int {
        if (y < -H - 4f || y > POKE + RAISE + 6f || x < SLOTS_X - 2f || x > W + 2f) return -1
        return ((x - SLOTS_X) / PITCH).toInt().coerceIn(0, SLOTS - 1)
    }

    fun onBuckle(x: Float, y: Float) = x in -2f..STAR_W + 2f && y in -H - 2f..11f

    /** A tool's top-left offset in the slot so its tip pokes [POKE] (plus [raise]) below the flap. */
    fun toolTop(item: BagContents.Item, raise: Float = 0f) = POKE + raise - ToolSize.of(item.stationery.tool).lengthMm

    private val leather = Paint(Paint.ANTI_ALIAS_FLAG)
    private val darker = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x38000000 }
    private val stitch = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99F3E3C8.toInt(); strokeWidth = 0.5f; pathEffect = DashPathEffect(floatArrayOf(2f, 1.5f), 0f) }
    private val emptyLoop = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x55F3E3C8; strokeWidth = 0.45f; pathEffect = DashPathEffect(floatArrayOf(1.4f, 1.2f), 0f) }
    private val r = RectF()

    /**
     * Draws the flap. [visibleTop] clips it from above (the satchel shows only its lower part at
     * the screen edge). [chosen] is drawn raised, and so is [out], a ruler lying over the paper; [ghost] (dragged out, or in hand elsewhere) is
     * drawn faded in its loop; [skip] is left out (lifted under a finger). [dropAt] lights a slot
     * a tool is being dragged over. Returns each filled slot's cell with what is in it: a tool, or a
     * holder (BAG-21), which hangs there small ([HolderOnFlap]).
     */
    fun draw(
        canvas: Canvas, contents: BagContents, look: SatchelLook, art: BagArt, names: NameTape.Names,
        visibleTop: Float = -H, chosen: Id? = null, out: Id? = null, ghost: Id? = null, skip: Id? = null, dropAt: Int = -1,
        showEmpty: Boolean = true,
    ): List<Pair<RectF, BagContents.Slotted>> {
        val slots = contents.onFlap
        darker.color = Shade.mix(look.argb, 0xFF000000.toInt(), 0.28f)
        val top = maxOf(-H, visibleTop)
        val right = if (showEmpty) W else (slotX(slots.size - 1) + PITCH / 2 + 3f).coerceAtLeast(STAR_W + 8f)
        // The flap itself, its lower corners rounded; it continues up past [visibleTop].
        r.set(0.6f, top - 6f, right + 0.6f, 1.4f); canvas.drawRoundRect(r, 6f, 6f, shadow)
        bare(canvas, look, top, right)
        val places = ArrayList<Pair<RectF, BagContents.Slotted>>()
        canvas.save(); canvas.clipRect(0f, top, W + 40f, 40f)
        for (i in 0 until SLOTS) {
            val x = slotX(i)
            val it = slots.getOrNull(i)
            if (it == null) {
                if (showEmpty) { r.set(x - PITCH / 2 + 3f, LOOP_TOP, x + PITCH / 2 - 3f, LOOP_BOTTOM); canvas.drawRoundRect(r, 2f, 2f, emptyLoop) }
                if (i == dropAt) highlight(canvas, i)
                continue
            }
            canvas.save(); canvas.translate(x, 0f)
            when (it) {
                is BagContents.Item -> {
                    if (it.id != skip) held(canvas, it, art, names, raised = it.id == chosen || it.id == out, faded = it.id == ghost)
                    band(canvas, loopHalf(it))
                }
                is BagContents.Holder -> if (it.id != skip) hanging(canvas, contents, it, art, names.mirrored)
            }
            canvas.restore()
            if (i == dropAt) highlight(canvas, i)
            places += slotRect(i) to it
        }
        canvas.restore()
        return places
    }

    /** Tool [it] standing in its loop. */
    private fun held(canvas: Canvas, it: BagContents.Item, art: BagArt, names: NameTape.Names, raised: Boolean, faded: Boolean) {
        if (faded) canvas.saveLayerAlpha(null, 80)
        canvas.save(); canvas.translate(0f, toolTop(it, if (raised) RAISE else 0f))
        // A tool wider than the slot (the eraser) is drawn a little smaller to fit.
        val s = ToolSize.of(it.stationery.tool)
        val fit = ((PITCH - 4f) / s.widthMm).coerceAtMost(1f)
        if (fit < 1f) canvas.scale(fit, fit, 0f, s.lengthMm)
        names.draw(canvas, it, art)
        canvas.restore()
        if (faded) canvas.restore()
    }

    /** The loop over a tool's barrel, [half] as wide as the tool, holds it to the flap (owner, 2026-12-20: a fixed strap sat on top of the wider eraser). */
    private fun band(canvas: Canvas, half: Float) {
        r.set(-half, LOOP_TOP + 0.6f, half, LOOP_BOTTOM + 0.9f); canvas.drawRoundRect(r, 2f, 2f, shadow)
        r.set(-half, LOOP_TOP, half, LOOP_BOTTOM); canvas.drawRoundRect(r, 2f, 2f, darker)
        // The band's ends tuck round the tool: a little shade where it bends.
        r.set(-half, LOOP_TOP, -half + 1.6f, LOOP_BOTTOM); canvas.drawRoundRect(r, 1f, 1f, shadow)
        r.set(half - 1.6f, LOOP_TOP, half, LOOP_BOTTOM); canvas.drawRoundRect(r, 1f, 1f, shadow)
        r.set(-half + 1f, LOOP_TOP + 1f, half - 1f, LOOP_BOTTOM - 1f); canvas.drawRoundRect(r, 1.5f, 1.5f, stitch)
    }

    /** Holder [it] in front of its loop, whose ends show at both sides: a band across it would hide what is inside. */
    private fun hanging(canvas: Canvas, contents: BagContents, it: BagContents.Holder, art: BagArt, mirrored: Boolean) {
        val half = PITCH / 2f - 0.8f
        r.set(-half, LOOP_TOP, half, LOOP_BOTTOM); canvas.drawRoundRect(r, 2f, 2f, darker)
        r.set(-half + 0.8f, LOOP_TOP + 1f, half - 0.8f, LOOP_BOTTOM - 1f); canvas.drawRoundRect(r, 1.5f, 1.5f, stitch)
        art.holders.draw(canvas, contents, it, mirrored)
    }

    /** The flap's leather with its stitching and its buckle. */
    private fun bare(canvas: Canvas, look: SatchelLook, top: Float, right: Float) {
        leather.color = look.argb
        darker.color = Shade.mix(look.argb, 0xFF000000.toInt(), 0.28f)
        r.set(0f, top - 6f, right, 0f); canvas.drawRoundRect(r, 6f, 6f, leather)
        texture(canvas, r, look.material)
        r.set(2.5f, top - 6f, right - 2.5f, -2.5f); canvas.drawRoundRect(r, 4f, 4f, stitch)
        // The buckle: a strap of the same leather hanging from the flap through a brass buckle,
        // the satchel's real fastening (owner, 2026-12-20: a stitched star didn't look right).
        buckle(canvas)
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
            val rnd = Random(7)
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

    /** Half the loop band's width round [item]: its drawn width plus a little to wrap it. */
    fun loopHalf(item: BagContents.Item): Float {
        val s = ToolSize.of(item.stationery.tool)
        val drawn = s.widthMm * ((PITCH - 4f) / s.widthMm).coerceAtMost(1f)
        return (drawn / 2f + 2.2f).coerceIn(6f, PITCH / 2f - 0.5f)
    }

    /**
     * The buckle strap: hangs from the flap over its lower edge, through a brass frame with its
     * prong through a punched hole, and its tongue end below.
     */
    private fun buckle(canvas: Canvas) {
        val cx = STAR_W / 2f + 0.5f
        val sw = 12f
        // The strap, shadowed on the flap.
        r.set(cx - sw / 2, -16f, cx + sw / 2, 8.5f); canvas.drawRoundRect(RectF(r).apply { offset(0.5f, 0.9f) }, 2.5f, 2.5f, shadow)
        canvas.drawRoundRect(r, 2.5f, 2.5f, darker)
        r.inset(1.3f, 1.3f); canvas.drawRoundRect(r, 2f, 2f, stitch)
        // The keeper loop above the buckle.
        r.set(cx - sw / 2 - 0.8f, -15f, cx + sw / 2 + 0.8f, -12.4f); canvas.drawRoundRect(r, 1f, 1f, darker); canvas.drawRoundRect(r, 1f, 1f, shadow)
        // The brass frame: a rounded rectangle wider than the strap, lit from the upper left.
        val l = cx - sw / 2 - 2.4f; val rt = cx + sw / 2 + 2.4f; val t = -9.5f; val b = 1.5f
        r.set(l + 0.4f, t + 0.7f, rt + 0.4f, b + 0.7f); brass.shader = null; brass.color = 0x55000000; brass.style = Paint.Style.STROKE; brass.strokeWidth = 2.2f
        canvas.drawRoundRect(r, 2.4f, 2.4f, brass)
        brass.color = 0xFF000000.toInt() // the shader takes the paint's alpha: keep the brass solid
        brass.shader = LinearGradient(l, t, rt, b, intArrayOf(0xFFF3D98B.toInt(), 0xFFC9A24E.toInt(), 0xFF8E6B2A.toInt()), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        r.set(l, t, rt, b); canvas.drawRoundRect(r, 2.4f, 2.4f, brass)
        // The centre bar and the prong through the strap's hole.
        brass.style = Paint.Style.FILL
        r.set(l, (t + b) / 2 - 0.55f, rt, (t + b) / 2 + 0.55f); canvas.drawRoundRect(r, 0.5f, 0.5f, brass)
        brass.shader = null; brass.color = 0xFF2A1A10.toInt(); canvas.drawCircle(cx, 3.6f, 0.9f, brass)
        brass.color = 0xFF000000.toInt()
        brass.shader = LinearGradient(cx - 0.6f, 0f, cx + 0.6f, 0f, intArrayOf(0xFFF3D98B.toInt(), 0xFF8E6B2A.toInt()), null, Shader.TileMode.CLAMP)
        r.set(cx - 0.6f, (t + b) / 2 - 0.4f, cx + 0.6f, 3.8f); canvas.drawRoundRect(r, 0.6f, 0.6f, brass)
        brass.shader = null; brass.style = Paint.Style.FILL
    }

    private val brass = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Lights slot [i] as the drop target, drawn over a still picture of the flap. */
    fun dropHighlight(canvas: Canvas, i: Int) = highlight(canvas, i)

    private fun highlight(canvas: Canvas, i: Int) {
        val x = slotX(i)
        r.set(x - PITCH / 2 + 1.5f, LOOP_TOP - 2f, x + PITCH / 2 - 1.5f, LOOP_BOTTOM + 2f); canvas.drawRoundRect(r, 3f, 3f, drop)
    }

    /**
     * The tool in hand when it is not in a quick slot, drawn just past the flap's end and raised
     * like a slotted one (owner, 2026-12-20: there was no sign of what was in use). [x] is its
     * centre; [tipY] where its tip ends.
     */
    fun drawActive(canvas: Canvas, item: BagContents.Item, art: BagArt, names: NameTape.Names, x: Float, tipY: Float) {
        val s = ToolSize.of(item.stationery.tool)
        canvas.save(); canvas.translate(x, tipY - s.lengthMm)
        art.tools.drawShadow(canvas, item.stationery.tool, item.stationery.style?.let(art.styleOf), 1.2f, 1.6f)
        names.draw(canvas, item, art)
        canvas.restore()
    }

    /** Where the active tool sits past the flap's end, given how many slots are shown. */
    fun activeX(shownSlots: Int, item: BagContents.Item?): Float {
        val w = item?.let { ToolSize.of(it.stationery.tool).widthMm } ?: 12f
        val end = if (shownSlots >= SLOTS) W else slotX(shownSlots - 1) + PITCH / 2 + 3f
        return end.coerceAtLeast(STAR_W + 8f) + 5f + w / 2
    }

}
