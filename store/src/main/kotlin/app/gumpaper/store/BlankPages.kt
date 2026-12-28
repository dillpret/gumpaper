package app.gumpaper.store

import app.gumpaper.core.Id

/** At most [limit] of the pieces of ink saved on [surface]: enough to tell whether there is any, without reading it. */
internal fun Store.portionIds(surface: Id, limit: Int): List<Id> = db.query(
    "SELECT id FROM ink_portion WHERE surface_seq = (SELECT seq FROM surface WHERE id = ?) LIMIT ?", surface.toBytes(), limit) { Id.fromBytes(it.bytes(0)) }
