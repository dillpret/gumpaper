package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.edit.EditCodec
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Bag
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.Container
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.Face
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.EraserStyle
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.LookCodec
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.PastedText
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.PictureUse
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.Placed
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.PrintedClip
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.Stationery
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolLook
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.model.codeOf
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.layout.FrozenLayout
import java.util.concurrent.ConcurrentHashMap

/**
 * Typed reads and writes over one GumPaper database. Not thread-safe: on the tablet only the
 * save thread writes (see [SaveQueue]); readers use their own connection.
 */
class Store(val db: Db) {

    // Bags and books

    fun insertBag(b: Bag) = db.exec("INSERT INTO bag(id, created_at) VALUES (?, ?)", b.id.toBytes(), b.createdAt)

    fun bags(): List<Bag> = db.query("SELECT id, created_at FROM bag ORDER BY id") { Bag(Id.fromBytes(it.bytes(0)), it.long(1)) }

    fun insertBook(b: Book) = db.exec(
        "INSERT INTO book(id, bag_id, kind, text_source_id, created_at, trashed_at) VALUES (?, ?, ?, ?, ?, ?)",
        b.id.toBytes(), b.bag.toBytes(), b.kind.code, b.textSource?.toBytes(), b.createdAt, b.trashedAt,
    )

    fun books(bag: Id): List<Book> = db.query(
        "SELECT id, bag_id, kind, text_source_id, created_at, trashed_at FROM book WHERE bag_id = ? ORDER BY id", bag.toBytes(),
    ) { Book(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), codeOf<BookKind>(it.string(2)), it.bytesOrNull(3)?.let(Id::fromBytes), it.long(4), it.longOrNull(5)) }

    fun setBookTrashed(book: Id, at: Long?) = db.exec("UPDATE book SET trashed_at = ? WHERE id = ?", at, book.toBytes())

    /**
     * Permanently removes a book with everything bound into it (BIBLE-09 disposal): its surfaces,
     * layouts, notes, the ink on them, marks left with no ink, its binding and its undo history.
     */
    fun disposeBook(book: Id) = db.transaction {
        val b = book.toBytes()
        val seqs = "SELECT seq FROM surface WHERE book_id = ?"
        val portions = "SELECT seq FROM ink_portion WHERE surface_seq IN ($seqs)"
        val marks = db.query(
            "SELECT DISTINCT mark_id FROM ink_portion WHERE surface_seq IN ($seqs) UNION SELECT id FROM mark WHERE annotation_id IN (SELECT id FROM annotation WHERE book_id = ?)", b, b,
        ) { it.bytes(0) }
        db.exec("DELETE FROM ink_portion_band WHERE seq IN ($portions)", b)
        db.exec("DELETE FROM ink_portion_box WHERE seq IN ($portions)", b)
        db.exec("DELETE FROM ink_portion WHERE surface_seq IN ($seqs)", b)
        db.exec("UPDATE mark SET annotation_id = NULL WHERE annotation_id IN (SELECT id FROM annotation WHERE book_id = ?)", b)
        // Ink is per surface, so a mark that also reached another book keeps its other portions.
        marks.forEach { db.exec("DELETE FROM mark WHERE id = ? AND NOT EXISTS (SELECT 1 FROM ink_portion WHERE mark_id = ?)", it, it) }
        db.exec("DELETE FROM annotation WHERE book_id = ?", b)
        db.exec("DELETE FROM heading WHERE book_id = ?", b)
        db.exec("DELETE FROM layout WHERE surface_id IN (SELECT id FROM surface WHERE book_id = ?)", b)
        // Clippings lying in the book go with it (their backlinks with them, CLIP-09).
        db.exec("DELETE FROM clipping WHERE surface_id IN (SELECT id FROM surface WHERE book_id = ?)", b)
        // Photos, stickers, notes and scraps lying in it go too, and stop holding on to their pictures.
        db.exec("DELETE FROM picture_use WHERE kind IN (?, ?) AND user_id IN (SELECT id FROM surface WHERE book_id = ?)", PictureUse.PLACED.code, PictureUse.WASTEBASKET.code, b)
        db.exec("DELETE FROM placed_object WHERE surface_id IN (SELECT id FROM surface WHERE book_id = ?)", b)
        db.exec("DELETE FROM pasted_text WHERE book_id = ?", b)
        db.exec("DELETE FROM printed_clip WHERE book_id = ?", b)
        db.exec("DELETE FROM surface WHERE book_id = ?", b)
        db.exec("DELETE FROM binding WHERE book_id = ?", b)
        // Its cover's and spine's ink and what is laid on them, and how it stood in the bag.
        BagInk.ofBook(book).forEach(::dropKept)
        forgetHistory(book)
        db.exec("DELETE FROM book WHERE id = ?", b)
    }

    /**
     * Permanently removes a note from the wastebasket (SAFE-12): its section, the writing in it, and
     * the links from Bible marks (which stay as plain marks). Its Bible's undo history goes too,
     * since that history can refer to the note.
     */
    fun disposeNote(note: Id) = db.transaction {
        val n = note.toBytes()
        val (book, section) = db.queryOne("SELECT book_id, section_id FROM annotation WHERE id = ?", n) { it.bytes(0) to it.bytes(1) } ?: return@transaction
        dropInkOn(section)
        // What still lies in it goes with it; what was taken off it before waits in the wastebasket on its own (SAFE-16).
        val sectionId = Id.fromBytes(section)
        (clipsOn(sectionId) + objectsOn(sectionId)).filter { it.trashedAt == null }.forEach { dropThing(it.id) }
        db.exec("UPDATE mark SET annotation_id = NULL WHERE annotation_id = ?", n)
        db.exec("DELETE FROM annotation WHERE id = ?", n)
        db.exec("DELETE FROM layout WHERE surface_id = ?", section)
        db.exec("DELETE FROM surface WHERE id = ?", section)
        forgetHistory(Id.fromBytes(book))
    }

    /**
     * Throws a page in the wastebasket away for good (SAFE-12, SAFE-18) with its ink, headings and
     * what lies on it. What was taken off it before waits in the wastebasket on its own. True when
     * its notebook's undo history had to go too, because a step in it still knew the page.
     */
    fun disposePage(page: Id): Boolean = db.transaction {
        val p = page.toBytes()
        val book = db.queryOne("SELECT book_id FROM surface WHERE id = ? AND trashed_at IS NOT NULL", p) { it.bytes(0) } ?: return@transaction false
        val heads = db.query("SELECT surface_id FROM heading WHERE page_id = ?", p) { Id.fromBytes(it.bytes(0)) }
        val things = (clipsOn(page) + objectsOn(page)).filter { it.trashedAt == null }.map { it.id }
        val gone = (heads + things + page).toHashSet()
        val known = db.query("SELECT data FROM history WHERE workspace_id = ?", book) { EditCodec.decode(it.bytes(0)).touches(gone) }.any { it }
        if (known) forgetHistory(Id.fromBytes(book))
        things.forEach(::dropThing)
        heads.forEach { dropInkOn(it.toBytes()); deleteHeading(it) }
        dropInkOn(p); deleteSurface(page)
        known
    }

    /** Removes the ink on surface [id], and the marks that had no other. */
    private fun dropInkOn(id: ByteArray) {
        val seq = "SELECT seq FROM surface WHERE id = ?"
        val portions = "SELECT seq FROM ink_portion WHERE surface_seq IN ($seq)"
        val marks = db.query("SELECT DISTINCT mark_id FROM ink_portion WHERE surface_seq IN ($seq)", id) { it.bytes(0) }
        db.exec("DELETE FROM ink_portion_band WHERE seq IN ($portions)", id)
        db.exec("DELETE FROM ink_portion_box WHERE seq IN ($portions)", id)
        db.exec("DELETE FROM ink_portion WHERE surface_seq IN ($seq)", id)
        marks.forEach { db.exec("DELETE FROM mark WHERE id = ? AND NOT EXISTS (SELECT 1 FROM ink_portion WHERE mark_id = ?)", it, it) }
    }

    /**
     * Removes a clipping or placed object with its ink and its hold on its picture. The words of
     * lettering and pasted text stay with the book: copies of the piece may share them.
     */
    private fun dropThing(id: Id) {
        val b = id.toBytes()
        dropInkOn(b)
        db.exec("DELETE FROM clipping WHERE surface_id = ?", b)
        deleteObject(id)
    }

    // Things taken off their paper (SAFE-08, SAFE-16): the same rows as ever, with trashed_at set.

    private val inLiveBook = "s.book_id IN (SELECT id FROM book WHERE bag_id = ? AND trashed_at IS NULL)"

    private fun hasInk(surface: Id) = db.queryOne("SELECT 1 FROM ink_portion WHERE surface_seq = (SELECT seq FROM surface WHERE id = ?) LIMIT 1", surface.toBytes()) { true } == true

    /** What waits in [bag]'s wastebasket after being taken off a page, a Bible or a note, newest first. A deleted book keeps its own with it. */
    fun trashedThings(bag: Id): List<Placed> {
        val b = bag.toBytes()
        val all: List<Placed> = db.query("$clipColumns WHERE c.trashed_at IS NOT NULL AND $inLiveBook", b, read = ::clipRow) +
            db.query("$objectColumns WHERE o.trashed_at IS NOT NULL AND $inLiveBook", b, read = ::objectRow)
        return all.filter { it.worthKeeping(written = hasInk(it.id)) }.sortedByDescending { it.trashedAt }
    }

    /**
     * Throws [things] in the wastebasket away for good (SAFE-12). The undo history of a book is
     * dropped only when a step in it still knows one of them. Returns those books.
     */
    fun disposeThings(things: Collection<Placed>): Set<Id> = db.transaction {
        val cleared = HashSet<Id>()
        for ((book, own) in things.filter { it.trashedAt != null }.groupBy { it.book }) {
            val ids = own.mapTo(HashSet()) { it.id }
            val steps = db.query("SELECT data FROM history WHERE workspace_id = ?", book.toBytes()) { EditCodec.decode(it.bytes(0)).touches(ids) }
            if (steps.any { it }) { forgetHistory(book); cleared += book }
            ids.forEach(::dropThing)
        }
        cleared
    }

    /**
     * About how many bytes the wastebasket of [bag] holds (SAFE-10): the ink and layouts of
     * deleted Bibles and notes, the ink on things taken off their paper and the pictures only
     * they still show, plus a small allowance per deleted bag item. Approximate on purpose: it
     * tells the owner what emptying would free, not an exact file size.
     */
    fun wastebasketBytes(bag: Id): Long {
        val b = bag.toBytes()
        val trashedBooks = "SELECT id FROM book WHERE bag_id = ? AND trashed_at IS NOT NULL"
        val noteSections = """SELECT a.section_id FROM annotation a JOIN book k ON k.id = a.book_id
            WHERE k.bag_id = ? AND k.trashed_at IS NULL AND a.trashed_at IS NOT NULL"""
        // Deleted pages (SAFE-18) and what lies on them; live headings and things name their page as parent.
        val pages = "SELECT id FROM surface WHERE trashed_at IS NOT NULL AND book_id IN (SELECT id FROM book WHERE bag_id = ?)"
        val liesOnPages = """SELECT surface_id FROM heading WHERE page_id IN ($pages)
            UNION SELECT surface_id FROM placed_object WHERE parent_id IN ($pages) AND trashed_at IS NULL
            UNION SELECT surface_id FROM clipping WHERE parent_id IN ($pages) AND trashed_at IS NULL"""
        val surfaces = "SELECT seq FROM surface WHERE book_id IN ($trashedBooks) OR id IN ($noteSections) OR id IN ($pages) OR id IN ($liesOnPages)"
        val ink = db.queryOne("SELECT COALESCE(SUM(LENGTH(points) + 64), 0) FROM ink_portion WHERE surface_seq IN ($surfaces)", b, b, b, b, b, b) { it.long(0) } ?: 0L
        val layouts = db.queryOne(
            "SELECT COALESCE(SUM(LENGTH(data)), 0) FROM layout WHERE surface_id IN (SELECT id FROM surface WHERE book_id IN ($trashedBooks) OR id IN ($noteSections))", b, b,
        ) { it.long(0) } ?: 0L
        val pasted = db.queryOne("SELECT COALESCE(SUM(LENGTH(content) + LENGTH(layout)), 0) FROM pasted_text WHERE book_id IN ($trashedBooks)", b) { it.long(0) } ?: 0L
        val printed = db.queryOne("SELECT COALESCE(SUM(LENGTH(layout)), 0) FROM printed_clip WHERE book_id IN ($trashedBooks)", b) { it.long(0) } ?: 0L
        val items = (db.queryOne("SELECT COUNT(*) FROM stationery WHERE bag_id = ? AND trashed_at IS NOT NULL", b) { it.long(0) } ?: 0L) +
            (db.queryOne("SELECT COUNT(*) FROM container WHERE bag_id = ? AND trashed_at IS NOT NULL", b) { it.long(0) } ?: 0L) +
            (db.queryOne("SELECT COUNT(*) FROM divider WHERE bag_id = ? AND trashed_at IS NOT NULL", b) { it.long(0) } ?: 0L)
        val things = trashedThings(bag)
        val onThings = things.sumOf { t -> db.queryOne("SELECT COALESCE(SUM(LENGTH(points) + 64), 0) FROM ink_portion WHERE surface_seq = (SELECT seq FROM surface WHERE id = ?)", t.id.toBytes()) { it.long(0) } ?: 0L }
        val binned = db.queryOne("SELECT COALESCE(SUM(LENGTH(data)), 0) FROM on_bag WHERE bag_id = ? AND kind = ?", b, Kept.TAKEN_OFF.code) { it.long(0) } ?: 0L
        val inBin = "(u.kind = '${PictureUse.WASTEBASKET.code}' OR u.user_id IN (SELECT surface_id FROM placed_object WHERE parent_id IN ($pages)))"
        val pictures = db.queryOne(
            """SELECT COALESCE(SUM(p.bytes), 0) FROM picture p WHERE p.bag_id = ?
               AND EXISTS (SELECT 1 FROM picture_use u WHERE u.bag_id = p.bag_id AND u.hash = p.hash AND $inBin)
               AND NOT EXISTS (SELECT 1 FROM picture_use u WHERE u.bag_id = p.bag_id AND u.hash = p.hash AND u.kind <> '${PictureUse.HISTORY.code}' AND NOT $inBin)""", b, b, b,
        ) { it.long(0) } ?: 0L
        return ink + layouts + pasted + printed + onThings + binned + pictures + (items + things.size + trashedPages(bag).size) * 256
    }

    /** Notes in the wastebasket on live books of [bag]: id, book, scroll division, colour, deleted at. */
    fun trashedNotes(bag: Id): List<TrashedNoteRow> = db.query(
        """SELECT a.id, a.book_id, s.division, a.argb, a.trashed_at FROM annotation a
           JOIN book b ON b.id = a.book_id JOIN surface s ON s.id = a.scroll_id
           WHERE b.bag_id = ? AND b.trashed_at IS NULL AND a.trashed_at IS NOT NULL ORDER BY a.trashed_at DESC""", bag.toBytes(),
    ) { TrashedNoteRow(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), it.stringOrNull(2), it.long(3).toInt(), it.long(4)) }

    class TrashedNoteRow(val id: Id, val book: Id, val division: String?, val argb: Int, val at: Long)

    // The bag's contents (WU-11)

    fun insertStationery(s: Stationery, place: Place) = db.transaction {
        db.exec(
            "INSERT INTO stationery(id, bag_id, tool, style_id, keepsake_id, created_at, trashed_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            s.id.toBytes(), s.bag.toBytes(), s.tool.code, s.style?.toBytes(), s.keepsake?.toBytes(), s.createdAt, s.trashedAt,
        )
        setPlace(s.id, place)
        useStickerPicture(s.id, s.bag, s.style)
    }

    fun deleteStationery(id: Id) = db.transaction {
        db.exec("DELETE FROM picture_use WHERE kind = ? AND user_id = ?", PictureUse.STICKER.code, id.toBytes())
        db.exec("DELETE FROM bag_place WHERE item_id = ?", id.toBytes())
        db.exec("DELETE FROM stationery WHERE id = ?", id.toBytes())
    }

    fun setStationeryStyle(id: Id, style: Id?) = db.transaction {
        db.exec("UPDATE stationery SET style_id = ? WHERE id = ?", style?.toBytes(), id.toBytes())
        db.queryOne("SELECT bag_id FROM stationery WHERE id = ?", id.toBytes()) { Id.fromBytes(it.bytes(0)) }?.let { useStickerPicture(id, it, style) }
    }

    /**
     * Makes a tool the Keepsake [keepsake]. The keepsake row then stays for ever, even once the tool
     * is thrown away: ink and undo histories keep naming the category they were made in (SAFE-13).
     */
    fun setKeepsake(bag: Id, item: Id, keepsake: Id?) = db.transaction {
        if (keepsake != null) db.exec("INSERT OR IGNORE INTO keepsake(id, bag_id, created_at) VALUES (?, ?, ?)", keepsake.toBytes(), bag.toBytes(), System.currentTimeMillis())
        db.exec("UPDATE stationery SET keepsake_id = ? WHERE id = ?", keepsake?.toBytes(), item.toBytes())
    }

    /** The picture on a sticker, or tiled on a pad, with [style]. */
    fun pictureOf(style: Id?): String? = (style?.let(::look) as? Sheet)?.look?.picture

    /** A sticker or pad holds on to its picture for as long as it exists, in the wastebasket too (IMPORT-04). */
    private fun useStickerPicture(item: Id, bag: Id, style: Id?) {
        db.exec("DELETE FROM picture_use WHERE kind = ? AND user_id = ?", PictureUse.STICKER.code, item.toBytes())
        pictureOf(style)?.let { addPictureUse(bag, it, PictureUse.STICKER, item) }
    }
    fun setStationeryTrashed(id: Id, at: Long?) = db.exec("UPDATE stationery SET trashed_at = ? WHERE id = ?", at, id.toBytes())

    /** Every stationery item of [bag], trashed ones included, oldest first. */
    fun stationery(bag: Id): List<Stationery> = db.query(
        "SELECT id, bag_id, tool, style_id, keepsake_id, created_at, trashed_at FROM stationery WHERE bag_id = ? ORDER BY created_at, id", bag.toBytes(),
    ) {
        Stationery(
            Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), codeOf<ToolType>(it.string(2)), it.bytesOrNull(3)?.let(Id::fromBytes),
            it.bytesOrNull(4)?.let(Id::fromBytes), it.long(5), it.longOrNull(6),
        )
    }

    fun setPlace(item: Id, p: Place) = db.exec(
        "INSERT OR REPLACE INTO bag_place(item_id, divider_id, container_id, x_mm, y_mm, rot_deg) VALUES (?, ?, ?, ?, ?, ?)",
        item.toBytes(), p.divider.toBytes(), p.container?.toBytes(), p.xMm, p.yMm, p.rotDeg.toDouble(),
    )

    fun place(item: Id): Place? = db.queryOne("SELECT divider_id, container_id, x_mm, y_mm, rot_deg FROM bag_place WHERE item_id = ?", item.toBytes()) {
        Place(Id.fromBytes(it.bytes(0)), it.double(2), it.double(3), it.double(4).toFloat(), it.bytesOrNull(1)?.let(Id::fromBytes))
    }

    fun insertDivider(d: Divider) = db.exec(
        "INSERT INTO divider(id, bag_id, order_key, argb, icon, tab_x, created_at, trashed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        d.id.toBytes(), d.bag.toBytes(), d.orderKey, d.argb, d.icon, d.tabX.toDouble(), d.createdAt, d.trashedAt,
    )

    fun updateDivider(d: Divider) = db.exec(
        "UPDATE divider SET order_key = ?, argb = ?, icon = ?, tab_x = ?, trashed_at = ? WHERE id = ?",
        d.orderKey, d.argb, d.icon, d.tabX.toDouble(), d.trashedAt, d.id.toBytes(),
    )

    fun deleteDivider(id: Id) = db.exec("DELETE FROM divider WHERE id = ?", id.toBytes())

    /** Every divider of [bag], trashed ones included, in order. */
    fun dividers(bag: Id): List<Divider> = db.query(
        "SELECT id, bag_id, order_key, argb, icon, tab_x, created_at, trashed_at FROM divider WHERE bag_id = ? ORDER BY order_key, id", bag.toBytes(),
    ) { Divider(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), it.string(2), it.long(3).toInt(), it.string(4), it.double(5).toFloat(), it.long(6), it.longOrNull(7)) }

    fun insertContainer(c: Container, place: Place) = db.transaction {
        db.exec(
            "INSERT INTO container(id, bag_id, kind, material, argb, created_at, trashed_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            c.id.toBytes(), c.bag.toBytes(), c.kind.code, c.material, c.argb, c.createdAt, c.trashedAt,
        )
        setPlace(c.id, place)
    }

    fun deleteContainer(id: Id) = db.transaction {
        db.exec("DELETE FROM bag_place WHERE item_id = ?", id.toBytes())
        db.exec("DELETE FROM container WHERE id = ?", id.toBytes())
    }

    fun updateContainer(c: Container) = db.exec(
        "UPDATE container SET material = ?, argb = ?, trashed_at = ? WHERE id = ?", c.material, c.argb, c.trashedAt, c.id.toBytes(),
    )

    /** Every container of [bag], trashed ones included, oldest first. */
    fun containers(bag: Id): List<Container> = db.query(
        "SELECT id, bag_id, kind, material, argb, created_at, trashed_at FROM container WHERE bag_id = ? ORDER BY created_at, id", bag.toBytes(),
    ) { Container(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), codeOf<ContainerKind>(it.string(2)), it.string(3), it.long(4).toInt(), it.long(5), it.longOrNull(6)) }

    fun insertSwatch(bag: Id, index: Int, argb: Int) = db.transaction {
        db.exec("UPDATE swatch SET idx = idx + 1 WHERE bag_id = ? AND idx >= ?", bag.toBytes(), index)
        db.exec("INSERT INTO swatch(bag_id, idx, argb) VALUES (?, ?, ?)", bag.toBytes(), index, argb)
    }

    fun deleteSwatch(bag: Id, index: Int) = db.transaction {
        db.exec("DELETE FROM swatch WHERE bag_id = ? AND idx = ?", bag.toBytes(), index)
        db.exec("UPDATE swatch SET idx = idx - 1 WHERE bag_id = ? AND idx > ?", bag.toBytes(), index)
    }

    /**
     * Sets or clears ([data] null) what is kept [on] a part of the bag. Pictures shown by what
     * lies there are in use as decoration, and by what was taken off as the wastebasket's (IMPORT-04).
     */
    fun setKept(bag: Id, on: KeptOn, data: ByteArray?) = db.transaction {
        val wearer = on.wearer.toBytes(); val use = if (on.what == Kept.TAKEN_OFF) PictureUse.WASTEBASKET else PictureUse.DECORATION
        db.exec("DELETE FROM on_bag WHERE wearer_id = ? AND kind = ?", wearer, on.what.code)
        if (on.what == Kept.TAKEN_OFF || on.what == Kept.LAID) db.exec("DELETE FROM picture_use WHERE kind = ? AND user_id = ?", use.code, wearer)
        if (data != null) {
            db.exec("INSERT INTO on_bag(wearer_id, kind, bag_id, data) VALUES (?, ?, ?, ?)", wearer, on.what.code, bag.toBytes(), data)
            for (hash in Decor.picturesIn(on.what, data)) addPictureUse(bag, hash, use, on.wearer)
        }
    }

    /** Everything kept for [wearer] goes, with its hold on pictures. */
    private fun dropKept(wearer: Id) {
        db.exec("DELETE FROM on_bag WHERE wearer_id = ?", wearer.toBytes())
        db.exec("DELETE FROM picture_use WHERE kind IN (?, ?) AND user_id = ?", PictureUse.DECORATION.code, PictureUse.WASTEBASKET.code, wearer.toBytes())
    }

    /** Everything kept for the parts of [bag]. */
    fun kept(bag: Id): Map<KeptOn, ByteArray> = db.query("SELECT wearer_id, kind, data FROM on_bag WHERE bag_id = ?", bag.toBytes()) {
        KeptOn(Id.fromBytes(it.bytes(0)), codeOf(it.string(1))) to it.bytes(2)
    }.toMap()

    fun swatches(bag: Id): List<Int> = db.query("SELECT argb FROM swatch WHERE bag_id = ? ORDER BY idx", bag.toBytes()) { it.long(0).toInt() }

    fun setQuickSlots(bag: Id, items: List<Id>) = db.transaction {
        db.exec("DELETE FROM quick_slot WHERE bag_id = ?", bag.toBytes())
        items.forEachIndexed { i, it -> db.exec("INSERT INTO quick_slot(bag_id, idx, item_id) VALUES (?, ?, ?)", bag.toBytes(), i, it.toBytes()) }
    }

    fun quickSlots(bag: Id): List<Id> = db.query("SELECT item_id FROM quick_slot WHERE bag_id = ? ORDER BY idx", bag.toBytes()) { Id.fromBytes(it.bytes(0)) }

    // Surfaces

    fun insertSurface(s: Surface) = db.exec(
        """INSERT INTO surface(id, book_id, kind, face, parent_id, order_key, width_mm, height_mm, created_at, modified_at, division, outline)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        s.id.toBytes(), s.book.toBytes(), s.kind.code, s.face.code, s.parent?.toBytes(), s.orderKey,
        s.size?.width, s.size?.height, s.createdAt, s.modifiedAt, s.division, s.outline?.encode(),
    )

    /**
     * Removes a surface that no longer holds ink (a deleted notebook page, NOTE-05): its ink is
     * taken away first by the same edit, so a portion left here is a bug and is refused.
     */
    fun deleteSurface(id: Id) = db.transaction {
        val b = id.toBytes()
        val left = db.queryOne("SELECT COUNT(*) FROM ink_portion WHERE surface_seq = (SELECT seq FROM surface WHERE id = ?)", b) { it.long(0) } ?: 0L
        require(left == 0L) { "surface $id still holds $left ink portions" }
        db.exec("DELETE FROM layout WHERE surface_id = ?", b)
        db.exec("DELETE FROM surface WHERE id = ?", b)
    }

    /** Moves a surface among its siblings (page reorder, NOTE-05). */
    fun setSurfaceOrder(id: Id, orderKey: String) = db.exec("UPDATE surface SET order_key = ? WHERE id = ?", orderKey, id.toBytes())

    /** Changes only a surface's shape (OBJECT-17 to OBJECT-21); its ink is never touched (ENG-15). */
    fun setOutline(surface: Id, outline: Outline?) =
        db.exec("UPDATE surface SET outline = ? WHERE id = ?", outline?.encode(), surface.toBytes())

    /** Moves a notebook page to the wastebasket or back, with everything on it (SAFE-18). */
    fun setSurfaceTrashed(id: Id, at: Long?) = db.exec("UPDATE surface SET trashed_at = ? WHERE id = ?", at, id.toBytes())

    /** Every notebook page in the wastebasket. */
    fun trashedPageIds(): Set<Id> = db.query("SELECT id FROM surface WHERE trashed_at IS NOT NULL") { Id.fromBytes(it.bytes(0)) }.toHashSet()

    /** The pages in [bag]'s wastebasket and when they went there, newest first; those of a deleted notebook too. */
    fun trashedPages(bag: Id): List<Pair<Surface, Long>> = db.query(
        """SELECT id, book_id, kind, face, parent_id, order_key, width_mm, height_mm, created_at, modified_at, division, outline, trashed_at
           FROM surface WHERE trashed_at IS NOT NULL AND book_id IN (SELECT id FROM book WHERE bag_id = ?) ORDER BY trashed_at DESC, id""", bag.toBytes(),
    ) { surfaceRow(it) to it.long(12) }

    /** The surfaces of [book], without its pages in the wastebasket. */
    fun surfaces(book: Id): List<Surface> = db.query(
        """SELECT id, book_id, kind, face, parent_id, order_key, width_mm, height_mm, created_at, modified_at, division, outline
           FROM surface WHERE book_id = ? AND trashed_at IS NULL ORDER BY order_key, id""", book.toBytes(),
    ) { surfaceRow(it) }

    private fun surfaceRow(it: Row): Surface {
        val w = it.doubleOrNull(6); val h = it.doubleOrNull(7)
        return Surface(
            Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), codeOf<SurfaceKind>(it.string(2)), codeOf<Face>(it.string(3)),
            it.bytesOrNull(4)?.let(Id::fromBytes), it.string(5), if (w != null && h != null) MmSize(w, h) else null, it.long(8), it.long(9),
            it.stringOrNull(10), it.bytesOrNull(11)?.let(Outline::decode),
        )
    }

    // Scripture clippings (CLIP-01, XREF-05): a surface plus where it lies and what it shows.

    fun insertClip(c: ScriptureClip) = db.transaction {
        insertSurface(c.surface)
        db.exec(
            "INSERT INTO clipping(surface_id, parent_id, x_mm, y_mm, rot_deg, scale, trashed_at, taped, look, unfinished, pasted_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            c.id.toBytes(), c.parent.toBytes(), c.xMm, c.yMm, c.rotDeg, c.scale, c.trashedAt, if (c.taped) 1 else 0, lookOf(c), if (c.unfinished) 1 else 0, c.pasted?.toBytes(),
        )
        setPassage(c)
    }

    /** Which verses a scripture clipping shows, and its lines once it is finished. */
    private fun setPassage(c: ScriptureClip) {
        if (c.pasted != null) return
        db.exec(
            "INSERT OR REPLACE INTO passage(clipping_id, source_book_id, book_code, from_chapter, from_verse, to_chapter, to_verse, printed_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            c.id.toBytes(), c.sourceBook.toBytes(), c.bookCode, c.fromChapter, c.fromVerse, c.toChapter, c.toVerse, c.printed?.toBytes(),
        )
    }

    // The lines of finished scripture clippings (ENG-16): written once, before the edit that finishes the clipping.

    fun insertPrintedClip(p: PrintedClip) = db.exec("INSERT OR IGNORE INTO printed_clip(id, book_id, layout) VALUES (?, ?, ?)", p.id.toBytes(), p.book.toBytes(), p.layout)

    fun printedClip(id: Id): PrintedClip? = db.queryOne("SELECT id, book_id, layout FROM printed_clip WHERE id = ?", id.toBytes()) {
        PrintedClip(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), it.bytes(2))
    }

    // The words of pasted text clippings (PASTE-05): written once, before the clipping showing them.

    fun insertPastedText(t: PastedText) = db.exec(
        "INSERT OR IGNORE INTO pasted_text(id, book_id, content, layout, look) VALUES (?, ?, ?, ?, ?)", t.id.toBytes(), t.book.toBytes(), t.content, t.layout, t.look)

    fun pastedText(id: Id): PastedText? = db.queryOne("SELECT id, book_id, content, layout, look FROM pasted_text WHERE id = ?", id.toBytes()) {
        PastedText(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), it.bytes(2), it.bytes(3), it.string(4))
    }

    /** A clipping moved, resized, reworded, finished, taped, moved to another page or taken off (WU-23): its row and its surface's place and size. */
    fun updateClip(c: ScriptureClip) = db.transaction {
        db.exec(
            "UPDATE surface SET parent_id = ?, width_mm = ?, height_mm = ?, modified_at = ?, order_key = ?, outline = ?, division = ? WHERE id = ?",
            c.parent.toBytes(), c.surface.size?.width, c.surface.size?.height, c.surface.modifiedAt, c.surface.orderKey, c.surface.outline?.encode(), c.surface.division, c.id.toBytes(),
        )
        db.exec(
            "UPDATE clipping SET parent_id = ?, x_mm = ?, y_mm = ?, rot_deg = ?, scale = ?, trashed_at = ?, taped = ?, look = ?, unfinished = ?, pasted_id = ? WHERE surface_id = ?",
            c.parent.toBytes(), c.xMm, c.yMm, c.rotDeg, c.scale, c.trashedAt, if (c.taped) 1 else 0, lookOf(c), if (c.unfinished) 1 else 0, c.pasted?.toBytes(), c.id.toBytes(),
        )
        setPassage(c)
    }

    /** A plain scrap stores no look. */
    private fun lookOf(c: ScriptureClip): String? = LookCodec.encode(c.look).ifEmpty { null }

    /** Removes a clipping and its surface. Only an undo does this (placing is one undoable step). */
    fun deleteClip(id: Id) = db.transaction {
        db.exec("DELETE FROM clipping WHERE surface_id = ?", id.toBytes())
        db.exec("DELETE FROM surface WHERE id = ?", id.toBytes())
    }

    private val clipColumns = """SELECT s.id, s.book_id, s.kind, s.face, s.parent_id, s.order_key, s.width_mm, s.height_mm, s.created_at, s.modified_at, s.division, s.outline,
                  c.x_mm, c.y_mm, c.rot_deg, c.scale, c.trashed_at, c.taped, c.look, c.unfinished, c.pasted_id,
                  p.source_book_id, p.book_code, p.from_chapter, p.from_verse, p.to_chapter, p.to_verse, p.printed_id
           FROM clipping c JOIN surface s ON s.id = c.surface_id LEFT JOIN passage p ON p.clipping_id = c.surface_id"""

    /** Clippings lying on [parent], oldest first (later ones lie on top). */
    fun clipsOn(parent: Id): List<ScriptureClip> =
        db.query("$clipColumns WHERE c.parent_id = ? ORDER BY s.created_at, s.id", parent.toBytes(), read = ::clipRow)

    /** Clippings in all of [scroll]'s margin sections, in one read (PERF-05: never a query per note). */
    fun clipsInMargin(scroll: Id): List<ScriptureClip> = db.query(
        "$clipColumns WHERE c.parent_id IN (SELECT section_id FROM annotation WHERE scroll_id = ?) ORDER BY s.created_at, s.id", scroll.toBytes(), read = ::clipRow)

    /** Every clipping cut from Bible [source], in any book, for its backlink labels (CLIP-08), oldest first. */
    fun clipsFrom(source: Id): List<ScriptureClip> =
        db.query("$clipColumns WHERE p.source_book_id = ? ORDER BY s.created_at, s.id", source.toBytes(), read = ::clipRow)

    /** Every clipping lying in book [book] (a notebook's pages), oldest first, in one read. */
    fun clipsInBook(book: Id): List<ScriptureClip> =
        db.query("$clipColumns WHERE s.book_id = ? ORDER BY s.created_at, s.id", book.toBytes(), read = ::clipRow)

    fun clipById(id: Id): ScriptureClip? = db.query("$clipColumns WHERE c.surface_id = ?", id.toBytes(), read = ::clipRow).firstOrNull()

    private fun clipRow(it: Row): ScriptureClip {
        val surface = surfaceRow(it); val pasted = it.bytesOrNull(20)?.let(Id::fromBytes)
        val c = if (pasted != null) ScriptureClip.ofPasted(surface, pasted, 0.0, 0.0)
            else ScriptureClip(surface, Id.fromBytes(it.bytes(21)), it.string(22), it.long(23).toInt(), it.long(24).toInt(), it.long(25).toInt(), it.long(26).toInt(), 0.0, 0.0,
                printed = it.bytesOrNull(27)?.let(Id::fromBytes))
        return c.copy(xMm = it.double(12), yMm = it.double(13), rotDeg = it.double(14).toFloat(), scale = it.double(15).toFloat(), trashedAt = it.longOrNull(16),
            taped = it.long(17) != 0L, look = LookCodec.decode(it.stringOrNull(18).orEmpty()), unfinished = it.long(19) != 0L)
    }

    // Photos, stickers, sticky notes and paper scraps (WU-26): a surface plus its look and place.

    fun insertObject(o: PlacedObject) = db.transaction {
        insertSurface(o.surface)
        db.exec(
            "INSERT INTO placed_object(surface_id, book_id, parent_id, look, x_mm, y_mm, rot_deg, scale, trashed_at, taped, keepsake_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            o.id.toBytes(), o.book.toBytes(), o.parent.toBytes(), LookCodec.encode(o.look), o.xMm, o.yMm, o.rotDeg, o.scale, o.trashedAt, if (o.taped) 1 else 0, o.keepsake?.toBytes(),
        )
        usePicture(o)
    }

    /** An object moved, reshaped, restacked, moved to another page or taken off; its ink never changes (OBJECT-20). */
    fun updateObject(o: PlacedObject) = db.transaction {
        db.exec(
            "UPDATE surface SET parent_id = ?, width_mm = ?, height_mm = ?, modified_at = ?, order_key = ?, outline = ? WHERE id = ?",
            o.parent.toBytes(), o.widthMm, o.heightMm, o.surface.modifiedAt, o.surface.orderKey, o.surface.outline?.encode(), o.id.toBytes(),
        )
        db.exec(
            "UPDATE placed_object SET parent_id = ?, look = ?, x_mm = ?, y_mm = ?, rot_deg = ?, scale = ?, trashed_at = ?, taped = ? WHERE surface_id = ?",
            o.parent.toBytes(), LookCodec.encode(o.look), o.xMm, o.yMm, o.rotDeg, o.scale, o.trashedAt, if (o.taped) 1 else 0, o.id.toBytes(),
        )
        usePicture(o)
    }

    /** Removes an object and its surface: an undo of placing it, or throwing it away for good. */
    fun deleteObject(id: Id) = db.transaction {
        db.exec("DELETE FROM placed_object WHERE surface_id = ?", id.toBytes())
        dropPicture(id)
        db.exec("DELETE FROM surface WHERE id = ?", id.toBytes())
    }

    private fun dropPicture(o: Id) = db.exec("DELETE FROM picture_use WHERE kind IN (?, ?) AND user_id = ?", PictureUse.PLACED.code, PictureUse.WASTEBASKET.code, o.toBytes())

    /** Records which picture [o] holds on to: on its paper, or in the wastebasket (a blank thing taken off is not there, and then only undo needs it; IMPORT-04). */
    private fun usePicture(o: PlacedObject) {
        dropPicture(o.id)
        val hash = o.look.picture ?: return
        val use = if (o.trashedAt == null) PictureUse.PLACED else if (o.worthKeeping(written = hasInk(o.id))) PictureUse.WASTEBASKET else return
        bagOf(o.book)?.let { addPictureUse(it, hash, use, o.id) }
    }

    private val objectColumns = """SELECT s.id, s.book_id, s.kind, s.face, s.parent_id, s.order_key, s.width_mm, s.height_mm, s.created_at, s.modified_at, s.division, s.outline,
                  o.look, o.x_mm, o.y_mm, o.rot_deg, o.scale, o.trashed_at, o.taped, o.keepsake_id
           FROM placed_object o JOIN surface s ON s.id = o.surface_id"""

    fun objectsOn(parent: Id): List<PlacedObject> =
        db.query("$objectColumns WHERE o.parent_id = ? ORDER BY s.created_at, s.id", parent.toBytes(), read = ::objectRow)

    /** Objects in all of [scroll]'s margin sections, in one read (PERF-05: never a query per note). */
    fun objectsInMargin(scroll: Id): List<PlacedObject> = db.query(
        "$objectColumns WHERE o.parent_id IN (SELECT section_id FROM annotation WHERE scroll_id = ?) ORDER BY s.created_at, s.id", scroll.toBytes(), read = ::objectRow)

    /** Every object lying in [book], in one read. */
    fun objectsInBook(book: Id): List<PlacedObject> =
        db.query("$objectColumns WHERE o.book_id = ? ORDER BY s.created_at, s.id", book.toBytes(), read = ::objectRow)

    fun objectById(id: Id): PlacedObject? = db.query("$objectColumns WHERE o.surface_id = ?", id.toBytes(), read = ::objectRow).firstOrNull()

    private fun objectRow(it: Row) = PlacedObject(
        surfaceRow(it), LookCodec.decode(it.string(12)), it.double(13), it.double(14), it.double(15).toFloat(), it.double(16).toFloat(), it.longOrNull(17), it.long(18) != 0L,
        it.bytesOrNull(19)?.let(Id::fromBytes),
    )

    /** The bag [book] belongs to. */
    fun bagOf(book: Id): Id? = db.queryOne("SELECT bag_id FROM book WHERE id = ?", book.toBytes()) { Id.fromBytes(it.bytes(0)) }

    // Notebook headings (NOTE-06 to NOTE-09): a surface plus its level and place on its page.

    fun insertHeading(h: Heading) = db.transaction {
        insertSurface(h.surface)
        db.exec(
            "INSERT INTO heading(surface_id, book_id, page_id, level, x_mm, y_mm, trashed_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            h.id.toBytes(), h.surface.book.toBytes(), h.page.toBytes(), h.level, h.xMm, h.yMm, h.trashedAt,
        )
    }

    /** Moves, resizes or relevels a heading; its ink is in its own millimetres and never changes. */
    fun updateHeading(h: Heading) = db.transaction {
        db.exec("UPDATE heading SET level = ?, x_mm = ?, y_mm = ?, trashed_at = ? WHERE surface_id = ?", h.level, h.xMm, h.yMm, h.trashedAt, h.id.toBytes())
        db.exec("UPDATE surface SET width_mm = ?, height_mm = ?, modified_at = ? WHERE id = ?", h.widthMm, h.heightMm, h.surface.modifiedAt, h.id.toBytes())
    }

    /** Removes a heading whose ink the same edit already took away (see [deleteSurface]). */
    fun deleteHeading(id: Id) = db.transaction {
        db.exec("DELETE FROM heading WHERE surface_id = ?", id.toBytes())
        deleteSurface(id)
    }

    private val headingColumns = """SELECT s.id, s.book_id, s.kind, s.face, s.parent_id, s.order_key, s.width_mm, s.height_mm, s.created_at, s.modified_at, s.division, s.outline,
                  h.level, h.x_mm, h.y_mm, h.trashed_at
           FROM heading h JOIN surface s ON s.id = h.surface_id"""

    /** Every heading in [book]'s pages, in one read (PERF-05). */
    fun headings(book: Id): List<Heading> =
        db.query("$headingColumns WHERE h.book_id = ? ORDER BY s.created_at, s.id", book.toBytes(), read = ::headingRow)

    fun headingById(id: Id): Heading? = db.queryOne("$headingColumns WHERE h.surface_id = ?", id.toBytes(), read = ::headingRow)

    private fun headingRow(it: Row) = Heading(surfaceRow(it), it.long(12).toInt(), it.double(13), it.double(14), it.longOrNull(15))

    fun surfaceById(id: Id): Surface? = db.queryOne(
        """SELECT id, book_id, kind, face, parent_id, order_key, width_mm, height_mm, created_at, modified_at, division, outline
           FROM surface WHERE id = ?""", id.toBytes(),
    ) { surfaceRow(it) }

    // Pictures (ENG-14): files live outside the database; these rows list them and their users.

    fun insertPicture(p: Picture) = db.exec(
        "INSERT OR IGNORE INTO picture(bag_id, hash, mime, width_px, height_px, bytes, added_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
        p.bag.toBytes(), p.hash, p.mime, p.widthPx, p.heightPx, p.bytes, p.addedAt,
    )

    fun pictures(bag: Id): List<Picture> = db.query(
        "SELECT bag_id, hash, mime, width_px, height_px, bytes, added_at FROM picture WHERE bag_id = ? ORDER BY added_at, hash", bag.toBytes(),
    ) { Picture(Id.fromBytes(it.bytes(0)), it.string(1), it.string(2), it.long(3).toInt(), it.long(4).toInt(), it.long(5), it.long(6)) }

    fun addPictureUse(bag: Id, hash: String, kind: PictureUse, user: Id) = db.exec(
        "INSERT OR IGNORE INTO picture_use(bag_id, hash, kind, user_id) VALUES (?, ?, ?, ?)", bag.toBytes(), hash, kind.code, user.toBytes(),
    )

    fun removePictureUse(bag: Id, hash: String, kind: PictureUse, user: Id) = db.exec(
        "DELETE FROM picture_use WHERE bag_id = ? AND hash = ? AND kind = ? AND user_id = ?", bag.toBytes(), hash, kind.code, user.toBytes(),
    )

    fun pictureUses(bag: Id, hash: String): Int =
        db.queryOne("SELECT COUNT(*) FROM picture_use WHERE bag_id = ? AND hash = ?", bag.toBytes(), hash) { it.long(0) }!!.toInt()

    /** Undo step [seq] of [workspace] can bring picture [hash] back into [book] (IMPORT-04). */
    fun keepForHistory(workspace: Id, seq: Long, book: Id, hash: String) {
        bagOf(book)?.let { addPictureUse(it, hash, PictureUse.HISTORY, historyUser(workspace, seq)) }
    }

    /** The same for a workshop step that can bring back a sticker's old look or a sticker itself. */
    fun keepStylesForHistory(bag: Id, seq: Long, styles: Collection<Id>) {
        for (s in styles) pictureOf(s)?.let { addPictureUse(bag, it, PictureUse.HISTORY, historyUser(bag, seq)) }
    }

    /** The same for a workshop step that can bring [pictures] back to a cover, spine, the flap or a divider. */
    fun keepDecorForHistory(bag: Id, seq: Long, pictures: Collection<String>) {
        for (hash in pictures) addPictureUse(bag, hash, PictureUse.HISTORY, historyUser(bag, seq))
    }

    /** Drops one undo step for good, with its hold on pictures. */
    fun forgetHistory(workspace: Id, seq: Long) {
        db.exec("DELETE FROM history WHERE workspace_id = ? AND seq = ?", workspace.toBytes(), seq)
        db.exec("DELETE FROM picture_use WHERE kind = ? AND user_id = ?", PictureUse.HISTORY.code, historyUser(workspace, seq).toBytes())
    }

    /** Drops [workspace]'s whole undo history. */
    fun forgetHistory(workspace: Id) {
        for (seq in db.query("SELECT seq FROM history WHERE workspace_id = ?", workspace.toBytes()) { it.long(0) }) forgetHistory(workspace, seq)
    }

    /** An id standing for one undo step in the picture use table. */
    private fun historyUser(workspace: Id, seq: Long) = Id.of(workspace.hi, workspace.lo xor seq)

    fun picture(bag: Id, hash: String): Picture? = db.queryOne(
        "SELECT bag_id, hash, mime, width_px, height_px, bytes, added_at FROM picture WHERE bag_id = ? AND hash = ?", bag.toBytes(), hash,
    ) { Picture(Id.fromBytes(it.bytes(0)), it.string(1), it.string(2), it.long(3).toInt(), it.long(4).toInt(), it.long(5), it.long(6)) }

    /** Pictures of [bag] that nothing uses any more: only these may be deleted from disk. */
    fun unusedPictures(bag: Id): List<Picture> {
        val used = db.query("SELECT DISTINCT hash FROM picture_use WHERE bag_id = ?", bag.toBytes()) { it.string(0) }.toHashSet()
        return pictures(bag).filter { it.hash !in used }
    }

    /**
     * About how much of the database is [bag]'s (IMPORT-04): books, ink and the bag itself share
     * one file, so with several bags it is split by how many surfaces each one's books have.
     */
    fun writingBytes(bag: Id): Long {
        val file = db.queryOne("PRAGMA page_count") { it.long(0) }!! * db.queryOne("PRAGMA page_size") { it.long(0) }!!
        if (bags().size <= 1) return file
        val all = db.queryOne("SELECT COUNT(*) FROM surface") { it.long(0) }!!.coerceAtLeast(1)
        val mine = db.queryOne("SELECT COUNT(*) FROM surface s JOIN book b ON b.id = s.book_id WHERE b.bag_id = ?", bag.toBytes()) { it.long(0) }!!
        return file * mine / all
    }

    fun deletePicture(bag: Id, hash: String) = db.transaction {
        require(pictureUses(bag, hash) == 0) { "picture $hash is still in use" }
        db.exec("DELETE FROM picture WHERE bag_id = ? AND hash = ?", bag.toBytes(), hash)
    }

    private fun surfaceSeq(id: Id): Long =
        db.queryOne("SELECT seq FROM surface WHERE id = ?", id.toBytes()) { it.long(0) } ?: error("no surface $id")

    // Brush styles: immutable, stored once per distinct content.

    /** Returns the id of the stored snapshot equal to [style], storing it with [newId] if new. */
    fun internStyle(style: ToolLook, newId: Id): Id {
        val text = when (style) { is BrushStyle -> BrushStyleCodec.encode(style); is Sheet -> LookCodec.encode(style); is LetterStyle -> style.encode(); is RulerStyle -> style.encode(); is EraserStyle -> style.encode() }
        val hash = BrushStyleCodec.hash(text)
        db.queryOne("SELECT id FROM brush_style WHERE hash = ?", hash) { Id.fromBytes(it.bytes(0)) }?.let { return it }
        db.exec("INSERT INTO brush_style(id, hash, data) VALUES (?, ?, ?)", newId.toBytes(), hash, text)
        return newId
    }

    /** The ink of a pen's style, or null for a pad or a sticker. */
    fun style(id: Id): BrushStyle? = look(id) as? BrushStyle

    // A stored look never changes and is never deleted, and every tool, holder, strip and stroke
    // asks for its own each time it is drawn: kept once read, or the bag is a query a tool a frame.
    private val looks = ConcurrentHashMap<Id, ToolLook>()

    /** What a stationery item with style [id] looks like: its ink, or its pieces. */
    fun look(id: Id): ToolLook? = looks[id] ?: db.queryOne("SELECT data FROM brush_style WHERE id = ?", id.toBytes()) { val t = it.string(0); LookCodec.sheet(t) ?: LetterStyle.decode(t) ?: RulerStyle.decode(t) ?: EraserStyle.decode(t) ?: BrushStyleCodec.decode(t) }
        ?.also { looks[id] = it }

    // Notes (Section 6): each with exactly one margin section surface.

    fun insertAnnotation(a: Annotation, section: Surface) = db.transaction {
        insertSurface(section)
        db.exec(
            "INSERT INTO annotation(id, book_id, scroll_id, section_id, start, argb, created_at, trashed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            a.id.toBytes(), a.book.toBytes(), a.scroll.toBytes(), a.section.toBytes(), a.start, a.argb.toLong(), a.createdAt, a.trashedAt,
        )
    }

    /** Removes a note and its section. Only an undo does this, after its marks are gone. */
    fun deleteAnnotation(a: Annotation) = db.transaction {
        db.exec("UPDATE mark SET annotation_id = NULL WHERE annotation_id = ?", a.id.toBytes())
        db.exec("DELETE FROM annotation WHERE id = ?", a.id.toBytes())
        db.exec("DELETE FROM surface WHERE id = ?", a.section.toBytes())
    }

    fun setAnnotationTrashed(note: Id, at: Long?) =
        db.exec("UPDATE annotation SET trashed_at = ? WHERE id = ?", at, note.toBytes())

    /** Marks linked to [note]. */
    fun marksOf(note: Id): List<Id> = db.query("SELECT id FROM mark WHERE annotation_id = ?", note.toBytes()) { Id.fromBytes(it.bytes(0)) }

    fun annotations(scroll: Id): List<Annotation> = db.query(
        "SELECT id, book_id, scroll_id, section_id, start, argb, created_at, trashed_at FROM annotation WHERE scroll_id = ? ORDER BY created_at, id",
        scroll.toBytes(), read = ::annotationRow,
    )

    private fun annotationRow(it: Row) = Annotation(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), Id.fromBytes(it.bytes(2)), Id.fromBytes(it.bytes(3)), it.stringOrNull(4), it.long(5).toInt(), it.long(6), it.longOrNull(7))

    // Marks and ink

    fun insertMark(m: Mark) = db.exec(
        "INSERT INTO mark(id, action_id, style_id, annotation_id, keepsake_id) VALUES (?, ?, ?, ?, ?)",
        m.id.toBytes(), m.action.toBytes(), m.style.toBytes(), m.annotation?.toBytes(), m.keepsake?.toBytes(),
    )

    fun setMarkAnnotation(mark: Id, annotation: Id?) =
        db.exec("UPDATE mark SET annotation_id = ? WHERE id = ?", annotation?.toBytes(), mark.toBytes())

    fun deleteMark(mark: Id) = db.transaction {
        db.query("SELECT id FROM ink_portion WHERE mark_id = ?", mark.toBytes()) { Id.fromBytes(it.bytes(0)) }.forEach(::deletePortion)
        db.exec("DELETE FROM mark WHERE id = ?", mark.toBytes())
    }

    fun mark(id: Id): Mark? = db.queryOne(
        "SELECT id, action_id, style_id, annotation_id, keepsake_id FROM mark WHERE id = ?", id.toBytes(),
    ) { Mark(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), Id.fromBytes(it.bytes(2)), it.bytesOrNull(3)?.let(Id::fromBytes), it.bytesOrNull(4)?.let(Id::fromBytes)) }

    fun insertPortion(p: InkPortion) = db.transaction {
        val s = surfaceSeq(p.surface)
        db.exec(
            "INSERT INTO ink_portion(id, mark_id, surface_seq, origin_x, origin_y, points) VALUES (?, ?, ?, ?, ?, ?)",
            p.id.toBytes(), p.mark.toBytes(), s, p.origin.x, p.origin.y, p.points,
        )
        val seq = db.queryOne("SELECT seq FROM ink_portion WHERE id = ?", p.id.toBytes()) { it.long(0) }!!
        db.exec(
            "INSERT INTO ink_portion_box(seq, surface_seq, min_x, max_x, min_y, max_y) VALUES (?, ?, ?, ?, ?, ?)",
            seq, s, p.bounds.minX, p.bounds.maxX, p.bounds.minY, p.bounds.maxY,
        )
        for (band in bands(p.bounds.minY, p.bounds.maxY)) db.exec("INSERT INTO ink_portion_band(surface_seq, band, seq) VALUES (?, ?, ?)", s, band, seq)
    }

    fun deletePortion(id: Id) = db.transaction {
        val seq = db.queryOne("SELECT seq FROM ink_portion WHERE id = ?", id.toBytes()) { it.long(0) } ?: return@transaction
        db.exec("DELETE FROM ink_portion_band WHERE seq = ?", seq)
        db.exec("DELETE FROM ink_portion_box WHERE seq = ?", seq)
        db.exec("DELETE FROM ink_portion WHERE seq = ?", seq)
    }

    /**
     * Ink portions of [surface] whose bounds meet [region] (surface millimetres), oldest first.
     * Callers clip precisely when drawing.
     */
    fun portionsIn(surface: Id, region: MmRect): List<InkPortion> = inkIn(surface, region).map { it.first }

    /** Portions of [surface] meeting [region] with each portion's brush style id (for drawing). */
    fun inkIn(surface: Id, region: MmRect): List<Pair<InkPortion, Id>> {
        // A surface not saved yet has no saved ink.
        val s = db.queryOne("SELECT seq FROM surface WHERE id = ?", surface.toBytes()) { it.long(0) } ?: return emptyList()
        val (b0, b1) = bandOf(region.minY) to bandOf(region.maxY)
        return db.query(
            """SELECT p.id, p.mark_id, p.origin_x, p.origin_y, b.min_x, b.min_y, b.max_x, b.max_y, p.points, m.style_id
               FROM ink_portion_box b JOIN ink_portion p ON p.seq = b.seq JOIN mark m ON m.id = p.mark_id
               WHERE b.seq IN (SELECT seq FROM ink_portion_band WHERE surface_seq = ? AND band BETWEEN ? AND ?)
                 AND b.min_x <= ? AND b.max_x >= ? AND b.min_y <= ? AND b.max_y >= ?
               ORDER BY p.seq""",
            s, b0, b1, region.maxX, region.minX, region.maxY, region.minY,
        ) {
            InkPortion(
                Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), surface, MmPoint(it.double(2), it.double(3)),
                MmRect(it.double(4), it.double(5), it.double(6), it.double(7)), it.bytes(8),
            ) to Id.fromBytes(it.bytes(9))
        }
    }

    class NotePortion(val portion: Id, val mark: Id, val note: Id, val bounds: MmRect)

    /** Every portion on [surface] whose mark belongs to a note. */
    fun notePortions(surface: Id): List<NotePortion> {
        val s = db.queryOne("SELECT seq FROM surface WHERE id = ?", surface.toBytes()) { it.long(0) } ?: return emptyList()
        return db.query(
            """SELECT p.id, m.annotation_id, b.min_x, b.min_y, b.max_x, b.max_y, m.id
               FROM ink_portion p JOIN mark m ON m.id = p.mark_id JOIN ink_portion_box b ON b.seq = p.seq
               WHERE p.surface_seq = ? AND m.annotation_id IS NOT NULL ORDER BY p.seq""", s,
        ) { NotePortion(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(6)), Id.fromBytes(it.bytes(1)), MmRect(it.double(2), it.double(3), it.double(4), it.double(5))) }
    }

    // Keepsake uses (WU-28)

    class KeepsakeInk(val portion: Id, val surface: Id, val bounds: MmRect)

    /** Every piece of ink [keepsake] has left in books that are not in the wastebasket, oldest first (TAG-04). */
    fun keepsakeInk(keepsake: Id): List<KeepsakeInk> = db.query(
        """SELECT p.id, s.id, b.min_x, b.min_y, b.max_x, b.max_y
           FROM mark m JOIN ink_portion p ON p.mark_id = m.id JOIN ink_portion_box b ON b.seq = p.seq
           JOIN surface s ON s.seq = p.surface_seq JOIN book k ON k.id = s.book_id
           WHERE m.keepsake_id = ? AND k.trashed_at IS NULL ORDER BY p.seq""", keepsake.toBytes(),
    ) { KeepsakeInk(Id.fromBytes(it.bytes(0)), Id.fromBytes(it.bytes(1)), MmRect(it.double(2), it.double(3), it.double(4), it.double(5))) }

    /** Every sticker, strip of tape and sticky note laid with [keepsake] and still there. */
    fun keepsakeObjects(keepsake: Id): List<PlacedObject> = db.query(
        "$objectColumns JOIN book k ON k.id = o.book_id WHERE o.keepsake_id = ? AND o.trashed_at IS NULL AND k.trashed_at IS NULL ORDER BY s.created_at, s.id",
        keepsake.toBytes(), read = ::objectRow)

    /** The note whose margin section [section] is. */
    fun annotationOf(section: Id): Annotation? = db.queryOne(
        "SELECT id, book_id, scroll_id, section_id, start, argb, created_at, trashed_at FROM annotation WHERE section_id = ?", section.toBytes(), read = ::annotationRow)

    /** How far down [scroll] the first of [note]'s marks is, or null when it has none there. */
    fun noteTop(note: Id, scroll: Id): Double? = db.queryOne(
        """SELECT MIN(b.min_y) FROM mark m JOIN ink_portion p ON p.mark_id = m.id JOIN ink_portion_box b ON b.seq = p.seq
           WHERE m.annotation_id = ? AND p.surface_seq = (SELECT seq FROM surface WHERE id = ?)""", note.toBytes(), scroll.toBytes(),
    ) { it.doubleOrNull(0) }

    private fun bandOf(y: Double): Long = Math.floorDiv(Math.floor(y).toLong(), BAND_MM.toLong())
    private fun bands(minY: Double, maxY: Double): LongRange = bandOf(minY)..bandOf(maxY)

    // Meta

    // ---- Binding and frozen layout (ENG-01) ----

    fun putBinding(book: Id, options: String, boundAt: Long?) =
        db.exec("INSERT OR REPLACE INTO binding(book_id, options, bound_at) VALUES (?, ?, ?)", book.toBytes(), options, boundAt)

    /** Options JSON and bound time (null while a draft). */
    fun binding(book: Id): Pair<String, Long?>? =
        db.queryOne("SELECT options, bound_at FROM binding WHERE book_id = ?", book.toBytes()) { it.string(0) to it.longOrNull(1) }

    fun putLayout(surface: Id, layout: FrozenLayout) =
        db.exec("INSERT OR REPLACE INTO layout(surface_id, format, data) VALUES (?, ?, ?)", surface.toBytes(), FrozenLayout.FORMAT.toLong(), layout.encode())

    fun layout(surface: Id): FrozenLayout? = db.queryOne("SELECT format, data FROM layout WHERE surface_id = ?", surface.toBytes()) {
        // Books bound by an earlier build keep their older format, which still decodes.
        check(it.long(0) in 1L..FrozenLayout.FORMAT.toLong()) { "layout format ${it.long(0)} is newer than this app" }
        FrozenLayout.decode(it.bytes(1))
    }

    fun meta(key: String): String? = db.queryOne("SELECT value FROM meta WHERE key = ?", key) { it.string(0) }
    fun setMeta(key: String, value: String) = db.exec("INSERT OR REPLACE INTO meta(key, value) VALUES (?, ?)", key, value)

    companion object {
        /** Height of a spatial-index band (ADR 0024). */
        const val BAND_MM = 32
    }
}
