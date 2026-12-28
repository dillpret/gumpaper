package app.gumpaper.app.clip

import app.gumpaper.core.model.ScriptureClip

/** The verses of a scripture clipping, such as "Psalm 23:1-3", after [bookName]. */
fun ScriptureClip.reference(bookName: String): String =
    if (fromChapter == toChapter) "$bookName $fromChapter:$fromVerse" + (if (toVerse != fromVerse) "-$toVerse" else "")
    else "$bookName $fromChapter:$fromVerse\u2013$toChapter:$toVerse"
