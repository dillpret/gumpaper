package app.gumpaper.app.study

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.PopupWindow
import app.gumpaper.app.bag.BookCover
import app.gumpaper.app.bag.CoverFlap
import app.gumpaper.app.bag.OpenBagView
import app.gumpaper.app.bag.WorkshopView
import app.gumpaper.app.bible.StudyInput
import app.gumpaper.app.settings.CrashLogView
import app.gumpaper.app.settings.SettingsCard
import app.gumpaper.app.ui.IconDrawable
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.bag.BagContents
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BookKind
import app.gumpaper.core.nav.back
import app.gumpaper.store.BibleShelf
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.Settings
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.NotebookBinding

/**
 * The open bag, its settings and the bag workshop, over the study screen (BAG-01, BAG-15).
 */
internal class BagOverStudy(study: StudyScreen) : StudyPart(study) {
    var openBagView: OpenBagView? = null
        private set
    private var bagDivider: Id? = null
    var workshop: WorkshopView? = null
        private set

    /** Opens the bag workshop over study; study keeps its place, focus and tool. */
    fun openWorkshop(): WorkshopView = workshop ?: WorkshopView(
        context, bagTools, study.art, { backToBag() },
        onNewBible = { closeWorkshop(); study.onNewBible?.invoke() },
        onNewNotebook = { closeWorkshop(); study.onNewNotebook?.invoke() },
        desk = study.desk,
        onSettings = { anchor -> workshop?.let { w -> settingsCard(anchor, w.testBible()?.let { b -> { w.confirmTestBible(b) } }) { w.settings } } ?: error("no workshop") },
        markSettings = graph.backups::markIfNeeded,
        leftHanded = study.leftHanded,
        satchelLook = { satchel.look },
        onSatchelLook = { l -> satchel.look = l; graph.saveMeta(Settings.satchel(bible.bag), l.encode()) },
        pictures = study.pictures.pictureDesk,
        onCollection = { study.collections.openCollection(it) }, prints = { study.collections.prints[it] ?: 0 }, onHelp = { study.openGuide("workshop") },
        eraser = study.hand.eraserSize, fingersWrite = { !graph.stylusHint.stylusUsed },
    ).also { w ->
        workshop = w
        study.collections.countPrints()
        // Above every study control (they are elevated too).
        study.layOver(w, 40f)
        w.requestApplyInsets()
    }

    /** CREATE-11: shows [book], just bound and open here, closed and ready to write on; leaving that leads back to it. */
    fun finishCover(book: Book) {
        val cover = (study.desk.covers() + study.desk.notebooks()).firstOrNull { it.book.id == book.id } ?: return
        openWorkshop().finishBook(cover) { closeWorkshop() }
    }

    fun closeWorkshop() {
        val w = workshop ?: return
        w.release(); study.removeView(w); workshop = null
        // The settings card may have moved margin clippings above or beside the writing.
        if (Ui.clipBeside(context) == study.marginNotes.stacked) study.marginNotes.refreshMargin()
        study.hand.loadTools(); if (input.tool == StudyInput.Tool.PEN) study.hand.inkAgain()
    }

    /** Back inside the workshop: the bench first, then back to the open bag. */
    fun backInWorkshop(): Boolean {
        val w = workshop ?: return false
        if (!w.back()) backToBag()
        return true
    }

    /**
     * Done in the workshop: back to the open bag it was reached from, on the divider the
     * workshop was showing (owner, 2026-12-20: not jarringly back to the page).
     */
    fun backToBag() {
        val d = workshop?.divider
        closeWorkshop()
        if (d != null) { bagDivider = d; graph.saveMeta(Settings.openDivider(bible.bag), d.toString()) }
        openBag(animate = false)
    }

    /**
     * Opens the bag over the page where it was last left (BAG-01, BAG-05). Focus is kept. It
     * opens out of the satchel at the top edge, the cover flap swinging up, unless [animate] is
     * off (coming back from the workshop, where the bag was already open).
     */
    fun openBag(animate: Boolean = true): OpenBagView = openBagView ?: run {
        val c = bagTools.contents
        if (bagDivider == null) bagDivider = graph.reader.meta(Settings.openDivider(bible.bag))?.let { k -> c.liveDividers.firstOrNull { it.id.toString() == k }?.id }
        if (c.liveDividers.none { it.id == bagDivider }) bagDivider = c.liveDividers.getOrNull(2)?.id ?: c.liveDividers.firstOrNull()?.id
        val openKey = Settings.openContainer(bible.bag)
        val open = graph.reader.meta(openKey)?.let { k -> c.containers.firstOrNull { it.container.id.toString() == k && it.place.divider == bagDivider }?.container?.id }
        OpenBagView(context, { bagTools.contents }, study.art, bagDivider, open,
            bibles = { bookCovers() },
            onBible = { b ->
                closeBag()
                // Switching books through the bag is a history hop (NAV-04).
                if (b.kind == BookKind.NOTEBOOK) study.openNotebook(b)
                else if (notebook != null && b.id == bible.id) { study.recordHop(); study.closeNotebook() }
                else if (b.id != bible.id) { study.inHand.settleHeld(); study.recordHop(); study.onOpenBible?.invoke(b) }
            },
            onPick = { study.hand.pickFromBag(it) },
            onDivider = { d -> bagDivider = d; graph.saveMeta(Settings.openDivider(bible.bag), d.toString()) },
            onContainer = { id -> graph.saveMeta(openKey, id?.toString() ?: "") },
            onWorkshop = { closeBag(); openWorkshop() },
            onDismiss = { closeBag() },
            // The bag opens out of the satchel: its flap is the same flap, quick slots and all.
            from = if (!animate || satchel.width == 0) null else OpenBagView.SatchelOrigin(
                if (study.leftHanded) satchel.right - satchel.flapLeft - CoverFlap.W * satchel.k else satchel.left + satchel.flapLeft,
                satchel.top + satchel.flapBottom, satchel.k),
            look = satchel.look,
            chosen = satchel.chosen, out = satchel.out,
            activeLeft = study.leftHanded,
            onCollection = { study.collections.openCollection(it) }, prints = { study.collections.prints[it] ?: 0 },
        ).also { v ->
            study.collections.countPrints()
            openBagView = v
            study.layOver(v, 30f)
            addBagChrome()
            satchel.visibility = View.INVISIBLE
        }
    }

