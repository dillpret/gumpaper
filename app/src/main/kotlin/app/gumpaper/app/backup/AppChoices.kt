package app.gumpaper.app.backup

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The choices on the settings card, which live outside the database (light or dark, writing hand,
 * margin clippings), as one piece of text that goes along with a backup.
 */
object AppChoices {
    private const val PREFS = "chrome"

    /** The same choices always give the same text, so an unchanged bag is recognised as unchanged. */
    fun read(context: Context): String = buildJsonObject {
        for ((k, v) in context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.toSortedMap()) when (v) { is Boolean -> put(k, v); is String -> put(k, v) }
    }.toString()

    fun apply(context: Context, text: String) {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear()
        for ((k, v) in Json.parseToJsonElement(text).jsonObject) { val p = v.jsonPrimitive; if (p.isString) e.putString(k, p.content) else p.booleanOrNull?.let { e.putBoolean(k, it) } }
        e.commit()
    }
}
