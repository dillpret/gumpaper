package app.gumpaper.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import app.gumpaper.app.export.Exporter
import app.gumpaper.app.export.Sheet
import app.gumpaper.ink.Strokes
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * Checks an export (WU-30): the PDF has one page per sheet at the sheet's size, and each PDF page,
 * rendered back by Android's PDF renderer, looks like the same sheet drawn as a picture by the
 * page-drawing code (acceptance 2). Comparisons happen at a low density, so they test what is
 * drawn, not antialiasing.
 */
object ExportChecks {
    const val K = 4.0

    class Result(val pages: Int, val meanDiff: List<Double>, val darkPdf: List<Int>, val darkPng: List<Int>)

    fun comparePdf(pdf: File, sheets: List<Sheet>, meshes: Strokes.MeshCache, saveDir: File?, name: String): Result {
        val diffs = ArrayList<Double>(); val dPdf = ArrayList<Int>(); val dPng = ArrayList<Int>()
        PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
            for (i in 0 until minOf(r.pageCount, sheets.size)) {
                val png = Exporter.picture(meshes, sheets[i], K)
                val back = Bitmap.createBitmap(png.width, png.height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                r.openPage(i).use { p -> p.render(back, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                // Compare on white, as a viewer shows both.
                val flat = Bitmap.createBitmap(png.width, png.height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                Canvas(flat).drawBitmap(png, 0f, 0f, null)
                diffs += meanDiff(flat, back); dPdf += dark(back); dPng += dark(flat)
                saveDir?.let { d ->
                    d.mkdirs()
                    FileOutputStream(File(d, "$name-p${i + 1}-pdf.png")).use { back.compress(Bitmap.CompressFormat.PNG, 90, it) }
                    FileOutputStream(File(d, "$name-p${i + 1}-png.png")).use { flat.compress(Bitmap.CompressFormat.PNG, 90, it) }
                }
            }
            val res = Result(r.pageCount, diffs, dPdf, dPng)
            Log.i("GumPaperTest", "EXPORT $name pages=${res.pages} meanDiff=${diffs.map { "%.2f".format(it) }} darkPdf=$dPdf darkPng=$dPng size=${pdf.length()}")
            return res
        }
    }

    private fun meanDiff(a: Bitmap, b: Bitmap): Double {
        val w = minOf(a.width, b.width); val h = minOf(a.height, b.height)
        val pa = IntArray(w * h); val pb = IntArray(w * h)
        a.getPixels(pa, 0, w, 0, 0, w, h); b.getPixels(pb, 0, w, 0, 0, w, h)
        var sum = 0L
        for (i in pa.indices) {
            val x = pa[i]; val y = pb[i]
            sum += abs(((x shr 16) and 255) - ((y shr 16) and 255)) + abs(((x shr 8) and 255) - ((y shr 8) and 255)) + abs((x and 255) - (y and 255))
        }
        return sum / (3.0 * pa.size)
    }

    /** Pixels clearly darker than paper: ink and print. */
    private fun dark(b: Bitmap): Int {
        val p = IntArray(b.width * b.height); b.getPixels(p, 0, b.width, 0, 0, b.width, b.height)
        return p.count { ((it shr 16) and 255) + ((it shr 8) and 255) + (it and 255) < 3 * 120 }
    }
}
