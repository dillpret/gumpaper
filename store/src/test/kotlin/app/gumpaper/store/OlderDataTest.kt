package app.gumpaper.store

// Spec: ENG-05, ENG-16, SAFE-03

import app.gumpaper.core.Id
import app.gumpaper.core.bag.Kept
import app.gumpaper.core.model.ToolType
import app.gumpaper.text.decor.Decor
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Opens data saved by earlier builds with this one (ADR 0009). `src/test/resources/older` holds one
 * small made-up database for each schema and format the app has saved in since its first Bible,
 * written by the code of that time. Each is upgraded as at launch, compared with what it held, read
 * back in full, and every undo step in it is taken and redone.
 *
 * What 1.0 or later saved must come through an upgrade unchanged, value for value. Data from before it
 * has to open, read back and undo, but its values are not compared: two steps started the bag's undo
 * history over on purpose (ADR 0035).
 *
 * A build that changes what is saved has to add its own (see [thisBuildsOwnDataIsKept]).
 */
class OlderDataTest {
    private val dir = Files.createTempDirectory("gp-older").toFile()

    /** Runs [check] on every kept database and names all that fail, not only the first. */
    private fun each(check: (name: String, file: File) -> Unit) {
        val kept = kept()
        assertTrue(kept.size >= 20, "the saved data is missing: ${kept.map { it.name }}")
        val failed = kept.mapNotNull { f ->
            val copy = File(dir, f.name.removeSuffix(".gz"))
            GZIPInputStream(f.inputStream()).use { i -> copy.outputStream().use(i::copyTo) }
            runCatching { check(copy.name, copy) }.exceptionOrNull()?.let { f.name to it }
        }
        failed.firstOrNull()?.let { (_, first) -> throw AssertionError("cannot use data saved by ${failed.size} of ${kept.size} earlier builds:\n" + failed.joinToString("\n") { "${it.first}: ${it.second}" }, first) }
    }

    /** As the app opens it on the tablet: foreign keys on, a snapshot before upgrading. */
    private fun <T> opened(file: File, use: (Db) -> T): T = JdbcDb(file.path).use { db ->
        db.exec("PRAGMA foreign_keys = ON")
        Schema.migrator.migrate(db) { from -> File(dir, "${file.name}-before-v$from").path }
        use(db)
    }

    @Test fun `upgrading loses and changes nothing, and ends with the tables of a new install`() {
        val fresh = JdbcDb(File(dir, "fresh.db").path).use { db -> Schema.migrator.migrate(db) { error("fresh") }; shape(db) }
        each { _, file ->
            val (from, columns, before) = JdbcDb(file.path).use { db ->
                val columns = columns(db)
                Triple(db.userVersion, columns, columns.mapValues { (t, c) -> rows(db, t, c) })
            }
            opened(file) { db ->
                assertEquals(Schema.migrator.latest, db.userVersion)
                assertEquals("ok", db.queryOne("PRAGMA integrity_check") { it.string(0) })
                assertEquals(emptyList(), db.query("PRAGMA foreign_key_check") { it.string(0) }, "rows that point at nothing")
                assertEquals(fresh, shape(db))
                if (from >= VERSION_ONE) for ((table, own) in columns) {
                    val rewritten = REWRITTEN.filter { from < it.step && it.table == table }.map { it.column }
                    val still = own - rewritten.toSet()
                    fun List<List<String>>.kept() = map { r -> r.filterIndexed { i, _ -> own[i] in still } }
                    assertEquals(before.getValue(table).kept(), rows(db, table, own).kept(), "what was in $table")
                }
            }
        }
    }

    @Test fun `everything saved reads back`() = each { _, file -> opened(file) { WholeBag.read(Store(it)) } }

