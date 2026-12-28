package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.model.PastedText
import app.gumpaper.core.model.PrintedClip

// The lines of finished scripture clippings (ENG-16): written once, before the edit that finishes the clipping.

fun Store.insertPrintedClip(p: PrintedClip) = db.exec("INSERT OR IGNORE INTO printed_clip(id, book_id, layout) VALUES (?, ?, ?)", p.id.toBytes(), p.book.toBytes(), p.layout)

fun Store.printedClip(id: Id): PrintedClip? = db.queryOne("SELECT id, book_id, layout FROM printed_clip WHERE id = ?", id.toBytes()) {
    PrintedClip(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), it.bytes(2))
}

// The words of pasted text clippings (PASTE-05): written once, before the clipping showing them.

fun Store.insertPastedText(t: PastedText) = db.exec(
    "INSERT OR IGNORE INTO pasted_text(id, book_id, content, layout, look) VALUES (?, ?, ?, ?, ?)", t.id.toBytes(), t.book.toBytes(), t.content, t.layout, t.look)

fun Store.pastedText(id: Id): PastedText? = db.queryOne("SELECT id, book_id, content, layout, look FROM pasted_text WHERE id = ?", id.toBytes()) {
    PastedText(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), it.bytes(2), it.bytes(3), it.string(4))
}
