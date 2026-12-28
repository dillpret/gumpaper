package app.gumpaper.app.bag

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.model.DarkPaper
import kotlin.math.abs

/** A paper and the colour of the print on it, to try stationery on (TOOL-02). */
data class TestPaper(val name: String, val paperArgb: Int, val printArgb: Int = printOn(paperArgb)) {
    val dark: Boolean get() = DarkPaper.isDark(paperArgb)

    /** Too close to [o] to tell apart on the sheet. */
    private fun like(o: TestPaper) = near(paperArgb, o.paperArgb) && near(printArgb, o.printArgb)

    companion object {
        /** Light to dark, each with the print that suits it. */
        val PRESETS = listOf(
            TestPaper("Cream paper", 0xFFFBF7EC.toInt()),
            TestPaper("White paper", 0xFFFFFFFF.toInt()),
            TestPaper("Tan paper, brown print", 0xFFD9C9A8.toInt(), 0xFF4A3222.toInt()),
            TestPaper("Grey paper, light print", 0xFF2A2D35.toInt()),
            TestPaper("Dark blue paper, light print", 0xFF1C2333.toInt(), 0xFFDCE3EE.toInt()),
            TestPaper("Dark brown paper, light print", 0xFF2E2B27.toInt(), 0xFFE9D9B8.toInt()),
        )

        /** Print that reads on [paperArgb], for paper with no print of its own. */
        fun printOn(paperArgb: Int): Int = if (DarkPaper.isDark(paperArgb)) 0xFFECE6DA.toInt() else 0xFF262320.toInt()

        private fun near(a: Int, b: Int) = listOf(16, 8, 0).all { abs(((a shr it) and 255) - ((b shr it) and 255)) <= 10 }

        /** The presets, then those of [own] (the papers of the bag's books) that look like none before them. */
        fun choices(own: List<TestPaper>): List<TestPaper> = own.fold(PRESETS) { all, p -> if (all.any(p::like)) all else all + p }

        /** Which of [among] to begin on: the one most like [open], the paper of the book in use. */
        fun start(among: List<TestPaper>, open: TestPaper?): TestPaper = open?.let { o -> among.firstOrNull { it == o } ?: among.firstOrNull(o::like) } ?: among.first()
    }
}

/** The papers offered above the scratch sheet and the one picked, the same on every bench until the workshop closes. */
class TestPapers(own: List<TestPaper>) {
    val all = TestPaper.choices(own)
    var now = TestPaper.start(all, own.firstOrNull())
}

/**
 * The papers in a row above the scratch sheet (owner, 2026-12-23: stationery looks different on
 * dark and light pages). Each is a scrap of itself with a little print on it, so it needs no words.
 */
@SuppressLint("ViewConstructor")
class TestPaperRow(context: Context, private val papers: TestPapers, private val onPick: (TestPaper) -> Unit) : HorizontalScrollView(context) {
    private val chips = papers.all.map { it to chip(it) }

    init {
        isHorizontalScrollBarEnabled = false
        val gap = Ui.dp(context, 8f).toInt()
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(gap, gap, gap, gap)
            chips.forEach { (_, v) -> addView(v, LinearLayout.LayoutParams(Ui.dp(context, 72f).toInt(), Ui.dp(context, 48f).toInt()).apply { rightMargin = gap }) }
        })
        mark()
        // One of the books' own papers may be past the edge.
        post { chips.firstOrNull { it.first == papers.now }?.second?.let { v -> if (v.right > scrollX + width) scrollTo(v.right + gap - width, 0) } }
    }

    private fun chip(t: TestPaper): View = object : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = t.printArgb; strokeCap = Paint.Cap.ROUND; typeface = Typeface.SERIF }
        override fun onDraw(canvas: Canvas) {
            val u = height / 48f
            p.textSize = 23 * u
            canvas.drawText("Aa", 9 * u, 32 * u, p)
            p.strokeWidth = 1.6f * u
            for (i in 0..2) canvas.drawLine(43 * u, (17 + i * 7) * u, (if (i == 2) 55 else 62) * u, (17 + i * 7) * u, p)
        }
    }.apply {
        contentDescription = t.name; tooltipText = t.name; isClickable = true
        background = GradientDrawable().apply { cornerRadius = Ui.dp(context, 8f); setColor(t.paperArgb) }
        setOnClickListener { papers.now = t; mark(); onPick(t) }
    }

    private fun mark() = chips.forEach { (t, v) ->
        val on = t == papers.now
        (v.background as GradientDrawable).setStroke(Ui.dp(context, if (on) 3f else 1f).toInt(), if (on) Ui.ACCENT else (Ui.INK and 0xFFFFFF or 0x55000000))
        v.isSelected = on
    }
}
