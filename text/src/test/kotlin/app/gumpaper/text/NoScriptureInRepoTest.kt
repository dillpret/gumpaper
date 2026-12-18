package app.gumpaper.text

// Spec: TEXT-01

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * TEXT-01: the ESV text is for personal prototype use and is never distributed, so no file in
 * the repository may hold it. The app imports it from the user's own package at run time.
 */
class NoScriptureInRepoTest {
    // Split so this file never matches itself.
    private val markers = listOf("English Standard" + " Version", "In the beginning, God created" + " the heavens", "Crossway" + " Bibles")

    @Test fun noEsvTextIsCommitted() {
        var root = File("").absoluteFile
        while (!File(root, "settings.gradle.kts").exists() && root.parentFile != null) root = root.parentFile
        val skip = setOf(".git", "build", ".gradle", "node_modules")
        val hits = root.walkTopDown().onEnter { it.name !in skip }.filter { it.isFile && it.length() < 20_000_000 }
            .filter { f -> f.extension in setOf("", "json", "txt", "kt", "kts", "md", "xml", "html", "tsv", "csv", "usfm", "osis") }
            .filter { f -> val t = runCatching { f.readText() }.getOrDefault(""); markers.any { it in t } }
            .map { it.relativeTo(root).path }.toList()
        assertTrue(hits.isEmpty(), "ESV text found in: $hits")
    }
}
