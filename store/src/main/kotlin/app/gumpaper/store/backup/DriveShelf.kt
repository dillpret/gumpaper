package app.gumpaper.store.backup

/** The labels on GumPaper's files in Drive, and what is there now. */
internal object Labels {
    const val APP = "gumpaperApp"; const val KIND = "kind"
    const val FOLDER = "folder"; const val PICTURES = "pictures"; const val PICTURE = "picture"; const val ARCHIVE = "archive"; const val LIST = "list"
    const val POINT = "point"; const val SET = "set"; const val HASH = "sha256"; const val AT = "at"
    const val DEVICE = "device"; const val SCHEMA = "schema"; const val CONTENT = "content"; const val COUNT = "pictures"; const val ROOM = "room"
}

/** A complete restore point in Drive (BACKUP-02), as listed without downloading anything. */
class RestorePoint internal constructor(
    val point: String, val set: String, val createdAt: Long, val device: String, val schema: Int, val content: String,
    /** How many pictures it holds, and what it all comes to. */
    val pictures: Int, val bytes: Long,
    internal val list: Drive.Item, internal val archive: Drive.Item,
)

/**
 * One look at everything [app] keeps in Drive. The everyday app and the preview app have folders
 * of their own and never see each other's backups. Always read afresh, never remembered: the
 * owner can move or delete anything in the visible folder at any time (BACKUP-07).
 */
internal class DriveShelf(private val drive: Drive, private val app: String) {
    private val all = drive.find(Labels.APP, app)
    private fun kind(k: String) = all.filter { it.props[Labels.KIND] == k }

    val lists = kind(Labels.LIST)
    val archives = kind(Labels.ARCHIVE)
    val pictures = kind(Labels.PICTURE)

    val points: List<RestorePoint> = lists.mapNotNull { l ->
        val id = l.props[Labels.POINT] ?: return@mapNotNull null
        val a = archives.firstOrNull { it.props[Labels.POINT] == id } ?: return@mapNotNull null
        RestorePoint(id, l.props[Labels.SET] ?: "", l.props[Labels.AT]?.toLongOrNull() ?: l.createdAt, l.props[Labels.DEVICE] ?: "", l.props[Labels.SCHEMA]?.toIntOrNull() ?: 0,
            l.props[Labels.CONTENT] ?: "", l.props[Labels.COUNT]?.toIntOrNull() ?: 0, l.props[Labels.ROOM]?.toLongOrNull() ?: a.bytes, l, a)
    }.distinctBy { it.point }.sortedByDescending { it.createdAt }

    /** The picture files that are whole, by content. */
    fun whole(): Map<String, Drive.Item> = pictures.filter { p -> p.props[Labels.HASH].let { h -> h != null && (p.sha256 == null || p.sha256 == h) } }
        .sortedBy { it.createdAt }.groupBy { it.props.getValue(Labels.HASH) }.mapValues { it.value.first() }

    private fun folder(kind: String, name: String, parent: String?): String =
        (kind(kind).minByOrNull { it.createdAt } ?: drive.createFolder(name, parent, mapOf(Labels.APP to app, Labels.KIND to kind))).id

    val home: String by lazy { folder(Labels.FOLDER, folderName(app), null) }
    val pictureFolder: String by lazy { folder(Labels.PICTURES, "pictures", home) }
}

/** The visible folder (BACKUP-07): "GumPaper", or "GumPaper-Preview" for the preview app. */
fun folderName(app: String): String = "GumPaper" + app.removePrefix("app.gumpaper").split('.').filter { it.isNotEmpty() }.joinToString("") { "-" + it.replaceFirstChar(Char::uppercase) }
