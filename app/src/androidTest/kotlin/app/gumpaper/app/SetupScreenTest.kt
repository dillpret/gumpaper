package app.gumpaper.app

// Spec: TEXT-06, BACKUP-06

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.gumpaper.app.create.BibleSetup
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The first screen: it names no file, and what it asks for stays in view when a file is refused. */
@RunWith(AndroidJUnit4::class)
class SetupScreenTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun words(v: View): List<String> = when {
        !v.isShown -> emptyList()
        v is TextView -> listOf(v.text.toString())
        v is ViewGroup -> (0 until v.childCount).flatMap { words(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun <T> on(s: ActivityScenario<MainActivity>, f: (MainActivity) -> T): T {
        var r: T? = null
        s.onActivity { r = f(it) }
        return r!!
    }

    private fun shot(name: String) {
        inst.waitForIdleSync(); Thread.sleep(500)
        val bmp = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(inst.targetContext.getExternalFilesDir(null), "screenshots").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test fun refusingAFileKeepsTheAskInView() {
        val notABible = File(inst.targetContext.cacheDir, "holiday-list.zip").apply { writeText("sunscreen, hat, book") }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                on(s) { it.showSetup(null) }
                inst.waitForIdleSync()
                val first = on(s) { words(it.window.decorView) }
                assertTrue("$first", BibleSetup.WELCOME in first)
                assertTrue("a backup can be restored instead: $first", "Restore a backup" in first)
                assertFalse("no file is named: $first", first.any { "esv" in it.lowercase() || ".zip" in it })
                shot("setup-first")

                on(s) { it.importBible(Uri.fromFile(notABible)) }
                val end = SystemClock.uptimeMillis() + 20_000
                while (SystemClock.uptimeMillis() < end && !on(s) { a -> "not a Bible text file" in a.setupNotice!!.text }) Thread.sleep(50)
                inst.waitForIdleSync()
                val after = on(s) { words(it.window.decorView) }
                assertTrue("refused in plain words: $after", after.any { "not a Bible text file" in it })
                assertTrue("the ask is still there: $after", BibleSetup.WELCOME in after)
                assertFalse("no technical names: $after", after.any { "manifest" in it || ".json" in it })
                shot("setup-refused")
            }
        } finally { notABible.delete() }
    }
}
