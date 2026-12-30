package app.gumpaper.app.create

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import app.gumpaper.app.graph.AppGraph
import app.gumpaper.app.notebook.NotebookArt
import app.gumpaper.app.surface.CoverPeek
import app.gumpaper.app.surface.StillScene
import app.gumpaper.app.ui.BuildInTurn
import app.gumpaper.app.ui.Ui
import app.gumpaper.core.Id
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.model.Book
import app.gumpaper.ink.text.PaperTexture
import app.gumpaper.store.NotebookShelf
import app.gumpaper.store.PendingWrite
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.PageSize
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The book-creation workshop for an extra notebook (WU-21, CREATE-02 to CREATE-06, CREATE-08
 * notebook options, NOTE-03, NOTE-04). Options in words with "?" help on the left (binding is
 * permanent, UX-13), a live page on the right drawn by the same paper art as the notebook itself,
 * shown at actual size where it fits, with a disposable writing test. Every change is saved to
 * the draft at once (CREATE-03); Bind asks first, then freezes size, structure and ruling.
 */
class NotebookWorkshop(
    context: Context,
    private val graph: AppGraph,
    val draft: Book,
    private val onBound: (Book) -> Unit,
    private val onLater: () -> Unit,
) : FrameLayout(context) {
    var binding: NotebookBinding = NotebookShelf.binding(graph.reader, draft.id) ?: NotebookBinding()
        private set
    private val options = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val inTurn = BuildInTurn(options, atOnce = 2)
    private val gap = Ui.dp(context, 10f).toInt()
    private val refreshers = ArrayList<() -> Unit>()
    val preview = Preview()

    /** The tablet's landscape screen in millimetres, for the "Screen" page size (NOTE-04). */
    private val screenMm: MmSize = resources.displayMetrics.let { m ->
        val w = m.widthPixels / (m.xdpi / 25.4); val h = m.heightPixels / (m.ydpi / 25.4)
        MmSize(maxOf(w, h).roundToInt().toDouble(), minOf(w, h).roundToInt().toDouble())
    }

    init {
        setBackgroundColor(Ui.palette.table)
        val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.palette.card) }
        left.addView(Ui.title(context, "A new notebook", 24f).apply { setPadding(gap * 2, gap * 2, gap * 2, 0) })
        left.addView(TextView(context).apply {
            typeface = Ui.font(context); textSize = 13.5f; setTextColor(Ui.INK); alpha = 0.75f
            text = "Every choice is saved as you go. Size, pages and ruling are fixed once it is bound; the cover can be changed later."
            setPadding(gap * 2, gap / 2, gap * 2, gap)
        })
        left.addView(ScrollView(context).apply { addView(options.apply { setPadding(gap * 2, 0, gap * 2, gap * 2) }) },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL; setPadding(gap * 2, gap, gap * 2, gap * 2) }
        buttons.addView(Ui.notNowPill(context) { onLater() })
        buttons.addView(Ui.pill(context, "Bind notebook") { confirmBind() }.apply { Ui.selected(this, true) },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        left.addView(buttons)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(left, LinearLayout.LayoutParams(Ui.dp(context, 380f).toInt(), LayoutParams.MATCH_PARENT))
        row.addView(preview, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        buildOptions()
        setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
    }

    private fun buildOptions() {
        group("Look") {
            choice("Light or dark", "Cream paper with dark ruling, or grey paper with light ruling for light inks. Only colours change, and each can still be changed.",
                listOf("light" to "Light", "dark" to "Dark"), { if (it.night) "dark" else "light" }) { b, v ->
                val d = if (v == "dark") NotebookBinding.dark() else NotebookBinding()
                b.copy(paperArgb = d.paperArgb, rulingArgb = d.rulingArgb, marginLineArgb = d.marginLineArgb)
            }
        }

        group("Pages") {
            choice("Pages or one canvas", "Separate pages one under another, or one continuous canvas you can keep extending, for mind maps and long notes. This is fixed at binding.",
                listOf("paged" to "Pages", "canvas" to "One canvas"), { if (it.paged) "paged" else "canvas" }) { b, v ->
                if (v == "paged") b.copy(paged = true, widthMm = b.widthMm ?: sized(b).widthMm, heightMm = b.heightMm ?: sized(b).heightMm) else b.copy(paged = false)
            }
            choice("Page size", "Paper sizes as in a stationery shop. Screen matches this tablet held sideways.",
                PageSize.entries.map { it.code to it.label }, { it.sizeCode }, enabled = { it.paged || it.widthMm != null || it.heightMm != null }) { b, v ->
                b.withSize(PageSize.entries.first { it.code == v }, screenMm).let { n -> if (n.widthMm == null || n.heightMm == null) n.copy(widthMm = n.widthMm ?: 148.0, heightMm = n.heightMm ?: 210.0) else n }
            }
            choice("Orientation", "Upright (portrait) or sideways (landscape) pages.",
                listOf("portrait" to "Upright", "landscape" to "Sideways"), { if (it.landscape) "landscape" else "portrait" }, enabled = { it.sizeCode != PageSize.SCREEN.code }) { b, v ->
                b.withLandscape(v == "landscape")
            }
            slider("Custom width", "Any width in millimetres.", 50.0, 600.0, 5.0, { it.widthMm ?: 0.0 }, { "${it.roundToInt()} mm" },
                enabled = { it.sizeCode == PageSize.CUSTOM.code && it.widthMm != null }) { b, v -> b.copy(widthMm = v) }
            slider("Custom height", "Any height in millimetres.", 50.0, 900.0, 5.0, { it.heightMm ?: 0.0 }, { "${it.roundToInt()} mm" },
                enabled = { it.sizeCode == PageSize.CUSTOM.code && it.heightMm != null }) { b, v -> b.copy(heightMm = v) }
            choice("Canvas width", "A canvas can stop at the page width or go on to the right for ever.",
                listOf("finite" to "Page width", "infinite" to "Endless"), { if (it.widthMm == null) "infinite" else "finite" }, enabled = { !it.paged }) { b, v ->
                b.copy(widthMm = if (v == "infinite") null else sized(b).widthMm)
            }
            choice("Canvas height", "A canvas can stop at the page height or go on downwards for ever.",
                listOf("finite" to "Page height", "infinite" to "Endless"), { if (it.heightMm == null) "infinite" else "finite" }, enabled = { !it.paged }) { b, v ->
                b.copy(heightMm = if (v == "infinite") null else sized(b).heightMm)
            }
            toggle("Page numbers", "Small numbers at the foot of each page.", { it.pageNumbers }, enabled = { it.paged }) { b, v -> b.copy(pageNumbers = v) }
        }

        group("Paper") {
            swatches("Paper colour", "The colour of every page.", PAPERS, { it.paperArgb }) { b, c -> b.copy(paperArgb = c) }
            choice("Paper texture", "A faint grain fixed to the paper.", PaperTexture.KINDS, { it.paperTexture }) { b, v -> b.copy(paperTexture = v) }
            choice("Ruling", "Blank, lined, squared or dotted paper. No other templates.",
                listOf("blank" to "Blank", "lines" to "Lines", "grid" to "Grid", "dots" to "Dots"), { it.ruling }) { b, v -> b.copy(ruling = v) }
            slider("Ruling spacing", "Distance between lines, squares or dots.", 4.0, 12.0, 0.5, { it.rulingSpacingMm }, { "%.1f mm".format(it) },
                enabled = { it.ruling != "blank" }) { b, v -> b.copy(rulingSpacingMm = v) }
            swatches("Ruling colour", "The colour of the lines, squares or dots.", RULINGS, { it.rulingArgb }, enabled = { it.ruling != "blank" }) { b, c -> b.copy(rulingArgb = c) }
            toggle("Margin line", "A coloured line down the left of each page.", { it.marginLine }) { b, v -> b.copy(marginLine = v) }
        }

        group("Cover") {
            swatches("Cover colour", "Shows in the bag and peeks out behind the first page. Can be changed after binding.", COVERS, { it.coverArgb }) { b, c -> b.copy(coverArgb = c) }
            choice("Cover material", "Leather, cloth, linen or kraft card.",
                listOf("leather" to "Leather", "cloth" to "Cloth", "linen" to "Linen", "kraft" to "Kraft"), { it.coverMaterial }) { b, v -> b.copy(coverMaterial = v) }
            choice("Page edges", "Plain, gilt or coloured, seen in the bag and down the side of the open pages.",
                listOf("plain" to "Plain", "gilt" to "Gilt", "coloured" to "Coloured"), { it.pageEdges }) { b, v -> b.copy(pageEdges = v) }
        }
    }

    /** [b]'s size code as a finite page, for switching a canvas back to finite. */
    private fun sized(b: NotebookBinding): NotebookBinding = b.copy(widthMm = b.widthMm ?: 148.0, heightMm = b.heightMm ?: 210.0)
        .let { n -> PageSize.entries.firstOrNull { it.code == n.sizeCode && it != PageSize.CUSTOM }?.let { n.withSize(it, screenMm) } ?: n }

    fun change(f: (NotebookBinding) -> NotebookBinding) {
        val next = f(binding)
        if (next == binding) return
        binding = next
        refreshers.forEach { it() }
        // Saved behind with everything else, so it is kept trying while storage is full (SAVE-06).
        graph.saves.submit(PendingWrite("a notebook's choices") { NotebookShelf.saveDraft(it, draft.id, next) })
        preview.invalidate()
    }

    // ---- Option rows ----

    private fun group(title: String, rows: () -> Unit) = inTurn.add {
        options.addView(TextView(context).apply { typeface = Ui.font(context); textSize = 19f; setTextColor(Ui.INK); text = title },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = gap * 2 })
        rows()
    }

    private fun heading(name: String, help: String, end: View? = null): View {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(context).apply { typeface = Ui.font(context); textSize = 15.5f; setTextColor(Ui.INK); text = name })
        val helpText = TextView(context).apply { typeface = Ui.font(context); textSize = 13.5f; setTextColor(Ui.INK); alpha = 0.72f; text = help; visibility = View.GONE }
        row.addView(TextView(context).apply {
            typeface = Ui.font(context); textSize = 13f; setTextColor(Ui.INK); alpha = 0.55f; text = "?"; gravity = Gravity.CENTER
            contentDescription = "What is $name?"
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(Ui.dp(context, 1.2f).toInt(), Ui.palette.line) }
            setOnClickListener { helpText.visibility = if (helpText.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        }, LinearLayout.LayoutParams(Ui.dp(context, 26f).toInt(), Ui.dp(context, 26f).toInt()).apply { leftMargin = gap; topMargin = gap / 2; bottomMargin = gap / 2 })
        if (end != null) { row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)); row.addView(end) }
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 48f).toInt())); addView(helpText) }
        options.addView(box)
        return box
    }

    private fun choice(name: String, help: String, values: List<Pair<String, String>>, get: (NotebookBinding) -> String,
                       enabled: (NotebookBinding) -> Boolean = { true }, set: (NotebookBinding, String) -> NotebookBinding) {
        val head = heading(name, help)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val pills = values.map { (v, caption) -> v to Ui.pill(context, caption) { if (enabled(binding)) change { b -> set(b, v) } } }
        pills.forEach { (_, p) -> row.addView(p, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = gap / 2 }) }
        val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        options.addView(scroll)
        val refresh = {
            pills.forEach { (v, p) -> Ui.selected(p, get(binding) == v) }
            val on = enabled(binding); scroll.alpha = if (on) 1f else 0.35f; head.alpha = if (on) 1f else 0.5f
        }
        refreshers += refresh; refresh()
    }

    private fun toggle(name: String, help: String, get: (NotebookBinding) -> Boolean, enabled: (NotebookBinding) -> Boolean = { true }, set: (NotebookBinding, Boolean) -> NotebookBinding) {
        @Suppress("UseSwitchCompatOrMaterialCode")
        val sw = Switch(context).apply { contentDescription = name }
        sw.setOnCheckedChangeListener { _, on -> change { b -> set(b, on) } }
        val head = heading(name, help, end = sw)
        val refresh = { if (sw.isChecked != get(binding)) sw.isChecked = get(binding); val on = enabled(binding); sw.isEnabled = on; head.alpha = if (on) 1f else 0.5f }
        refreshers += refresh; refresh()
    }

    private fun slider(name: String, help: String, min: Double, max: Double, step: Double, get: (NotebookBinding) -> Double, show: (Double) -> String,
                       enabled: (NotebookBinding) -> Boolean = { true }, set: (NotebookBinding, Double) -> NotebookBinding) {
        val value = TextView(context).apply { typeface = Ui.font(context); textSize = 14f; setTextColor(Ui.INK); alpha = 0.8f }
        val head = heading(name, help, end = value)
        val steps = ((max - min) / step).roundToInt()
        val bar = SeekBar(context).apply {
            this.max = steps; contentDescription = name
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) change { b -> set(b, min + p * step) } }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = Unit
            })
        }
        options.addView(bar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, 40f).toInt()))
        val refresh = {
            val v = get(binding); value.text = show(v)
            val p = ((v - min) / step).roundToInt().coerceIn(0, steps); if (bar.progress != p) bar.progress = p
            val on = enabled(binding); bar.isEnabled = on; bar.alpha = if (on) 1f else 0.35f; head.alpha = if (on) 1f else 0.5f
            val show = enabled(binding) || name.startsWith("Ruling"); bar.visibility = if (show) View.VISIBLE else View.GONE; head.visibility = bar.visibility
        }
        refreshers += refresh; refresh()
    }

    private fun swatches(name: String, help: String, colours: List<Int>, get: (NotebookBinding) -> Int, enabled: (NotebookBinding) -> Boolean = { true }, set: (NotebookBinding, Int) -> NotebookBinding) {
        val head = heading(name, help)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val size = Ui.dp(context, 44f).toInt()
        val chips = colours.map { c ->
            c to View(context).apply {
                contentDescription = "$name ${Integer.toHexString(c)}"
                background = InsetDrawable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c or 0xFF000000.toInt()) }, Ui.dp(context, 4f).toInt())
                setOnClickListener { if (enabled(binding)) change { b -> set(b, c) } }
            }
        }
        chips.forEach { (_, v) -> row.addView(v, LinearLayout.LayoutParams(size, size)) }
        val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        options.addView(scroll)
        val refresh = {
            chips.forEach { (c, v) -> (((v.background as InsetDrawable).drawable) as GradientDrawable).setStroke(Ui.dp(context, if (get(binding) == c) 3f else 1f).toInt(), if (get(binding) == c) Ui.ACCENT else Ui.palette.line) }
            val on = enabled(binding); scroll.alpha = if (on) 1f else 0.35f; head.alpha = if (on) 1f else 0.5f
        }
        refreshers += refresh; refresh()
    }

    // ---- Leaving and binding ----

    /** Back: the draft is already saved, so just leave. */
    fun back(): Boolean { onLater(); return true }

    private fun confirmBind() {
        val b = binding
        val w = b.widthMm?.roundToInt(); val h = b.heightMm?.roundToInt()
        val what = if (b.paged) "$w by $h mm pages" else when {
            w == null && h == null -> "one canvas endless to the right and downwards"
            w == null -> "one canvas $h mm tall and endless to the right"
            h == null -> "one canvas $w mm wide and endless downwards"
            else -> "one $w by $h mm canvas"
        }
        AlertDialog.Builder(context).setTitle("Bind this notebook?")
            .setMessage("It will have $what with ${if (b.ruling == "blank") "blank paper" else "${b.ruling} ruling"}. These can't be changed once it is bound. The cover can.")
            .setPositiveButton("Bind") { _, _ -> bind() }.setNegativeButton("Not yet", null).show()
    }

    fun bind() {
        val snapshot = binding
        graph.change { NotebookShelf.saveDraft(it, draft.id, snapshot); NotebookShelf.bind(it, draft.id, System.currentTimeMillis(), Id::new) } ?: return
        onBound(draft)
    }

    fun release() = Unit

    // ---- The live page ----

    /** Test strokes on the sample page, in page millimetres; never saved (CREATE-04). */
    private val strokes = ArrayList<Path>()
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 0.5f }

    inner class Preview : View(context) {
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
        private val note = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.font(context); textAlign = Paint.Align.CENTER }
        private var scale = 1f; private var left = 0f; private var top = 0f
        private val live = TestLine(this)
        private val paper = StillScene("sample paper", picture = false)
        private val open = StillScene("open notebook", picture = false)
        private val closed = StillScene("closed notebook", picture = false)

        /** The sample sheet: the page size, or a window of an endless canvas. */
        private fun sheet(b: NotebookBinding) = MmSize(b.widthMm ?: 180.0, b.heightMm ?: 240.0)

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Ui.palette.table)
            val b = binding
            val s = sheet(b)
            val actual = resources.displayMetrics.xdpi / 25.4f
            val room = gap * 4f
            // The closed notebook lies in the top right corner, and the sheet never under it.
            val most = Ui.dp(context, 104f) / max(s.width, s.height).toFloat()
            val bw = s.width.toFloat() * most; val bh = s.height.toFloat() * most; val bx = width - gap * 2 - bw
            scale = min(actual, min((bx - room) / s.width.toFloat(), (height - room * 2) / s.height.toFloat()))
            left = min((width - s.width.toFloat() * scale) / 2, bx - room / 2 - s.width.toFloat() * scale); top = (height - s.height.toFloat() * scale) / 2
            val r = RectF(left, top, left + s.width.toFloat() * scale, top + s.height.toFloat() * scale)
            canvas.drawRect(r.left + 4f, r.top + 6f, r.right + 4f, r.bottom + 6f, shadow)
            val coverArgb = b.coverArgb or 0xFF000000.toInt(); val edgeArgb = CoverPeek.edge(b.pageEdges, b.edgeArgb)
            // Room for the cover on all sides of the sheet, as its scene is kept from its own top left corner.
            val around = 3f * scale
            canvas.save(); canvas.translate(left - around, top - around)
            open.draw(canvas, (r.width() + 2 * around).toInt() + 1, (r.height() + 2 * around).toInt() + 1, listOf(coverArgb, b.coverMaterial, edgeArgb, s, scale)) {
                it.translate(around, around); it.scale(scale, scale); BindSample.openBook(it, s.width.toFloat(), s.height.toFloat(), coverArgb, b.coverMaterial, edgeArgb)
            }
            canvas.restore()
            canvas.save()
            canvas.clipRect(r)
            canvas.translate(left, top)
            paper.draw(canvas, r.width().toInt() + 1, r.height().toInt() + 1, listOf(b, scale)) { it.scale(scale, scale); NotebookArt(b).drawPaper(it, MmRect(0.0, 0.0, s.width, s.height), scale.toDouble()) }
            canvas.scale(scale, scale)
            inkPaint.color = if (b.night) 0xFFE8E2D6.toInt() else 0xFF22304A.toInt()
            strokes.forEach { canvas.drawPath(it, inkPaint) }
            live.draw(canvas, inkPaint)
            canvas.restore()
            // Its cover, material and page edges at a glance, as it sits closed in the bag (CREATE-04).
            val by = gap * 2f
            canvas.drawRect(bx + 3f, by + 5f, bx + bw + 3f, by + bh + 5f, shadow)
            canvas.save(); canvas.translate(bx, by)
            closed.draw(canvas, bw.toInt() + 1, bh.toInt() + 1, listOf(coverArgb, b.coverMaterial, edgeArgb, bw, bh)) { BindSample.closedBook(it, 0f, 0f, bw, bh, coverArgb, b.coverMaterial, edgeArgb) }
            canvas.restore()
            // Endless sides fade into the table, so the sheet reads as part of something bigger.
            note.color = Ui.INK; note.alpha = 160; note.textSize = Ui.dp(context, 13f)
            val caption = buildString {
                append(if (scale >= actual - 0.01f) "Actual size" else "Shown at ${(scale / actual * 100).roundToInt()}%")
                if (!b.paged && (b.widthMm == null || b.heightMm == null)) append(". The canvas carries on ${if (b.widthMm == null && b.heightMm == null) "to the right and downwards" else if (b.widthMm == null) "to the right" else "downwards"}")
                append(". Try a pen on it.")
            }
            canvas.drawText(caption, width / 2f, r.bottom + gap * 2.4f, note)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val toPage = { x: Float, y: Float -> (x - left) / scale to (y - top) / scale }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { live.down(e, toPage); parent.requestDisallowInterceptTouchEvent(true) }
                MotionEvent.ACTION_MOVE -> live.move(e, toPage)
                MotionEvent.ACTION_UP -> live.up()?.let { strokes += it }
                MotionEvent.ACTION_CANCEL -> live.up()
            }
            invalidate(); return true
        }
    }

    companion object {
        val PAPERS = listOf(0xFFFBF7EC, 0xFFFFFFFF, 0xFFF3EAD6, 0xFFEFE6F2, 0xFFE8F0E6, 0xFFE6EEF5, 0xFFF7E3DA, 0xFFD9C9A8, 0xFF2A2D35, 0xFF1F2A3A, 0xFF33302B).map { it.toInt() }
        val RULINGS = listOf(0x553A6EA5, 0x66888888, 0x55B0846B, 0x5582A383, 0x55C0504D, 0x55A9C2E0, 0x66E9E2D0)
        val COVERS = listOf(0xFF3A4E6B, 0xFF2D4A3E, 0xFF7A3B2E, 0xFF5A3A2A, 0xFF8C6D4F, 0xFF2B2B33, 0xFFB5838D, 0xFFD8A94A, 0xFF5D7A8C, 0xFF6B5B95).map { it.toInt() }
    }
}
