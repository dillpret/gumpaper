package app.gumpaper.app.study

/** One job of the [StudyScreen], with its own state. What every part works on is at hand under its own name. */
internal abstract class StudyPart(protected val study: StudyScreen) {
    protected val context get() = study.context
    protected val graph get() = study.graph
    protected val bible get() = study.bible
    protected val doc get() = study.doc
    protected val page get() = study.page
    protected val margin get() = study.margin
    protected val input get() = study.input
    protected val clipArt get() = study.clipArt
    /** The bag's contents, and changes to them. */
    protected val bagTools get() = study.bagTools
    protected val satchel get() = study.satchel
    /** The extra notebook open over the Bible, or null. */
    protected val notebook get() = study.notebook
}
