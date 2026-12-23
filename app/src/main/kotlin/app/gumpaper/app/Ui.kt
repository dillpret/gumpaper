package app.gumpaper.app

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Process
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.TextView
import kotlin.math.ceil

/** Small shared look for Phase 1 controls until the visual system (WU-19) replaces it. */
object Ui {
    /**
     * A thread for pictures someone is waiting to see. Not Java's low priorities: Android keeps
     * those on its slow cores with a few percent of the time, and the picture comes late.
     */
    fun worker(name: String, work: Runnable) = Thread({ Process.setThreadPriority(5); work.run() }, name)

    /**
     * Non-diegetic chrome colours (UX-10): Catppuccin Latte in light mode, Mocha in dark. Only
     * chrome uses these; bound paper, scripture, stationery, ink and pictures never do (UX-11).
     */
    class Palette(val desk: Int, val pill: Int, val ink: Int, val accent: Int, val card: Int, val cell: Int, val cellOn: Int, val line: Int, val dark: Boolean,
        /** The workshop's worktable and the stationery bench behind its cards (owner, 2026-12-19: workshops follow light or dark too). */
        val table: Int = desk, val bench: Int = desk) {
        /** The warm red of whatever removes something (UX-15). */
        val danger: Int get() = if (dark) 0xFFF38BA8.toInt() else 0xFFB4304A.toInt()
    }

    // Light: Catppuccin Latte text and lavender on warm cream and kraft, as in the approved mockups
    // (desk kraft, pill and card cream, cells parchment, selected lavender wash, warm brown hairline).
    val LATTE = Palette(0xFFE9DCC4.toInt(), 0xF7FFFDF6.toInt(), 0xFF4C4F69.toInt(), 0xFF7287FD.toInt(), 0xFFFBF6EA.toInt(), 0xFFF3ECDC.toInt(), 0xFFE4E0F7.toInt(), 0x2E6B4A2A, false, table = 0xFFB89A74.toInt(), bench = 0xFFD9CBB2.toInt())
    // Mocha: crust, base (95%), text, peach, base, mantle, surface0, text at 20%.
    val MOCHA = Palette(0xFF11111B.toInt(), 0xF21E1E2E.toInt(), 0xFFCDD6F4.toInt(), 0xFFFAB387.toInt(), 0xFF1E1E2E.toInt(), 0xFF181825.toInt(), 0xFF313244.toInt(), 0x33CDD6F4, true, table = 0xFF2A2420.toInt(), bench = 0xFF181825.toInt())

    /** The chrome palette for this activity; set from the system light/dark setting at creation. */
    var palette: Palette = LATTE
        private set

    /** The owner's override (UX-10): follow the system, or always light or dark. */
    enum class ThemeChoice { SYSTEM, LIGHT, DARK }

    fun themeChoice(ctx: Context): ThemeChoice =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("chrome.theme", null)
            ?.let { s -> ThemeChoice.entries.firstOrNull { it.name == s } } ?: ThemeChoice.SYSTEM

