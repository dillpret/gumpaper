package app.gumpaper.core.tiles

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * One cached raster tile of one surface (ADR 0005). Tiles live in surface-local millimetres, so
 * moving a surface or scrolling never invalidates them, and margin sections growing or sliding
 * never re-render the sections themselves.
 *
 * At [level] L a tile is [TileGrid.PX] pixels square and draws 2^L pixels per millimetre.
 */
data class TileKey(val surface: Id, val level: Int, val tx: Int, val ty: Int) {
    val mmSize get() = TileGrid.mmSize(level)
    val pxPerMm get() = TileGrid.pxPerMm(level)
    val rect get() = MmRect(tx * mmSize, ty * mmSize, (tx + 1) * mmSize, (ty + 1) * mmSize)
    fun parent() = TileKey(surface, level - 1, Math.floorDiv(tx, 2), Math.floorDiv(ty, 2))
}

object TileGrid {
    const val PX = 512
    /** 1/16 px per mm: a whole Bible book at a glance. */
    const val MIN_LEVEL = -4
    /** 32 px per mm: deep zoom on the acceptance tablet (about 11 px per mm at 1:1). */
    const val MAX_LEVEL = 5

    fun pxPerMm(level: Int): Double = Math.scalb(1.0, level)
    fun mmSize(level: Int): Double = PX / pxPerMm(level)

    /** The level whose density is nearest the screen's pixels per millimetre, rounding up so text stays crisp. */
    fun levelFor(screenPxPerMm: Double): Int {
        val exact = ln(screenPxPerMm) / ln(2.0)
        val near = exact.roundToInt()
        return (if (exact - near > 0.05) near + 1 else near).coerceIn(MIN_LEVEL, MAX_LEVEL)
    }

    /** Tiles of [surface] at [level] that cover [local] (surface millimetres). */
    fun covering(surface: Id, local: MmRect, level: Int): List<TileKey> {
        if (local.isEmpty) return emptyList()
        val s = mmSize(level)
        val x0 = floor(local.minX / s).toInt(); val x1 = floor(local.maxX / s).toInt()
        val y0 = floor(local.minY / s).toInt(); val y1 = floor(local.maxY / s).toInt()
        return buildList((x1 - x0 + 1) * (y1 - y0 + 1)) { for (ty in y0..y1) for (tx in x0..x1) add(TileKey(surface, level, tx, ty)) }
    }

    /** Every cached level's tiles that [changed] touches, for invalidation after an edit. */
    fun touched(key: TileKey, changed: MmRect) = key.rect.intersects(changed)
}
