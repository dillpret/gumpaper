package app.gumpaper.app.study

import android.view.View
import android.view.ViewGroup.LayoutParams
import android.widget.FrameLayout
import android.widget.Toast
import androidx.ink.authoring.InProgressStrokesView
import app.gumpaper.app.bag.BagArt
import app.gumpaper.app.bag.SatchelView
import app.gumpaper.app.bible.MarginView
import app.gumpaper.app.bible.StudyInput
import app.gumpaper.app.bible.StudyView
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookMode
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.edit.History
import app.gumpaper.core.model.Book
import app.gumpaper.core.notes.NoteFocus
import app.gumpaper.ink.TileRenderer
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.Document
import app.gumpaper.store.Edits
import app.gumpaper.store.Workshop
import app.gumpaper.text.layout.BibleBinding

/**
 * The open Bible and what lies ready around it: its paper, its margin, the pen's way in, the bag
 * and the notebook open over it. Every part of the study screen works on these. The table knows
 * none of the parts, so it is the only thing they all share.
 */
internal class StudyTable(
    /** Where the parts lay their cards. */
    val screen: FrameLayout,
    val graph: AppGraph,
    val bible: Book,
    /** What the bag's things are drawn with. */
    val art: BagArt,
    /** The bag's contents, and changes to them; study only reads its tools (BAG-10). */
    val bagTools: Workshop,
    val satchel: SatchelView,
) {
    val context get() = screen.context
    val history: History = Edits.loadHistory(graph.reader, bible.id, HISTORY_DEPTH, graph::noUndo)
    val doc = Document(graph.reader, graph.saves, history)
    val page = StudyView(context, graph.budget, graph.meshes, graph.reader, doc, graph.standIns)
    val ipv = InProgressStrokesView(context)
    val input = StudyInput(page, ipv, doc, bible.id)
    /** The magic margin (MARGIN-02). */
    val margin = MarginView(context, page, TileRenderer(graph.meshes), doc)
    /** Which note new marks join (Section 6, WU-12). */
    val notes = NoteFocus()
    val look = BibleShelf.binding(graph.reader, bible.id) ?: BibleBinding()
    /** CTRL-01, CTRL-02: handedness, read once (changing it recreates the screen). */
    val leftHanded = Ui.leftHanded(context)
    /** How placed scripture clippings look (XREF-05). */
    val clipArt = graph.clipArt()

    /** The extra notebook open full screen over the Bible (NOTE-02), or null while reading the Bible. */
    var notebook: NotebookMode? = null
    /** Something waits in the hand for a tap to be laid down. */
    val placing: Boolean get() = (notebook?.input?.placing ?: input.placing) != null

    /** What Undo or Redo would do has changed. */
    var onSteps: () -> Unit = {}

    /** Lays [v] over the whole screen, [dp] up: a card with its shade, or a screen of its own. */
    fun layOver(v: View, dp: Float) {
        v.elevation = Ui.dp(context, dp)
        screen.addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun say(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    private companion object {
        const val HISTORY_DEPTH = 500
    }
}
