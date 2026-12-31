package app.gumpaper.app.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * Small hand-drawn-feeling icons for controls, so controls show an object instead of an English
 * word (UX-13). Drawn on a 24-unit grid with round ends, like ink lines.
 */
class IconDrawable(private val icon: Icon, private val sizePx: Int, var ink: Int = Ui.INK, var fill: Int = 0) : Drawable() {
    enum class Icon {
        UNDO, REDO, NOTE, CLOSE, DONE, THEME_SYSTEM, THEME_LIGHT, THEME_DARK, RESTORE, THROW_AWAY, EMPTY_BIN, SPONGE, DELETE_NOTE,
        // Stationery bench control groups (UX-13): what each row changes, drawn instead of named.
        COLOUR, SIZE, OPACITY, NIB, PRESSURE, FINISH, BODY, HARDNESS, GRAIN, STRENGTH, MIX, SMOOTH,
        // The crash logbook (ENG-09).
        LOGBOOK,
        // The writing hand (CTRL-01): a mitten-like hand holding a pen, palm facing the screen.
        HAND_RIGHT, HAND_LEFT,
        // The satchel's look (BAG-17).
        SATCHEL,
        // Drawn labels (TOOL-05, BAG-02): a tag with a scribble, and the label eraser.
        LABEL, RUB,
        // The settings card: a cog with rounded teeth.
        SETTINGS,
        // The help guide: a question mark.
        HELP,
        // Edit the bag (BAG-15): a pencil laid across, its tip rounded.
        EDIT,
        // Something to stick down (WU-26).
        STICKER,
        // Make something new: a plus in a soft square.
        MAKE,
        // Share or export (EXPORT-01): a soft tray with an arrow lifting out of it.
        SHARE,
        // Cross references (XREF-01): a slip of paper pulled from a page by a curved arrow.
        XREF,
        // Take a placed object off the page (undoable): a lifting corner.
        REMOVE,
        // Scripture clippings (WU-23): a printed scrap with a scissor cut; tape a strip of tape;
        // untape a strip peeling up; source a small open book with a return arrow.
        CLIP, TAPE, UNTAPE, SOURCE,
        // Hold menus (2026-12-21): duplicate = two sheets, one lying over the other; send to back
        // = a sheet sliding under another.
        COPY, TO_BACK,
        // Pictures (WU-26): a print with hills and a sun.
        PICTURE,
        // Shape and frame: a picture in its frame.
        FRAME,
        // Paste text as a clipping (PASTE-01): a clipboard with printed lines.
        PASTE,
        // A Keepsake's collection (TAG-05): an envelope with a print peeking out.
        KEEPSAKE,
        // Lettering (Section 9.4): a capital with its serifs; lines of type to the left, middle and
        // right; words down a spine one above the other, or running along it; a book on its spine.
        LETTERS, ALIGN_LEFT, ALIGN_CENTRE, ALIGN_RIGHT, STACKED, ALONG, SPINE,
        // All of what lies on the desk in sight (BAG-23): a sheet between four corners.
        WHOLE,
    }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val r = RectF()
    /** Soft corners on every shape: no sharp points (owner, 2026-12-18). */
    private val soft = CornerPathEffect(1.6f)

    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx

