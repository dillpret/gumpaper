package app.gumpaper.core.cache

/**
 * One memory budget shared by every render cache: tiles, Ink meshes, decoded images,
 * collection crops and margin clippings (PERF-13, ADR 0018). Caches are bounded by bytes, never
 * by item count; when the total goes over budget the least recently used entry across all
 * caches is evicted first, so a busy cache can borrow room an idle one is not using.
 *
 * Thread-safe; all caches of one budget share its lock.
 */
class CacheBudget(maxBytes: Long) {
    @Volatile var maxBytes: Long = maxBytes
        private set

    internal val lock = Any()
    private val caches = ArrayList<ByteCache<*, *>>()
    private var tick = 0L
    var usedBytes = 0L
        private set

    internal fun nextTick() = ++tick

    internal fun register(c: ByteCache<*, *>) = synchronized(lock) { caches += c }

    internal fun adjust(delta: Long) {
        usedBytes += delta
    }

    /** Evicts until under budget. Called with [lock] held. */
    internal fun enforce() {
        while (usedBytes > maxBytes) {
            val victim = caches.filter { it.isNotEmptyLocked() }.minByOrNull { it.oldestTickLocked() } ?: return
            victim.evictOldestLocked()
        }
    }

    /** Shrinks the budget's contents to [fraction] of the maximum, e.g. on Android onTrimMemory. */
    fun trimTo(fraction: Double) = synchronized(lock) {
        val target = (maxBytes * fraction.coerceIn(0.0, 1.0)).toLong()
        while (usedBytes > target) {
            val victim = caches.filter { it.isNotEmptyLocked() }.minByOrNull { it.oldestTickLocked() } ?: break
            victim.evictOldestLocked()
        }
    }

    fun resize(newMax: Long) = synchronized(lock) { maxBytes = newMax; enforce() }
}

/**
 * A cache whose entries count against a [CacheBudget] by their byte size. [onEvict] releases
 * resources (for example recycles a bitmap); it runs under the budget's lock, so keep it short.
 */
class ByteCache<K : Any, V : Any>(
    private val budget: CacheBudget,
    private val sizeOf: (V) -> Long,
    private val onEvict: (K, V) -> Unit = { _, _ -> },
) {
    private class Entry<V>(val value: V, val bytes: Long, var tick: Long)

    /**
     * Recency is the entry's tick alone (owner 2026-12-20: tiles flickered blurry and sharp while
     * writing, never settling): bookkeeping that only looks at entries ([peek]) must not make them
     * recent, or every look over all tiles shuffled which tile counted as least recently used and
     * tiles on screen were evicted in turn, again and again.
     */
    private val map = HashMap<K, Entry<V>>()

    init { budget.register(this) }

    operator fun get(key: K): V? = synchronized(budget.lock) {
        map[key]?.also { it.tick = budget.nextTick() }?.value
    }

    /** The value for [key] without counting as a use (bookkeeping, not drawing). */
    fun peek(key: K): V? = synchronized(budget.lock) { map[key]?.value }

    fun put(key: K, value: V) = synchronized(budget.lock) {
        val bytes = sizeOf(value)
        require(bytes >= 0)
        map.remove(key)?.let { old -> budget.adjust(-old.bytes); if (old.value !== value) onEvict(key, old.value) }
        map[key] = Entry(value, bytes, budget.nextTick())
        budget.adjust(bytes)
        budget.enforce()
    }

    fun remove(key: K) = synchronized(budget.lock) {
        map.remove(key)?.let { budget.adjust(-it.bytes); onEvict(key, it.value) }
    }

    /** Removes every entry whose key matches, e.g. all tiles of a surface after an edit. */
    fun removeIf(predicate: (K) -> Boolean) = synchronized(budget.lock) {
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (predicate(e.key)) { it.remove(); budget.adjust(-e.value.bytes); onEvict(e.key, e.value.value) }
        }
    }

    val size: Int get() = synchronized(budget.lock) { map.size }
    val bytes: Long get() = synchronized(budget.lock) { map.values.sumOf { it.bytes } }

    internal fun isNotEmptyLocked() = map.isNotEmpty()
    internal fun oldestTickLocked() = map.values.minOf { it.tick }

    internal fun evictOldestLocked() {
        val e = map.entries.minByOrNull { it.value.tick } ?: return
        map.remove(e.key)
        budget.adjust(-e.value.bytes)
        onEvict(e.key, e.value.value)
    }
}
