package app.gumpaper.app.study


/**
 * One job of the study screen, with its own state. It works on the [table], and is given by name
 * whatever else it uses: parts made before it directly, and what is left to parts made after it
 * through a small interface of its own. So no two parts lean on each other.
 */
internal abstract class StudyPart(protected val table: StudyTable) {
    protected val context get() = table.context
    protected val screen get() = table.screen
    protected val graph get() = table.graph
    protected val bible get() = table.bible
    protected val doc get() = table.doc
    protected val page get() = table.page
    protected val margin get() = table.margin
    protected val input get() = table.input
    protected val notes get() = table.notes
    protected val clipArt get() = table.clipArt
    protected val bagTools get() = table.bagTools
    protected val satchel get() = table.satchel
    protected val leftHanded get() = table.leftHanded
    /** The extra notebook open over the Bible, or null. */
    protected val notebook get() = table.notebook

    /** Something was done that Undo can take back. */
    protected fun refreshUndo() = table.onSteps()
}
