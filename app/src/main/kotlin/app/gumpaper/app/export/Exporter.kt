package app.gumpaper.app.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import android.net.Uri
import app.gumpaper.core.export.ExportPlan
import app.gumpaper.core.export.ExportPlan.Format
import app.gumpaper.ink.PhotoDetail
import app.gumpaper.ink.Strokes
import app.gumpaper.ink.TileRenderer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDateTime
import kotlin.math.ceil

/**
 * One sheet of an export: a notebook page, a piece of an endless canvas, a note. [draw] paints
 * it onto a canvas in pixels at the given pixels per millimetre with its top-left at the origin,
 * using the renderer it is given: the same page-drawing code the screen uses (ENG-15).
 * [words] name it in a PNG's file name ("page 3").
 */
class Sheet(val widthMm: Double, val heightMm: Double, val words: String, val draw: (Canvas, TileRenderer, Double) -> Unit)

/**
 * Writes sheets as one PDF or one PNG per sheet into the app's exports folder (EXPORT-01) with
 * EXPORT-02 names, and shares them through the Android share sheet. Runs off the UI thread.
 *
 * PDFs: each page is the sheet's size in points. The sheet is drawn at [ExportPlan.PX_PER_MM]
 * and scaled down, so hairlines, grain and fades are those of a 300 dpi picture, while ink is
 * vector (outline paths), text is real text and ruling is lines (EXPORT-03).
 */
object Exporter {
    fun dir(context: Context): File = File(context.cacheDir, "exports").apply { mkdirs() }

    /** The share sheet's content address for [f], served by [ExportProvider]. */
    fun uri(context: Context, f: File): Uri = Uri.Builder().scheme("content").authority(context.packageName + ".exports").appendPath(f.name).build()

    /** Old exports are cleared once a share app has had an hour to read them. */
    private fun tidy(context: Context, now: Long) {
        dir(context).listFiles()?.forEach { if (now - it.lastModified() > 60 * 60 * 1000L) it.delete() }
    }

    fun write(context: Context, meshes: Strokes.MeshCache, sheets: List<Sheet>, format: Format, nameWords: List<String>, rangeWords: String, at: LocalDateTime = LocalDateTime.now(), quality: ExportPlan.Quality = ExportPlan.Quality.PRINT, photos: Int = 1): List<File> {
        require(sheets.isNotEmpty()) { "nothing to export" }
        tidy(context, System.currentTimeMillis())
        val made = ArrayList<File>()
        /** Half an export is never left to be shared. */
        fun make(name: String, draw: (File) -> Unit) = File(dir(context), name).also { made += it; draw(it) }
        fun name(words: String) = ExportPlan.fileName(nameWords + words, at.year, at.monthValue, at.dayOfMonth, at.hour, at.minute, format)
        return try {
            when (format) {
                Format.PDF -> listOf(make(name(rangeWords)) { pdf(meshes, sheets, it, quality, photos) })
                Format.PNG -> sheets.map { s -> make(name(if (sheets.size == 1) rangeWords else s.words)) { png(meshes, s, it, quality) } }
            }
        } catch (e: Throwable) { made.forEach { it.delete() }; throw e }
    }

    fun pdf(meshes: Strokes.MeshCache, sheets: List<Sheet>, out: File, quality: ExportPlan.Quality = ExportPlan.Quality.PRINT, photos: Int = 1) {
        val renderer = TileRenderer(meshes, vectorInk = true, photos = PhotoDetail(quality.dpi / 25.4, ExportPlan.photoPixels(photos)))
        val doc = PdfDocument()
        try {
            val k = ExportPlan.PX_PER_MM
            val down = (ExportPlan.PT_PER_MM / k).toFloat()
            sheets.forEachIndexed { i, s ->
                val w = ceil(s.widthMm * ExportPlan.PT_PER_MM).toInt().coerceAtLeast(1)
                val h = ceil(s.heightMm * ExportPlan.PT_PER_MM).toInt().coerceAtLeast(1)
                val page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, i + 1).create())
                // A page left open would throw when the document closes, and hide what went wrong.
                try {
                    val c = page.canvas
                    c.save(); c.scale(down, down)
                    s.draw(c, renderer, k)
                    c.restore()
                } finally { doc.finishPage(page) }
            }
            whole(FileOutputStream(out)) { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    fun png(meshes: Strokes.MeshCache, s: Sheet, out: File, quality: ExportPlan.Quality = ExportPlan.Quality.PRINT) {
        val k = ExportPlan.pngPxPerMm(s.widthMm, s.heightMm)
        val bmp = picture(meshes, s, if (quality == ExportPlan.Quality.SHARE) k / 2 else k)
        try {
            whole(FileOutputStream(out)) { if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("the picture could not be packed") }
        } finally {
            bmp.recycle()
        }
    }

    /**
     * Lets [write] fill [out], and throws when any of it did not get there. Android's own PDF and
     * picture writers drop what goes wrong underneath them, such as a full disk, and carry on.
     */
    internal fun whole(out: OutputStream, write: (OutputStream) -> Unit) = out.use {
        var wrong: IOException? = null
        fun <T> watch(f: () -> T): T = try { f() } catch (e: IOException) { if (wrong == null) wrong = e; throw e }
        val watched = object : OutputStream() {
            override fun write(b: Int) = watch { out.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) = watch { out.write(b, off, len) }
            override fun flush() = watch { out.flush() }
        }
        try { write(watched); watched.flush() } catch (e: Exception) { throw wrong ?: e }
        wrong?.let { throw it }
    }

    /** [s] drawn into a new bitmap at [k] pixels per millimetre. */
    fun picture(meshes: Strokes.MeshCache, s: Sheet, k: Double): Bitmap {
        val w = ceil(s.widthMm * k).toInt().coerceAtLeast(1); val h = ceil(s.heightMm * k).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        s.draw(Canvas(bmp), TileRenderer(meshes), k)
        return bmp
    }

    /** The share sheet for [files]: one file, or several pictures at once. */
    fun shareIntent(context: Context, files: List<File>, format: Format): Intent {
        val uris = files.map { uri(context, it) }
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        send.type = format.mime
        send.putExtra(Intent.EXTRA_SUBJECT, files.first().name)
        send.clipData = ClipData.newUri(context.contentResolver, files.first().name, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, files.first().name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
