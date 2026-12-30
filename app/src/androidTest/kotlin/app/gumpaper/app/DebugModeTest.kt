package app.gumpaper.app

// Spec: ENG-17, AC-60, EXPORT-02, PRIV-01

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import app.gumpaper.app.debug.DebugMode
import app.gumpaper.app.debug.DebugSession
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.core.debug.Watch
import java.io.File
import java.io.FileOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Debug mode from start to the log in Downloads: what it catches, that it goes on after a restart, and that it is off otherwise. */
@RunWith(AndroidJUnit4::class)
class DebugModeTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val tablet = inst.targetContext.applicationContext
    private val logs = File(tablet.filesDir, "debug-log")

    @After fun end() {
        inst.runOnMainSync { DebugMode.stop(tablet) { r -> r.uri?.let { tablet.contentResolver.delete(it, null, null) } } }
        waitFor("the log to end") { logs.listFiles().orEmpty().none { it.name.endsWith(".open") } }
        logs.deleteRecursively()
    }

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 40_000
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; inst.waitForIdleSync(); Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }

    private fun badge(v: View?): View? = when {
        v?.contentDescription?.startsWith("Debug mode is on") == true -> v
        v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { badge(v.getChildAt(it)) }
        else -> null
    }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(500)
        val bmp = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun touch(a: MainActivity, action: Int, from: Long, x: Float, tool: Int = MotionEvent.TOOL_TYPE_FINGER) {
        val p = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val c = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; y = a.window.decorView.height * 0.6f; pressure = 0.5f; size = 0.01f })
        val e = MotionEvent.obtain(from, SystemClock.uptimeMillis(), action, 1, p, c, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        a.dispatchTouchEvent(e); e.recycle()
    }

    /** What the UI thread is kept busy with, to be found by its name in the log. */
    private fun dawdle(ms: Long) { val to = System.nanoTime() + ms * 1_000_000; while (System.nanoTime() < to) Math.sin(to.toDouble()) }

    private fun text() = logs.listFiles().orEmpty().single().readText()

    @Test fun aLogIsWrittenFromStartToStop() {
        AppGraph.get(tablet).let { g -> if (BibleSetup.firstBible(g) == null) g.onSaveThread { BibleSetup.importAndBind(g, SamplePackage.files) { _, _ -> } } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("the study screen") { on(s) { a -> a.study != null && a.study!!.page.pxPerMm > 0f } }
            assertFalse(on(s) { DebugMode.on }); assertNull("off, nothing is noted", Watch.notes); assertNull(on(s) { a -> badge(a.window.decorView) })
            on(s) { a -> DebugMode.start(a) }
            assertNotNull(on(s) { a -> badge(a.window.decorView) })
            waitFor("the log to begin") { "One note costs" in text() }
            shot("debug-1-badge")
            on(s) { a ->
                val t = SystemClock.uptimeMillis(); val w = a.window.decorView.width
                touch(a, MotionEvent.ACTION_DOWN, t, w * 0.3f); touch(a, MotionEvent.ACTION_MOVE, t, w * 0.32f); touch(a, MotionEvent.ACTION_UP, t, w * 0.34f)
            }
            on(s) { dawdle(400) }
            on(s) { DebugMode.mark() }
            waitFor("the mark") { "MARKED BY THE OWNER" in text() }
            waitFor("the stall") { "dawdle" in text() }
            on(s) { a -> a.study!!.bag.openWorkshop() }
            waitFor("the workshop") { "opened" in text() || "WorkshopView" in text() }
            var saved: DebugMode.Saved? = null
            on(s) { a -> DebugMode.stop(a) { saved = it } }
            assertNull("nothing is noted any more", Watch.notes); assertNull(on(s) { a -> badge(a.window.decorView) })
            waitFor("the log in Downloads") { saved != null }
            assertTrue(saved!!.name, Regex("""gumpaper-log-\d{4}-\d\d-\d\d-\d{6}\.txt""").matches(saved!!.name))
            val log = tablet.contentResolver.openInputStream(saved!!.uri!!)!!.use { it.readBytes().decodeToString() }
            tablet.contentResolver.delete(saved!!.uri!!, null, null)
            assertEquals("the app keeps no copy", 0, logs.listFiles().orEmpty().size)
            for (l in listOf("GumPaper ", "The bag: ", "touch: finger", "reports 3", "STUCK", "SUMS ", "frames ", "SUMMARY", "Where the UI thread was")) assertTrue("no '$l' in\n$log", l in log)
            val cost = Regex("One note costs (\\d+) ns").find(log)!!.groupValues[1].toInt()
            assertTrue("a note costs $cost ns", cost < 50_000)
        }
    }

    /** The pen is recorded only when that was asked for, also after a restart. */
    @Test fun thePenIsRecordedOnlyWhenAsked() {
        AppGraph.get(tablet).let { g -> if (BibleSetup.firstBible(g) == null) g.onSaveThread { BibleSetup.importAndBind(g, SamplePackage.files) { _, _ -> } } }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            waitFor("the study screen") { on(s) { a -> a.study != null && a.study!!.page.pxPerMm > 0f } }
            fun stroke() = on(s) { a ->
                val t = SystemClock.uptimeMillis(); val pen = MotionEvent.TOOL_TYPE_STYLUS
                touch(a, MotionEvent.ACTION_DOWN, t, 700f, pen); touch(a, MotionEvent.ACTION_MOVE, t, 712.5f, pen); touch(a, MotionEvent.ACTION_CANCEL, t, 720f, pen)
            }
            on(s) { a -> DebugMode.start(a) }; stroke()
            waitFor("the stroke") { "touch: pen" in text() }
            assertFalse("not unless asked", "\nPEN " in text())
            end()
            on(s) { a -> DebugMode.start(a, pen = true) }; stroke()
            waitFor("the pen") { Regex("PEN \\d+ taken-away 720").containsMatchIn(text()) }
            // Only the pen's own lines: on a slow machine a SLOW line can come between two of them.
            val pen = text().lines().filter { it.startsWith("PEN ") }.joinToString("\n")
            assertTrue(text(), Regex("PEN \\d+ lands 700\\.00 .*\nPEN \\d+ moves 712\\.50 ").containsMatchIn(pen))
            assertTrue(DebugSession.recordsPen(logs.listFiles().orEmpty().single()))
        }
    }

    @Test fun startedAgainAtOnceItIsNotEndedWithTheOldLog() {
        inst.runOnMainSync { DebugMode.start(tablet) }
        val first = logs.listFiles().orEmpty().single().name
        var old: DebugMode.Saved? = null
        inst.runOnMainSync { DebugMode.stop(tablet) { old = it }; assertNull(Watch.notes); DebugMode.start(tablet) }
        waitFor("the first log to end") { old != null }
        old?.uri?.let { tablet.contentResolver.delete(it, null, null) }
        assertEquals(first.removeSuffix(".open"), old?.name)
        assertTrue(DebugMode.on); assertNotNull("the new one still notes", Watch.notes)
        assertEquals(1, logs.listFiles().orEmpty().count { it.name.endsWith(".open") && it.name != first })
    }

    @Test fun itGoesOnAfterTheAppWasClosed() {
        // As a crash or a restart leaves it: a log not yet ended.
        logs.mkdirs(); File(logs, "gumpaper-log-2026-01-01-000000.txt.open").writeText("before\n")
        inst.runOnMainSync { DebugMode.carryOn(tablet) }
        assertTrue(DebugMode.on)
        waitFor("the log to go on") { "started again" in text() }
        DebugMode.crashed(IllegalStateException("a made-up crash"))
        val log = text()
        assertTrue(log, log.startsWith("before\n")); assertTrue(log, "CRASH" in log && "a made-up crash" in log && "itGoesOnAfterTheAppWasClosed" in log)
    }
}
