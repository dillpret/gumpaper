package app.gumpaper.core.debug

/**
 * What debug mode takes note of (ENG-17). [slowMs]: one that took longer gets a line of its own in
 * the log; all of them are counted. [a] and [b] say what a note's two numbers are.
 */
enum class What(val words: String, val slowMs: Double, val a: String = "", val b: String = "") {
    // What the owner did: always a line of its own.
    SCREEN("screen", ALWAYS),
    TOUCH("touch", ALWAYS, "reports", "longest wait ms"),
    MARK("MARKED BY THE OWNER", ALWAYS),
    /** One report of the pen, packed by [PenTrace]; only while the pen is recorded too. */
    PEN("PEN", ALWAYS),

    // Between the pen and the screen.
    TOUCH_WAITED("touch waited for the app", 24.0),
    TOUCH_HANDLED("touch handled", 8.0),
    STROKE_KEPT("stroke kept", 6.0),
    STROKE_DRIED("stroke dried (lift to dry ink)", 250.0),
    ERASE_SWEEP("eraser sweep", 6.0),
    MESH("stroke shape built", 30.0),

    // Drawing on the UI thread.
    DRAW_PAPER("paper drawn", 8.0, "blurry tiles", "bare tiles"),
    DRAW_MARGIN("margin drawn", 8.0),
    DRAW_BAG("open bag drawn", 8.0),
    DRAW_WORKSHOP("workshop table drawn", 8.0),
    OPEN("opened", 16.0),

    // Beside it.
    TILE_READ("tile read", 30.0, "ink", "level"),
    TILE_DRAWN("tile drawn", 60.0, "ink", "level"),
    TILE_UPLOADED("tile handed over", 16.0, "ink", "level"),
    MARGIN_GATHERED("margin gathered", 60.0),
    MARGIN_SHOWN("margin laid out", 8.0),
    CLIPPING_DRAWN("clipping drawn", 60.0),
    PICTURE_READ("picture read", 80.0),

    // The database.
    DB_READ("database read", 12.0, "rows"),
    SAVE("saved", 80.0, "changes"),
    SAVE_WAITED_FOR("waited for the save thread", 8.0),
}

private const val ALWAYS = -1.0

/**
 * Where the app takes note of how long things take, for debug mode (ENG-17). Off, which is almost
 * always, it costs one look at a field. On, a note is a few numbers put in a list made beforehand
 * ([Notes]): no words are put together, nothing is allocated, and no thread ever waits for another
 * or for the disk. Everything else happens later, on the log's own thread ([LogBook]).
 */
object Watch {
    @Volatile var notes: Notes? = null

    inline fun <T> time(what: What, a: Long = 0, text: String? = null, block: () -> T): T {
        val n = notes ?: return block()
        val from = System.nanoTime()
        try { return block() } finally { n.add(what, from, System.nanoTime() - from, a, 0, text) }
    }

    /** Something that was timed already: it ended now and took [tookNs]. */
    fun took(what: What, tookNs: Long, a: Long = 0, b: Long = 0) {
        val n = notes ?: return
        n.add(what, System.nanoTime() - tookNs, tookNs, a, b, null)
    }

    /** Something that happened, in words that are there already. */
    fun mark(what: What, text: String) { notes?.add(what, System.nanoTime(), 0, 0, 0, text) }
}
