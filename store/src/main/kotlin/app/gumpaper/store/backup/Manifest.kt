package app.gumpaper.store.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * What one backup file holds (BACKUP-02): the database, the settings and every picture by content
 * hash. It is the last entry of the file, so a file that was cut short has none (ADR 0033).
 */
data class Manifest(
    val createdAt: Long,
    val app: String,
    val appVersion: String,
    /** What the owner calls the tablet it was made on. */
    val device: String,
    val schema: Int,
    val dbSha: String,
    val dbBytes: Long,
    val settingsSha: String,
    val pictures: List<Pic>,
    /** Pictures the bag lists whose files were already gone from the tablet; a restore does not expect them. */
    val missing: List<String> = emptyList(),
) {
    data class Pic(val hash: String, val bytes: Long, val name: String)

    /** Equal for two backups of a bag nothing was changed in between. */
    val content: String get() = Hashes.ofText("$dbSha $settingsSha")

    fun encode(): String = buildJsonObject {
        put("format", FORMAT)
        put("createdAt", createdAt); put("app", app); put("appVersion", appVersion); put("device", device); put("schema", schema)
        put("databaseSha256", dbSha); put("databaseBytes", dbBytes); put("settingsSha256", settingsSha)
        putJsonArray("pictures") { pictures.forEach { p -> addJsonObject { put("sha256", p.hash); put("bytes", p.bytes); put("name", p.name) } } }
        putJsonArray("missingPictures") { missing.forEach { add(it) } }
    }.toString()

    companion object {
        const val FORMAT = 1

        fun decode(text: String): Manifest {
            val o = try { Json.parseToJsonElement(text).jsonObject } catch (e: Exception) { throw BackupException(Problem.DAMAGED, "the list of a backup cannot be read", e) }
            try {
                fun s(k: String) = o.getValue(k).jsonPrimitive.content
                fun n(k: String) = o.getValue(k).jsonPrimitive.long
                if (n("format") > FORMAT) throw BackupException(Problem.NEWER, "backup format ${n("format")}")
                return Manifest(
                    n("createdAt"), s("app"), s("appVersion"), s("device"), n("schema").toInt(),
                    hash(s("databaseSha256")), n("databaseBytes"), hash(s("settingsSha256")),
                    (o.getValue("pictures") as JsonArray).map { val p = it as JsonObject; Pic(hash(p.getValue("sha256").jsonPrimitive.content), p.getValue("bytes").jsonPrimitive.long, p.getValue("name").jsonPrimitive.content) },
                    o["missingPictures"]?.jsonArray?.map { hash((it as JsonPrimitive).content) } ?: emptyList(),
                )
            } catch (e: BackupException) { throw e } catch (e: Exception) { throw BackupException(Problem.DAMAGED, "the list of a backup is incomplete", e) }
        }

        /** Hashes become file names on the tablet, so nothing else is ever let through. */
        private fun hash(s: String): String = s.also { require(Hashes.isHash(it)) { "not a hash" } }

        private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm")

        /** EXPORT-02: `gumpaper-backup-2026-12-10-0300`, in the tablet's own time. */
        fun nameAt(at: Long, zone: ZoneId): String = "gumpaper-backup-" + STAMP.format(Instant.ofEpochMilli(at).atZone(zone))

        fun pictureName(hash: String, addedAt: Long, mime: String, zone: ZoneId): String =
            "gumpaper-picture-" + STAMP.format(Instant.ofEpochMilli(addedAt).atZone(zone)) + "-" + hash.take(12) +
                when (mime) { "image/jpeg" -> ".jpg"; "image/png" -> ".png"; "image/webp" -> ".webp"; else -> "" }
    }
}
