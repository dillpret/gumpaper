package app.gumpaper.core.xref

import java.io.ByteArrayOutputStream

/**
 * The bundled OpenBible.info cross-reference snapshot, indexed for lookup by the pressed verse
 * (XREF-02, XREF-04, XREF-09, ADR 0012, ADR 0027). References only: verse text always comes from
 * the local Bible package.
 *
 * In memory: the "from" verses sorted ascending, each with a slice of targets already in vote
 * order (most votes first). Votes themselves are not kept: the app never shows them (XREF-02).
 * A lookup is a binary search, so it costs microseconds and never touches the network.
 */
class XrefIndex private constructor(
    /** Snapshot date as OpenBible stamps it ("2026-12-14"). */
    val snapshot: String,
    private val froms: IntArray,
    /** froms[i]'s targets are starts/ends[offsets[i] until offsets[i + 1]]. */
    private val offsets: IntArray,
    private val starts: IntArray,
    /** A range's last verse, or 0 for a single verse. */
    private val ends: IntArray,
) {
    /** One reference: a verse or a range [start]..[end] (ranges may cross chapters, rarely books). */
    data class Target(val start: Verse, val end: Verse?) {
        val isRange get() = end != null && end != start
    }

    val verseCount get() = froms.size
    val referenceCount get() = starts.size

    /** References from [verse] in vote order (XREF-04: no reverse lookup). Empty when it has none. */
    fun from(verse: Verse): List<Target> {
        val i = froms.binarySearch(verse.packed)
        if (i < 0) return emptyList()
        return (offsets[i] until offsets[i + 1]).map { j -> Target(Verse(starts[j]), ends[j].takeIf { it != 0 }?.let(::Verse)) }
    }

    fun count(verse: Verse): Int {
        val i = froms.binarySearch(verse.packed)
        return if (i < 0) 0 else offsets[i + 1] - offsets[i]
    }

    /** The snapshot in its bundled form (format below). */
    fun encode(): ByteArray {
        val out = ByteArrayOutputStream(starts.size * 5)
        out.write(MAGIC)
        out.write(FORMAT)
        val date = snapshot.encodeToByteArray()
        varint(out, date.size); out.write(date)
        varint(out, froms.size)
        var prevFrom = 0
        for (i in froms.indices) {
            varint(out, froms[i] - prevFrom); prevFrom = froms[i]
            varint(out, offsets[i + 1] - offsets[i])
            for (j in offsets[i] until offsets[i + 1]) {
                varint(out, starts[j])
                // A range end is stored as its distance from the start plus one; 0 is a single verse.
                varint(out, if (ends[j] == 0) 0 else ends[j] - starts[j] + 1)
            }
        }
        return out.toByteArray()
    }

    companion object {
        /**
         * Bundled format 1: "GPXR", format byte 1, varint date length + UTF-8 date, varint verse
         * count, then per "from" verse ascending: varint delta from the previous packed verse,
         * varint target count, and per target in vote order: varint packed start, varint
         * (end - start + 1) or 0 for a single verse. Varints are unsigned LEB128.
         */
        private val MAGIC = "GPXR".encodeToByteArray()
        private const val FORMAT = 1

        fun decode(bytes: ByteArray): XrefIndex {
            val r = Reader(bytes)
            for (b in MAGIC) if (r.byte() != b.toInt()) throw IllegalArgumentException("not a cross-reference snapshot")
            val format = r.byte()
            if (format != FORMAT) throw IllegalArgumentException("cross-reference snapshot format $format is newer than this app")
            val dateLen = r.varint()
            if (r.pos + dateLen > bytes.size) throw IllegalArgumentException("cross-reference snapshot is cut short")
            val date = String(bytes, r.pos, dateLen, Charsets.UTF_8); r.pos += dateLen
            val n = r.varint()
            val froms = IntArray(n); val offsets = IntArray(n + 1)
            var starts = IntArray(n * 12); var ends = IntArray(n * 12)
            var k = 0; var prev = 0
            for (i in 0 until n) {
                prev += r.varint(); froms[i] = prev
                val c = r.varint()
                offsets[i] = k
                if (k + c > starts.size) { val size = maxOf(k + c, starts.size * 3 / 2); starts = starts.copyOf(size); ends = ends.copyOf(size) }
                repeat(c) {
                    val s = r.varint(); val d = r.varint()
                    starts[k] = s; ends[k] = if (d == 0) 0 else s + d - 1; k++
                }
            }
            offsets[n] = k
            return XrefIndex(date, froms, offsets, starts.copyOf(k), ends.copyOf(k))
        }

        /**
         * Builds the index from OpenBible's `cross_references.txt` (tab separated: from verse,
         * to verse or range, votes; header line carries the date). References with negative
         * votes (readers judged them unhelpful) are dropped; the rest keep OpenBible's ranking,
         * most votes first, ties in file order. Lines naming a book or verse this canon doesn't
         * know are reported, never guessed.
         */
        fun fromOpenBible(lines: Sequence<String>, problems: MutableList<String> = ArrayList()): XrefIndex {
            class Row(val from: Int, val start: Int, val end: Int, val votes: Int, val order: Int)
            var date = ""
            val rows = ArrayList<Row>(350_000)
            var order = 0
            for (line in lines) {
                if (line.isBlank()) continue
                val cols = line.split('\t')
                if (cols[0] == "From Verse") {
                    date = Regex("""\d{4}-\d{2}-\d{2}""").find(line)?.value ?: ""
                    continue
                }
                if (cols.size < 3) { problems += "short line: $line"; continue }
                val votes = cols[2].trim().toIntOrNull() ?: run { problems += "bad votes: $line"; null } ?: continue
                if (votes < 0) continue
                val from = osis(cols[0]) ?: run { problems += "bad verse: $line"; null } ?: continue
                val range = cols[1].split('-')
                val start = osis(range[0]) ?: run { problems += "bad verse: $line"; null } ?: continue
                val end = if (range.size > 1) osis(range[1]) ?: run { problems += "bad verse: $line"; null } ?: continue else null
                // A "range" ending at or before its start is a single verse.
                val endPacked = end?.packed?.takeIf { it > start.packed } ?: 0
                rows += Row(from.packed, start.packed, endPacked, votes, order++)
            }
            rows.sortWith(compareBy<Row> { it.from }.thenByDescending { it.votes }.thenBy { it.order })
            val fromList = ArrayList<Int>(); val offs = ArrayList<Int>()
            val starts = IntArray(rows.size); val ends = IntArray(rows.size)
            rows.forEachIndexed { i, row ->
                if (fromList.isEmpty() || fromList.last() != row.from) { fromList += row.from; offs += i }
                starts[i] = row.start; ends[i] = row.end
            }
            offs += rows.size
            return XrefIndex(date, fromList.toIntArray(), offs.toIntArray(), starts, ends)
        }

        /** "Gen.1.1" to a verse, or null when the book or numbers are unknown. */
        fun osis(s: String): Verse? {
            val p = s.trim().split('.')
            if (p.size != 3) return null
            val book = Books.numberOsis(p[0]) ?: return null
            val ch = p[1].toIntOrNull() ?: return null
            val v = p[2].toIntOrNull() ?: return null
            if (ch !in 1..255 || v !in 1..255) return null
            return Verse.of(book, ch, v)
        }

        private fun varint(out: ByteArrayOutputStream, value: Int) {
            var v = value
            require(v >= 0)
            while (v >= 0x80) { out.write((v and 0x7F) or 0x80); v = v ushr 7 }
            out.write(v)
        }
    }

    private class Reader(val b: ByteArray) {
        var pos = 0
        fun byte(): Int { if (pos >= b.size) throw IllegalArgumentException("cross-reference snapshot is cut short"); return b[pos++].toInt() and 0xFF }
        fun varint(): Int {
            var shift = 0; var v = 0
            while (true) {
                val x = byte()
                v = v or ((x and 0x7F) shl shift)
                if (x < 0x80) return v
                shift += 7
                if (shift > 28) throw IllegalArgumentException("bad varint in cross-reference snapshot")
            }
        }
    }
}