    override fun draw(canvas: Canvas) {
        val k = bounds.width() / 24f
        canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat()); canvas.scale(k, k)
        stroke.color = ink; stroke.strokeWidth = 2.2f
        stroke.pathEffect = soft; solid.pathEffect = soft
        path.reset()
        when (icon) {
            Icon.UNDO, Icon.REDO -> {
                if (icon == Icon.REDO) canvas.scale(-1f, 1f, 12f, 12f)
                // A curling arrow back to the left, like a stroke being taken back.
                path.moveTo(8f, 6f); path.lineTo(4f, 10f); path.lineTo(8f, 14f)
                canvas.drawPath(path, stroke)
                path.reset(); path.moveTo(4.5f, 10f); path.lineTo(14f, 10f); path.cubicTo(18.5f, 10f, 20.5f, 13f, 20.5f, 15.5f); path.cubicTo(20.5f, 18.5f, 18f, 20f, 15f, 20f); path.lineTo(11f, 20f)
                canvas.drawPath(path, stroke)
            }
            Icon.NOTE -> {
                // A bookmark tab drawn in the chrome's ink with a bold plus inside: "a new note",
                // legible on light and dark chrome. The colour the note will take is a separate
                // small swatch at its corner (ANNO-14), never the tab itself (owner 2026-12-19:
                // a tab in the pen's colour read badly and hid the plus).
                path.moveTo(2.5f, 6.5f); path.lineTo(16.5f, 6.5f); path.lineTo(21.5f, 12f); path.lineTo(16.5f, 17.5f); path.lineTo(2.5f, 17.5f); path.close()
                stroke.strokeWidth = 1.6f; canvas.drawPath(path, stroke)
                // The plus floats clear of the outline, so it reads as a plus and not a split tab.
                stroke.strokeWidth = 2.3f
                canvas.drawLine(7.5f, 12f, 13.5f, 12f, stroke); canvas.drawLine(10.5f, 9f, 10.5f, 15f, stroke)
                if (fill != 0) {
                    solid.color = Ui.palette.pill; canvas.drawCircle(19f, 19.5f, 4.6f, solid)
                    solid.color = fill or 0xFF000000.toInt(); canvas.drawCircle(19f, 19.5f, 3.4f, solid)
                    stroke.strokeWidth = 0.8f; stroke.color = 0x40000000; canvas.drawCircle(19f, 19.5f, 3.4f, stroke)
                    stroke.color = ink
                }
            }
            Icon.CLOSE -> { canvas.drawLine(6f, 6f, 18f, 18f, stroke); canvas.drawLine(18f, 6f, 6f, 18f, stroke) }
            Icon.DONE -> { path.moveTo(5f, 12.5f); path.lineTo(10f, 17.5f); path.lineTo(19.5f, 7f); canvas.drawPath(path, stroke) }
            // UX-10 theme: half-filled moon (follow the system), a sun (light), a crescent (dark).
            Icon.THEME_SYSTEM -> {
                stroke.strokeWidth = 1.8f; canvas.drawCircle(12f, 12f, 7.5f, stroke)
                r.set(4.5f, 4.5f, 19.5f, 19.5f); solid.color = ink; canvas.drawArc(r, 90f, 180f, true, solid)
            }
            Icon.THEME_LIGHT -> {
                stroke.strokeWidth = 1.8f; canvas.drawCircle(12f, 12f, 4.5f, stroke)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0); val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
                    canvas.drawLine(12f + c * 7.5f, 12f + s * 7.5f, 12f + c * 9.8f, 12f + s * 9.8f, stroke)
                }
            }
            Icon.HAND_RIGHT, Icon.HAND_LEFT -> {
                if (icon == Icon.HAND_LEFT) canvas.scale(-1f, 1f, 12f, 12f)
                // A rounded hand from the side with a pen in it, nib down to the left.
                stroke.strokeWidth = 1.8f
                path.moveTo(10f, 20f); path.cubicTo(7f, 18f, 7f, 13f, 9f, 11f); path.lineTo(12f, 8f)
                path.cubicTo(13.5f, 6.5f, 16f, 6.5f, 17.5f, 8f); path.cubicTo(19.5f, 10f, 19.5f, 14f, 18f, 17f); path.lineTo(16f, 20f)
                canvas.drawPath(path, stroke)
                stroke.strokeWidth = 2.4f; stroke.color = 0xFF7287FD.toInt()
                canvas.drawLine(16f, 4f, 6f, 16.5f, stroke)
                stroke.color = ink; stroke.strokeWidth = 1.4f
                canvas.drawCircle(5.6f, 17.1f, 0.9f, stroke)
            }
            Icon.SATCHEL -> {
                // A small satchel with a flap and handle.
                stroke.strokeWidth = 1.8f
                r.set(4f, 9f, 20f, 20f); canvas.drawRoundRect(r, 3f, 3f, stroke)
                path.moveTo(4.5f, 11f); path.cubicTo(8f, 15f, 16f, 15f, 19.5f, 11f); canvas.drawPath(path, stroke)
                r.set(9f, 4f, 15f, 10f); canvas.drawArc(r, 180f, 180f, false, stroke)
                solid.color = 0xFFC9A54A.toInt(); canvas.drawCircle(12f, 14f, 1.3f, solid)
            }
            Icon.SETTINGS -> {
                // A cog drawn as a ring of soft bumps around a hole: no sharp teeth.
                stroke.strokeWidth = 1.7f
                path.reset()
                val teeth = 8
                for (i in 0 until teeth * 2) {
                    val a = Math.PI * i / teeth
                    val rr = if (i % 2 == 0) 8.6f else 6.6f
                    val x = 12f + (rr * Math.cos(a)).toFloat(); val y = 12f + (rr * Math.sin(a)).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                stroke.pathEffect = CornerPathEffect(1.8f); canvas.drawPath(path, stroke); stroke.pathEffect = soft
                canvas.drawCircle(12f, 12f, 2.8f, stroke)
            }
            Icon.HELP -> {
                path.moveTo(8.2f, 8.6f); path.cubicTo(8.2f, 2.8f, 16.2f, 3f, 16f, 8.4f); path.cubicTo(15.9f, 11.6f, 12f, 11.4f, 12f, 15f)
                canvas.drawPath(path, stroke)
                solid.color = ink; canvas.drawCircle(12f, 19.4f, 1.5f, solid)
            }
            Icon.EDIT -> {
                stroke.strokeWidth = 1.8f
                canvas.save(); canvas.rotate(-45f, 12f, 12f)
                // Barrel, ferrule line, and a cone that ends in a round nub (no perfect points).
                r.set(8.5f, 9.5f, 21f, 14.5f); canvas.drawRoundRect(r, 1.6f, 1.6f, stroke)
                canvas.drawLine(18f, 9.5f, 18f, 14.5f, stroke)
                path.moveTo(8.5f, 9.5f); path.lineTo(4.2f, 11.4f); path.quadTo(3.4f, 12f, 4.2f, 12.6f); path.lineTo(8.5f, 14.5f)
                canvas.drawPath(path, stroke)
                canvas.restore()
            }
            Icon.MAKE -> {
                stroke.strokeWidth = 1.8f
                r.set(4f, 4f, 20f, 20f); canvas.drawRoundRect(r, 4.5f, 4.5f, stroke)
                stroke.strokeWidth = 2.2f
                canvas.drawLine(12f, 8.5f, 12f, 15.5f, stroke); canvas.drawLine(8.5f, 12f, 15.5f, 12f, stroke)
            }
            Icon.SHARE -> {
                stroke.strokeWidth = 1.9f
                path.moveTo(5f, 12.5f); path.lineTo(5f, 18.5f); path.quadTo(5f, 20.5f, 7f, 20.5f); path.lineTo(17f, 20.5f); path.quadTo(19f, 20.5f, 19f, 18.5f); path.lineTo(19f, 12.5f)
                canvas.drawPath(path, stroke)
                stroke.strokeWidth = 2.2f
                canvas.drawLine(12f, 4f, 12f, 15f, stroke)
                path.reset(); path.moveTo(8f, 8f); path.lineTo(12f, 4f); path.lineTo(16f, 8f); canvas.drawPath(path, stroke)
            }
            Icon.XREF -> {
                stroke.strokeWidth = 1.7f
                r.set(3.5f, 4f, 13.5f, 17f); canvas.drawRoundRect(r, 1.8f, 1.8f, stroke)
                canvas.drawLine(6f, 8f, 11f, 8f, stroke); canvas.drawLine(6f, 11f, 10f, 11f, stroke)
                r.set(13f, 11f, 21f, 20.5f); canvas.drawRoundRect(r, 1.6f, 1.6f, stroke)
                stroke.strokeWidth = 1.9f
                path.moveTo(9.5f, 14f); path.quadTo(10.5f, 19f, 15f, 19.5f)
                canvas.drawPath(path, stroke)
            }
            Icon.REMOVE -> {
                // A scrap with its corner lifting off the paper.
                stroke.strokeWidth = 1.8f
                path.moveTo(4f, 6f); path.lineTo(20f, 6f); path.lineTo(20f, 13f); path.lineTo(13f, 20f); path.lineTo(4f, 20f); path.close()
                canvas.drawPath(path, stroke)
                path.reset(); path.moveTo(20f, 13f); path.quadTo(14.5f, 13.5f, 13f, 20f); canvas.drawPath(path, stroke)
            }
            Icon.CLIP -> {
                // A scrap of printed lines with a pinked (zigzag) bottom edge, cut from a page.
                stroke.strokeWidth = 1.7f
                path.moveTo(4f, 16.5f); path.lineTo(4f, 4.5f); path.lineTo(20f, 4.5f); path.lineTo(20f, 16.5f)
                var x = 20f; var up = true
                while (x > 4.2f) { x -= 2f; path.lineTo(maxOf(x, 4f), if (up) 19f else 16.5f); up = !up }
                canvas.drawPath(path, stroke)
                stroke.strokeWidth = 1.5f
                canvas.drawLine(7f, 8.5f, 17f, 8.5f, stroke); canvas.drawLine(7f, 12f, 15f, 12f, stroke)
            }
            Icon.FRAME -> {
                stroke.strokeWidth = 1.8f
                r.set(3f, 3f, 21f, 21f); canvas.drawRoundRect(r, 1.6f, 1.6f, stroke)
                stroke.strokeWidth = 1.5f
                canvas.drawOval(7f, 7f, 17f, 17f, stroke)
            }
            Icon.STICKER -> {
                // A round smiling sticker with its edge peeling up; square ones read as "take it off".
                stroke.strokeWidth = 1.8f
                r.set(3.5f, 3.5f, 20.5f, 20.5f)
                path.arcTo(r, 85f, 280f); path.quadTo(14.5f, 13f, 12.7f, 20.5f); canvas.drawPath(path, stroke)
                canvas.drawCircle(9f, 9.6f, 0.5f, stroke); canvas.drawCircle(14.6f, 9.6f, 0.5f, stroke)
                path.reset(); path.moveTo(7.8f, 13.4f); path.quadTo(9.4f, 16f, 12f, 15.6f); canvas.drawPath(path, stroke)
            }
            Icon.PICTURE -> {
                stroke.strokeWidth = 1.8f
                r.set(3.5f, 5f, 20.5f, 19f); canvas.drawRoundRect(r, 2.2f, 2.2f, stroke)
                stroke.strokeWidth = 1.6f
                path.moveTo(4f, 16f); path.lineTo(9f, 11f); path.lineTo(13f, 15f); path.lineTo(15.5f, 12.8f); path.lineTo(20f, 16.5f); canvas.drawPath(path, stroke)
                canvas.drawCircle(15.8f, 8.9f, 1.3f, stroke)
            }
            Icon.TAPE, Icon.UNTAPE -> {
                // A scrap with a strip of tape across its corner (untape: the strip's end curls up).
                stroke.strokeWidth = 1.6f
                r.set(3.5f, 8f, 17f, 20.5f); canvas.drawRoundRect(r, 1.2f, 1.2f, stroke)
                canvas.save(); canvas.rotate(-35f, 15f, 8f)
                if (icon == Icon.TAPE) {
                    r.set(9f, 5.5f, 21f, 10.5f); canvas.drawRect(r, stroke)
                } else {
                    path.moveTo(9f, 5.5f); path.lineTo(16f, 5.5f); path.quadTo(21f, 5.5f, 21f, 1.5f)
                    path.moveTo(9f, 10.5f); path.lineTo(16f, 10.5f); path.quadTo(23.5f, 10.5f, 21f, 1.5f)
                    path.moveTo(9f, 5.5f); path.lineTo(9f, 10.5f)
                    canvas.drawPath(path, stroke)
                }
                canvas.restore()
            }
            Icon.KEEPSAKE -> {
                stroke.strokeWidth = 1.7f
                canvas.save(); canvas.rotate(-7f, 12f, 8f); r.set(7f, 2.8f, 16.5f, 14f); canvas.drawRoundRect(r, 1.2f, 1.2f, stroke); canvas.restore()
                solid.color = if (fill != 0) fill else Ui.CARD
                path.moveTo(3.5f, 10.5f); path.lineTo(8.5f, 10.5f); path.quadTo(12f, 15f, 15.5f, 10.5f); path.lineTo(20.5f, 10.5f); path.lineTo(20.5f, 21f); path.lineTo(3.5f, 21f); path.close()
                canvas.drawPath(path, solid); canvas.drawPath(path, stroke)
            }
            Icon.WHOLE -> {
                stroke.strokeWidth = 1.7f
                for ((x, y) in listOf(3.5f to 3.5f, 20.5f to 3.5f, 20.5f to 20.5f, 3.5f to 20.5f)) {
                    val dx = if (x < 12) 4.5f else -4.5f; val dy = if (y < 12) 4.5f else -4.5f
                    canvas.drawLine(x, y, x + dx, y, stroke); canvas.drawLine(x, y, x, y + dy, stroke)
                }
                r.set(8f, 8.5f, 16f, 15.5f); canvas.drawRoundRect(r, 1.8f, 1.8f, stroke)
            }
            Icon.PASTE -> {
                stroke.strokeWidth = 1.7f
                r.set(4.5f, 4.5f, 19.5f, 21f); canvas.drawRoundRect(r, 2.4f, 2.4f, stroke)
                solid.color = if (fill != 0) fill else Ui.CARD
                r.set(8.5f, 2.5f, 15.5f, 6.8f); canvas.drawRoundRect(r, 1.8f, 1.8f, solid); canvas.drawRoundRect(r, 1.8f, 1.8f, stroke)
                stroke.strokeWidth = 1.5f
                canvas.drawLine(8f, 11f, 16f, 11f, stroke); canvas.drawLine(8f, 14.2f, 16f, 14.2f, stroke); canvas.drawLine(8f, 17.4f, 13f, 17.4f, stroke)
            }
            Icon.COPY -> {
                stroke.strokeWidth = 1.8f
                r.set(3.5f, 3.5f, 15f, 15f); canvas.drawRoundRect(r, 2.5f, 2.5f, stroke)
                solid.color = if (fill != 0) fill else Ui.CARD
                r.set(9f, 9f, 20.5f, 20.5f); canvas.drawRoundRect(r, 2.5f, 2.5f, solid); canvas.drawRoundRect(r, 2.5f, 2.5f, stroke)
            }
            Icon.TO_BACK -> {
                stroke.strokeWidth = 1.8f
                // The sheet behind, partly hidden by the front one, with a small downward arrow.
                path.moveTo(9f, 15f); path.lineTo(3.5f, 15f); path.lineTo(3.5f, 3.5f); path.lineTo(15f, 3.5f); path.lineTo(15f, 9f)
                canvas.drawPath(path, stroke)
                r.set(9f, 9f, 20.5f, 20.5f); canvas.drawRoundRect(r, 2.5f, 2.5f, stroke)
            }
            Icon.SOURCE -> {
                // An open book, with an arrow curving back into it: "where this came from".
                stroke.strokeWidth = 1.6f
                path.moveTo(12f, 9f); path.quadTo(8f, 7f, 3f, 8f); path.lineTo(3f, 19f); path.quadTo(8f, 18f, 12f, 20f)
                path.quadTo(16f, 18f, 21f, 19f); path.lineTo(21f, 8f); path.quadTo(16f, 7f, 12f, 9f); path.lineTo(12f, 20f)
                canvas.drawPath(path, stroke)
                path.reset(); stroke.strokeWidth = 1.8f
                path.moveTo(18f, 2.5f); path.quadTo(13f, 1.5f, 13.5f, 6f); canvas.drawPath(path, stroke)
                path.reset(); path.moveTo(11.5f, 4f); path.lineTo(13.5f, 6.2f); path.lineTo(15.8f, 4.4f); canvas.drawPath(path, stroke)
            }
            Icon.LABEL -> {
                // A rounded luggage tag on a loop of string, with a handwritten scribble.
                stroke.strokeWidth = 1.7f
                r.set(3.5f, 7f, 20.5f, 17f); canvas.drawRoundRect(r, 3f, 3f, stroke)
                canvas.drawCircle(6.8f, 12f, 1f, stroke)
                stroke.strokeWidth = 1.3f
                path.moveTo(9.5f, 13.5f); path.cubicTo(10.5f, 9.5f, 11.5f, 9.5f, 12f, 13f); path.cubicTo(12.6f, 15f, 14f, 9.5f, 15f, 11.5f); path.cubicTo(15.8f, 13.5f, 16.8f, 12.5f, 18f, 11f)
                canvas.drawPath(path, stroke)
                path.reset(); path.moveTo(6.8f, 11f); path.cubicTo(5f, 5f, 9f, 3f, 11f, 4.5f); canvas.drawPath(path, stroke)
            }
            Icon.RUB -> {
                // A soft block eraser, tilted, with a crumb or two.
                stroke.strokeWidth = 1.7f
                canvas.save(); canvas.rotate(-30f, 12f, 12f)
                r.set(5f, 8.5f, 19f, 15.5f); canvas.drawRoundRect(r, 2.2f, 2.2f, stroke)
                canvas.drawLine(10.5f, 8.8f, 10.5f, 15.2f, stroke)
                canvas.restore()
                solid.color = ink; canvas.drawCircle(7f, 19.5f, 0.9f, solid); canvas.drawCircle(10f, 20.5f, 0.7f, solid)
            }
            Icon.LOGBOOK -> {
                // A small ruled logbook with a ribbon: where GumPaper notes what went wrong.
                stroke.strokeWidth = 1.8f
                r.set(5f, 3.5f, 19f, 20.5f); canvas.drawRoundRect(r, 2f, 2f, stroke)
                stroke.strokeWidth = 1.3f
                for (y in listOf(8.5f, 11.5f, 14.5f)) canvas.drawLine(8.5f, y, 16f, y, stroke)
                solid.color = 0xFFE64553.toInt(); r.set(13.2f, 2.5f, 15.2f, 7f); canvas.drawRoundRect(r, 0.8f, 0.8f, solid)
            }
            Icon.RESTORE -> {
                // An arrow lifting something back up out of a tray.
                path.moveTo(4f, 14f); path.lineTo(4f, 20f); path.lineTo(20f, 20f); path.lineTo(20f, 14f); canvas.drawPath(path, stroke)
                canvas.drawLine(12f, 16f, 12f, 4.5f, stroke); canvas.drawLine(12f, 4.5f, 8f, 8.5f, stroke); canvas.drawLine(12f, 4.5f, 16f, 8.5f, stroke)
            }
            Icon.THROW_AWAY, Icon.EMPTY_BIN -> {
                // A wastebasket; throwing away adds a scrap falling in, emptying tips it with a sweep of lines.
                if (icon == Icon.EMPTY_BIN) canvas.rotate(-25f, 12f, 20f)
                path.moveTo(6f, 9f); path.lineTo(7.5f, 21f); path.lineTo(16.5f, 21f); path.lineTo(18f, 9f); path.close(); canvas.drawPath(path, stroke)
                stroke.strokeWidth = 1.4f; canvas.drawLine(9.5f, 12f, 10f, 18.5f, stroke); canvas.drawLine(14.5f, 12f, 14f, 18.5f, stroke)
                stroke.strokeWidth = 2.2f
                if (icon == Icon.THROW_AWAY) { r.set(9.5f, 2f, 14.5f, 6.5f); canvas.drawRoundRect(r, 1.2f, 1.2f, stroke) }
                else { canvas.drawLine(19f, 6f, 22f, 4f, stroke); canvas.drawLine(19.5f, 9f, 23f, 8.5f, stroke) }
            }
            Icon.SPONGE -> {
                // A soft yellow kitchen sponge, tilted, wiping a clean streak under it (critique
                // 2026-12-19: the old outline with bubbles read as a robot face).
                canvas.save(); canvas.rotate(-14f, 12f, 10f)
                r.set(5f, 4f, 19f, 13f); solid.color = 0xFFF2CC5B.toInt(); canvas.drawRoundRect(r, 3f, 3f, solid)
                solid.color = 0xFF6FA86B.toInt(); r.set(5f, 4f, 19f, 6.5f); canvas.drawRoundRect(r, 2f, 2f, solid)
                canvas.drawRoundRect(RectF(5f, 4f, 19f, 13f), 3f, 3f, stroke)
                solid.color = 0x66000000; for ((px, py) in listOf(9f to 9.5f, 13f to 11f, 15.5f to 8.5f)) canvas.drawCircle(px, py, 0.9f, solid)
                canvas.restore()
                stroke.strokeWidth = 1.6f; path.reset(); path.moveTo(3.5f, 19.5f); path.quadTo(12f, 15.5f, 20.5f, 19f); canvas.drawPath(path, stroke)
            }
            Icon.DELETE_NOTE -> {
                // A bookmark tab with a cross: the note goes, its marks stay.
                path.moveTo(3f, 7f); path.lineTo(15f, 7f); path.lineTo(19f, 11f); path.lineTo(15f, 15f); path.lineTo(3f, 15f); path.close(); canvas.drawPath(path, stroke)
                canvas.drawLine(15f, 15.5f, 21f, 21.5f, stroke); canvas.drawLine(21f, 15.5f, 15f, 21.5f, stroke)
            }
            Icon.COLOUR -> {
                // A paint palette with three dabs.
                path.moveTo(12f, 3.5f); path.cubicTo(4f, 3.5f, 2.5f, 11f, 4.5f, 15.5f); path.cubicTo(6f, 19f, 9f, 17f, 10.5f, 18.5f)
                path.cubicTo(12f, 20.5f, 13f, 21f, 15f, 20.5f); path.cubicTo(20f, 19f, 21.5f, 14f, 20.5f, 10f); path.cubicTo(19.5f, 6f, 16.5f, 3.5f, 12f, 3.5f)
                canvas.drawPath(path, stroke)
                for ((i, pt) in listOf(8f to 9f, 13f to 7.5f, 17f to 11f).withIndex()) { solid.color = intArrayOf(0xFFE58FA8.toInt(), 0xFFF2CC5B.toInt(), 0xFF8FB8E5.toInt())[i]; canvas.drawCircle(pt.first, pt.second, 1.9f, solid) }
            }
            Icon.SIZE -> { stroke.strokeWidth = 1.2f; canvas.drawLine(4f, 7f, 20f, 7f, stroke); stroke.strokeWidth = 2.4f; canvas.drawLine(4f, 12f, 20f, 12f, stroke); stroke.strokeWidth = 4.2f; canvas.drawLine(4.5f, 18f, 19.5f, 18f, stroke) }
            Icon.OPACITY -> { solid.color = ink; canvas.drawCircle(9f, 12f, 6f, solid); solid.color = (ink and 0xFFFFFF) or 0x55000000; canvas.drawCircle(15f, 12f, 6f, solid) }
            Icon.NIB -> {
                // A fountain-pen nib with a round end.
                path.moveTo(7.5f, 3.5f); path.lineTo(16.5f, 3.5f); path.cubicTo(17f, 10f, 14f, 16f, 12f, 20.5f); path.cubicTo(10f, 16f, 7f, 10f, 7.5f, 3.5f); canvas.drawPath(path, stroke)
                stroke.strokeWidth = 1.4f; canvas.drawLine(12f, 11f, 12f, 18f, stroke); solid.color = ink; canvas.drawCircle(12f, 9.5f, 1.3f, solid)
            }
            Icon.PRESSURE -> {
                // A stroke that swells where it is pressed.
                path.moveTo(3f, 15f); path.cubicTo(7f, 15f, 9f, 8.5f, 12f, 8.5f); path.cubicTo(15f, 8.5f, 17f, 15f, 21f, 15f)
                path.cubicTo(17f, 16f, 15f, 13f, 12f, 13f); path.cubicTo(9f, 13f, 7f, 16f, 3f, 15f); solid.color = ink; canvas.drawPath(path, solid)
                stroke.strokeWidth = 1.6f; canvas.drawLine(12f, 2.5f, 12f, 6f, stroke); canvas.drawLine(10f, 4.5f, 12f, 6.2f, stroke); canvas.drawLine(14f, 4.5f, 12f, 6.2f, stroke)
            }
            Icon.FINISH -> { sparkleAt(canvas, 10f, 13f, 7f); sparkleAt(canvas, 18f, 6f, 3.2f) }
            Icon.BODY -> {
                // A pen barrel with a clip.
                r.set(9f, 2.5f, 15f, 17f); canvas.drawRoundRect(r, 3f, 3f, stroke)
                path.moveTo(9.5f, 17f); path.cubicTo(10f, 19f, 11f, 21.5f, 12f, 21.5f); path.cubicTo(13f, 21.5f, 14f, 19f, 14.5f, 17f); canvas.drawPath(path, stroke)
                stroke.strokeWidth = 1.6f; canvas.drawLine(16.5f, 4f, 16.5f, 11f, stroke)
            }
            Icon.HARDNESS, Icon.SMOOTH, Icon.GRAIN, Icon.STRENGTH -> marks(canvas)
            Icon.MIX -> {
                // A colour wheel with a plus.
                val cols = intArrayOf(0xFFE58FA8.toInt(), 0xFFF2CC5B.toInt(), 0xFF9BD28A.toInt(), 0xFF8FB8E5.toInt(), 0xFFB7A6E0.toInt(), 0xFFF0A070.toInt())
                r.set(3f, 3f, 21f, 21f); for (i in 0 until 6) { solid.color = cols[i]; canvas.drawArc(r, i * 60f, 60f, true, solid) }
                solid.color = 0xFFFFFDF6.toInt(); canvas.drawCircle(12f, 12f, 4.8f, solid)
                stroke.strokeWidth = 1.8f; canvas.drawLine(9.5f, 12f, 14.5f, 12f, stroke); canvas.drawLine(12f, 9.5f, 12f, 14.5f, stroke)
            }
            Icon.LETTERS -> {
                stroke.strokeWidth = 2f
                path.moveTo(5f, 19.5f); path.lineTo(12f, 4f); path.lineTo(19f, 19.5f); canvas.drawPath(path, stroke)
                stroke.strokeWidth = 1.7f
                canvas.drawLine(8.2f, 14.5f, 15.8f, 14.5f, stroke); canvas.drawLine(3f, 19.8f, 7.6f, 19.8f, stroke); canvas.drawLine(16.4f, 19.8f, 21f, 19.8f, stroke)
            }
            Icon.ALIGN_LEFT, Icon.ALIGN_CENTRE, Icon.ALIGN_RIGHT -> {
                stroke.strokeWidth = 2f
                floatArrayOf(16f, 10f, 14f, 8f).forEachIndexed { i, w ->
                    val x = when (icon) { Icon.ALIGN_LEFT -> 4f; Icon.ALIGN_RIGHT -> 20f - w; else -> 12f - w / 2 }
                    canvas.drawLine(x, 5.5f + i * 4.4f, x + w, 5.5f + i * 4.4f, stroke)
                }
            }
            Icon.STACKED, Icon.ALONG -> {
                // A spine with its words one above the other, or running down it.
                stroke.strokeWidth = 1.7f
                r.set(6f, 2.5f, 18f, 21.5f); canvas.drawRoundRect(r, 2f, 2f, stroke)
                stroke.strokeWidth = 2f
                if (icon == Icon.STACKED) { canvas.drawLine(9.5f, 7.5f, 14.5f, 7.5f, stroke); canvas.drawLine(9f, 12f, 15f, 12f, stroke); canvas.drawLine(10f, 16.5f, 14f, 16.5f, stroke) }
                else { canvas.drawLine(10.2f, 6f, 10.2f, 18f, stroke); canvas.drawLine(14f, 6f, 14f, 14f, stroke) }
            }
            Icon.SPINE -> {
                // Books on a shelf, seen from their spines.
                stroke.strokeWidth = 1.7f
                r.set(3.5f, 4f, 9f, 20f); canvas.drawRoundRect(r, 1.4f, 1.4f, stroke)
                r.set(9f, 6.5f, 14f, 20f); canvas.drawRoundRect(r, 1.4f, 1.4f, stroke)
                canvas.save(); canvas.rotate(-12f, 17f, 20f); r.set(15.4f, 5f, 20f, 20f); canvas.drawRoundRect(r, 1.4f, 1.4f, stroke); canvas.restore()
                canvas.drawLine(5.3f, 8f, 7.2f, 8f, stroke)
            }
            Icon.THEME_DARK -> {
                path.addCircle(12f, 12f, 8f, Path.Direction.CW)
                val cut = Path().apply { addCircle(16f, 9f, 6.5f, Path.Direction.CW) }
                path.op(cut, Path.Op.DIFFERENCE); solid.color = ink; canvas.drawPath(path, solid)
            }
        }
        canvas.restore()
    }

    /** What a tool's marks are like: how dark, calm, grainy or strong. */
    private fun marks(canvas: Canvas) {
        when (icon) {
            Icon.HARDNESS -> {
                // Pencil marks from faint to dark.
                for (i in 0 until 4) { stroke.color = (ink and 0xFFFFFF) or ((0x40 + i * 0x3F) shl 24); stroke.strokeWidth = 1.6f + i * 0.5f; canvas.drawLine(5f + i * 4.5f, 18f, 7f + i * 4.5f, 6f, stroke) }
            }
            // A shaky line above a calm one.
            Icon.SMOOTH -> {
                path.rewind(); path.moveTo(4f, 8f)
                for (i in 1..8) path.lineTo(4f + i * 2f, 8f + (if (i % 2 == 0) 1.8f else -1.8f))
                canvas.drawPath(path, stroke)
                path.rewind(); path.moveTo(4f, 17f); path.cubicTo(9f, 13.5f, 15f, 20.5f, 20f, 17f)
                canvas.drawPath(path, stroke)
            }
            Icon.GRAIN -> { solid.color = ink; for (i in 0 until 22) { val x = 4f + (i * 7 % 17); val y = 5f + (i * 11 % 15); canvas.drawCircle(x, y, 0.6f + (i % 3) * 0.35f, solid) } }
            Icon.STRENGTH -> {
                // A wax tint that stops at its cap: a filled bar with an empty end.
                r.set(3.5f, 8f, 20.5f, 16f); stroke.strokeWidth = 1.6f; canvas.drawRoundRect(r, 3f, 3f, stroke)
                solid.color = ink; r.set(3.5f, 8f, 15f, 16f); canvas.drawRoundRect(r, 3f, 3f, solid)
            }
            else -> Unit
        }
    }

    private fun sparkleAt(canvas: Canvas, cx: Float, cy: Float, rr: Float) {
        val q = rr * 0.28f
        val p = Path().apply { moveTo(cx, cy - rr); quadTo(cx + q, cy - q, cx + rr, cy); quadTo(cx + q, cy + q, cx, cy + rr); quadTo(cx - q, cy + q, cx - rr, cy); quadTo(cx - q, cy - q, cx, cy - rr); close() }
        solid.color = ink; canvas.drawPath(p, solid)
    }

    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; solid.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { stroke.colorFilter = colorFilter; solid.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
