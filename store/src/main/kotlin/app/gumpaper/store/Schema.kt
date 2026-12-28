package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.model.PictureUse

/**
 * The GumPaper database schema. Version 1 is the Phase 1 foundation (WU-06).
 *
 * Conventions:
 * - Entity ids are 16-byte BLOBs (core `Id`). Enums are stored by their `code` string.
 * - Geometry is millimetres (REAL). Ink points are StrokeCodec BLOBs relative to an origin.
 * - Times are Unix milliseconds.
 * - Never edit a published migration: add the next one (ADR 0009).
 */
object Schema {
    val migrations = listOf(
        Migration(1, "Phase 1 foundation") { db -> V1.forEach { db.exec(it) } },
        Migration(2, "Undo and redo history") { db -> V2.forEach { db.exec(it) } },
        Migration(3, "Bound scrolls name their text division") { db -> V3.forEach { db.exec(it) } },
        Migration(4, "Bag dividers, item places and the swatch box") { db -> V4.forEach { db.exec(it) } },
        Migration(5, "Quick slots") { db -> V5.forEach { db.exec(it) } },
        Migration(6, "Pouches and pen rolls") { db -> V6.forEach { db.exec(it) } },
        Migration(7, "Surface outlines and picture files") { db -> V7.forEach { db.exec(it) } },
        Migration(8, "Drawn labels") { db -> V8.forEach { db.exec(it) } },
        Migration(9, "Scripture clippings") { db -> V9.forEach { db.exec(it) } },
        Migration(10, "Notebook headings") { db -> V10.forEach { db.exec(it) } },
        Migration(11, "Taped clippings") { db -> V11.forEach { db.exec(it) } },
        Migration(12, "Pasted text clippings") { db -> V12.forEach { db.exec(it) } },
        Migration(13, "Placed objects") { db -> V13.forEach { db.exec(it) } },
        Migration(14, "Shaped and framed clippings") { db -> V14.forEach { db.exec(it) } },
        Migration(15, "Placed objects remember their Keepsake") { db -> V15.forEach { db.exec(it) } },
        Migration(16, "Scripture clippings show their reference") { db -> V16.forEach { db.exec(it) } },
        Migration(17, "Clippings are shaped, then finished") { db -> V17.forEach { db.exec(it) } },
        Migration(18, "Notebook pages in the wastebasket") { db -> V18.forEach { db.exec(it) } },
        Migration(19, "Clippings keep their printed lines, apart from which verses they are") { db -> V19.forEach { db.exec(it) } },
        Migration(20, "What is kept on the bag says what it is", ::nameWhatIsOnTheBag),
        Migration(21, "Ink on the bag is kept stroke by stroke, as on a page", BagInkMigration::run),
    )

    val migrator = Migrator(migrations)

