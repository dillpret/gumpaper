package app.gumpaper.core.model

import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import java.util.Base64
import java.util.TreeMap

/**
 * Stored text form of an [ObjectLook]: sorted `key=value` pairs, with only what differs from the
 * defaults written, so a new option never changes how an older look is stored or read.
 */
object LookCodec {
    private val PLAIN = ObjectLook()

    fun encode(l: ObjectLook): String {
        val m = TreeMap<String, String>()
        fun put(k: String, v: Any?, plain: Any?) { if (v != plain) m[k] = v.toString() }
        fun colour(k: String, v: Int, plain: Int) { if (v != plain) m[k] = v.toUInt().toString(16).padStart(8, '0') }
        put("picture", l.picture, null); put("art", l.art, null)
        l.crop?.let { m["crop"] = "${it.minX},${it.minY},${it.maxX},${it.maxY}" }
        put("shape", l.shape.code, PLAIN.shape.code); put("corner", l.cornerMm, PLAIN.cornerMm)
        l.cut?.let { m["cut"] = Base64.getEncoder().withoutPadding().encodeToString(it.encode()) }
        put("edge", l.edge.code, PLAIN.edge.code); put("edges", l.sides?.encode(), null)
        put("frame", l.frame.code, PLAIN.frame.code); put("frameMm", l.frameMm, PLAIN.frameMm); colour("frameArgb", l.frameArgb, PLAIN.frameArgb)
        colour("paper", l.paperArgb, PLAIN.paperArgb); put("texture", l.texture, PLAIN.texture); put("crinkled", l.crinkled, PLAIN.crinkled)
        put("ruling", l.ruling.code, PLAIN.ruling.code); put("rulingMm", l.rulingMm, PLAIN.rulingMm)
        put("pattern", l.pattern.code, PLAIN.pattern.code); colour("patternArgb", l.patternArgb, PLAIN.patternArgb); put("patternMm", l.patternMm, PLAIN.patternMm)
        // The three see-through values are always written with a material: retuning a preset must
        // never change what is already placed (OBJECT-24).
        if (l.material != Material.PAPER || !l.opaque || l.cloud != 0f || l.cutOff != 0f) {
            m["material"] = l.material.code; m["see"] = l.seeThrough.toString(); m["cloud"] = l.cloud.toString(); m["cutOff"] = l.cutOff.toString()
        }
        put("finish", l.finish.code, PLAIN.finish.code); put("border", l.borderMm, PLAIN.borderMm); put("seed", l.seed, PLAIN.seed)
        colour("borderArgb", l.borderArgb, PLAIN.borderArgb); put("inside", l.inside?.code, null); colour("insideArgb", l.insideArgb, PLAIN.insideArgb)
        put("end", l.tapeEnd?.code, null); put("letters", l.letters, null)
        return m.entries.joinToString(";") { "${it.key}=${it.value}" }
    }

    /** Pads and stickers share the pens' style table; this start tells them apart. */
    private const val SHEET = "sheet="

    fun encode(s: Sheet): String = "$SHEET${s.size.width}x${s.size.height};${encode(s.look)}"

    /** The pad or sticker in [text], or null when it is a pen's style. */
    fun sheet(text: String): Sheet? {
        if (!text.startsWith(SHEET)) return null
        val (w, h) = text.substring(SHEET.length, text.indexOf(';')).split('x').map { it.toDouble() }
        return Sheet(decode(text.substringAfter(';')), MmSize(w, h))
    }

    fun decode(text: String): ObjectLook {
        val m = if (text.isEmpty()) emptyMap() else text.split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
        fun d(k: String, v: Double) = m[k]?.toDouble() ?: v
        fun f(k: String, v: Float) = m[k]?.toFloat() ?: v
        fun colour(k: String, v: Int) = m[k]?.toUInt(16)?.toInt() ?: v
        val material = m["material"]?.let { codeOf<Material>(it) } ?: PLAIN.material
        val first = ObjectLook(
            picture = m["picture"], art = m["art"],
            crop = m["crop"]?.split(',')?.map { it.toDouble() }?.let { MmRect(it[0], it[1], it[2], it[3]) },
            shape = m["shape"]?.let { codeOf<CutShape>(it) } ?: PLAIN.shape, cornerMm = d("corner", PLAIN.cornerMm),
            cut = m["cut"]?.let { Outline.decode(Base64.getDecoder().decode(it)) },
            edge = m["edge"]?.let { codeOf<CutEdge>(it) } ?: PLAIN.edge,
            frame = m["frame"]?.let { codeOf<FrameStyle>(it) } ?: PLAIN.frame, frameMm = d("frameMm", PLAIN.frameMm), frameArgb = colour("frameArgb", PLAIN.frameArgb),
            paperArgb = colour("paper", PLAIN.paperArgb), texture = f("texture", PLAIN.texture), crinkled = m["crinkled"] == "true",
            ruling = m["ruling"]?.let { codeOf<SheetRuling>(it) } ?: PLAIN.ruling, rulingMm = d("rulingMm", PLAIN.rulingMm),
            pattern = m["pattern"]?.let { codeOf<SheetPattern>(it) } ?: PLAIN.pattern, patternArgb = colour("patternArgb", PLAIN.patternArgb), patternMm = d("patternMm", PLAIN.patternMm),
            material = material, seeThrough = f("see", material.seeThrough), cloud = f("cloud", material.cloud), cutOff = f("cutOff", material.cutOff),
            finish = m["finish"]?.let { codeOf<Finish>(it) } ?: PLAIN.finish, borderMm = d("border", PLAIN.borderMm), seed = m["seed"]?.toInt() ?: PLAIN.seed,
            tapeEnd = m["end"]?.let { codeOf<TapeEnd>(it) },
            letters = m["letters"]?.let { Id.parse(it) },
        )
        return since10(first, m, ::colour)
    }

    /** What was added after version 1.0, on [l]; without it a piece looks as it did then. */
    private fun since10(l: ObjectLook, m: Map<String, String>, colour: (String, Int) -> Int) = l.copy(
        sides = m["edges"]?.let(EdgeSides::decode), inside = m["inside"]?.let { codeOf<Inside>(it) },
        borderArgb = colour("borderArgb", PLAIN.borderArgb), insideArgb = colour("insideArgb", PLAIN.insideArgb),
    )
}
