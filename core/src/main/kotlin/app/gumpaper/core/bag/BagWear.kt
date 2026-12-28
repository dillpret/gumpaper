package app.gumpaper.core.bag

import app.gumpaper.core.Id
import app.gumpaper.core.edit.Op

/** The things lying on one part of the bag, or taken off it: their own [bytes] (the text module's Decor) and the ink on each. */
class Laid(val bytes: ByteArray, private val ink: Map<Id, LabelInk> = emptyMap()) {
    fun inkOn(thing: Id): LabelInk = ink[thing] ?: LabelInk.BLANK

    /** Whether [o] holds the very same things with the same ink on them. */
    fun sameAs(o: Laid): Boolean = this === o || bytes.contentEquals(o.bytes) && ink.mapValues { it.value.ids() } == o.ink.mapValues { it.value.ids() }
    private fun LabelInk.ids() = strokes.map { it.id }
}

/**
 * Everything the parts of a bag wear, in memory: their ink, what is laid on them, what was taken
 * off, and how the books stand. The same object is given back until it changes, so what draws it
 * can tell by looking. Safe on any thread.
 */
class BagWear(kept: Map<KeptOn, ByteArray> = emptyMap(), ink: Map<InkOn, List<BagStroke>> = emptyMap()) {
    private val keptMap = HashMap(kept)
    private val inkMap = HashMap(ink)
    private val labels = HashMap<Id, LabelInk>()
    private val lying = HashMap<KeptOn, Laid>()

    /** What is kept as [what] for [wearer], in its own bytes, or null. */
    @Synchronized fun kept(wearer: Id, what: Kept): ByteArray? = keptMap[KeptOn(wearer, what)]

    @Synchronized fun strokes(on: InkOn): List<BagStroke> = inkMap[on].orEmpty()

    /** Everything written on [wearer] and on what lies there or was taken off it. */
    @Synchronized fun allInk(wearer: Id): Map<InkOn, List<BagStroke>> = inkMap.filterKeys { it.wearer == wearer }

    /** The ink on [wearer] itself. */
    @Synchronized fun label(wearer: Id): LabelInk = labels.getOrPut(wearer) {
        val way = keptMap[KeptOn(wearer, Kept.LABEL)] ?: return LabelInk.EMPTY
        LabelInk(strokes(InkOn(wearer)).map { it.stroke }, LabelInk.Space.of(way[0].toInt()))
    }

    /** What lies on [wearer], or null. */
    fun laid(wearer: Id): Laid? = things(wearer, Kept.LAID)
    /** What was taken off [wearer], or null. */
    fun takenOff(wearer: Id): Laid? = things(wearer, Kept.TAKEN_OFF)

    @Synchronized private fun things(wearer: Id, what: Kept): Laid? {
        val on = KeptOn(wearer, what); val bytes = keptMap[on] ?: return null
        return lying.getOrPut(on) {
            Laid(bytes, inkMap.entries.mapNotNull { (k, s) -> if (k.wearer == wearer && k.thing != null) k.thing to LabelInk(s.map { it.stroke }, LabelInk.Space.OBJECT) else null }.toMap())
        }
    }

    @Synchronized fun apply(op: Op.SetKept) {
        if (op.to == null) keptMap.remove(op.on) else keptMap[op.on] = op.to
        if (op.on.what == Kept.LABEL) labels.remove(op.on.wearer) else lying.remove(op.on)
    }

    @Synchronized fun apply(op: Op.SetInk) {
        val gone = op.removed.mapTo(HashSet()) { it.id }
        val left = (inkMap[op.on].orEmpty().filter { it.id !in gone } + op.added).sortedBy { it.order }
        if (left.isEmpty()) inkMap.remove(op.on) else inkMap[op.on] = left
        val w = op.on.wearer
        if (op.on.thing == null) labels.remove(w) else { lying.remove(KeptOn(w, Kept.LAID)); lying.remove(KeptOn(w, Kept.TAKEN_OFF)) }
    }

    /** What changes when the ink [on] something becomes [to], or null: only the strokes that go and the ones that are new. */
    fun rewritten(bag: Id, on: InkOn, to: List<LabelInk.Stroke>): Op.SetInk? {
        val held = strokes(on); val had = held.mapTo(HashSet()) { it.id }; val wanted = to.mapTo(HashSet()) { it.id }
        var top = held.maxOfOrNull { it.order } ?: 0
        val removed = held.filter { it.id !in wanted }
        val added = to.filter { it.id !in had }.map { BagStroke.of(it, ++top) }
        return if (removed.isEmpty() && added.isEmpty()) null else Op.SetInk(bag, on, removed, added)
    }

    /** What changes when [wearer]'s own ink becomes [ink]: nothing, its strokes, or whether it has a label at all. */
    fun relabelled(bag: Id, wearer: Id, ink: LabelInk): List<Op> {
        val from = kept(wearer, Kept.LABEL); val to = if (ink.isEmpty) null else byteArrayOf(ink.space.code.toByte())
        val way = if (from.contentEquals(to)) null else Op.SetKept(bag, KeptOn(wearer, Kept.LABEL), from, to)
        return listOfNotNull(way, rewritten(bag, InkOn(wearer), ink.strokes))
    }
}
