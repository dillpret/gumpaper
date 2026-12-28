package app.gumpaper.store

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DamagedBagTest {
    private val dir = Files.createTempDirectory("gp-damaged").toFile()
    @AfterTest fun end() { dir.deleteRecursively() }

    @Test fun aDamagedBagIsKeptWhole() {
        val d = DamagedBag(dir)
        assertFalse(d.any || d.suspected)
        d.found(); assertTrue(DamagedBag(dir).suspected); assertFalse(d.any, "a mark is not a bag")
        File(dir, "gumpaper.db").writeText("one"); File(dir, "gumpaper.db-wal").writeText("log")
        val first = d.setAside("2026-12-28-080000")
        assertEquals("one", File(first, "gumpaper.db").readText()); assertEquals("log", File(first, "gumpaper.db-wal").readText())
        assertFalse(File(dir, "gumpaper.db").exists() || File(dir, "gumpaper.db-wal").exists()); assertTrue(d.any); assertFalse(d.suspected)
        // A second one never takes the place of the first.
        File(dir, "gumpaper.db").writeText("two")
        val second = d.setAside("2026-12-28-080000")
        assertEquals("one", File(first, "gumpaper.db").readText()); assertEquals("two", File(second, "gumpaper.db").readText())
    }
}
