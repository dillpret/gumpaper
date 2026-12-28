package app.gumpaper.app.surface

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RenderNode

/**
 * Everything that stays still while one thing is lifted and dragged over it, recorded once into
 * a GPU layer and then only placed each frame (owner, 2026-12-20: dragging in the bag workshop
 * wasn't smooth). Each move then draws one texture plus the lifted thing, instead of redrawing
 * every tool, holder, stitch, weave and stroke of bag ink. Shared by anything that drags over a
 * busy scene: bag tools and holders now, and photos, tape and stickers on pages later.
 *
 * Call [invalidate] whenever the still part changes (a drop target lights up, the contents
 * change, the view is zoomed); [draw] re-records it at the next frame. On a software canvas
 * (screenshots, tests) it simply draws the scene.
 */
class StillScene(name: String = "still",
    /**
     * Kept as one ready picture. Without it only the drawing is kept: for a scene a [MovingPart]
     * changes inside, or one larger than the screen, scrolled about.
     */
    private val picture: Boolean = true,
) {
    private val node = RenderNode(name)
    private var valid = false
    private var w = 0
    private var h = 0

    /** Draws the still scene into [canvas] (a [w] by [h] pixel view), recording it with [record] if it changed. */
    fun draw(canvas: Canvas, width: Int, height: Int, record: (Canvas) -> Unit) {
        if (!canvas.isHardwareAccelerated || width <= 0 || height <= 0) { record(canvas); return }
        if (!valid || width != w || height != h || !node.hasDisplayList()) {
            w = width; h = height
            node.setPosition(0, 0, width, height)
            // A compositing layer: the recorded drawing is rasterised once, then each frame is a blit.
            if (picture) node.setUseCompositingLayer(true, null)
            val c = node.beginRecording(width, height)
            try { record(c) } finally { node.endRecording() }
            valid = true
        }
        canvas.drawRenderNode(node)
    }

    /** The same for a scene that is told by what it shows: it is recorded again when [key] changes. */
    fun draw(canvas: Canvas, width: Int, height: Int, key: Any, record: (Canvas) -> Unit) {
        if (key != shown) { shown = key; valid = false }
        draw(canvas, width, height, record)
    }
    private var shown: Any? = null

    fun invalidate() { valid = false }

    /** Frees the recording (the drag ended); the next drag records afresh. */
    fun release() { valid = false; node.discardDisplayList() }
}

/**
 * The one thing that changes inside a [StillScene], such as the line under the pen, in its own
 * place and order there: beneath a cover's stickers, above its ink. Each frame draws only this
 * again, and everything over and under it stays as recorded. On a software canvas it is simply drawn.
 */
class MovingPart(name: String = "moving",
    /**
     * Kept as one ready picture: for a part that seldom changes and is much to draw, such as a page
     * of writing beside the line. What is only recorded is drawn anew by the GPU each frame.
     */
    private val picture: Boolean = false,
) {
    private val node = RenderNode(name).apply { setClipToBounds(false) }
    private val at = Matrix()
    private val back = Matrix()
    private var part: ((Canvas) -> Unit)? = null

    /** Whether it has its place in the scene last recorded. */
    val placed get() = part != null

    /** Marks this place in the scene being recorded on [canvas] for what [draw] draws, now and at each [again]. */
    fun place(canvas: Canvas, draw: (Canvas) -> Unit) {
        @Suppress("DEPRECATION") canvas.getMatrix(at)
        if (!canvas.isHardwareAccelerated || !at.invert(back)) { draw(canvas); return }
        part = draw
        // As large as the scene: ink that mixes with what is under it (highlighter, wax) is drawn in a
        // layer the size of the canvas, and on a canvas without a size it went missing altogether.
        node.setPosition(0, 0, canvas.width, canvas.height)
        if (picture) node.setUseCompositingLayer(true, null)
        again()
        canvas.save(); canvas.concat(back); canvas.drawRenderNode(node); canvas.restore()
    }

    /** What moves has changed. */
    fun again() {
        val draw = part ?: return
        // Under the scene's own transform, which ink reads to know how finely to draw.
        val c = node.beginRecording()
        try { c.concat(at); draw(c) } finally { node.endRecording() }
    }

    fun release() { part = null; node.discardDisplayList() }
}
