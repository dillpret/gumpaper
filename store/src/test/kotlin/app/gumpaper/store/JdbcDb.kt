package app.gumpaper.store

import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet

/** sqlite-jdbc implementation of [Db] for JVM tests. */
class JdbcDb(path: String) : Db {
    private val c: Connection = DriverManager.getConnection("jdbc:sqlite:$path")
    private var depth = 0

    private fun prepare(sql: String, args: Array<out Any?>): PreparedStatement =
        c.prepareStatement(sql).apply {
            args.forEachIndexed { i, a ->
                when (a) {
                    null -> setObject(i + 1, null)
                    is Int -> setInt(i + 1, a)
                    is Long -> setLong(i + 1, a)
                    is Double -> setDouble(i + 1, a)
                    is Float -> setDouble(i + 1, a.toDouble())
                    is String -> setString(i + 1, a)
                    is ByteArray -> setBytes(i + 1, a)
                    is Boolean -> setInt(i + 1, if (a) 1 else 0)
                    else -> error("unsupported argument ${a::class}")
                }
            }
        }

    override fun exec(sql: String, vararg args: Any?) {
        prepare(sql, args).use { it.execute() }
    }

    override fun <T> query(sql: String, vararg args: Any?, read: (Row) -> T): List<T> =
        prepare(sql, args).use { st ->
            st.executeQuery().use { rs ->
                val row = JdbcRow(rs)
                buildList { while (rs.next()) add(read(row)) }
            }
        }

    override fun <T> transaction(block: () -> T): T {
        if (depth++ == 0) c.autoCommit = false
        try {
            val r = block()
            if (depth == 1) c.commit()
            return r
        } catch (t: Throwable) {
            if (depth == 1) runCatching { c.rollback() }.onFailure(t::addSuppressed) // as AndroidDb
            throw t
        } finally {
            // It commits, which fails where SQLite itself has rolled back already.
            if (--depth == 0) runCatching { c.autoCommit = true }
        }
    }

    override var userVersion: Int
        get() = query("PRAGMA user_version") { it.long(0).toInt() }.single()
        set(v) { exec("PRAGMA user_version = $v") }

    override fun close() = c.close()

    private class JdbcRow(private val rs: ResultSet) : Row {
        override fun long(i: Int) = rs.getLong(i + 1)
        override fun longOrNull(i: Int) = rs.getLong(i + 1).takeUnless { rs.wasNull() }
        override fun double(i: Int) = rs.getDouble(i + 1)
        override fun doubleOrNull(i: Int) = rs.getDouble(i + 1).takeUnless { rs.wasNull() }
        override fun string(i: Int): String = rs.getString(i + 1)
        override fun stringOrNull(i: Int): String? = rs.getString(i + 1)
        override fun bytes(i: Int): ByteArray = rs.getBytes(i + 1)
        override fun bytesOrNull(i: Int): ByteArray? = rs.getBytes(i + 1)
    }
}
