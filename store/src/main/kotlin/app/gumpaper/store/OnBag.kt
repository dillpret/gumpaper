package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.bag.BagStroke
import app.gumpaper.core.bag.BagWear
import app.gumpaper.core.bag.InkOn
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.Laid
import app.gumpaper.core.model.PictureUse
import app.gumpaper.core.model.codeOf
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.decor.DecorBin

// What the parts of the bag wear: one row for each part and kind (Kept), and one for each stroke.

/**
 * Sets or clears ([data] null) what is kept [on] a part of the bag. Pictures shown by what
 * lies there are in use as decoration, and by what was taken off as the wastebasket's (IMPORT-04).
 */
fun Store.setKept(bag: Id, on: KeptOn, data: ByteArray?) = db.transaction {
    val wearer = on.wearer.toBytes(); val use = if (on.what == Kept.TAKEN_OFF) PictureUse.WASTEBASKET else PictureUse.DECORATION
    db.exec("DELETE FROM on_bag WHERE wearer_id = ? AND kind = ?", wearer, on.what.code)
    if (on.what == Kept.TAKEN_OFF || on.what == Kept.LAID) db.exec("DELETE FROM picture_use WHERE kind = ? AND user_id = ?", use.code, wearer)
    if (data != null) {
        db.exec("INSERT INTO on_bag(wearer_id, kind, bag_id, data) VALUES (?, ?, ?, ?)", wearer, on.what.code, bag.toBytes(), data)
        for (hash in Decor.picturesIn(on.what, data)) addPictureUse(bag, hash, use, on.wearer)
    }
}

/** Strokes [on] a part of the bag, or a thing lying there, go and come. */
fun Store.setBagInk(bag: Id, on: InkOn, removed: List<BagStroke>, added: List<BagStroke>) = db.transaction {
    val wearer = on.wearer.toBytes(); val surface = (on.thing ?: on.wearer).toBytes()
    for (s in removed) db.exec("DELETE FROM bag_stroke WHERE wearer_id = ? AND surface_id = ? AND id = ?", wearer, surface, s.id.toBytes())
    for (s in added) db.exec(
        "INSERT INTO bag_stroke(wearer_id, surface_id, id, bag_id, ord, argb, width_mm, style_id, keepsake_id, x_mm, y_mm, points) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        wearer, surface, s.id.toBytes(), bag.toBytes(), s.order, s.argb, s.widthMm, s.style?.toBytes(), s.keepsake?.toBytes(), s.origin.x, s.origin.y, s.points,
    )
}

/** Everything the parts of [bag] wear. */
fun Store.wear(bag: Id): BagWear = BagWear(kept(bag), bagInk(bag))

private fun Store.bagInk(bag: Id): Map<InkOn, List<BagStroke>> = db.query(
    "SELECT wearer_id, surface_id, id, ord, argb, width_mm, style_id, keepsake_id, x_mm, y_mm, points FROM bag_stroke WHERE bag_id = ? ORDER BY ord, id", bag.toBytes(),
) {
    val wearer = Id.fromBytes(it.bytes(0)); val surface = Id.fromBytes(it.bytes(1))
    InkOn(wearer, surface.takeIf { s -> s != wearer }) to BagStroke(Id.fromBytes(it.bytes(2)), it.long(3), it.long(4).toInt(), it.double(5).toFloat(),
        it.bytesOrNull(6)?.let(Id::fromBytes), it.bytesOrNull(7)?.let(Id::fromBytes), MmPoint(it.double(8), it.double(9)), it.bytes(10))
}.groupBy({ it.first }, { it.second })

/** Writes [ink] on [wearer] without an undo step: starter pictures. */
internal fun Store.writeLabel(bag: Id, wearer: Id, ink: LabelInk) = Edits.apply(this, BagWear().relabelled(bag, wearer, ink))

/** How much of the bag's ink is on things in the wastebasket (SAFE-10). */
internal fun Store.binnedInkBytes(bag: Id): Long = kept(bag).filterKeys { it.what == Kept.TAKEN_OFF }.entries.sumOf { (on, bytes) ->
    DecorBin.decode(Laid(bytes), on.wearer).things.sumOf { t ->
        db.queryOne("SELECT COALESCE(SUM(LENGTH(points) + 64), 0) FROM bag_stroke WHERE wearer_id = ? AND surface_id = ?", on.wearer.toBytes(), t.piece.id.toBytes()) { it.long(0) } ?: 0L
    }
}

/** Everything kept for [wearer] and written there goes, with its hold on pictures. */
internal fun Store.dropKept(wearer: Id) {
    db.exec("DELETE FROM bag_stroke WHERE wearer_id = ?", wearer.toBytes())
    db.exec("DELETE FROM on_bag WHERE wearer_id = ?", wearer.toBytes())
    db.exec("DELETE FROM picture_use WHERE kind IN (?, ?) AND user_id = ?", PictureUse.DECORATION.code, PictureUse.WASTEBASKET.code, wearer.toBytes())
}

/** Everything kept for the parts of [bag]. */
fun Store.kept(bag: Id): Map<KeptOn, ByteArray> = db.query("SELECT wearer_id, kind, data FROM on_bag WHERE bag_id = ?", bag.toBytes()) {
    KeptOn(Id.fromBytes(it.bytes(0)), codeOf(it.string(1))) to it.bytes(2)
}.toMap()
