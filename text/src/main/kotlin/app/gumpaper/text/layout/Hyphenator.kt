package app.gumpaper.text.layout

/**
 * Liang's hyphenation algorithm (as in TeX) with the hyph-utf8 American English patterns
 * (bundled unmodified with their notice, `hyph/hyph-en-us-NOTICE.txt`). Returns the character
 * indices inside a word where a hyphen may go, honouring at least [leftMin] letters before and
 * [rightMin] after (the patterns' own minimums are 2 and 3).
 */
class Hyphenator(patterns: Sequence<String>, exceptions: Sequence<String>, val leftMin: Int = 2, val rightMin: Int = 3) {
    private val table = HashMap<String, IntArray>()
    private val exceptionPoints = HashMap<String, IntArray>()
    private var maxLen = 0

    init {
        for (raw in patterns) {
            val p = raw.trim()
            if (p.isEmpty() || p.startsWith("%")) continue
            val letters = StringBuilder()
            val values = ArrayList<Int>()
            var pending = 0
            for (ch in p) {
                if (ch.isDigit()) pending = ch - '0' else { values += pending; pending = 0; letters.append(ch) }
            }
            values += pending
            table[letters.toString()] = values.toIntArray()
            maxLen = maxOf(maxLen, letters.length)
        }
        for (raw in exceptions) {
            val e = raw.trim()
            if (e.isEmpty() || e.startsWith("%")) continue
            val word = e.replace("-", "")
            val points = ArrayList<Int>()
            var i = 0
            for (ch in e) if (ch == '-') points += i else i++
            exceptionPoints[word.lowercase()] = points.toIntArray()
        }
    }

    /** Break positions (index of the first character after the hyphen), ascending. */
    fun points(word: String): IntArray {
        val lower = word.lowercase()
        if (lower.length < leftMin + rightMin || lower.any { !it.isLetter() }) return IntArray(0)
        exceptionPoints[lower]?.let { pts -> return pts.filter { it >= leftMin && it <= lower.length - rightMin }.toIntArray() }
        val w = ".$lower."
        val v = IntArray(w.length + 1)
        for (start in w.indices) {
            for (len in 1..minOf(maxLen, w.length - start)) {
                val pat = table[w.substring(start, start + len)] ?: continue
                for (k in pat.indices) if (pat[k] > v[start + k]) v[start + k] = pat[k]
            }
        }
        // v[i + 1] is the value between word characters i - 1 and i.
        return (leftMin..lower.length - rightMin).filter { v[it + 1] % 2 == 1 }.toIntArray()
    }

    /** "hyphenation" -> ["hy", "phen", "ation"] (for tests and debugging). */
    fun parts(word: String): List<String> {
        val pts = points(word)
        var last = 0
        return buildList { for (p in pts) { add(word.substring(last, p)); last = p }; add(word.substring(last)) }
    }

    companion object {
        /** The bundled American English patterns. */
        val ENGLISH: Hyphenator by lazy {
            fun res(name: String) = Hyphenator::class.java.getResourceAsStream("/app/gumpaper/text/hyph/$name")!!.bufferedReader().readLines().asSequence()
            Hyphenator(res("hyph-en-us.pat.txt"), res("hyph-en-us.hyp.txt"))
        }
    }
}
