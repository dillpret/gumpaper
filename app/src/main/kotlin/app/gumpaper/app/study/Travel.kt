package app.gumpaper.app.study

import app.gumpaper.core.model.Book
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.nav.NavLocation
import app.gumpaper.core.xref.Verse
import app.gumpaper.store.KeepsakeUses

/** Going to another book: what any part may ask for, without knowing all that has to be put away first. */
internal interface Travel {
    /** The place being left joins the history (NAV-04); a [link] is come back over in one press (NAV-11). */
    fun recordHop(link: Boolean = false)
    /** Opens [book] full screen over the Bible (NOTE-02). */
    fun openNotebook(book: Book, record: Boolean = true)
    /** Back to the Bible from a notebook. */
    fun closeNotebook()
    /** Opens another Bible of the bag in place of this one, where it was left. */
    fun openBible(book: Book)
    /** Opens the workshop for changing the bound [book] (CREATE-12), and comes back here after it. */
    fun changeBook(book: Book)
    /** Shows everything anew, where it is now: undoing went back past a change to the book itself. */
    fun openAgain()
    /** As [openBible], and then goes to a place in it on its own study screen (NAV-04, TAG-11). */
    fun openBible(book: Book, then: (Arrivals) -> Unit)
}

/** Where another Bible's study screen can be asked to go once it is open. */
internal interface Arrivals {
    fun atPlace(to: NavLocation)
    fun atPassage(c: ScriptureClip)
    fun atVerses(first: Verse, last: Verse)
    fun atUse(r: KeepsakeUses.Result)
}

/** What waits in the hand to be laid down, for the parts that must put it away first. */
internal interface Held {
    /** The passage picked but not yet laid down, or null. */
    val passage: HeldPassage?
    /** Before something else is picked up: lays down or puts away what is in the hand. */
    fun settle()
    /** Drops whatever is in the hand. False when it was empty. */
    fun cancel(): Boolean
}
