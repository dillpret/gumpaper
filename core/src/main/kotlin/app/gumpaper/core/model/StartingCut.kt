package app.gumpaper.core.model

/**
 * The edge and frame new photos, or new clippings, start with (OBJECT-28), at the size they have
 * on the page. Only these are taken over: a new piece keeps its own shape, crop and picture.
 */
class StartingCut(look: ObjectLook, scale: Double = 1.0) {
    /** What is kept of the look it was taken from. */
    val look = ObjectLook(edge = look.edge, sides = look.cutSides, frame = look.frame,
        frameMm = if (look.frame == FrameStyle.NONE) 0.0 else look.frameMm * scale, frameArgb = if (look.frame == FrameStyle.NONE) ObjectLook.WHITE else look.frameArgb)

    val plain get() = look == ObjectLook()

    /** New piece [l] as it starts. Each has an edge of its own from [seed]. One that already has an edge or a frame keeps it. */
    fun on(l: ObjectLook, seed: Int): ObjectLook =
        if (plain || l.hasEdge || l.frame != FrameStyle.NONE) l
        else l.copy(edge = look.edge, sides = look.sides, frame = look.frame, frameMm = look.frameMm, frameArgb = look.frameArgb, seed = if (l.seed != 0) l.seed else seed)

    override fun equals(other: Any?) = other is StartingCut && other.look == look
    override fun hashCode() = look.hashCode()
}
