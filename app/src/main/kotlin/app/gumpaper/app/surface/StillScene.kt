package app.gumpaper.app.surface

import android.graphics.Canvas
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
class StillScene(name: String = "still") {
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
            node.setUseCompositingLayer(true, null)
            val c = node.beginRecording(width, height)
            try { record(c) } finally { node.endRecording() }
            valid = true
        }
        canvas.drawRenderNode(node)
    }

    fun invalidate() { valid = false }

    /** Frees the recording (the drag ended); the next drag records afresh. */
    fun release() { valid = false; node.discardDisplayList() }
}