    fun setThemeChoice(ctx: Context, c: ThemeChoice) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("chrome.theme", c.name).apply()
    }

    /** CTRL-01, CTRL-02: handedness. Left-handed use mirrors the margin, labels, satchel and cluster. */
    fun leftHanded(ctx: Context): Boolean = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("hand.left", false)

    fun setLeftHanded(ctx: Context, left: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("hand.left", left).commit()
    }

    /**
     * MARGIN-06 (owner, 2026-12-19): magic margin clippings sit above each note's writing by
     * default, giving the writing the margin's full width; some people prefer them beside it.
     */
    fun clipBeside(ctx: Context): Boolean = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("margin.clip.beside", false)

    fun setClipBeside(ctx: Context, beside: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("margin.clip.beside", beside).apply()
    }

    private const val PREFS = "chrome"

    private var nunito: Typeface? = null

    /**
     * The chrome typeface: Nunito, rounded and friendly, as in the mockups (bundled in the ink
     * module's assets). It is a variable font whose default weight is 200, so ask for 700.
     */
    fun font(ctx: Context): Typeface = nunito ?: runCatching {
        Typeface.Builder(ctx.assets, "fonts/nunito.ttf").setFontVariationSettings("'wght' 700").build()
    }.getOrDefault(Typeface.DEFAULT_BOLD).also { nunito = it }

    /** Warm shadows under chrome, not grey ones (WU-19). Ruled out as the CI emulator crash. */
    fun warmShadow(v: View) {
        val c = if (palette.dark) 0xFF000000.toInt() else 0xFF6B4A2A.toInt()
        v.outlineAmbientShadowColor = c; v.outlineSpotShadowColor = c
    }

    fun applyTheme(ctx: Context) {
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        palette = when (themeChoice(ctx)) { ThemeChoice.LIGHT -> LATTE; ThemeChoice.DARK -> MOCHA; ThemeChoice.SYSTEM -> if (night) MOCHA else LATTE }
    }

    val DESK get() = palette.desk
    val INK get() = palette.ink
    val PILL get() = palette.pill
    val ACCENT get() = palette.accent
    /** Chrome cards and popups (book picker, eraser sizes). */
    val CARD get() = palette.card

    /** Text written on the workshop's paper cards and wooden bench, which never change with the theme. */
    const val PAPER_INK = 0xFF2B2722.toInt()

    /** The default bound paper colour: never themed (UX-11). */
    const val PAPER = 0xFFFBF7EC.toInt()

    fun dp(ctx: Context, v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    fun pill(ctx: Context, label: String, onClick: () -> Unit): TextView = TextView(ctx).apply { typeface = Ui.font(context);
        text = label
        setTextColor(INK)
        textSize = 16f
        gravity = Gravity.CENTER
        val h = dp(ctx, 14f).toInt(); val v = dp(ctx, 8f).toInt()
        setPadding(h, v, h, v)
        minWidth = dp(ctx, 48f).toInt(); minHeight = dp(ctx, 48f).toInt() // ACC-01
        background = GradientDrawable().apply {
            // A soft rounded square, like the mockups' buttons, never a hard-edged capsule.
            cornerRadius = dp(ctx, 16f); setColor(PILL); setStroke(dp(ctx, 1f).toInt(), palette.line)
        }
        elevation = dp(ctx, 3f)
        warmShadow(this)
        setOnClickListener { onClick() }
        isClickable = true
    }

    /**
     * A round control showing [icon] instead of a word (UX-13); [description] is read aloud by
     * TalkBack and shown on long press. At least 48 dp to touch (ACC-01).
     */
    fun iconPill(ctx: Context, icon: IconDrawable.Icon, description: String, onClick: () -> Unit): TextView = pill(ctx, "", onClick).apply {
        val s = dp(ctx, 26f).toInt()
        setCompoundDrawablesRelativeWithIntrinsicBounds(IconDrawable(icon, s), null, null, null)
        val pad = dp(ctx, 11f).toInt(); setPadding(pad, pad, pad, pad)
        minWidth = dp(ctx, 48f).toInt(); minHeight = dp(ctx, 48f).toInt()
        contentDescription = description
        tooltipText = description
    }

    /** A control with both its icon and a short name, for actions whose icon alone isn't obvious. */
    fun iconTextPill(ctx: Context, icon: IconDrawable.Icon, label: String, onClick: () -> Unit): TextView = pill(ctx, label, onClick).apply {
        setCompoundDrawablesRelativeWithIntrinsicBounds(IconDrawable(icon, dp(ctx, 24f).toInt()), null, null, null)
        compoundDrawablePadding = dp(ctx, 8f).toInt()
        // A short name never breaks over two lines inside its button: ask for its whole width.
        // (Not isSingleLine: that resets minHeight below the 48 dp touch size, ACC-01.)
        minWidth = maxOf(minWidth, ceil(paint.measureText(label) + paddingLeft + paddingRight + dp(ctx, 24f) + compoundDrawablePadding).toInt() + 2)
    }

    /**
     * UX-16: leaving a screen where things were made or changed. The words for leaving are these
     * four everywhere, always shown, never only a tick or a cross.
     */
    fun donePill(ctx: Context, onClick: () -> Unit): TextView =
        iconTextPill(ctx, IconDrawable.Icon.DONE, "Done", onClick).apply { contentDescription = "Done" }

    /** UX-16: leaving a screen that was only looked at. */
    fun closePill(ctx: Context, onClick: () -> Unit): TextView =
        iconTextPill(ctx, IconDrawable.Icon.CLOSE, "Close", onClick).apply { contentDescription = "Close" }

    /**
     * UX-16: leaving without keeping what was changed, where another button keeps it; [keeps]
     * says what that means here ("leave the label as it was") on a long press and to TalkBack.
     */
    fun cancelPill(ctx: Context, keeps: String, onClick: () -> Unit): TextView =
        iconTextPill(ctx, IconDrawable.Icon.CLOSE, "Cancel", onClick).apply { contentDescription = "Cancel and $keeps"; tooltipText = contentDescription }

    /** UX-16: leaving an unfinished book to come back to. */
    fun notNowPill(ctx: Context, onClick: () -> Unit): TextView = pill(ctx, "Not now", onClick).apply { contentDescription = "Not now" }

    /**
     * A quiet button that removes something for good (SAFE-17, UX-15): words in the warm red of
     * the hold menus' last row, flat on its card so it never looks like the main choice.
     */
    fun quietDangerPill(ctx: Context, icon: IconDrawable.Icon, label: String, onClick: () -> Unit): TextView = iconTextPill(ctx, icon, label, onClick).apply {
        background = RippleDrawable(ColorStateList.valueOf((palette.danger and 0x00FFFFFF) or 0x33000000), null,
            GradientDrawable().apply { cornerRadius = dp(ctx, 16f); setColor(0xFFFFFFFF.toInt()) })
        elevation = 0f
        setTextColor(palette.danger)
        (compoundDrawablesRelative[0] as? IconDrawable)?.ink = palette.danger
    }

    /** A chosen pill or the card's main button: lit, with a strong outline. Its words stay in full ink, as the accent on it is too pale to read. */
    fun selected(v: TextView, on: Boolean) {
        (v.background as? GradientDrawable)?.run {
            setColor(if (on) palette.cellOn else PILL)
            setStroke(dp(v.context, if (on) 2f else 1f).toInt(), if (on) ACCENT else palette.line)
        }
        v.setTextColor(INK)
    }

    /** How much of the foot of [v]'s window the keyboard, or else Android's own bar, covers. */
    fun keyboardPx(v: View): Int {
        val r = v.rootWindowInsets ?: return 0
        if (Build.VERSION.SDK_INT >= 30) return r.getInsets(WindowInsets.Type.ime() or WindowInsets.Type.systemBars()).bottom
        // Before Android 11 a window that doesn't resize is told nothing: what is left of it shows.
        val seen = Rect(); v.getWindowVisibleDisplayFrame(seen)
        @Suppress("DEPRECATION")
        return maxOf(r.systemWindowInsetBottom, v.rootView.height - seen.bottom)
    }

    fun title(ctx: Context, text: String, sizeSp: Float = 22f) = TextView(ctx).apply { typeface = Ui.font(context);
        this.text = text; textSize = sizeSp; setTextColor(INK); gravity = Gravity.CENTER; typeface = font(ctx)
    }

    val TRANSPARENT = Color.TRANSPARENT
}
