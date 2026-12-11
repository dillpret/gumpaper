package app.gumpaper.store

/** One forward-only schema step, from version [to] - 1 to [to] (ADR 0009). */
class Migration(val to: Int, val describe: String, val apply: (Db) -> Unit)

/** Thrown when the file was written by a newer GumPaper: it is refused, never opened (ENG-05). */
class NewerSchemaException(val found: Int, val supported: Int) :
    IllegalStateException("This GumPaper data was saved by a newer version of the app (schema $found; this app knows up to $supported). Update GumPaper to open it.")

/**
 * Brings a database up to the latest schema.
 *
 * - A fresh file (version 0) is created at the latest version in one transaction.
 * - An older file first gets a full safety snapshot (via [snapshotPath]), then each step runs in
 *   its own transaction, so a failure leaves the file at the last good version.
 * - A newer file is refused with [NewerSchemaException].
 */
class Migrator(private val migrations: List<Migration>) {
    val latest: Int = migrations.maxOfOrNull { it.to } ?: 0

    init {
        migrations.forEachIndexed { i, m -> require(m.to == i + 1) { "migrations must be numbered 1, 2, 3... with no gaps" } }
    }

    /** Returns the version the file was at before migrating. */
    fun migrate(db: Db, snapshotPath: (fromVersion: Int) -> String): Int {
        val from = db.userVersion
        if (from > latest) throw NewerSchemaException(from, latest)
        if (from == latest) return from
        if (from > 0) db.snapshotTo(snapshotPath(from))
        for (m in migrations.drop(from)) {
            db.transaction {
                m.apply(db)
                db.userVersion = m.to
            }
        }
        return from
    }
}
