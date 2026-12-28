package app.gumpaper.app.ui

import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityNodeProvider

/**
 * Tells screen readers what is drawn on [host], a view that paints many things itself (the bag,
 * a page), as if each were a control of its own: found by touch, read aloud, and used with a
 * double tap (ACC-01). [parts] lists what shows now, in reading order; it is only asked while a
 * screen reader is on. A plain press is a finger tap at the part's own spot, sent to [touch].
 */
class SpokenParts(private val host: View, private val touch: View = host, private val scroll: ((forward: Boolean) -> Boolean)? = null, private val parts: () -> List<Part>) {
    /**
     * One thing drawn: [bounds] in [host]'s pixels; [at] is where a tap means it (default its
     * middle). [press] and [hold] replace the tap and the long press; [tappable] false only reads.
     */
    class Part(
        /** The same thing keeps the same key, so the reader's focus stays on it. */
        val key: Any,
        val label: String, val bounds: RectF, val at: Pair<Float, Float>? = null,
        val selected: Boolean = false, val heading: Boolean = false, val tappable: Boolean = true,
        val pressLabel: String? = null, val press: (() -> Unit)? = null,
        val holdLabel: String? = null, val hold: (() -> Unit)? = null,
        /** Where exactly it is when [bounds] also takes in other things (a verse's own lines); null is all of [bounds]. */
        val shape: List<RectF>? = null,
    ) {
        internal fun covers(x: Float, y: Float) = shape?.any { it.contains(x, y) } ?: bounds.contains(x, y)
    }

    private val manager = host.context.getSystemService(AccessibilityManager::class.java)
    private val ids = HashMap<Any, Int>()
    private var focused = NONE
    private var hovered = NONE
    private var listed: List<Part> = emptyList()
    private var listedAt = -1L
    private var said = 0

    private fun now(): List<Part> {
        val t = SystemClock.uptimeMillis()
        // One look round the screen asks for every part in turn.
        if (listedAt < 0 || t - listedAt > KEEP_MS) { listed = parts().mapNotNull(::onHost); listedAt = t }
        return listed
    }

    /** [p] with the part of it that shows, or null when none of it does. */
    private fun onHost(p: Part): Part? {
        val r = RectF(p.bounds)
        if (!r.intersect(0f, 0f, host.width.toFloat(), host.height.toFloat()) || r.width() < 1f || r.height() < 1f) return null
        val at = p.at?.takeIf { it.first in 0f..host.width.toFloat() && it.second in 0f..host.height.toFloat() } ?: (r.centerX() to r.centerY())
        return Part(p.key, p.label, r, at, p.selected, p.heading, p.tappable, p.pressLabel, p.press, p.holdLabel, p.hold, p.shape)
    }

    private fun idOf(p: Part) = ids.getOrPut(p.key) { ids.size + 1 }
    private fun part(id: Int) = now().firstOrNull { idOf(it) == id }

    /** Everything a screen reader finds here now (test hook). */
    internal fun list(): List<Part> { listedAt = -1; return now() }

    /** Says the drawing may have changed; costs nothing unless a screen reader is on. */
    fun drawn() {
        if (!manager.isEnabled) return
        listedAt = -1
        host.removeCallbacks(tell); host.postDelayed(tell, SETTLE_MS)
    }

