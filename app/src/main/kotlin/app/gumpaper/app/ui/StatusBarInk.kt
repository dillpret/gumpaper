package app.gumpaper.app.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsetsController
import app.gumpaper.core.model.DarkPaper

/**
 * Keeps Android's clock and battery readable: they sit straight on the page, whose paper has its
 * own colour whatever the light or dark setting says (UX-11), so their colour follows the paper
 * behind them. When the two ends of the bar lie on papers that need different icons (a dark
 * margin beside a cream page), the icons suit the wider one and this view lays a soft wash of it
 * under the bar over the other.
 *
 * [behind] says what colour the page has at a point of [over], without anything lying on top.
 */
class StatusBarInk(private val over: ViewGroup, private val behind: (Float, Float) -> Int) : View(over.context) {
    /** The bar's height in pixels. */
    var barPx = 0
        set(v) { if (field != v) { field = v; invalidate() } }

    /** Whether the icons are dark now; null until the first frame (test hook). */
    internal var darkIcons: Boolean? = null
        private set
    /** The wash's left and right edge and colour, or null while the whole bar is on one paper. */
    internal var wash: Triple<Float, Float, Int>? = null
        private set
    private val paint = Paint()

    private val check = ViewTreeObserver.OnPreDrawListener { follow(); true }
    private var watching: ViewTreeObserver? = null

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); darkIcons = null; watching = viewTreeObserver.also { it.addOnPreDrawListener(check) } }

    override fun onDetachedFromWindow() {
        (watching?.takeIf { it.isAlive } ?: viewTreeObserver).removeOnPreDrawListener(check); watching = null
        super.onDetachedFromWindow()
    }

    private fun follow() {
        val w = over.width
        if (w == 0) return
        // No bar (hidden, or full screen): nothing to keep readable.
        if (barPx == 0) { if (wash != null) { wash = null; invalidate() }; return }
        val y = barPx / 2f
        fun wantsDark(x: Float) = wantsDark(shown(x, y))
        val left = wantsDark(w * CLOCK_AT); val right = wantsDark(w * (1 - CLOCK_AT))
        if (left == right) { set(left, null); return }
        // Where the two papers meet, to one part in SAMPLES, and the wider side wins.
        val from = (1..SAMPLES).firstOrNull { wantsDark(w * it / SAMPLES.toFloat()) != left && it > SAMPLES * CLOCK_AT } ?: SAMPLES
        val meet = w * (from - 0.5f) / SAMPLES
        val leftWins = meet >= w / 2f
        val colour = shown(w * (if (leftWins) CLOCK_AT else 1 - CLOCK_AT), y)
        set(if (leftWins) left else right, if (leftWins) Triple(meet, w.toFloat(), colour) else Triple(0f, meet, colour))
    }

    private fun set(dark: Boolean, wash: Triple<Float, Float, Int>?) {
        if (wash != this.wash) { this.wash = wash; invalidate() }
        if (dark == darkIcons) return
        darkIcons = dark
        icons(context, dark)
    }

    /** The colour at ([x], [y]) with every full-screen sheet and shade lying over the page. */
    private fun shown(x: Float, y: Float): Int = over(over, behind(x, y))

    private fun over(g: ViewGroup, under: Int): Int {
        var c = under
        // In the order they are drawn: the raised ones last.
        val sheets = (0 until g.childCount).map(g::getChildAt).filter { it.visibility == VISIBLE && it.top == 0 && it.left == 0 && it.width == over.width && it.height >= over.height && it !== this }.sortedBy { it.elevation }
        for (v in sheets) {
            val own = (v as? Sheet)?.sheetArgb ?: (v.background as? ColorDrawable)?.color
            if (own != null) c = blend(own, c)
            if (v is ViewGroup) c = over(v, c)
        }
        return c
    }

    override fun onDraw(canvas: Canvas) {
        val (x0, x1, c) = wash ?: return
        val h = barPx * 1.4f
        val clear = c and 0x00FFFFFF
        paint.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(clear or 0xE6000000.toInt(), clear or 0xD0000000.toInt(), clear), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(x0, 0f, x1, h, paint)
    }

    /** A full-screen view that paints its own backdrop instead of having a background colour. */
    interface Sheet { val sheetArgb: Int }

    companion object {
        /** How far in from each end of the bar the clock and the battery are, as a share of its width. */
        private const val CLOCK_AT = 0.05f
        private const val SAMPLES = 40
        /** The paper's luminance at which black and white icons are equally readable. */
        private const val EVEN = 0.18

        fun wantsDark(argb: Int) = DarkPaper.luminance(argb) > EVEN

        private fun blend(top: Int, under: Int): Int {
            val a = (top ushr 24) / 255f
            fun ch(s: Int) = (((top shr s) and 255) * a + ((under shr s) and 255) * (1 - a)).toInt()
            return 0xFF000000.toInt() or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        /** Sets the status bar's icons dark or light. */
        fun icons(context: Context, dark: Boolean) {
            val window = (context as? Activity)?.window ?: return
            if (Build.VERSION.SDK_INT >= 30) {
                val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                window.insetsController?.setSystemBarsAppearance(if (dark) light else 0, light)
            } else @Suppress("DEPRECATION") {
                val v = window.decorView; val light = SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                v.systemUiVisibility = if (dark) v.systemUiVisibility or light else v.systemUiVisibility and light.inv()
            }
        }
    }
}