    private val V1 = listOf(
        """CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)""",

        """CREATE TABLE bag(id BLOB PRIMARY KEY, created_at INTEGER NOT NULL)""",

        // Imported text (TEXT-04): one row per imported package, its books and chapters.
        """CREATE TABLE text_source(
            id BLOB PRIMARY KEY, scheme TEXT NOT NULL, title TEXT NOT NULL,
            package_schema TEXT NOT NULL, content_hash TEXT NOT NULL UNIQUE, imported_at INTEGER NOT NULL)""",
        """CREATE TABLE text_division(
            source_id BLOB NOT NULL REFERENCES text_source(id),
            path TEXT NOT NULL, ord INTEGER NOT NULL, title TEXT, body TEXT,
            PRIMARY KEY(source_id, path))""",
        """CREATE INDEX text_division_order ON text_division(source_id, ord)""",

        """CREATE TABLE book(
            id BLOB PRIMARY KEY, bag_id BLOB NOT NULL REFERENCES bag(id), kind TEXT NOT NULL,
            text_source_id BLOB REFERENCES text_source(id), created_at INTEGER NOT NULL, trashed_at INTEGER)""",
        """CREATE INDEX book_bag ON book(bag_id)""",

        // Binding choices (CREATE-08) as JSON, frozen once bound_at is set.
        """CREATE TABLE binding(book_id BLOB PRIMARY KEY REFERENCES book(id), options TEXT NOT NULL, bound_at INTEGER)""",

        // seq is a compact integer key used by the spatial index; id is the stable identity.
        """CREATE TABLE surface(
            seq INTEGER PRIMARY KEY, id BLOB NOT NULL UNIQUE, book_id BLOB NOT NULL REFERENCES book(id),
            kind TEXT NOT NULL, face TEXT NOT NULL, parent_id BLOB, order_key TEXT NOT NULL,
            width_mm REAL, height_mm REAL, created_at INTEGER NOT NULL, modified_at INTEGER NOT NULL)""",
        """CREATE INDEX surface_book ON surface(book_id, order_key)""",
        """CREATE INDEX surface_parent ON surface(parent_id)""",

        // Frozen typeset layout of a bound scroll or page (ADR 0007), in its own format.
        """CREATE TABLE layout(surface_id BLOB PRIMARY KEY REFERENCES surface(id), format INTEGER NOT NULL, data BLOB NOT NULL)""",

        // Immutable brush-style snapshots, stored once per distinct content.
        """CREATE TABLE brush_style(id BLOB PRIMARY KEY, hash BLOB NOT NULL UNIQUE, data TEXT NOT NULL)""",

        """CREATE TABLE keepsake(id BLOB PRIMARY KEY, bag_id BLOB NOT NULL REFERENCES bag(id), created_at INTEGER NOT NULL)""",

        """CREATE TABLE stationery(
            id BLOB PRIMARY KEY, bag_id BLOB NOT NULL REFERENCES bag(id), tool TEXT NOT NULL,
            style_id BLOB REFERENCES brush_style(id), keepsake_id BLOB UNIQUE REFERENCES keepsake(id),
            created_at INTEGER NOT NULL, trashed_at INTEGER)""",

        """CREATE TABLE annotation(
            id BLOB PRIMARY KEY, book_id BLOB NOT NULL REFERENCES book(id),
            scroll_id BLOB NOT NULL REFERENCES surface(id), section_id BLOB NOT NULL UNIQUE REFERENCES surface(id),
            start TEXT, argb INTEGER NOT NULL, created_at INTEGER NOT NULL, trashed_at INTEGER)""",
        """CREATE INDEX annotation_scroll ON annotation(scroll_id)""",

        """CREATE TABLE mark(
            id BLOB PRIMARY KEY, action_id BLOB NOT NULL, style_id BLOB NOT NULL REFERENCES brush_style(id),
            annotation_id BLOB REFERENCES annotation(id), keepsake_id BLOB REFERENCES keepsake(id))""",
        """CREATE INDEX mark_annotation ON mark(annotation_id) WHERE annotation_id IS NOT NULL""",
        """CREATE INDEX mark_keepsake ON mark(keepsake_id) WHERE keepsake_id IS NOT NULL""",

        """CREATE TABLE ink_portion(
            seq INTEGER PRIMARY KEY, id BLOB NOT NULL UNIQUE, mark_id BLOB NOT NULL REFERENCES mark(id),
            surface_seq INTEGER NOT NULL REFERENCES surface(seq),
            origin_x REAL NOT NULL, origin_y REAL NOT NULL, points BLOB NOT NULL)""",
        """CREATE INDEX ink_portion_mark ON ink_portion(mark_id)""",
        """CREATE INDEX ink_portion_surface ON ink_portion(surface_seq)""",

        // Spatial index of portion bounds (ADR 0024). Android's built-in SQLite has no R*Tree, so
        // each portion is listed in every horizontal band of its surface it meets (bands are
        // Store.BAND_MM tall); a query reads the bands of the visible region, then checks bounds.
        """CREATE TABLE ink_portion_box(
            seq INTEGER PRIMARY KEY REFERENCES ink_portion(seq), surface_seq INTEGER NOT NULL,
            min_x REAL NOT NULL, max_x REAL NOT NULL, min_y REAL NOT NULL, max_y REAL NOT NULL)""",
        """CREATE TABLE ink_portion_band(
            surface_seq INTEGER NOT NULL, band INTEGER NOT NULL, seq INTEGER NOT NULL,
            PRIMARY KEY(surface_seq, band, seq)) WITHOUT ROWID""",
        """CREATE INDEX ink_portion_band_seq ON ink_portion_band(seq)""",
    )

    private val V2 = listOf(
        // One linear history per workspace (SAFE-01 to SAFE-05). data is an EditCodec blob.
        """CREATE TABLE history(
            workspace_id BLOB NOT NULL, seq INTEGER NOT NULL, done INTEGER NOT NULL, data BLOB NOT NULL,
            created_at INTEGER NOT NULL, PRIMARY KEY(workspace_id, seq))""",
    )

    private val V3 = listOf(
        // A bound scroll's text division (e.g. "bible:PSA", or "bible:PSA/23" when bound by chapter).
        """ALTER TABLE surface ADD COLUMN division TEXT""",
    )