    @Test fun `every step can still be undone and redone`() = each { _, file ->
        val from = JdbcDb(file.path).use { it.userVersion }
        opened(file) { db ->
            val store = Store(db)
            val queue = ArrayList<() -> Unit>()
            val saves = SaveQueue(store, { _, task -> queue += task })
            fun saved() { while (queue.isNotEmpty()) queue.removeAt(0)(); assertEquals<SaveStatus>(SaveStatus.Saved, saves.status) }
            // Step 16 made placed clippings taller but not the ones in undo steps, so undoing a step from
            // before it brings the old height back. A later step that rewrites rows should do both.
            fun read() = WholeBag.read(store).let { if (from < 16) it.replace(CLIPPING_HEIGHT, "$1") else it }
            /** Back to the first step, forward as far as it was, and forward and back over any step that waited to be redone. */
            fun thereAndBack(undo: () -> Boolean, redo: () -> Boolean): Int {
                val before = read()
                var steps = 0
                while (undo()) { steps++; saved() }
                repeat(steps) { assertTrue(redo()); saved() }
                var more = 0
                while (redo()) { more++; saved() }
                repeat(more) { assertTrue(undo()); saved() }
                assertEquals(before, read(), "after undoing and redoing $steps steps")
                assertEquals(emptyList(), db.query("PRAGMA foreign_key_check") { it.string(0) })
                return steps + more
            }
            var steps = 0
            for (bag in store.bags()) {
                for (book in store.books(bag.id)) {
                    val doc = Document(store, saves, Edits.loadHistory(store, book.id, DEPTH))
                    steps += thereAndBack(doc::undo, doc::redo)
                }
                val workshop = Workshop.load(store, bag.id, saves, { store.internStyle(it, Id.new()) })
                steps += thereAndBack(workshop::undo, workshop::redo)
            }
            assertTrue(steps >= 10, "only $steps steps to take")
        }
    }

    @Test fun `an older bag gets what later builds put in every bag`() = each { _, file ->
        opened(file) { db ->
            val store = Store(db)
            for (bag in store.bags()) {
                // What is in the open bag: a tool in a holder that was thrown away waits with it.
                fun open() = Workshop.load(store, bag.id, SaveQueue(store, { _, _ -> }), { store.internStyle(it, Id.new()) }).contents
                val had = open().items.map { it.stationery.id }
                StarterBag.seedIfEmpty(store, bag.id, Id::new, 1)
                val now = open()
                assertTrue(now.items.map { it.stationery.id }.containsAll(had))
                assertNotNull(now.items.firstOrNull { it.stationery.tool == ToolType.LETTERING })
            }
            WholeBag.read(store)
        }
    }

    /**
     * When this fails, this build saves in a schema or format no kept database has. Run
     * `./gradlew -Pgumpaper.jvmOnly=true :store:saveSampleData` and commit the new file, so every
     * later build is tried on what this one saves. Never replace or remove a file that is on main.
     */
    @Test fun thisBuildsOwnDataIsKept() {
        val name = sample { nameOf(it) }
        assertTrue(kept().any { it.name == name }, "$name is not kept: run ./gradlew -Pgumpaper.jvmOnly=true :store:saveSampleData and commit it")
        // Before 1.0 the bag's writing was kept in tables that are gone, which the names still speak of.
        each { n, file -> JdbcDb(file.path).use { if (it.userVersion >= VERSION_ONE) assertEquals("$n.gz", nameOf(it), "a kept file is named after what is in it") } }
    }

    /** A table or column that is always empty in the sample would never be tried on a later build. */
    @Test fun theSampleHasSomethingInEveryColumn() = sample { db ->
        val empty = columns(db).flatMap { (t, cs) -> cs.filter { c -> db.queryOne("SELECT COUNT($c) FROM $t") { it.long(0) } == 0L }.map { "$t.$it" } }
        assertEquals(NEVER_FILLED, empty.toSet(), "SampleData does not save these, or saves one it never did")
    }

    private fun <T> sample(use: (Db) -> T): T = JdbcDb(File.createTempFile("sample", ".db", dir).path).use { SampleData.fill(it); use(it) }

