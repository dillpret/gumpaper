package app.gumpaper.app.guide

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.util.Log
import org.json.JSONObject

/**
 * The guide's pictures as GuidePicturesTest left them in the assets: `guide/light/NAME.webp` and
 * `guide/dark/NAME.webp`, with `guide/light.json` and `guide/dark.json` saying how big each is and
 * where in it the things it points at are.
 */
class GuidePictures(private val context: Context, dark: Boolean) {
    /** [marks]: each named place, as shares (0 to 1) of the picture's width and height. */
    class Info(val width: Int, val height: Int, val marks: Map<String, RectF>) {
        val aspect get() = width.toFloat() / height
    }

    private val look = if (dark) "dark" else "light"

    private val index: Map<String, Info> by lazy {
        val all = JSONObject(context.assets.open("guide/$look.json").use { it.readBytes().decodeToString() })
        all.keys().asSequence().associateWith { name ->
            val o = all.getJSONObject(name); val m = o.getJSONObject("marks")
            Info(o.getInt("width"), o.getInt("height"), m.keys().asSequence().associateWith { k ->
                m.getJSONArray(k).let { RectF(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat(), it.getDouble(3).toFloat()) }
            })
        }
    }

    /** What is known of picture [name], or null when it has not been taken. */
    fun info(name: String): Info? = index[name]

    /** Picture [name] at exactly [w] by [h] pixels, so drawing it never has to scale. */
    fun load(name: String, w: Int, h: Int): Bitmap? = load(name)?.let { if (it.width == w && it.height == h) it else Bitmap.createScaledBitmap(it, w, h, true) }

    fun load(name: String): Bitmap? = runCatching { context.assets.open("guide/$look/$name.webp").use(BitmapFactory::decodeStream) }.onFailure { Log.w("GumPaper", "no guide picture $name", it) }.getOrNull()
}