    private val V4 = listOf(
        // Stiff one-faced dividers in the open bag (BAG-03).
        """CREATE TABLE divider(
            id BLOB PRIMARY KEY, bag_id BLOB NOT NULL REFERENCES bag(id), order_key TEXT NOT NULL,
            argb INTEGER NOT NULL, icon TEXT NOT NULL, tab_x REAL NOT NULL, created_at INTEGER NOT NULL, trashed_at INTEGER)""",
        // Where each bag item sits; items keep their natural size (BAG-03, BAG-16).
        """CREATE TABLE bag_place(
            item_id BLOB PRIMARY KEY, divider_id BLOB NOT NULL REFERENCES divider(id), container_id BLOB,
            x_mm REAL NOT NULL, y_mm REAL NOT NULL, rot_deg REAL NOT NULL)""",
        // One swatch box per bag (UX-14), in order.
        """CREATE TABLE swatch(bag_id BLOB NOT NULL REFERENCES bag(id), idx INTEGER NOT NULL, argb INTEGER NOT NULL)""",
        """CREATE INDEX swatch_bag ON swatch(bag_id, idx)""",
    )

    private val V5 = listOf(
        // Up to eight quick slots per bag, in order (BAG-06); they reference items, never copy them.
        """CREATE TABLE quick_slot(bag_id BLOB NOT NULL REFERENCES bag(id), idx INTEGER NOT NULL, item_id BLOB NOT NULL, PRIMARY KEY(bag_id, idx))""",
    )

    private val V6 = listOf(
        // Pouches and pen rolls (BAG-16); placed through bag_place like any item, one nesting level.
        """CREATE TABLE container(
            id BLOB PRIMARY KEY, bag_id BLOB NOT NULL REFERENCES bag(id), kind TEXT NOT NULL, material TEXT NOT NULL,
            argb INTEGER NOT NULL, created_at INTEGER NOT NULL, trashed_at INTEGER)""",
    )

    private val V7 = listOf(
        // ENG-15: a writable surface's shape (Outline format 1); null means its size rectangle.
        """ALTER TABLE surface ADD COLUMN outline""",
        // ENG-14: pictures are immutable files outside the database, named by content hash and
        // owned by a bag; this table only lists them. Nothing imports pictures in Phase 1.
        """CREATE TABLE picture(
            bag_id BLOB NOT NULL REFERENCES bag(id), hash TEXT NOT NULL, mime TEXT NOT NULL,
            width_px INTEGER NOT NULL, height_px INTEGER NOT NULL, bytes INTEGER NOT NULL, added_at INTEGER NOT NULL,
            PRIMARY KEY(bag_id, hash))""",
        // One row per thing using a picture: a placed object, sticker, tape pattern, decoration,
        // an undo history entry or a wastebasket entry. Only a picture with no rows may be freed.
        """CREATE TABLE picture_use(
            bag_id BLOB NOT NULL, hash TEXT NOT NULL, kind TEXT NOT NULL, user_id BLOB NOT NULL,
            PRIMARY KEY(bag_id, hash, kind, user_id))""",
        """CREATE INDEX picture_use_user ON picture_use(user_id)""",
    )

    private val V8 = listOf(
        // TOOL-05, BAG-02, BAG-17: handwriting on a divider tab, a tool or the satchel flap
        // (LabelInk format 1). One label per owner; no row means no label.
        """CREATE TABLE label(owner_id BLOB PRIMARY KEY, bag_id BLOB NOT NULL REFERENCES bag(id), ink BLOB NOT NULL)""",
        """CREATE INDEX label_bag ON label(bag_id)""",
    )

    private val V9 = listOf(
        // CLIP-01, XREF-05: a scripture clipping is a surface (kind "clipping", parent = the
        // surface it lies on, size = its width and typeset height) plus this row: which verses of
        // which Bible copy it shows, and where it lies on its parent. Its text is typeset from
        // the source Bible, never copied.
        """CREATE TABLE scripture_clip(
            surface_id BLOB PRIMARY KEY REFERENCES surface(id), parent_id BLOB NOT NULL, source_book_id BLOB NOT NULL,
            book_code TEXT NOT NULL, from_chapter INTEGER NOT NULL, from_verse INTEGER NOT NULL,
            to_chapter INTEGER NOT NULL, to_verse INTEGER NOT NULL,
            x_mm REAL NOT NULL, y_mm REAL NOT NULL, rot_deg REAL NOT NULL, scale REAL NOT NULL, trashed_at INTEGER)""",
        """CREATE INDEX scripture_clip_parent ON scripture_clip(parent_id)""",
        """CREATE INDEX scripture_clip_source ON scripture_clip(source_book_id)""",
    )