    private var bagChrome: LinearLayout? = null
    var bagSettings: PopupWindow? = null
        private set

    /**
     * Two plain controls on the open bag (owner, 2026-12-19): "Edit bag" opens the bag workshop
     * (BAG-15; the stitched tag alone wasn't obvious) and the cog opens the settings card. Neither
     * creates anything, so the study bag stays safe to tap (BAG-13).
     */
    private fun addBagChrome() {
        val gap = Ui.dp(context, 10f).toInt()
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; elevation = Ui.dp(context, 32f) }
        lateinit var cog: View
        row.addView(Ui.iconTextPill(context, IconDrawable.Icon.EDIT, "Edit bag") { closeBag(); openWorkshop() }.apply { contentDescription = "Edit bag" })
        cog = Ui.iconPill(context, IconDrawable.Icon.SETTINGS, "Settings") { openBagSettings(cog) }
        graph.backups.markIfNeeded(cog)
        row.addView(cog, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        bagChrome = row
        // In the bottom corner: the top corner is where the tool in hand stands beside the bag.
        val bottom = study.rootWindowInsets?.let { @Suppress("DEPRECATION") it.systemWindowInsetBottom } ?: 0
        study.addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply { bottomMargin = bottom + gap * 2; rightMargin = gap * 2; marginEnd = gap * 2 })
    }

    fun openBagSettings(anchor: View = bagChrome ?: study) {
        bagSettings?.dismiss()
        bagSettings = settingsCard(anchor, { closeBag(); openWorkshop().confirmTestBible(bible) }) { bagSettings }
        // Margin clippings above or beside: picked up when the card closes.
        bagSettings?.setOnDismissListener { if (Ui.clipBeside(context) == study.marginNotes.stacked) study.marginNotes.refreshMargin() }
    }

    /** The settings card beside [anchor]; it is [shown] once it is open, and goes before anything on it is done. */
    private fun settingsCard(anchor: View, onTestBible: (() -> Unit)?, shown: () -> PopupWindow?): PopupWindow = SettingsCard.show(anchor,
        SettingsCard(context, Ui.themeChoice(context), study.leftHanded,
            onTheme = { c -> shown()?.dismiss(); Ui.setThemeChoice(context, c); (context as? Activity)?.recreate() },
            onHand = { left -> shown()?.dismiss(); Ui.setLeftHanded(context, left); (context as? Activity)?.recreate() },
            onCrashLogs = { shown()?.dismiss(); CrashLogView.open(context) },
            onTestBible = onTestBible?.let { make -> { shown()?.dismiss(); make() } }, storage = study.pictures.bagStorage,
            backup = graph.backups.sentence() to { shown()?.dismiss(); study.onBackups?.invoke(); Unit }))

    /** Bible [b] with its cover's looks, for the book divider (BAG-02). */
    fun cover(b: Book, open: Boolean = b.id == bible.id): BookCover {
        val l = BibleShelf.binding(graph.reader, b.id) ?: BibleBinding()
        return BookCover(b, l.coverArgb, l.pageEdges, l.edgeArgb, open, graph.workshop(b.bag).contents)
    }

    fun notebookCover(b: Book): BookCover {
        val l = NotebookShelf.binding(graph.reader, b.id) ?: NotebookBinding()
        return BookCover(b, l.coverArgb or 0xFF000000.toInt(), l.pageEdges, l.edgeArgb, b.id == notebook?.book?.id, graph.workshop(b.bag).contents)
    }

    fun bibleCovers(): List<BookCover> = BibleShelf.bibles(graph.reader, bible.bag).map { cover(it, open = it.id == bible.id && notebook == null) }

    /** Every book in the bag: the Bibles, then the extra notebooks. */
    fun bookCovers(): List<BookCover> = bibleCovers() + NotebookShelf.notebooks(graph.reader, bible.bag).map(::notebookCover)

    /** The Bible bag's contents as the study screen sees them. */
    fun workshopContents(): BagContents = bagTools.contents

    fun closeBag(): Boolean {
        val v = openBagView ?: return false
        openBagView = null
        bagChrome?.let { study.removeView(it) }; bagChrome = null
        // It turns back into the satchel, which shows again once it has.
        v.close { study.removeView(v); if (openBagView == null) satchel.visibility = View.VISIBLE }
        return true
    }
}
