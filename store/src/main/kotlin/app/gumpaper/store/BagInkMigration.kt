package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagStroke
import app.gumpaper.core.bag.InkOn
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.Laid
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.decor.DecorBin

/**
 * Version 21: ink on the bag is kept stroke by stroke in the pages' own ink format (TOOL-05, BAG-17).
 * Until then all the ink on a part of the bag was one value, and the ink on a sticker was inside
 * the value of everything lying beside it, so one more line wrote all of it again, twice over in
 * the undo history.
 */
internal object BagInkMigration {
    private val V21 = listOf(
        // surface_id is what the stroke is on: the wearer itself, or a thing lying on it or taken off it.
        """CREATE TABLE bag_stroke(
            wearer_id BLOB NOT NULL, surface_id BLOB NOT NULL, id BLOB NOT NULL, bag_id BLOB NOT NULL REFERENCES bag(id),
            ord INTEGER NOT NULL, argb INTEGER NOT NULL, width_mm REAL NOT NULL, style_id BLOB, keepsake_id BLOB,
            x_mm REAL NOT NULL, y_mm REAL NOT NULL, points BLOB NOT NULL,
            PRIMARY KEY(wearer_id, surface_id, id))""",
        """CREATE INDEX bag_stroke_bag ON bag_stroke(bag_id)""",
    )

    private class Row(val wearer: Id, val bag: Id, val data: ByteArray)

    fun run(db: Db) {
        V21.forEach { db.exec(it) }
        val store = Store(db)
        fun rows(kind: String) = db.query("SELECT wearer_id, bag_id, data FROM on_bag WHERE kind = ?", kind) { Row(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), it.bytes(2)) }
        fun Row.keep(kind: String, data: ByteArray?) = db.exec("UPDATE on_bag SET data = ? WHERE wearer_id = ? AND kind = ?", data, wearer.toBytes(), kind)
        fun Row.write(thing: Id?, ink: LabelInk) = store.setBagInk(bag, InkOn(wearer, thing), emptyList(), ink.strokes.mapIndexed { i, s -> BagStroke.of(s, i + 1L) })

        for (r in rows("ink")) { val ink = LabelInk.decode(r.data); r.write(null, ink); r.keep("ink", byteArrayOf(ink.space.code.toByte())) }
        db.exec("UPDATE on_bag SET kind = 'label' WHERE kind = 'ink'")
        for (r in rows("laid")) Decor.decode(Laid(r.data), r.wearer).let { d -> d.pieces.forEach { r.write(it.id, it.ink) }; r.keep("laid", d.encode()) }
        for (r in rows("taken-off")) DecorBin.decode(Laid(r.data), r.wearer).let { b -> b.things.forEach { r.write(it.piece.id, it.piece.ink) }; r.keep("taken-off", b.encode()) }
        // The bag's undo steps hold ink the old way (ADR 0030).
        for (bag in db.query("SELECT id FROM bag") { Id.fromBytes(it.bytes(0)) }) store.forgetHistory(bag)
    }
}
