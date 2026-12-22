package app.gumpaper.text.paste

/**
 * Turns what the clipboard (or another app's Share) carries into [TypedText] (PASTE-01, PASTE-04).
 * HTML is used when there is any, else the plain text, read as Markdown where it plainly is.
 */
object PasteReader {
    /** Longer clipboards are cut here before reading; [MAX_CHARS] of text is what a clipping holds. */
    private const val MAX_INPUT = 4_000_000

    /**
     * The most characters one text clipping holds, about 20,000 words (PASTE-04 [Gate]): typeset
     * in well under a second, and a scrap several metres long. The preview says when it cuts.
     */
    const val MAX_CHARS = 120_000

    fun read(html: String?, plain: String?): TypedText {
        val rich = html?.takeIf { it.isNotBlank() }?.let { HtmlReader.read(it.take(MAX_INPUT)) }?.takeIf { !it.isEmpty }
        val text = plain?.takeIf { it.isNotBlank() }?.take(MAX_INPUT)
        // Editors and chat apps wrap Markdown in HTML that styles nothing: the marks say more.
        if (rich != null && (rich.styled || text == null || !PlainReader.looksMarkdown(text))) return rich
        return text?.let(PlainReader::read) ?: rich ?: TypedText(emptyList())
    }
}