    private val V10 = listOf(
        // NOTE-06, NOTE-07: a heading area is a surface (kind "heading", parent = its page, size =
        // the area) plus this row: its level and where it lies on the page. Its title is the ink
        // on its surface; nothing is typed or recognised (NOTE-09).
        """CREATE TABLE heading(
            surface_id BLOB PRIMARY KEY REFERENCES surface(id), book_id BLOB NOT NULL REFERENCES book(id), page_id BLOB NOT NULL,
            level INTEGER NOT NULL, x_mm REAL NOT NULL, y_mm REAL NOT NULL, trashed_at INTEGER)""",
        """CREATE INDEX heading_book ON heading(book_id)""",
        """CREATE INDEX heading_page ON heading(page_id)""",
    )

    private val V11 = listOf(
        // CLIP-05: a taped clipping is fixed to its paper as a writing surface (WU-23).
        """ALTER TABLE scripture_clip ADD COLUMN taped INTEGER NOT NULL DEFAULT 0""",
    )

    private val V12 = listOf(
        // PASTE-01, PASTE-05: the words of a pasted text clipping, never changed once placed:
        // content (TypedText format 1), its frozen layout (ENG-16) and the look it was set with
        // (PasteStyle JSON). Copies of a clipping share the row; the notebook owns it.
        """CREATE TABLE pasted_text(
            id BLOB PRIMARY KEY, book_id BLOB NOT NULL REFERENCES book(id),
            content BLOB NOT NULL, layout BLOB NOT NULL, look TEXT NOT NULL)""",
        """CREATE INDEX pasted_text_book ON pasted_text(book_id)""",
        // Set for a pasted clipping (surface kind "text-clipping"), null for scripture.
        """ALTER TABLE scripture_clip ADD COLUMN pasted_id BLOB REFERENCES pasted_text(id)""",
    )

    private val V13 = listOf(
        // WU-26: a photo, sticker, sticky note or paper scrap is a surface (its size is the whole
        // picture or sheet, its outline what shows) plus this row: how it looks (LookCodec text,
        // which names its picture by content hash) and where it lies on its parent. Its ink is in
        // the surface's own millimetres, so nothing here ever moves ink (OBJECT-20, OBJECT-21).
        """CREATE TABLE placed_object(
            surface_id BLOB PRIMARY KEY REFERENCES surface(id), book_id BLOB NOT NULL REFERENCES book(id), parent_id BLOB NOT NULL,
            look TEXT NOT NULL, x_mm REAL NOT NULL, y_mm REAL NOT NULL, rot_deg REAL NOT NULL, scale REAL NOT NULL,
            trashed_at INTEGER, taped INTEGER NOT NULL DEFAULT 0)""",
        """CREATE INDEX placed_object_book ON placed_object(book_id)""",
        """CREATE INDEX placed_object_parent ON placed_object(parent_id)""",
    )

    private val V14 = listOf(
        // OBJECT-17 to OBJECT-20: a clipping's shape, edge and frame (LookCodec text), null for the plain scrap.
        """ALTER TABLE scripture_clip ADD COLUMN look TEXT""",
    )

    private val V15 = listOf(
        // TAG-04: a sticker, strip of tape or sticky note made with a Keepsake is a use of it, like a
        // mark (mark.keepsake_id, from version 1).
        """ALTER TABLE placed_object ADD COLUMN keepsake_id BLOB REFERENCES keepsake(id)""",
        """CREATE INDEX placed_object_keepsake ON placed_object(keepsake_id) WHERE keepsake_id IS NOT NULL""",
    )

    private val V16 = listOf(
        // CLIP-13: scripture clippings grew a 4 mm strip under their text for the reference
        // (ClipText.REFERENCE_MM); those already placed get it too. Nothing on them moves.
        """UPDATE surface SET height_mm = height_mm + 4.0 WHERE kind = 'clipping' AND height_mm IS NOT NULL""",
    )

    private val V17 = listOf(
        // CLIP-14, PASTE-03: set while a clipping is still being shaped. Those already on a page are finished.
        """ALTER TABLE scripture_clip ADD COLUMN unfinished INTEGER NOT NULL DEFAULT 0""",
    )

