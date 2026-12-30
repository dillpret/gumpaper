package app.gumpaper.app.data

import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteProgram
import android.util.Log
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.store.Db
import app.gumpaper.store.Row
import java.io.File

/**
 * [Db] over Android's framework SQLite. WAL mode with synchronous=NORMAL: a crash can lose the
 * last committed transactions but never corrupts the file (the trade measured in the proof,
 * SAVE-02 to SAVE-04).
 *
 * Left to itself, Android deletes a database it finds damaged. Here the file always stays: whatever
 * met the damage fails, and [onDamage] hears of it, on that thread.
 */
class AndroidDb(private val file: File, onDamage: () -> Unit = {}) : Db {
    private val db: SQLiteDatabase = SQLiteDatabase.openDatabase(
        file.path, null, SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,
        { Log.e("GumPaper", "${file.name} is damaged"); onDamage() },
    ).apply {
        try {
            rawQuery("PRAGMA synchronous = NORMAL", null).use { it.moveToFirst() }
            setForeignKeyConstraintsEnabled(true)
        } catch (e: Exception) { close(); throw e }
    }

    private fun bind(st: SQLiteProgram, args: Array<out Any?>) = args.forEachIndexed { i, a ->
        when (a) {
            null -> st.bindNull(i + 1)
            is Int -> st.bindLong(i + 1, a.toLong())
            is Long -> st.bindLong(i + 1, a)
            is Double -> st.bindDouble(i + 1, a)
            is Float -> st.bindDouble(i + 1, a.toDouble())
            is String -> st.bindString(i + 1, a)
            is ByteArray -> st.bindBlob(i + 1, a)
            is Boolean -> st.bindLong(i + 1, if (a) 1 else 0)
            else -> error("unsupported argument ${a::class}")
        }
    }

    override fun exec(sql: String, vararg args: Any?) {
        if (args.isEmpty()) db.execSQL(sql) else db.compileStatement(sql).use { bind(it, args); it.execute() }
    }

    override fun <T> query(sql: String, vararg args: Any?, read: (Row) -> T): List<T> = Watch.time(What.DB_READ, text = sql) {
        // rawQueryWithFactory binds through a statement so blobs and doubles keep their types.
        val cursor = db.rawQueryWithFactory({ _, driver, table, q ->
            bind(q, args)
            SQLiteCursor(driver, table, q)
        }, sql, null, "")
        cursor.use { c -> val row = CursorRow(c); buildList { while (c.moveToNext()) add(read(row)) } }
    }

    /**
     * On a full disk SQLite may roll back by itself, and rolling back once more then fails too. That
     * second failure must not stand in for the first: what is retried and what is given up goes by it.
     */
    override fun <T> transaction(block: () -> T): T {
        db.beginTransactionNonExclusive()
        val r = try {
            block().also { db.setTransactionSuccessful() }
        } catch (t: Throwable) {
            runCatching { db.endTransaction() }.onFailure(t::addSuppressed)
            throw t
        }
        db.endTransaction()
        return r
    }

    override var userVersion: Int
        get() = db.version
        set(v) { db.version = v }

    /** VACUUM INTO needs SQLite 3.27 (Android 11); checkpoint and copy works everywhere. */
    override fun snapshotTo(path: String) {
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        file.copyTo(File(path), overwrite = false)
    }

    override fun close() = db.close()

    private class CursorRow(private val c: Cursor) : Row {
        override fun long(i: Int) = c.getLong(i)
        override fun longOrNull(i: Int) = if (c.isNull(i)) null else c.getLong(i)
        override fun double(i: Int) = c.getDouble(i)
        override fun doubleOrNull(i: Int) = if (c.isNull(i)) null else c.getDouble(i)
        override fun string(i: Int): String = c.getString(i)
        override fun stringOrNull(i: Int): String? = if (c.isNull(i)) null else c.getString(i)
        override fun bytes(i: Int): ByteArray = c.getBlob(i)
        override fun bytesOrNull(i: Int): ByteArray? = if (c.isNull(i)) null else c.getBlob(i)
    }
}
