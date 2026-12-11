package app.gumpaper.store

/**
 * The small slice of SQLite the store needs. On the tablet it is backed by Android's framework
 * SQLite; in JVM tests by sqlite-jdbc. Keeping it this narrow lets every schema, migration and
 * saving rule be tested off-device in seconds.
 */
interface Db : AutoCloseable {
    fun exec(sql: String, vararg args: Any?)
    fun <T> query(sql: String, vararg args: Any?, read: (Row) -> T): List<T>
    fun <T> transaction(block: () -> T): T

    /** SQLite `PRAGMA user_version`: the schema version of this file. */
    var userVersion: Int

    /** Writes a consistent copy of the whole database to [path] (`VACUUM INTO`). */
    fun snapshotTo(path: String) = exec("VACUUM INTO ?", path)
}

/** One result row; columns are read by index in SELECT order. */
interface Row {
    fun long(i: Int): Long
    fun longOrNull(i: Int): Long?
    fun double(i: Int): Double
    fun doubleOrNull(i: Int): Double?
    fun string(i: Int): String
    fun stringOrNull(i: Int): String?
    fun bytes(i: Int): ByteArray
    fun bytesOrNull(i: Int): ByteArray?
}

fun <T> Db.queryOne(sql: String, vararg args: Any?, read: (Row) -> T): T? = query(sql, *args, read = read).firstOrNull()
