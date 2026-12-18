package app.gumpaper.text

// Spec: TEXT-02, TEXT-03

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BiblePackageTest {
    @Test fun readsBooksChaptersAndVerses() {
        val p = BiblePackage.read(TinyPackage.reader())
        assertEquals(listOf("GEN", "PSA"), p.books.map { it.id })
        assertEquals(listOf(1, 2), p.books[1].chapters[1].verses, "a verse split by a heading counts once")
        assertEquals(5, p.verseCount)
        assertTrue("\"sc\":1" in p.books[1].chapters[1].itemsJson, "layout flags survive")
        assertEquals(64, p.contentHash.length)
    }

    @Test fun hashChangesWithContent() {
        val a = BiblePackage.read(TinyPackage.reader()).contentHash
        val changed = TinyPackage.files.getValue("GEN.json").replace("And then.", "And then!")
        assertTrue(a != BiblePackage.read(TinyPackage.reader(mapOf("GEN.json" to changed))).contentHash)
    }

    @Test fun refusesBrokenPackages() {
        assertFailsWith<PackageException> { BiblePackage.read(TinyPackage.reader(mapOf("PSA.json" to null))) }
        assertFailsWith<PackageException> { BiblePackage.read(TinyPackage.reader(mapOf("GEN.json" to "{nope"))) }
        assertFailsWith<PackageException> { BiblePackage.read(TinyPackage.reader(mapOf("GEN.json" to TinyPackage.files.getValue("PSA.json")))) }
    }

    /**
     * Runs only where the real package is available (set GUMPAPER_ESV_DIR): checks the counts in
     * the package's build report (WU-07 acceptance 1 and 3).
     */
    @Test fun realPackageCounts() {
        val dir = System.getenv("GUMPAPER_ESV_DIR")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val p = BiblePackage.read { name -> File(dir, name).takeIf { it.exists() }?.readBytes() }
        assertEquals(66, p.books.size)
        assertEquals(31_086, p.verseCount)
        val mat17 = p.books.first { it.id == "MAT" }.chapters[16]
        assertTrue(21 !in mat17.verses, "Matthew 17:21 is omitted from the ESV main text")
        assertEquals(176, p.books.first { it.id == "PSA" }.chapters[118].verses.size)
    }
}
