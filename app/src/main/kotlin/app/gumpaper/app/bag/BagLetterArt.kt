package app.gumpaper.app.bag

import android.graphics.Canvas
import app.gumpaper.app.pictures.LetterArt
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.letter.BagLetters

/**
 * Lettering on the bag's own things (LETTER-01, BAG-17), drawn from its stored layouts over the ink
 * written there. Read from its bytes once and kept until they change.
 */
object BagLetterArt {
    /** What draws lettering anywhere; set with the bag's other pictures. */
    var art: LetterArt? = null

    private class Read(val bytes: ByteArray, val pieces: List<Pair<BagLetters.Piece, LetterArt.Piece>>)
    private val read = HashMap<Id, Read>()

    /** Draws the lettering [bytes] of [wearer], whose surface is [onArgb], on [canvas] in the wearer's millimetres. */
    fun draw(canvas: Canvas, wearer: Id, bytes: ByteArray?, onArgb: Int, pxPerMm: Float) {
        val art = art ?: return
        if (bytes == null) { read.remove(wearer); return }
        val r = read[wearer]?.takeIf { it.bytes === bytes || it.bytes.contentEquals(bytes) } ?: Read(bytes, BagLetters.decode(bytes).pieces.map { it to art.Piece(it.lettering) }).also { read[wearer] = it }
        for ((at, p) in r.pieces) piece(canvas, p, at.xMm, at.yMm, at.rotDeg, at.scale, onArgb, pxPerMm)
    }

    /** One piece where it lies. A blind press lets what it is pressed into show through. */
    fun piece(canvas: Canvas, p: LetterArt.Piece, xMm: Double, yMm: Double, rotDeg: Float, scale: Float, onArgb: Int, pxPerMm: Float) {
        canvas.save()
        canvas.translate(xMm.toFloat(), yMm.toFloat()); canvas.rotate(rotDeg); canvas.scale(scale, scale)
        art?.draw(canvas, p, (pxPerMm * scale).toDouble(), ALL, null, BibleBinding.dark(onArgb))
        canvas.restore()
    }

    private val ALL = MmRect(-1e4, -1e4, 1e4, 1e4)
}
