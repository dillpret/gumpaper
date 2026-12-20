package app.gumpaper.dataset

import app.gumpaper.core.xref.XrefIndex
import java.io.File
import java.util.zip.ZipFile

/**
 * Turns OpenBible.info's `cross-references.zip` into the bundled snapshot (XREF-09, ADR 0027):
 *
 *     ./gradlew -Pgumpaper.jvmOnly=true :dataset:xrefSnapshot -Pzip=/path/cross-references.zip
 *
 * writes app/src/main/assets/xref/openbible.gpxr. Updating the snapshot is a release task: fetch
 * the zip (a.openbible.info/data/cross-references.zip), run this, commit the asset and update
 * SOURCE in [XrefSnapshotTest]'s pinned facts.
 */
object XrefSnapshotTool {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2) { "usage: XrefSnapshotTool <cross-references.zip> <out.gpxr>" }
        val problems = ArrayList<String>()
        val index = ZipFile(args[0]).use { zip ->
            val entry = zip.entries().asSequence().first { it.name.endsWith("cross_references.txt") }
            zip.getInputStream(entry).bufferedReader().useLines { XrefIndex.fromOpenBible(it, problems) }
        }
        problems.forEach { System.err.println("problem: $it") }
        val bytes = index.encode()
        File(args[1]).apply { parentFile?.mkdirs() }.writeBytes(bytes)
        println("snapshot ${index.snapshot}: ${index.verseCount} verses, ${index.referenceCount} references, ${bytes.size} bytes, ${problems.size} problems")
    }
}