    private val tell = Runnable {
        val sum = now().fold(7) { h, p -> h * 31 + p.label.hashCode() + p.bounds.hashCode() + (if (p.selected) 1 else 0) }
        if (sum != said) { said = sum; host.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) }
    }

    private val provider = object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
            if (id == HOST_VIEW_ID) {
                @Suppress("DEPRECATION") val n = AccessibilityNodeInfo.obtain(host)
                host.onInitializeAccessibilityNodeInfo(n)
                for (p in now()) n.addChild(host, idOf(p))
                if (scroll != null) { n.isScrollable = true; n.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD); n.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD) }
                return n
            }
            val p = part(id) ?: return null
            @Suppress("DEPRECATION") val n = AccessibilityNodeInfo.obtain(host, id)
            n.setParent(host)
            n.packageName = host.context.packageName
            n.className = if (p.tappable) "android.widget.Button" else "android.widget.TextView"
            n.contentDescription = p.label
            n.isEnabled = true; n.isFocusable = true
            n.isVisibleToUser = host.isShown
            n.isSelected = p.selected
            n.isHeading = p.heading
            n.setBoundsInScreen(onScreen(p.bounds))
            if (p.tappable) { n.isClickable = true; n.addAction(AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, p.pressLabel)) }
            if (p.hold != null) { n.isLongClickable = true; n.addAction(AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, p.holdLabel)) }
            n.isAccessibilityFocused = id == focused
            n.addAction(if (id == focused) AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS else AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
            return n
        }

        override fun performAction(id: Int, action: Int, arguments: Bundle?): Boolean {
            if (id == HOST_VIEW_ID) return when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> scroll?.invoke(true) ?: false
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> scroll?.invoke(false) ?: false
                else -> host.performAccessibilityAction(action, arguments)
            }
            when (action) {
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                    if (focused == id || part(id) == null) return false
                    val was = focused; focused = id
                    if (was != NONE) send(was, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    host.invalidate(); send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                }
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                    if (focused != id) return false
                    focused = NONE; host.invalidate(); send(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                }
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    val p = part(id)?.takeIf { it.tappable } ?: return false
                    press(p); send(id, AccessibilityEvent.TYPE_VIEW_CLICKED); drawn()
                }
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> {
                    val hold = part(id)?.hold ?: return false
                    hold(); send(id, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED); drawn()
                }
                else -> return false
            }
            return true
        }
    }

    init {
        host.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        host.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun getAccessibilityNodeProvider(host: View) = provider
        }
        host.setOnHoverListener { _, e -> hover(e.x, e.y, e.actionMasked) }
    }

    /** Uses [p] as a double tap does. */
    internal fun press(p: Part) {
        p.press?.let { it(); return }
        val (x, y) = p.at ?: (p.bounds.centerX() to p.bounds.centerY())
        val a = IntArray(2).also(host::getLocationInWindow); val b = IntArray(2).also(touch::getLocationInWindow)
        val dx = if (touch === host) 0 else a[0] - b[0]; val dy = if (touch === host) 0 else a[1] - b[1]
        val t = SystemClock.uptimeMillis()
        for ((action, dt) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 40L)) {
            val e = MotionEvent.obtain(t, t + dt, action, x + dx, y + dy, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            touch.dispatchTouchEvent(e); e.recycle()
        }
    }

    /** A finger exploring the screen at ([x], [y]) of [host]: what is under it is read aloud. */
    fun hover(x: Float, y: Float, action: Int): Boolean {
        if (!manager.isEnabled || !manager.isTouchExplorationEnabled) return false
        val id = if (action == MotionEvent.ACTION_HOVER_EXIT) NONE else now().lastOrNull { it.covers(x, y) }?.let(::idOf) ?: NONE
        if (id != hovered) {
            val was = hovered; hovered = id
            if (id != NONE) send(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
            if (was != NONE) send(was, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        }
        return id != NONE
    }

    private fun onScreen(b: RectF): Rect {
        val r = RectF(b)
        // The left-handed satchel is drawn mirrored.
        host.matrix.mapRect(r)
        val at = IntArray(2); (host.parent as? View)?.getLocationOnScreen(at) ?: host.getLocationOnScreen(at)
        val inParent = host.parent is View
        r.offset(at[0] + (if (inParent) host.left else 0).toFloat(), at[1] + (if (inParent) host.top else 0).toFloat())
        return Rect().also { r.roundOut(it) }
    }

    private fun send(id: Int, type: Int) {
        if (!manager.isEnabled) return
        @Suppress("DEPRECATION") val e = AccessibilityEvent.obtain(type)
        e.packageName = host.context.packageName; e.className = "android.widget.Button"
        part(id)?.let { e.contentDescription = it.label }
        e.setSource(host, id)
        host.parent?.requestSendAccessibilityEvent(host, e)
    }

    private companion object {
        const val NONE = Int.MIN_VALUE
        const val KEEP_MS = 200L
        const val SETTLE_MS = 250L
    }
}
