package app.gumpaper.store

// Spec: ENG-05, CLIP-13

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
