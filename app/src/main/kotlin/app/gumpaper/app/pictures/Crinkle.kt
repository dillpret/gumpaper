package app.gumpaper.app.pictures

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.ObjectLook
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Paper that was crumpled and smoothed out again (OBJECT-31): soft creases, light on the side that
 * faces the top of the piece and shaded on the other. One seamless picture made once and laid over
 * every crinkled piece, each piece showing its own part of it. Drawn under writing and printed
 * words, and faint enough to read them by (FINISH-04).
 */
object Crinkle {
    private const val PX = 640
    private const val MM = 96f
    private const val CREASES = 85

    /** Over [sheet] of [look], when it is crinkled, where it meets [region]; [c] is clipped to the piece and in its millimetres, [k] device pixels each. */
    fun draw(c: Canvas, look: ObjectLook, sheet: MmRect, region: MmRect, k: Double) {
        if (!look.crinkled) return
        val l = max(sheet.minX, region.minX).toFloat(); val t = max(sheet.minY, region.minY).toFloat()
        val r = min(sheet.maxX, region.maxX).toFloat(); val b = min(sheet.maxY, region.maxY).toFloat()
        if (r <= l || b <= t || k < 0.8) return
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        val s = MM / PX
        p.shader = BitmapShader(CREASED.value, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            setLocalMatrix(Matrix().apply { setScale(s, s); postTranslate((look.seed * 37L % 96).toFloat(), (look.seed * 59L % 96).toFloat()) })
        }
        // Light shows far more on dark paper than on pale, and a picture is there to be seen.
        p.alpha = if (look.shownPicture != null) 140 else if (SheetArt.luma(look.paperArgb) < 0.35f) 120 else 255
        c.drawRect(l, t, r, b, p)
    }

    private val CREASED = lazy {
        val rnd = Random(20261230); val h = FloatArray(PX * PX)
        repeat(CREASES) { crease(h, rnd, it < CREASES / 4) }
        val px = IntArray(h.size) { i ->
            val v = h[i] / (1 + abs(h[i])) // however many creases meet, never harsh
            if (v > 0) ((v * 150).toInt() shl 24) or 0xFFFFFF else ((-v * 74).toInt() shl 24) or 0x2E2216
        }
        Bitmap.createBitmap(px, PX, PX, Bitmap.Config.ARGB_8888)
    }

    /** Adds one crease, somewhere, to the light and shade in [h]. */
    private fun crease(h: FloatArray, rnd: Random, long: Boolean) {
        val half = (if (long) 90 + rnd.nextInt(110) else 25 + rnd.nextInt(65)).toFloat()
        val fold = Fold(half, half * (0.16f + 0.2f * rnd.nextFloat()), rnd)
        val cx = rnd.nextInt(PX); val cy = rnd.nextInt(PX); val reach = (half + fold.wide).toInt()
        for (dy in -reach..reach) for (dx in -reach..reach) h[Math.floorMod(cy + dy, PX) * PX + Math.floorMod(cx + dx, PX)] += fold.shade(dx, dy)
    }

    /** A sharp bent line [half] pixels to each side of its middle, the paper tilted apart along it and flattening out [wide] pixels away. */
    private class Fold(private val half: Float, val wide: Float, rnd: Random) {
        private val turn = rnd.nextFloat() * 6.2832f
        private val ux = cos(turn); private val uy = sin(turn)
        private val tilt: Float
        private val bend: Float; private val uneven: Float; private val wave = rnd.nextFloat() * 6.2832f

        init {
            // How squarely its slopes face the light, which comes from the top left.
            val facing = uy * 0.45f - ux * 0.89f
            tilt = (0.35f + 0.75f * rnd.nextFloat()) * (if (abs(facing) < 0.25f) 0.25f else facing) * (if (rnd.nextBoolean()) 1 else -1)
            bend = (rnd.nextFloat() - 0.5f) * 0.35f / half; uneven = 0.25f + 0.5f * rnd.nextFloat()
        }

        /** How much lighter (above 0) or darker it makes the paper [dx], [dy] pixels from its middle. */
        fun shade(dx: Int, dy: Int): Float {
            val a = (dx * ux + dy * uy) / half
            if (abs(a) >= 1) return 0f
            val d = -dx * uy + dy * ux - bend * (a * half) * (a * half) - sin(a * 5 + wave) * half * 0.02f
            if (abs(d) > wide * 3) return 0f
            val fade = 1 - a * a; val near = abs(d) / (wide * fade + 1)
            // Both a broad slope and the narrow glint of the ridge itself; one side is shallower than the other.
            return tilt * fade * (0.45f * exp(-near * 2.2f) + 0.4f * exp(-abs(d) / 2.6f)) * (if (d > 0) 1f else -uneven) * min(abs(d), 1f)
        }
    }
}
