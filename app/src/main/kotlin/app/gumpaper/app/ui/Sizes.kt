package app.gumpaper.app.ui

/** "3.4 MB", as a person reads it. */
fun sizeInWords(bytes: Long): String = when {
    bytes < 1_000_000 -> "${(bytes + 999) / 1000} KB"
    bytes < 10_000_000 -> "%.1f MB".format(bytes / 1e6)
    bytes < 1_000_000_000 -> "${bytes / 1_000_000} MB"
    else -> "%.1f GB".format(bytes / 1e9)
}
