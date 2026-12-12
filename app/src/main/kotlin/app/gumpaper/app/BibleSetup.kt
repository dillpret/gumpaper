package app.gumpaper.app

import android.content.ContentResolver
import android.net.Uri
import app.gumpaper.core.Id
import app.gumpaper.core.model.Book
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.store.BibleImport
import app.gumpaper.store.BibleShelf
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.layout.BibleBinding
import java.util.zip.ZipInputStream

/**
 * First launch (TEXT-04, WU-17 "bind with defaults"): the owner picks the Bible text package
 * zip once; it is imported into the app's own database and bound with the default options.
 */
object BibleSetup {
    /** Reads the package files from a zip (flat, or inside one folder). */
    fun readZip(resolver: ContentResolver, uri: Uri): Map<String, ByteArray> {
        val files = HashMap<String, ByteArray>()
        resolver.openInputStream(uri)!!.use { raw ->
            ZipInputStream(raw.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = e.name.substringAfterLast('/')
                    if (!e.isDirectory && name.endsWith(".json")) files[name] = zip.readBytes()
                }
            }
        }
        return files
    }

    /** Imports and binds. Runs on the save thread; [progress] gets (books typeset, total). */
    fun importAndBind(graph: AppGraph, files: Map<String, ByteArray>, progress: (Int, Int) -> Unit): Book {
        val pkg = BiblePackage.read { files[it] }
        val store = graph.writer
        val now = System.currentTimeMillis()
        val source = BibleImport.import(store, pkg, Id.new(), now)
        val bag = BibleShelf.firstBag(store, Id::new, now)
        return BibleShelf.bind(store, bag.id, source, BibleBinding(), PaintMeasurer(graph.fonts), now, Id::new, progress)
    }

    /** The default Bible to open, if one is bound. */
    fun firstBible(graph: AppGraph): Book? {
        val bag = graph.reader.bags().firstOrNull() ?: return null
        return BibleShelf.bibles(graph.reader, bag.id).firstOrNull()
    }
}