    /** One table column a migration step rewrites on purpose, so its old values are not expected back. */
    private class Rewrite(val step: Int, val table: String, val column: String)

    companion object {
        /** The schema 1.0 saves in: from it on, no update may lose or change anything. */
        private const val VERSION_ONE = 21

        /** Each needs a test of its own for the new values, like step 16's in MigratorTest. */
        private val REWRITTEN = emptyList<Rewrite>()

        /** What this build has columns for but never saves. */
        private val NEVER_FILLED = setOf("annotation.start", "heading.trashed_at")

        private const val DEPTH = 500
        private val CLIPPING_HEIGHT = Regex("""(kind=SCRIPTURE_CLIPPING, [^)]*height=)[0-9.]+""")

        fun kept(): List<File> = File(OlderDataTest::class.java.getResource("/older")!!.toURI()).listFiles()!!.filter { it.name.endsWith(".db.gz") }.sortedBy { it.name }

        /** The file name for data like that in [db]: its schema, and the format number of each value with one of its own. */
        fun nameOf(db: Db): String {
            fun has(table: String) = db.queryOne("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", table) { true } == true
            fun first(table: String, column: String) = if (!has(table)) 0 else db.query("SELECT DISTINCT hex(substr($column, 1, 1)) FROM $table WHERE $column IS NOT NULL") { it.string(0).toInt(16) }.maxOrNull() ?: 0
            // What lies on the bag starts with a mark and then its format (Decor).
            val onBag = if (!has("on_bag")) emptyList() else db.query("SELECT DISTINCT hex(substr(data, 1, 2)) FROM on_bag WHERE kind = ?", Kept.LAID.code) { it.string(0).chunked(2).map { b -> b.toInt(16) } }
            val layout = db.queryOne("SELECT MAX(format) FROM layout") { it.long(0) }
            return "v%02d-layout%d-edit%d-stroke%d-typed%d-label%d-decor%d.db.gz".format(
                db.userVersion, layout, first("history", "data"), first("ink_portion", "points"), first("pasted_text", "content"),
                first("bag_stroke", "points"), onBag.maxOfOrNull { it[1] } ?: 0)
        }

        private fun tables(db: Db) = db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name") { it.string(0) }

        fun columns(db: Db): Map<String, List<String>> = tables(db).associateWith { t -> db.query("PRAGMA table_info($t)") { it.string(1) } }

        private fun rows(db: Db, table: String, columns: List<String>): List<List<String>> {
            val all = columns.joinToString(", ") { "quote($it)" }
            return db.query("SELECT $all FROM $table") { r -> columns.indices.map(r::string) }.sortedBy { it.joinToString() }
        }

        /** The tables, their columns and the indexes of [db]. */
        private fun shape(db: Db): Map<String, List<String>> = tables(db).associateWith { t ->
            db.query("PRAGMA table_info($t)") { "${it.string(1)} ${it.string(2)} ${it.long(3)} ${it.stringOrNull(4)} ${it.long(5)}" } +
                db.query("PRAGMA foreign_key_list($t)") { "${it.string(3)} -> ${it.string(2)}" }.sorted() +
                db.query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = ? ORDER BY name", t) { it.string(0) }
        }
    }
}

/** `./gradlew :store:saveSampleData`: keeps what this build saves for later builds to open. */
class SaveSampleData {
    @Test fun save() {
        val out = File(System.getProperty("gumpaper.olderData") ?: return)
        val file = File.createTempFile("sample", ".db")
        try {
            JdbcDb(file.path).use { SampleData.fill(it); it.exec("VACUUM") }
            val to = File(out, JdbcDb(file.path).use(OlderDataTest::nameOf))
            if (to.exists()) { println("${to.name} is kept already. If it is not on main yet and the sample has changed, delete it and run this again."); return }
            GZIPOutputStream(to.outputStream()).use { o -> file.inputStream().use { it.copyTo(o) } }
            println("Kept ${to.name} (${to.length() / 1024} KB). Commit it.")
        } finally { file.delete() }
    }
}
