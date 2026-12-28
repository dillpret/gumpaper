package app.gumpaper.store

// Spec: ENG-05, CLIP-13

import app.gumpaper.core.Id
import app.gumpaper.core.bag.BookPlace
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.model.Place
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MigratorTest {
    private val dir: File = Files.createTempDirectory("gp-store").toFile()

    private val v1 = Migration(1, "notes table") { it.exec("CREATE TABLE note(id INTEGER PRIMARY KEY, body TEXT NOT NULL)") }
    private val v2 = Migration(2, "add colour") { it.exec("ALTER TABLE note ADD COLUMN colour INTEGER NOT NULL DEFAULT 0") }
    private val boom = Migration(3, "fails half way") {
        it.exec("ALTER TABLE note ADD COLUMN extra TEXT")
        error("disk on fire")
    }

    @Test fun freshFileGoesStraightToLatest() {
        JdbcDb(File(dir, "a.db").path).use { db ->
            var snapshots = 0
            Migrator(listOf(v1, v2)).migrate(db) { snapshots++; File(dir, "snap").path }
            assertEquals(2, db.userVersion)
            assertEquals(0, snapshots, "nothing to protect in a new file")
        }
    }

    @Test fun upgradeTakesSafetySnapshotFirst() {
        val path = File(dir, "b.db").path
        JdbcDb(path).use { db ->
            Migrator(listOf(v1)).migrate(db) { error("unused") }
            db.exec("INSERT INTO note(body) VALUES (?)", "Psalm 23")
        }
        JdbcDb(path).use { db ->
            val snap = File(dir, "gumpaper-before-v1.db")
            Migrator(listOf(v1, v2)).migrate(db) { from -> File(dir, "gumpaper-before-v$from.db").path }
            assertEquals(2, db.userVersion)
            assertEquals(listOf("Psalm 23" to 0L), db.query("SELECT body, colour FROM note") { it.string(0) to it.long(1) })
            assertTrue(snap.exists())
            JdbcDb(snap.path).use { s ->
                assertEquals(1, s.userVersion)
                assertEquals(listOf("Psalm 23"), s.query("SELECT body FROM note") { it.string(0) })
            }
        }
    }

    @Test fun failedStepRollsBackToLastGoodVersion() {
        val path = File(dir, "c.db").path
        JdbcDb(path).use { db -> Migrator(listOf(v1, v2)).migrate(db) { error("unused") } }
        JdbcDb(path).use { db ->
            assertFailsWith<IllegalStateException> { Migrator(listOf(v1, v2, boom)).migrate(db) { File(dir, "snap-c.db").path } }
            assertEquals(2, db.userVersion)
            val cols = db.query("PRAGMA table_info(note)") { it.string(1) }
            assertTrue("extra" !in cols, "half-applied step must roll back")
        }
    }

    @Test fun placedScriptureGrowsAStripForItsReference() {
        val path = File(dir, "e.db").path
        JdbcDb(path).use { db ->
            Migrator(Schema.migrations.filter { it.to <= 15 }).migrate(db) { error("unused") }
            db.exec("PRAGMA foreign_keys = OFF")
            for ((n, kind) in listOf("clipping", "text-clipping", "photo").withIndex())
                db.exec("INSERT INTO surface(id, book_id, kind, face, order_key, width_mm, height_mm, created_at, modified_at) VALUES (?, ?, ?, 'front', '', 90.0, 30.0, 1, 1)",
                    byteArrayOf(n.toByte()), byteArrayOf(9), kind)
        }
        JdbcDb(path).use { db ->
            Schema.migrator.migrate(db) { File(dir, "snap-e.db").path }
            assertEquals(listOf("clipping" to 34.0, "text-clipping" to 30.0, "photo" to 30.0), db.query("SELECT kind, height_mm FROM surface ORDER BY seq") { it.string(0) to it.double(1) })
        }
    }

    /** Versions 19 and 20: clippings in their own tables, and what is on the bag under named kinds. */
    @Test fun clippingsAndTheBagsThingsKeepWhatTheyHeld() {
        val path = File(dir, "f.db").path
        val made = OlderDataTest.kept().last { it.name.startsWith("v18") }
        File(path).writeBytes(java.util.zip.GZIPInputStream(made.inputStream()).use { it.readBytes() })
        fun Db.count(sql: String) = queryOne("SELECT COUNT(*) FROM $sql") { it.long(0) }!!
        fun Db.held(table: String, column: String) = query("SELECT $column FROM $table") { it.bytes(0).contentHashCode() }.sorted()
        JdbcDb(path).use { db ->
            db.exec("PRAGMA foreign_keys = ON")
            val (book, bag) = db.query("SELECT id, bag_id FROM book") { Id.fromBytes(it.bytes(0)) to it.bytes(1) }.first()
            db.exec("INSERT INTO label(owner_id, bag_id, ink) VALUES (?, ?, ?)", Id.of(book.hi xor 0x7A1A_CE00_0000_0000L, book.lo).toBytes(), bag, BookPlace(Place(Id.new(), 1.0, 2.0), 3).encode())
            val labels = db.held("label", "ink"); val clips = db.count("scripture_clip"); val pasted = db.count("scripture_clip WHERE pasted_id IS NOT NULL")
            val uses = db.count("picture_use WHERE kind IN ('decoration', 'wastebasket')")
            assertTrue(labels.size > 5 && clips > pasted && pasted > 0, "the file holds enough to show it")
            Migrator(Schema.migrations.filter { it.to <= 20 }).migrate(db) { File(dir, "snap-f.db").path }
            assertEquals(labels, db.held("on_bag", "data"))
            assertEquals(setOf("ink", "laid", "taken-off", "spine-out", "place"), db.query("SELECT DISTINCT kind FROM on_bag") { it.string(0) }.toSet())
            assertEquals(uses, db.count("picture_use WHERE kind IN ('decoration', 'wastebasket')"))
            assertEquals(listOf(clips, clips - pasted), listOf(db.count("clipping"), db.count("passage")))
            assertEquals(0, db.query("PRAGMA foreign_key_check") { 1 }.size)
            Schema.migrator.migrate(db) { File(dir, "snap-g.db").path }
            assertEquals(3, BookPlace.decode(Store(db).kept(Id.fromBytes(bag))[KeptOn(book, Kept.PLACE)])?.order)
            WholeBag.read(Store(db)) // everything decodes, each kind as what it is
        }
    }

    @Test fun newerFileIsRefused() {
        val path = File(dir, "d.db").path
        JdbcDb(path).use { db -> db.userVersion = 9 }
        JdbcDb(path).use { db ->
            val e = assertFailsWith<NewerSchemaException> { Migrator(listOf(v1, v2)).migrate(db) { error("unused") } }
            assertEquals(9, e.found)
            assertEquals(9, db.userVersion, "refused file is left untouched")
        }
    }
}
