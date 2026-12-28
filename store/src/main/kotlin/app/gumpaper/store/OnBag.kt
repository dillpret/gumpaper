package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.model.PictureUse
import app.gumpaper.core.model.codeOf
import app.gumpaper.text.decor.Decor

// What the parts of the bag wear: one row for each part and kind (Kept).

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

/** Everything kept for [wearer] goes, with its hold on pictures. */
internal fun Store.dropKept(wearer: Id) {
    db.exec("DELETE FROM on_bag WHERE wearer_id = ?", wearer.toBytes())
    db.exec("DELETE FROM picture_use WHERE kind IN (?, ?) AND user_id = ?", PictureUse.DECORATION.code, PictureUse.WASTEBASKET.code, wearer.toBytes())
}

/** Everything kept for the parts of [bag]. */
fun Store.kept(bag: Id): Map<KeptOn, ByteArray> = db.query("SELECT wearer_id, kind, data FROM on_bag WHERE bag_id = ?", bag.toBytes()) {
    KeptOn(Id.fromBytes(it.bytes(0)), codeOf(it.string(1))) to it.bytes(2)
}.toMap()
