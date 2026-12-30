package app.gumpaper.app.settings

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import app.gumpaper.app.bible.Xrefs
import app.gumpaper.app.debug.DebugMode
import app.gumpaper.app.graph.BagStorage
import app.gumpaper.app.ui.Ui
import app.gumpaper.app.ui.WrapRow
import app.gumpaper.app.ui.sizeInWords

/**
 * The settings card (owner, 2026-12-18): app-wide choices that change how the whole screen is
 * laid out or coloured, named in words because they are rare and hard to guess from an icon
 * (light or dark chrome, writing hand, where margin clippings sit, crash logs, testing). Opened from one cog on the open bag and in the bag workshop, so
 * nothing this big can be flipped by an accidental tap.
 */
class SettingsCard(
    context: Context,
    theme: Ui.ThemeChoice,
    leftHanded: Boolean,
    private val onTheme: (Ui.ThemeChoice) -> Unit,
    private val onHand: (Boolean) -> Unit,
    private val onCrashLogs: () -> Unit,
    /** WU-20: makes a separate Bible full of test notes; null where there is no Bible to copy. */
    private val onTestBible: (() -> Unit)? = null,
    /** What the bag takes on the tablet (IMPORT-04), or null where no bag is open. */
    private val storage: BagStorage? = null,
    /** How backups stand, in a sentence, and the way to the backup card (BACKUP-05); null where neither can be reached. */
    backup: Pair<String, () -> Unit>? = null,
) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        val pad = Ui.dp(context, 18f).toInt()
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 18f); setColor(Ui.palette.card) }
        elevation = Ui.dp(context, 12f)
        addView(heading("Settings", 20f))
        section("Light or dark controls", "The colour of the buttons and cards around your pages. Pages, paper and ink never change.")
        choices(listOf("Follow the system" to Ui.ThemeChoice.SYSTEM, "Light" to Ui.ThemeChoice.LIGHT, "Dark" to Ui.ThemeChoice.DARK), theme) { onTheme(it) }
        section("Writing hand", "The magic margin sits on your writing side, and the bag and controls on the other side, clear of your hand.")
        choices(listOf("Right hand" to false, "Left hand" to true), leftHanded) { onHand(it) }
        section("Margin clippings", "Where each note's clipping of the verses sits: above your writing, so you can write across the whole margin, or beside it.")
        choices(listOf("Above my notes" to false, "Beside my notes" to true), Ui.clipBeside(context)) { Ui.setClipBeside(context, it) }
        backup?.let { (words, open) ->
            section("Backup", words)
            addView(Ui.pill(context, "Open backups") { open() }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(context, 6f).toInt() })
        }
        storage?.let { storageSection(it) }
        // XREF-09: the cross-reference provider and the snapshot bundled with this release.
        section("About", "GumPaper ${appVersion(context)}.\n" +
            "Cross references from OpenBible.info (CC BY), snapshot of ${Xrefs.SNAPSHOT_LABEL}, bundled with the app: " +
            "looking one up never uses the internet. Verse text always comes from your own Bible.")
        // UX-17: what is only for finding faults sits together, below everything used day to day.
        fun tool(label: String, act: () -> Unit) = Ui.pill(context, label) { act() }.also { addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(context, 6f).toInt() }) }
        section("Debug mode", DebugCard.WORDS)
        lateinit var debug: TextView; lateinit var withPen: TextView
        fun labels() { debug.text = if (DebugMode.on) "Stop debug mode" else "Start debug mode"; withPen.visibility = if (DebugMode.on) GONE else VISIBLE }
        debug = tool("Start debug mode") { if (DebugMode.on) DebugCard.stop(context) else DebugMode.start(context); labels() }
        withPen = tool("Start and record the pen") { DebugMode.start(context, pen = true); labels() }
        labels()
        section("Crash logs and testing", "If GumPaper ever closes unexpectedly, it writes a log here that you can read or share." +
            (if (onTestBible == null) "" else " The test copy is a separate copy of the open Bible full of made-up notes and marks, to test speed with years of use. Your own Bibles are not changed.") +
            if (WipeData.offered) " Wiping all data empties the app, to try the first launch again." else "")
        tool("Open crash logs") { onCrashLogs() }
        onTestBible?.let { make -> tool("Make a test copy with heavy data") { make() } }
        if (WipeData.offered) tool("Wipe all data") { WipeData.confirm(context) }
    }

    /**
     * IMPORT-04, IMPORT-05: what this bag takes, how much of it is pictures, and a button that
     * frees pictures nothing uses, after saying what goes and asking once.
     */
    private fun storageSection(storage: BagStorage) {
        fun words(b: Long) = sizeInWords(b)
        fun pictures(n: Int) = if (n == 1) "1 picture" else "$n pictures"
        val use = storage.read()
        fun about(u: BagStorage.Use) = "This bag takes about ${words(u.totalBytes)} on the tablet. " +
            if (u.pictures == 0) "There are no pictures in it yet." else "${words(u.pictureBytes)} of that is ${pictures(u.pictures)}."
        val text = section("Storage", about(use))
        if (use.unused == 0) return
        text.minLines = 3
        val row = WrapRow(context)
        fun pill(label: String, act: () -> Unit) = row.addView(Ui.pill(context, label) { act() })
        fun offer() {
            row.removeAllViews()
            text.text = about(use) + " Nothing uses ${pictures(use.unused)} (${words(use.unusedBytes)}) any more."
            pill("Free up ${words(use.unusedBytes)}") {
                row.removeAllViews()
                text.text = "Delete ${pictures(use.unused)} that no page, sticker, undo step or wastebasket uses? Your pages stay exactly as they are, but the pictures cannot be brought back."
                pill("Delete them") {
                    row.removeAllViews()
                    val n = storage.free()
                    text.text = (if (n == null) "Nothing was freed. Try again. " else "Freed ${pictures(n)}. ") + about(storage.read())
                }
                pill("Keep them") { offer() }
            }
        }
        offer()
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(context, 6f).toInt() })
    }

    private fun appVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    } catch (e: Exception) { "" }

    private fun heading(text: String, size: Float) = TextView(context).apply {
        typeface = Ui.font(context); this.text = text; textSize = size; setTextColor(Ui.INK)
    }

    private fun section(title: String, explain: String): TextView {
        val gap = Ui.dp(context, 16f).toInt()
        addView(heading(title, 16f), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
        val body = TextView(context).apply {
            typeface = Ui.font(context); text = explain; textSize = 13f; setTextColor(Ui.INK); alpha = 0.72f
        }
        addView(body, LayoutParams(Ui.dp(context, 400f).toInt(), LayoutParams.WRAP_CONTENT))
        return body
    }

    private fun <T> choices(options: List<Pair<String, T>>, current: T, pick: (T) -> Unit) {
        val row = WrapRow(context)
        val pills = ArrayList<TextView>()
        for ((label, value) in options) {
            val p = Ui.pill(context, label) {}
            p.setOnClickListener { pills.forEach { Ui.selected(it, it === p) }; if (value != current) pick(value) }
            Ui.selected(p, value == current)
            pills += p
            row.addView(p)
        }
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(context, 6f).toInt() })
    }

    companion object {
        /**
         * Opens [card] next to [anchor], below it when it fits and above it otherwise, and never
         * past the screen's edges: the bag's cog sits in the bottom corner (owner, 2026-12-21, the
         * card opened off the page). A card taller than the room scrolls.
         */
        fun show(anchor: View, card: SettingsCard): PopupWindow {
            val ctx = anchor.context
            val gap = Ui.dp(ctx, 8f).toInt()
            val margin = Ui.dp(ctx, 12f).toInt()
            val root = anchor.rootView
            val screen = Rect().also { root.getWindowVisibleDisplayFrame(it) }
            val insets = root.rootWindowInsets
            @Suppress("DEPRECATION") val top = maxOf(screen.top, insets?.systemWindowInsetTop ?: 0) + margin
            @Suppress("DEPRECATION") val bottom = minOf(screen.bottom, root.height - (insets?.systemWindowInsetBottom ?: 0)) - margin
            val at = IntArray(2).also { anchor.getLocationInWindow(it) }
            val width = minOf(Ui.dp(ctx, 440f).toInt(), screen.width() - margin * 2)
            card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val w = card.measuredWidth
            val below = bottom - (at[1] + anchor.height + gap)
            val above = at[1] - gap - top
            val h = minOf(card.measuredHeight, bottom - top)
            val y = when {
                card.measuredHeight <= below -> at[1] + anchor.height + gap
                card.measuredHeight <= above -> at[1] - gap - card.measuredHeight
                else -> (bottom - h).coerceAtLeast(top)
            }
            // Right edges line up with the anchor's, kept on screen.
            val x = (at[0] + anchor.width - w).coerceIn(screen.left + margin, maxOf(screen.left + margin, screen.right - margin - w))
            val scroll = ScrollView(ctx).apply { addView(card); isVerticalScrollBarEnabled = false }
            return PopupWindow(scroll, w, h, true).apply {
                elevation = Ui.dp(ctx, 50f)
                showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
            }
        }
    }
}
