package app.gumpaper.store

import app.gumpaper.core.Id

/**
 * Every small thing kept in the meta table, by its key: this is the whole list. A key names its
 * unit when it has one, and no choice is kept in screen pixels, so a backup means the same on
 * another tablet (only the zoom of a place left off is, and any zoom will do). Settings of the tablet and not of the bag (light or dark, writing hand) are in
 * the app's own preferences instead.
 */
object Settings {
    // Where the owner left off.
    /** The id of the Bible last open in study. */
    const val LAST_BIBLE = "study.last.bible"
    /** "book code,mm from the top,px per mm,mm from the left" of [bible]. */
    fun position(bible: Id) = "study.position.$bible"
    /** The same for [notebook], with its page's number first. */
    fun notebookPlace(notebook: Id) = "notebook.place.$notebook"
    /** The notebook open over [bible], empty when none is. */
    fun openNotebook(bible: Id) = "study.notebook.$bible"
    fun lastNotebook(bible: Id) = "study.notebook.last.$bible"
    /** The bag's shared history of places (NAV-04). */
    fun history(bag: Id) = "study.nav.bag.$bag"
    fun openDivider(bag: Id) = "bag.open.divider.$bag"
    fun openContainer(bag: Id) = "bag.open.container.$bag"

    // Choices.
    fun defaultBible(bag: Id) = "bible.default.$bag"
    /** "the page's share of the width,whether the margin is closed" (MARGIN-02). */
    fun split(portrait: Boolean) = "study.split." + if (portrait) "portrait" else "landscape"
    /** 1 to 3. */
    const val HEADING_LEVEL = "study.heading.level"
    /** The eraser's radius (BAG-11), in dp. */
    const val ERASER_DP = "study.eraser.dp"
    /** The look the next paste starts from (PasteStyle). */
    fun pasteStyle(bag: Id) = "paste.style.$bag"
    /** The edge and frame new photos start with (OBJECT-28), as a look. */
    fun newPhotos(bag: Id) = "look.new.photos.$bag"
    /** The same for new clippings. */
    fun newClippings(bag: Id) = "look.new.clippings.$bag"
    /** SatchelLook. */
    fun satchel(bag: Id) = "bag.satchel.$bag"

    // What outlives something else.
    /** A disposed Bible's text source and binding, for the clippings cut from it (CLIP-11). */
    fun ghost(bible: Id) = "bible.ghost.$bible"
    /** The marks a deleted note was linked to, so that a restore can link them again. */
    fun noteLinks(note: Id) = "note.links.$note"

    /** Set once [what] was put in a new [bag] (BAG-18), so that it never comes back after being thrown away. */
    fun seeded(what: String, bag: Id) = "bag.$what.seeded.$bag"
}
