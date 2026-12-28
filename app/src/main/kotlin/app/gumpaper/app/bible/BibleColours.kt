package app.gumpaper.app.bible

import app.gumpaper.ink.text.TextColours
import app.gumpaper.text.layout.BibleBinding

/** The ink colours of a Bible's printed text. */
fun BibleBinding.textColours() = TextColours(bodyArgb, verseNumberArgb, headingArgb, christArgb, chapterNumberArgb)
