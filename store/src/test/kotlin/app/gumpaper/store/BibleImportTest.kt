package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.text.BiblePackage
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BibleImportTest {
    private val manifest = """{"schema":"gumpaper-bible-manifest/1","id":"tst","name":"Test","abbrev":"T","edition":"x","books":[{"id":"GEN","name":"Genesis"},{"id":"EXO","name":"Exodus"}]}"""
    private fun book(id: String, name: String) =
        """{"schema":"gumpaper-bible-text/1","id":"$id","name":"$name","chapters":[{"n":1,"items":[{"k":"v","v":1,"plain":"a","runs":[{"t":"a","red":1}]}]},{"n":2,"items":[{"k":"v","v":1,"plain":"b","runs":[{"t":"b"}]}]}]}"""
    private val files = mapOf("manifest.json" to manifest, "GEN.json" to book("GEN", "Genesis"), "EXO.json" to book("EXO", "Exodus"))

    private fun store(): Store {
        val db = JdbcDb(File(Files.createTempDirectory("gp-bible").toFile(), "b.db").path)
        Schema.migrator.migrate(db) { error("fresh") }
        return Store(db)
    }

    @Test fun importsOnceInCanonicalOrder() {
        val s = store()
        val pkg = BiblePackage.read { files[it]?.toByteArray() }
        val id = BibleImport.import(s, pkg, Id.new(), 5)
        assertEquals(id, BibleImport.import(s, pkg, Id.new(), 6), "re-import is a no-op")
        assertEquals(listOf("GEN" to "Genesis", "EXO" to "Exodus"), BibleImport.books(s, id))
        assertTrue("\"red\":1" in BibleImport.chapterItems(s, id, "GEN", 1)!!)
        assertNull(BibleImport.chapterItems(s, id, "GEN", 3))
    }

    @Test fun realPackageImports() {
        val dir = System.getenv("GUMPAPER_ESV_DIR")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val s = store()
        val pkg = BiblePackage.read { name -> File(dir, name).takeIf { it.exists() }?.readBytes() }
        val started = System.nanoTime()
        val id = BibleImport.import(s, pkg, Id.new(), 1)
        println("ESV import: ${(System.nanoTime() - started) / 1_000_000} ms")
        assertEquals(66, BibleImport.books(s, id).size)
        assertEquals(1189L, s.db.queryOne("SELECT COUNT(*) FROM text_division WHERE source_id = ? AND body IS NOT NULL", id.toBytes()) { it.long(0) })
        val ps23 = BibleImport.chapterItems(s, id, "PSA", 23)!!
        assertTrue("\"kind\":\"superscription\"" in ps23 && "\"sc\":1" in ps23)
    }
}