    private val V18 = listOf(
        // SAFE-18: when a notebook page was deleted. Everything on it stays as it is.
        """ALTER TABLE surface ADD COLUMN trashed_at INTEGER""",
        """CREATE INDEX surface_trashed ON surface(trashed_at) WHERE trashed_at IS NOT NULL""",
    )

    private val V19 = listOf(
        // ENG-01, ENG-16: a finished scripture clipping's lines (FrozenLayout), never changed.
        """CREATE TABLE printed_clip(id BLOB PRIMARY KEY, book_id BLOB NOT NULL REFERENCES book(id), layout BLOB NOT NULL)""",
        """CREATE INDEX printed_clip_book ON printed_clip(book_id)""",
        // How any clipping lies and looks. It shows either pasted text or a passage, never both.
        """CREATE TABLE clipping(
            surface_id BLOB PRIMARY KEY REFERENCES surface(id), parent_id BLOB NOT NULL,
            x_mm REAL NOT NULL, y_mm REAL NOT NULL, rot_deg REAL NOT NULL, scale REAL NOT NULL, trashed_at INTEGER,
            taped INTEGER NOT NULL, look TEXT, unfinished INTEGER NOT NULL,
            pasted_id BLOB REFERENCES pasted_text(id))""",
        """CREATE INDEX clipping_parent ON clipping(parent_id)""",
        // CLIP-01: which verses of which Bible a scripture clipping shows.
        """CREATE TABLE passage(
            clipping_id BLOB PRIMARY KEY REFERENCES clipping(surface_id) ON DELETE CASCADE, source_book_id BLOB NOT NULL,
            book_code TEXT NOT NULL, from_chapter INTEGER NOT NULL, from_verse INTEGER NOT NULL,
            to_chapter INTEGER NOT NULL, to_verse INTEGER NOT NULL, printed_id BLOB REFERENCES printed_clip(id))""",
        """CREATE INDEX passage_source ON passage(source_book_id)""",
        """INSERT INTO clipping SELECT surface_id, parent_id, x_mm, y_mm, rot_deg, scale, trashed_at, taped, look, unfinished, pasted_id FROM scripture_clip""",
        """INSERT INTO passage SELECT surface_id, source_book_id, book_code, from_chapter, from_verse, to_chapter, to_verse, NULL FROM scripture_clip WHERE pasted_id IS NULL""",
        """DROP TABLE scripture_clip""",
    )

    private val V20 = listOf(
        // What each part of the bag wears (Kept): wearer_id is a book's cover, a divider's tab, a tool, a
        // holder, the bag's flap, or the face or spine that BagInk names.
        """CREATE TABLE on_bag(
            wearer_id BLOB NOT NULL, kind TEXT NOT NULL, bag_id BLOB NOT NULL REFERENCES bag(id), data BLOB NOT NULL,
            PRIMARY KEY(wearer_id, kind))""",
        """CREATE INDEX on_bag_bag ON on_bag(bag_id)""",
    )

    /** Until version 20 the kind was hidden in the key, whose first half was mixed with a number of its own for each. */
    private fun nameWhatIsOnTheBag(db: Db) {
        V20.forEach { db.exec(it) }
        val salts = mapOf("ink" to 0L, "laid" to 0x1E77_E400_0000_0000L, "taken-off" to 0x0B17_5A00_0000_0000L, "spine-out" to 0x57A7_D000_0000_0000L, "place" to 0x7A1A_CE00_0000_0000L)
        fun ids(table: String) = db.query("SELECT id FROM $table") { Id.fromBytes(it.bytes(0)) }
        val wearers = ids("bag") + ids("stationery") + ids("container") + ids("divider").flatMap(BagInk::ofDivider) + ids("book").flatMap(BagInk::ofBook)
        for (w in wearers) for ((kind, salt) in salts) {
            val old = Id.of(w.hi xor salt, w.lo).toBytes()
            db.exec("INSERT INTO on_bag(wearer_id, kind, bag_id, data) SELECT ?, ?, bag_id, ink FROM label WHERE owner_id = ?", w.toBytes(), kind, old)
            val use = if (kind == "taken-off") PictureUse.WASTEBASKET else PictureUse.DECORATION
            db.exec("UPDATE picture_use SET user_id = ?, kind = ? WHERE kind = ? AND user_id = ?", w.toBytes(), use.code, PictureUse.DECORATION.code, old)
        }
        db.exec("DROP TABLE label")
        // The bag's undo steps speak of the old keys (ADR 0030).
        Store(db).let { s -> ids("bag").forEach(s::forgetHistory) }
    }
}
