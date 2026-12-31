package app.gumpaper.app.pictures

import android.util.Log
import app.gumpaper.core.Id
import app.gumpaper.core.model.LookCodec
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.StartingCut
import app.gumpaper.store.Settings
import app.gumpaper.store.Store
import kotlin.random.Random

/** The edge and frame that new photos, and new clippings, start with in each bag (OBJECT-28). UI thread only. */
class StartingLooks(private val reader: Store, private val setting: (String, String) -> Unit) {
    private val known = HashMap<String, StartingCut>()

    fun photo(bag: Id, l: ObjectLook) = of(Settings.newPhotos(bag)).on(l, seed())
    fun clipping(bag: Id, l: ObjectLook) = of(Settings.newClippings(bag)).on(l, seed())

    /** What [l], lying at [scale], has now is what new photos start with. */
    fun usePhoto(bag: Id, l: ObjectLook, scale: Float) = keep(Settings.newPhotos(bag), l, scale)
    fun useClipping(bag: Id, l: ObjectLook, scale: Float) = keep(Settings.newClippings(bag), l, scale)

    private fun keep(key: String, l: ObjectLook, scale: Float) {
        val s = StartingCut(l, scale.toDouble())
        known[key] = s
        setting(key, LookCodec.encode(s.look))
    }

    private fun of(key: String): StartingCut = known.getOrPut(key) {
        // expected: a look from a newer version may not be read by this one; pieces then start plain, as they did before there was a choice.
        StartingCut(reader.meta(key)?.let { t -> runCatching { LookCodec.decode(t) }.onFailure { Log.w("GumPaper", "a starting look can't be read", it) }.getOrNull() } ?: ObjectLook())
    }

    private fun seed() = 1 + Random.nextInt(1_000_000)
}
