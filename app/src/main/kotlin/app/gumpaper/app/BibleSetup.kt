package app.gumpaper.app

import android.content.ContentResolver
import android.net.Uri
import app.gumpaper.core.Id
import app.gumpaper.core.model.Book
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.store.BibleImport
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.SaveQueue
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.NotABiblePackageException
import app.gumpaper.text.PackageException
import app.gumpaper.text.layout.BibleBinding
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * First launch (TEXT-04, WU-17 "bind with defaults"): the owner picks the Bible text package
 * zip once; it is imported into the app's own database and bound with the default options.
 */
object BibleSetup {
    /** No Bible is near this size: some other file, which must not fill the memory. */
    private const val MAX_BYTES = 128 shl 20
    private class ChosenFileTooBig : Exception("more than a Bible text file holds")

    /** Reads the package files from a zip (flat, or inside one folder). */
    fun readZip(resolver: ContentResolver, uri: Uri): Map<String, ByteArray> {
        val files = HashMap<String, ByteArray>()
        var room = MAX_BYTES
        (resolver.openInputStream(uri) ?: throw IOException("nothing to read")).use { raw ->
            ZipInputStream(raw.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = e.name.substringAfterLast('/')
                    if (!e.isDirectory && name.endsWith(".json")) files[name] = zip.readNBytes(room + 1).also { room -= it.size; if (room < 0) throw ChosenFileTooBig() }
                }
            }
        }
        return files
    }

    /** TEXT-06: the first screen's sentence, always in view: what GumPaper is and what it needs. */
    const val WELCOME = "GumPaper is a Bible you can write in, with notebooks and a bag of stationery beside it. " +
        "To begin, it needs your Bible text file: a zip file with the text of the Bible, prepared for GumPaper."

    /** TEXT-06: why a chosen file was not used, in plain words and without naming any file. */
    fun refusal(e: Throwable): String = when (e) {
        is ChosenFileTooBig, is NotABiblePackageException -> "The file you chose is not a Bible text file GumPaper can read. Nothing was changed."
        is PackageException -> "The Bible text file you chose is damaged or incomplete, so it was not used. Try another copy of it."
        else -> if (SaveQueue.isDiskFull(e)) "Storage is full, so your Bible text file could not be brought in. Free some space on the tablet, then choose it again."
            else "The file you chose could not be read. Try choosing it again."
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

    /** Imports the package and starts the first Bible as a draft with the defaults (CREATE-01). */
    fun importAndDraft(graph: AppGraph, files: Map<String, ByteArray>): Book {
        val pkg = BiblePackage.read { files[it] }
        val store = graph.writer
        val now = System.currentTimeMillis()
        val source = BibleImport.import(store, pkg, Id.new(), now)
        val bag = BibleShelf.firstBag(store, Id::new, now)
        return BibleShelf.drafts(store, bag.id).firstOrNull() ?: BibleShelf.newDraft(store, bag.id, source, BibleBinding(), now, Id::new)
    }

    /** The Bible to open: the one last open (NAV-02), else the default one, if any is bound. */
    fun firstBible(graph: AppGraph): Book? {
        val bag = graph.reader.bags().firstOrNull() ?: return null
        val all = BibleShelf.bibles(graph.reader, bag.id)
        val last = graph.reader.meta(LAST_KEY)
        return all.firstOrNull { it.id.toString() == last } ?: BibleShelf.defaultBible(graph.reader, bag.id)
    }

    /** A Bible draft waiting to be bound, if any. */
    fun pendingDraft(graph: AppGraph): Book? {
        val bag = graph.reader.bags().firstOrNull() ?: return null
        return BibleShelf.drafts(graph.reader, bag.id).firstOrNull()
    }

    /** CREATE-06: a new Bible starts as a draft with [from]'s settings and none of its content. Null when it can't be saved, which the owner is told. */
    fun draftLike(graph: AppGraph, from: Book): Book? = graph.change { store ->
        BibleShelf.newDraft(store, from.bag, from.textSource!!, BibleShelf.binding(store, from.id) ?: BibleBinding(), System.currentTimeMillis(), Id::new)
    }

    const val LAST_KEY = BibleShelf.LAST_KEY
}
