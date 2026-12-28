package app.gumpaper.app.create

import android.content.ContentResolver
import android.net.Uri
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.data.refusal
import app.gumpaper.core.Id
import app.gumpaper.core.model.Book
import app.gumpaper.ink.text.PaintMeasurer
import app.gumpaper.store.BibleImport
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.SaveQueue
import app.gumpaper.store.Settings
import app.gumpaper.store.StarterBag
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.NotABiblePackageException
import app.gumpaper.text.PackageException
import app.gumpaper.text.layout.BibleBinding
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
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
                    if (!e.isDirectory && name.endsWith(".json")) files[name] = readUpTo(zip, room).also { room -= it.size }
                }
            }
        }
        return files
    }

    /** All that is left of [from]. (readNBytes, which does this, needs Android 13.) */
    private fun readUpTo(from: InputStream, most: Int): ByteArray {
        val all = ByteArrayOutputStream(); val part = ByteArray(1 shl 16)
        while (true) {
            val n = from.read(part)
            if (n < 0) return all.toByteArray()
            if (all.size() + n > most) throw ChosenFileTooBig()
            all.write(part, 0, n)
        }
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

    /** Binds [draft] with [binding]'s choices, in the study and in the bag at once. Runs on the save thread. */
    fun bind(graph: AppGraph, draft: Book, binding: BibleBinding, firstLaunch: Boolean, progress: (Int, Int) -> Unit): Book {
        val store = graph.writer
        // Choices still waiting to be saved would come too late for a bound book.
        graph.saves.flush()
        BibleShelf.saveDraft(store, draft.id, binding)
        // BIBLE-10: binding another Bible keeps the default; the first one bound becomes it.
        val before = BibleShelf.defaultBible(store, draft.bag)
        val now = System.currentTimeMillis()
        return BibleShelf.bindDraft(store, draft.id, PaintMeasurer(graph.fonts), now, Id::new, progress) { book ->
            if (store.meta(Settings.defaultBible(book.bag)).isNullOrEmpty()) BibleShelf.setDefaultBible(store, book.bag, (before ?: book).id)
            // First launch: the starter pens suit the chosen look (owner, 2026-12-19).
            if (firstLaunch) StarterBag.seedIfEmpty(store, book.bag, Id::new, now, night = binding.night)
        }
    }

    /** Why a Bible was not bound, in plain words. */
    fun notBound(e: Throwable): String =
        if (SaveQueue.isDiskFull(e)) "Storage is full, so this Bible is not bound yet. Your choices are kept. Free some space on the tablet, then bind it again."
        else "This Bible could not be bound. Your choices are kept. Try again."

    /** The Bible to open: the one last open (NAV-02), else the default one, if any is bound. */
    fun firstBible(graph: AppGraph): Book? {
        val bag = graph.reader.bags().firstOrNull() ?: return null
        val all = BibleShelf.bibles(graph.reader, bag.id)
        val last = graph.reader.meta(Settings.LAST_BIBLE)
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

}
