package app.gumpaper.app

// Spec: CTRL-01, CTRL-02, SAFE-06, MARGIN-02, AC-05

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.ui.Ui
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The study screen's edges: the controls along the top never cover each other however wide the
 * margin is, and the collapsed margin's handle drags open although Android's Back swipe starts
 * at the same screen edge. Touches go through the system here, not straight to the views,
 * because only the system knows about the Back swipe.
 */
@RunWith(AndroidJUnit4::class)
class StudyTopEdgeTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: T? = null
        s.onActivity { r = f(it) }
        return r!!
    }

    private fun waitFor(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).use { it.readBytes().decodeToString().trim() }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(500)
        val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun find(root: View, description: String): View? {
        if (root.contentDescription == description && root.isShown) return root
        return (root as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it), description) } }
    }

    private fun rect(v: View): Rect { val at = IntArray(2).also(v::getLocationOnScreen); return Rect(at[0], at[1], at[0] + v.width, at[1] + v.height) }

    /** Pairs of top-edge controls that overlap, and controls hanging off the screen. */
    private fun clashes(a: MainActivity): List<String> {
        val study = a.study!!
        val shown = buildList {
            // (Not rect(): the left-handed satchel is drawn mirrored, which moves its reported corner.)
            add("satchel" to study.satchel.let { v -> val o = rect(study); Rect(v.left + o.left, v.top + o.top, v.right + o.left, v.bottom + o.top) })
            for (d in listOf("New note", "Paste", "Place a passage", "Add a picture", "Undo", "Redo", "Help guide", "Focused note")) find(study, d)?.let { add(d to rect(it)) }
            add("reference pills" to rect(study.topRow.nav))
        }
        val screen = rect(study)
        return shown.filter { !screen.contains(it.second) }.map { "${it.first} off screen at ${it.second}" } +
            shown.flatMapIndexed { i, (n, r) -> shown.drop(i + 1).filter { Rect.intersects(it.second, r) }.map { "$n $r under ${it.first} ${it.second}" } }
    }

    private fun ready(s: ActivityScenario<MainActivity>, left: Boolean) {
        waitFor("study screen") { on(s) { it.study != null && it.study!!.width > 0 } }
        if (on(s) { a -> a.study!!.table.leftHanded } != left) {
            on(s) { a -> Ui.setLeftHanded(a, left); a.recreate() }
            waitFor("the other hand") { on(s) { a -> a.study?.table?.leftHanded == left && a.study!!.width > 0 } }
        }
        on(s) { a -> a.study!!.closeNotebook() }
        inst.waitForIdleSync()
    }

    @Test fun topControlsNeverCoverEachOtherAndTheHandleDragsOpen() {
        val graph = AppGraph.get(inst.targetContext)
        if (BibleSetup.firstBible(graph) == null) graph.onSaveThread { BibleSetup.importAndBind(graph, SamplePackage.files) { _, _ -> } }
        val gestures = "com.android.internal.systemui.navbar.gestural"
        val buttons = "com.android.internal.systemui.navbar.threebutton"
        val wasGestures = shell("settings get secure navigation_mode") == "2"
        shell("cmd overlay enable-exclusive --category $gestures")
        waitFor("gesture navigation chosen") { shell("settings get secure navigation_mode") == "2" }
        Thread.sleep(2_000) // the system bars are rebuilt
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                for (left in listOf(true, false)) {
                    ready(s, left)
                    val hand = if (left) "left" else "right"
                    for (share in listOf(0.15, 0.35, 0.5, 2.0 / 3, 0.85)) {
                        on(s) { a -> a.study!!.marginPanel.setSplit(share, collapsed = false) }
                        inst.waitForIdleSync()
                        assertEquals("$hand-handed, margin share $share", emptyList<String>(), on(s, ::clashes))
                        if (share > 0.6 && share < 0.7) shot("20-top-edge-margin-open-$hand")
                        if (share > 0.8) shot("20-top-edge-margin-widest-$hand")
                    }

                    waitFor("gesture navigation") { on(s) { a -> a.window.decorView.rootWindowInsets.getInsets(WindowInsets.Type.systemGestures()).let { minOf(it.left, it.right) } > 0 } }
                    fun drag(): Boolean {
                        on(s) { a -> a.study!!.marginPanel.setSplit(0.5, collapsed = true) }
                        inst.waitForIdleSync(); Thread.sleep(700) // the system hears of the handle's place a little later
                        val r = on(s) { a -> rect(a.study!!) }
                        val from = if (left) r.left + 8 else r.right - 8
                        shell("input swipe $from ${r.centerY()} ${r.centerX()} ${r.centerY()} 500")
                        Thread.sleep(500)
                        return on(s) { a -> !a.study!!.marginPanel.collapsed }
                    }
                    // Without the handle's claim on the edge, the same drag is Android's: this is the
                    // bug, and it shows that the drag below really meets the Back swipe.
                    on(s) { a -> a.study!!.marginPanel.divider.reachable = false }
                    val unguarded = drag()
                    Log.i("GumPaperTest", "handle drag, $hand-handed, edge not claimed: opened=$unguarded")
                    on(s) { a -> a.study!!.marginPanel.divider.reachable = true }
                    assertTrue("the handle drags open, $hand-handed", drag())
                    assertEquals(0.5, on(s) { a -> a.study!!.margin.width / a.study!!.width.toDouble() }, 0.05)
                    assertTrue("the Back swipe takes an unclaimed edge drag, $hand-handed", !unguarded)
                    // Covered by the workshop, the edge belongs to Back again.
                    on(s) { a -> a.study!!.marginPanel.close(); a.study!!.bag.openWorkshop() }
                    assertTrue(on(s) { a -> a.study!!.marginPanel.divider.systemGestureExclusionRects.isEmpty() })
                    on(s) { a -> a.study!!.bag.closeWorkshop() }
                    assertEquals(1, on(s) { a -> a.study!!.marginPanel.divider.systemGestureExclusionRects.size })
                }
                on(s) { a -> a.study!!.marginPanel.setSplit(0.5, collapsed = true) }
            }
        } finally {
            if (!wasGestures) shell("cmd overlay enable-exclusive --category $buttons")
        }
    }
}
