package app.gumpaper.store

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.StrokeCodec
import app.gumpaper.core.StrokePoints
import app.gumpaper.core.bag.BagInk
import app.gumpaper.core.bag.LabelInk
import app.gumpaper.core.bag.SatchelLook
import app.gumpaper.core.edit.Edit
import app.gumpaper.core.edit.History
import app.gumpaper.core.edit.Op
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Body
import app.gumpaper.core.model.Book
import app.gumpaper.core.model.BrushStyle
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.CutEdge
import app.gumpaper.core.model.CutShape
import app.gumpaper.core.model.EraserKind
import app.gumpaper.core.model.EraserStyle
import app.gumpaper.core.model.Finish
import app.gumpaper.core.model.FrameStyle
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.InkTexture
import app.gumpaper.core.model.LetterAlign
import app.gumpaper.core.model.LetterStyle
import app.gumpaper.core.model.LetterTreatment
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.Material
import app.gumpaper.core.model.Nib
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.PastedText
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.PrintedClip
import app.gumpaper.core.model.RulerMaterial
import app.gumpaper.core.model.RulerStyle
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Sheet
import app.gumpaper.core.model.SheetPattern
import app.gumpaper.core.model.SheetRuling
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.TapeEnd
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.nav.NavHistory
import app.gumpaper.core.nav.NavLocation
import app.gumpaper.text.BiblePackage
import app.gumpaper.text.decor.Decor
import app.gumpaper.text.layout.BibleBinding
import app.gumpaper.text.layout.FontRef
import app.gumpaper.text.layout.NotebookBinding
import app.gumpaper.text.layout.TextMeasurer
import app.gumpaper.text.letter.LetterSetting
import app.gumpaper.text.letter.LetterTypesetter
import app.gumpaper.text.paste.PasteStyle
import app.gumpaper.text.paste.PasteTypesetter
import app.gumpaper.text.paste.TypedText
import java.security.MessageDigest

/**
 * Fills a new database with a little of everything the app can save, through the same code the app
 * saves with: bound Bibles with marks and notes, the bag with every kind of tool and holder, a
 * notebook and an endless scrapbook with every kind of thing in every look, the wastebasket, and
 * undo and redo steps for each. It is the full bag that is backed up, restored and updated
 * (WU-35); `./gradlew :store:saveSampleData` keeps it as saved data for later builds to open
 * (see OlderDataTest). When the app learns to save something new, add it here: SampleDataTest names
 * the kinds that are missing.
 *
 * Every word is made up: the repository is public and holds no ESV text (TEXT-04) and nobody's notes.
 */
object SampleData {
    /** The one picture in the sample, beside the saved databases under this name. */
    const val PICTURE = "picture.png"

    private object HalfEm : TextMeasurer {
        override fun advance(text: String, font: FontRef, sizeMm: Float) = text.length * sizeMm * 0.5
    }

    private class Sched : Scheduler {
        val queue = ArrayList<() -> Unit>()
        override fun schedule(delayMs: Long, task: () -> Unit) { queue += task }
        /** A save that fails is tried again and again, so give up instead of trying for ever. */
        fun runAll() { var n = 0; while (queue.isNotEmpty()) { check(n++ < 1_000) { "the sample is not being saved" }; queue.removeAt(0)() } }
    }

    /** A pen, pencil or tint in every look that ink can have. */
    val INKS: List<BrushStyle> = listOf(
        BrushStyle(ToolType.PEN, 0xFFE8D9B5.toInt(), 0.8f, nib = Nib.CHISEL, nibAngleDeg = 40f, finish = Finish.GLOSSY, body = Body.ACADEMIA, smoothing = 0.6f),
        BrushStyle(ToolType.PEN, 0xFFC9A24B.toInt(), 1.2f, pressureWidth = true, finish = Finish.METALLIC, body = Body.POP),
        BrushStyle(ToolType.PEN, 0xFFE79AB0.toInt(), 1.4f, finish = Finish.GLITTER),
        BrushStyle(ToolType.PEN, 0xFFA9CDBE.toInt(), 1f, grain = 0.7f, texture = InkTexture.SPLOTCHY),
        BrushStyle(ToolType.PENCIL, 0xFFB9BDC4.toInt(), 0.7f, hardness = 0.8f, grain = 0.5f),
        BrushStyle(ToolType.HIGHLIGHTER, 0xFFFFDA4A.toInt(), 4f, opacity = 0.8f, nib = Nib.RECTANGLE, grain = 0.4f, texture = InkTexture.DRY),
        BrushStyle(ToolType.WAX, 0xFFF5A97F.toInt(), 2f, grain = 0.6f, saturationCap = 0.5f),
    )

    /** Things that between them have every cut, edge, frame, ruling, pattern, material, tape end and finish. */
    val LOOKS: List<Pair<SurfaceKind, ObjectLook>> = run {
        val triangle = Outline(listOf(doubleArrayOf(2.0, 2.0, 43.0, 6.0, 20.0, 33.0)))
        CutShape.entries.map { SurfaceKind.PHOTO to ObjectLook(shape = it, cut = if (it == CutShape.FREE) triangle else null, crop = MmRect(3.0, 2.0, 40.0, 33.0)) } +
            FrameStyle.entries.map { SurfaceKind.PHOTO to ObjectLook(frame = it, frameMm = if (it == FrameStyle.NONE) 0.0 else 4.0, finish = Finish.GLOSSY) } +
            CutEdge.entries.mapIndexed { i, e -> SurfaceKind.SCRAP to ObjectLook(edge = e, seed = i + 3, paperArgb = 0xFFE8D9B5.toInt(), texture = 0.5f, crinkled = i % 2 == 1) } +
            SheetPattern.entries.map { SurfaceKind.SCRAP to ObjectLook(pattern = it, patternMm = 6.0) } +
            SheetRuling.entries.map { SurfaceKind.STICKY_NOTE to ObjectLook(ruling = it, rulingMm = 5.0, paperArgb = 0xFFFBE58A.toInt()) } +
            Finish.entries.map { SurfaceKind.STICKER to ObjectLook(finish = it, paperArgb = 0xFFE0607E.toInt(), borderMm = 1.0) } +
            Material.entries.mapIndexed { i, m -> SurfaceKind.TAPE to ObjectLook(tapeEnd = TapeEnd.entries[i % TapeEnd.entries.size], seed = i, paperArgb = 0xFFA9CDBE.toInt(), finish = Finish.entries[i % Finish.entries.size]).madeOf(m) }
    }

    private val files: Map<String, String> = run {
        val lines = listOf("The gate stood open by the river", "and the keeper counted new buds", "while travellers rested in the shade", "and wrote what they saw in a small book")
        fun verse(c: Int, v: Int): String {
            val t = lines[(c + v) % lines.size]
            val br = if (v % 4 == 1) ""","br":"p"""" else ""
            val marks = if (v == 2) ""","notes":[{"w":2,"a":"a","t":"Or the keepers"}],"xrefs":[{"w":0,"a":"b","refs":["Genesis 1:3"]}]""" else ""
            val red = if (v == 5) ""","red":1""" else ""
            return """{"k":"v","v":$v,"plain":"$t","runs":[{"t":"$t"$br$red}]$marks}"""
        }
        fun chapter(c: Int) = """{"n":$c,"items":[{"k":"h","kind":"section","t":"The Garden"},${(1..12).joinToString(",") { verse(c, it) }}]}"""
        fun poem(c: Int) = """{"n":$c,"items":[{"k":"h","kind":"superscription","t":"A Song of the sample."},${(1..6).joinToString(",") { v ->
            """{"k":"v","v":$v,"plain":"Sing to the LORD at dawn, let the fields answer","runs":[{"t":"Sing to the","br":"p","ind":1},{"t":"Lord","sc":1},{"t":"at dawn,"},{"t":"let the fields answer","br":"l","ind":2}]}""" }}]}"""
        fun book(id: String, name: String, chapters: List<String>) = """{"schema":"gumpaper-bible-text/1","id":"$id","name":"$name","chapters":[${chapters.joinToString(",")}]}"""
        mapOf(
            "manifest.json" to """{"schema":"gumpaper-bible-manifest/1","id":"smp","name":"Sample Bible","abbrev":"SMP","edition":"made up","books":[{"id":"GEN","name":"Genesis"},{"id":"PSA","name":"Psalms"}]}""",
            "GEN.json" to book("GEN", "Genesis", (1..3).map(::chapter)), "PSA.json" to book("PSA", "Psalms", (1..3).map(::poem)),
        )
    }

    /** The sample's picture as it is kept beside the saved databases. */
    fun picture(): ByteArray = SampleData::class.java.getResourceAsStream("/older/$PICTURE")!!.readBytes()

    /** Writes the sample into [db], a new empty database, setting its words with [measurer]. The file of [picture] is the caller's to keep. */
    fun fill(db: Db, measurer: TextMeasurer = HalfEm, picture: ByteArray = picture()) {
        db.exec("PRAGMA foreign_keys = ON") // as on the tablet
        Schema.migrator.migrate(db) { error("the sample starts from an empty database") }
        Filling(Store(db), measurer, picture).run {
            bibles()
            bag()
            notebook()
            scrapbook()
            covers()
            books()
            places()
            check(saves.status == SaveStatus.Saved) { "the sample was not saved: ${saves.status}" }
        }
    }

    private class Filling(val store: Store, val measurer: TextMeasurer, val pictureBytes: ByteArray) {
        var now = 1_766_000_000_000L
        val sched = Sched()
        val saves = SaveQueue(store, sched)
        val bag = BibleShelf.firstBag(store, Id::new, now).id
        lateinit var bible: Book
        lateinit var chapters: Book
        lateinit var bibleDoc: Document
        lateinit var workshop: Workshop
        lateinit var notes: Book
        lateinit var scraps: Book
        lateinit var notesDoc: Document
        lateinit var hash: String
        lateinit var keepsake: Id

        fun docOf(book: Book) = Document(store, saves, History(book.id, 100), clock = { now++ })
        fun Document.does(book: Book, vararg ops: Op) { perform(Edit(Id.new(), book.id, ops.toList())); sched.runAll() }
        fun Document.undone(book: Book, vararg ops: Op) { does(book, *ops); undo(); sched.runAll() }

        val pen = store.internStyle(BrushStyle(ToolType.PEN, 0xFF1F2A44.toInt(), 0.5f, pressureWidth = true), Id.new())
        val pencil = store.internStyle(BrushStyle(ToolType.PENCIL, 0xFF3C3C40.toInt(), 0.6f, hardness = 0.55f, grain = 0.6f), Id.new())
        val highlighter = store.internStyle(BrushStyle(ToolType.HIGHLIGHTER, 0xFFFFDA4A.toInt(), 4.5f), Id.new())
        val wax = store.internStyle(BrushStyle(ToolType.WAX, 0xFFF5A97F.toInt(), 1.6f), Id.new())

        fun portion(mark: Id, on: Id, x: Double, y: Double, w: Double): InkPortion {
            val n = 12
            val pts = StrokePoints(FloatArray(n) { (w * it / (n - 1)).toFloat() }, FloatArray(n) { it % 3 * 0.4f }, FloatArray(n) { 0.3f + it * 0.05f }, IntArray(n) { it * 8 })
            return InkPortion(Id.new(), mark, on, MmPoint(x, y), MmRect(x - 3, y - 3, x + w + 3, y + 4), StrokeCodec.encode(pts))
        }

        fun ink(on: Id, x: Double, y: Double, style: Id = pen, w: Double = 25.0, note: Id? = null, keepsake: Id? = null): Op.AddMark {
            val m = Mark(Id.new(), Id.new(), style, annotation = note, keepsake = keepsake)
            return Op.AddMark(m, listOf(portion(m.id, on, x, y, w)))
        }

        fun Store.insertPortionOf(page: Surface) = ink(page.id, 20.0, 20.0).let { insertMark(it.mark); it.portions.forEach(::insertPortion) }

        fun surface(book: Book, kind: SurfaceKind, on: Id, w: Double, h: Double) =
            Surface(Id.new(), book.id, kind, parent = on, orderKey = "", size = MmSize(w, h), createdAt = now++, modifiedAt = now)

        fun bibles() {
            val source = BibleImport.import(store, BiblePackage.read { files[it]?.toByteArray() }, Id.new(), now)
            bible = BibleShelf.bind(store, bag, source, BibleBinding(footnoteMarkers = true, marginTexture = "linen"), measurer, now, Id::new)
            chapters = BibleShelf.bind(store, bag, source, BibleBinding(chapterPages = true, justify = false, marginLikePage = true), measurer, now + 1, Id::new)
            bibleDoc = docOf(bible)
            val scrolls = BibleShelf.scrolls(store, bible)
            val page = scrolls[0].surface
            for ((i, style) in listOf(pen, pencil, highlighter, wax).withIndex()) bibleDoc.does(bible, ink(page.id, 30.0, 40.0 + i * 12, style))
            // A note in the margin, one waiting in the wastebasket, and a stroke rubbed out in the middle.
            for (trash in listOf(false, true)) {
                val section = Surface(Id.new(), bible.id, SurfaceKind.MARGIN_SECTION, parent = page.id, orderKey = "", size = null, createdAt = now, modifiedAt = now)
                val note = Annotation(Id.new(), bible.id, page.id, section.id, null, 0xFFC0392B.toInt(), now)
                val linked = ink(page.id, 40.0, 95.0, note = note.id)
                bibleDoc.does(bible, Op.AddAnnotation(note, section), linked)
                bibleDoc.does(bible, ink(section.id, 5.0, 8.0, note = note.id))
                if (trash) bibleDoc.does(bible, Op.SetMarkAnnotation(linked.mark.id, note.id, null), Op.TrashAnnotation(note.id, null, now))
            }
            val rubbed = ink(page.id, 30.0, 110.0, w = 60.0)
            bibleDoc.does(bible, rubbed)
            bibleDoc.does(bible, Op.ReplacePortions(rubbed.portions, listOf(portion(rubbed.mark.id, page.id, 30.0, 110.0, 20.0), portion(rubbed.mark.id, page.id, 70.0, 110.0, 20.0))))
            bibleDoc.does(bible, ink(scrolls[1].surface.id, 30.0, 40.0))
            bibleDoc.does(bible, Op.AddClipping(ScriptureClip(surface(bible, SurfaceKind.SCRIPTURE_CLIPPING, page.id, 80.0, 30.0), bible.id, "PSA", 1, 1, 1, 2, 60.0, 130.0)))
            bibleDoc.does(bible, Op.RemoveMark(rubbed.mark, store.portionsIn(page.id, page.size!!.let { MmRect(0.0, 0.0, it.width, it.height) }).filter { it.mark == rubbed.mark.id }))
            // The last step is undone, so it waits to be redone.
            bibleDoc.undone(bible, ink(page.id, 30.0, 150.0))
        }

        fun bag() {
            StarterBag.seedIfEmpty(store, bag, Id::new, now)
            workshop = Workshop.load(store, bag, saves, { store.internStyle(it, Id.new()) })
            workshop.run {
                val at = contents.liveDividers.first { it.icon == "pen" }.id
                val mine = create(ToolType.PEN, BrushStyle(ToolType.PEN, 0xFF6A4C93.toInt(), 0.7f), Place(at, 40.0, 90.0, 12f))
                setStyle(mine, BrushStyle(ToolType.PEN, 0xFF3E8E7E.toInt(), 0.9f)); move(mine, Place(at, 70.0, 95.0, -8f))
                trash(duplicate(mine)!!)
                val divider = addDivider(0xFF2F6B4F.toInt(), "star"); restyleDivider(divider, argb = 0xFF9B5DE5.toInt()); trashDivider(addDivider(0xFF101114.toInt(), "heart"))
                addSwatch(0xFF123456.toInt())
                toggleQuickSlot(mine)
                val pouch = addContainer(ContainerKind.POUCH, "canvas", 0xFF8B5A2B.toInt(), Place(divider, 30.0, 30.0))
                putIn(duplicate(mine)!!, pouch); restyleContainer(pouch, "leather", 0xFF6B4F2A.toInt())
                trashContainer(addContainer(ContainerKind.PEN_ROLL, "leather", 0xFF6B4F2A.toInt(), Place(divider, 90.0, 30.0)))
                val line = LabelInk.Stroke(0xFF102030.toInt(), 0.6f, floatArrayOf(4f, 5f, 10f, 9f, 18f, 5f))
                for (owner in listOf(divider, mine, bag)) setLabel(owner, LabelInk(listOf(line)))
                setLabel(BagInk.faceOf(divider), LabelInk.BLANK.plus(LabelInk.Stroke(0xFF102030.toInt(), 0.5f, floatArrayOf(10f, 12f, 40f, 14f), pen, floatArrayOf(0.4f, 0.8f), intArrayOf(0, 90))))
                setLabel(bible.id, LabelInk.BLANK.plus(LabelInk.Stroke(0xFFEDE3C8.toInt(), 0.5f, floatArrayOf(20f, 30f, 70f, 34f))))
                undo()
            }
            sched.runAll()
        }

        fun notebook() {
            notes = NotebookShelf.newDraft(store, bag, NotebookBinding(), now, Id::new)
            val first = NotebookShelf.bind(store, notes.id, now, Id::new)
            NotebookShelf.newDraft(store, bag, NotebookBinding(), now, Id::new)
            val thrown = NotebookShelf.newDraft(store, bag, NotebookBinding(), now, Id::new)
            store.insertPortionOf(NotebookShelf.bind(store, thrown.id, now, Id::new)); store.setBookTrashed(thrown.id, now)
            notesDoc = docOf(notes)
            val doc = notesDoc
            val stored = store.surfaces(notes.id).filter { it.kind == SurfaceKind.PAGE }
            NotebookShelf.pages(doc, notes.id, NotebookBinding(), null, now, Id::new).waiting?.let { doc.does(notes, Op.AddSurface(it), ink(it.id, 20.0, 60.0)) }
            doc.does(notes, ink(first.id, 20.0, 20.0, pencil))
            val heading = NotebookShelf.addHeading(doc, notes.id, first, 1, MmRect(15.0, 5.0, 95.0, 15.0), now)
            doc.does(notes, ink(heading.id, 3.0, 5.0))
            NotebookShelf.setHeading(doc, notes.id, heading, heading.copy(level = 2, xMm = 20.0), now)
            // Verses, loose and moved; from the build that could tape them, taped and written on.
            var clip = ScriptureClip(surface(notes, SurfaceKind.SCRIPTURE_CLIPPING, first.id, 80.0, 30.0), bible.id, "GEN", 1, 2, 1, 4, 20.0, 40.0)
            doc.does(notes, Op.AddClipping(clip))
            clip.copy(xMm = 24.0, rotDeg = 3f, taped = true).let { doc.does(notes, Op.SetClipping(clip, it), ink(it.id, 5.0, 25.0)); clip = it }
            val off = ScriptureClip(surface(notes, SurfaceKind.SCRIPTURE_CLIPPING, first.id, 60.0, 20.0), bible.id, "PSA", 2, 1, 2, 3, 20.0, 150.0)
            doc.does(notes, Op.AddClipping(off), ink(off.id, 5.0, 10.0)); doc.does(notes, Op.SetClipping(off, off.copy(trashedAt = now)))
            val words = TypedText(listOf(
                TypedText.Paragraph(listOf(TypedText.Run("On keeping a garden", bold = true)), TypedText.Kind.HEADING, 1),
                TypedText.Paragraph(listOf(TypedText.Run("Water it early, "), TypedText.Run("and walk the rows", italic = true), TypedText.Run(" each day.")))))
            val style = PasteStyle(widthMm = 70.0, source = "A made-up book")
            val set = PasteTypesetter(measurer).typeset(words, style)
            val pasted = PastedText(Id.new(), notes.id, words.encode(), set.encode(), style.encode())
            store.insertPastedText(pasted)
            val scrap = ScriptureClip(surface(notes, SurfaceKind.TEXT_CLIPPING, first.id, set.widthMm, set.heightMm), notes.id, "", 0, 0, 0, 0, 20.0, 90.0, taped = true, pasted = pasted.id)
            doc.does(notes, Op.AddClipping(scrap), ink(scrap.id, 5.0, 10.0))
            doc.does(notes, Op.SetClipping(scrap, scrap.copy(look = ObjectLook(edge = CutEdge.TORN, seed = 3))))
            doc.does(notes, Op.AddClipping(ScriptureClip(surface(notes, SurfaceKind.SCRIPTURE_CLIPPING, first.id, 80.0, 34.0), bible.id, "GEN", 2, 1, 2, 2, 100.0, 90.0, unfinished = true)))
            val lines = PrintedClip(Id.new(), notes.id, set.encode())
            store.insertPrintedClip(lines)
            doc.does(notes, Op.AddClipping(ScriptureClip(surface(notes, SurfaceKind.SCRIPTURE_CLIPPING, first.id, 70.0, set.heightMm), bible.id, "GEN", 1, 3, 1, 4, 20.0, 130.0, printed = lines.id)))
            hash = picture()
            fun put(kind: SurfaceKind, look: ObjectLook, w: Double, h: Double, x: Double, y: Double, keepsake: Id? = null) =
                PlacedObject(surface(notes, kind, first.id, w, h), look, x, y, keepsake = keepsake)
            val photo = put(SurfaceKind.PHOTO, ObjectLook(picture = hash), 40.0, 40.0, 120.0, 20.0)
            doc.does(notes, Op.AddObject(photo), ink(photo.id, 5.0, 5.0))
            doc.does(notes, Op.SetObject(photo, photo.looking(photo.look.copy(crop = MmRect(5.0, 5.0, 35.0, 30.0))).copy(rotDeg = -6f, scale = 1.2f)))
            val gone = put(SurfaceKind.STICKER, ObjectLook(picture = hash), 20.0, 20.0, 150.0, 90.0)
            doc.does(notes, Op.AddObject(put(SurfaceKind.STICKY_NOTE, ObjectLook(paperArgb = 0xFFFFF2A8.toInt()), 50.0, 50.0, 120.0, 120.0)),
                Op.AddObject(put(SurfaceKind.SCRAP, ObjectLook(paperArgb = 0xFFE8D9B5.toInt(), texture = 0.4f), 60.0, 30.0, 20.0, 180.0)),
                Op.AddObject(put(SurfaceKind.STICKER, ObjectLook(picture = hash, borderMm = 1.0), 20.0, 20.0, 150.0, 60.0)),
                Op.AddObject(gone), Op.SetObject(gone, gone.copy(trashedAt = now)),
                Op.AddObject(put(SurfaceKind.TAPE, ObjectLook(tapeEnd = TapeEnd.JAGGED, seed = 7).madeOf(Material.WASHI), 60.0, 12.0, 30.0, 35.0)))
            // One note hangs off the side of the page, and one stroke runs over the page, a photo and the note.
            val hanging = put(SurfaceKind.STICKY_NOTE, ObjectLook(paperArgb = 0xFFCDE7F0.toInt()), 50.0, 50.0, 125.0, 60.0)
            doc.does(notes, Op.AddObject(hanging))
            Mark(Id.new(), Id.new(), pen).let { m -> doc.does(notes, Op.AddMark(m, listOf(portion(m.id, first.id, 90.0, 80.0, 30.0), portion(m.id, photo.id, 5.0, 30.0, 20.0), portion(m.id, hanging.id, 5.0, 20.0, 40.0)))) }
            val letters = LetterTypesetter(measurer).set(TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run("The "), TypedText.Run("Garden", sizeMm = 14f, argb = 0xFF2D5D8A.toInt()))))), LetterSetting(LetterStyle(sizeMm = 9f)))
            val row = PastedText(Id.new(), notes.id, letters.text.encode(), letters.layout.encode(), letters.setting.encode())
            store.insertPastedText(row)
            doc.does(notes, Op.AddObject(put(SurfaceKind.LETTERING, ObjectLook(letters = row.id), letters.widthMm, letters.heightMm, 90.0, 10.0)))
            val tool = workshop.contents.items.first { it.stationery.tool == ToolType.HIGHLIGHTER }.stationery
            keepsake = workshop.makeKeepsake(tool.id, Place(workshop.contents.item(tool.id)!!.place.divider, 30.0, 90.0), 0xFFE8D9B5.toInt())!!
            sched.runAll()
            doc.does(notes, ink(first.id, 20.0, 210.0, tool.style!!, keepsake = keepsake), Op.AddObject(put(SurfaceKind.STICKY_NOTE, ObjectLook(), 30.0, 30.0, 150.0, 180.0, keepsake)))
            bibleDoc.does(bible, ink(BibleShelf.scrolls(store, bible)[0].surface.id, 30.0, 60.0, tool.style!!, keepsake = keepsake))
            // A copied page, a page moved to the front and one deleted; the last step waits to be redone.
            fun pages() = doc.surfaces(notes.id, SurfaceKind.PAGE)
            NotebookShelf.duplicate(doc, notes.id, pages(), first.id, now, Id::new); sched.runAll()
            NotebookShelf.move(doc, notes.id, pages(), pages().last().id, first.id); sched.runAll()
            NotebookShelf.delete(doc, notes.id, pages(), pages()[2].id); sched.runAll()
            doc.undone(notes, ink(first.id, 20.0, 230.0))
        }

        fun picture(): String {
            val bytes = pictureBytes
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            store.insertPicture(Picture(bag, hash, "image/png", 64, 64, bytes.size.toLong(), now))
            return hash
        }


        /**
         * An endless dark canvas with a line of ink in every pen look, and a piece of paper, photo,
         * sticker or strip of tape in every cut, edge, frame, ruling, pattern, material and finish.
         */
        fun scrapbook() {
            scraps = NotebookShelf.newDraft(store, bag, NotebookBinding.dark().copy(sizeCode = "custom", widthMm = null, heightMm = null, ruling = "dots", marginLine = true, paperTexture = "linen", coverMaterial = "leather"), now, Id::new)
            val canvas = NotebookShelf.bind(store, scraps.id, now, Id::new)
            val doc = docOf(scraps)
            INKS.forEachIndexed { i, style -> doc.does(scraps, ink(canvas.id, 20.0, 20.0 + i * 10, store.internStyle(style, Id.new()), 60.0)) }
            LOOKS.forEachIndexed { i, (kind, look) ->
                val shown = if (kind == SurfaceKind.PHOTO || look.pattern == SheetPattern.PICTURE) look.copy(picture = hash) else look
                val o = PlacedObject(surface(scraps, kind, canvas.id, 45.0, if (kind == SurfaceKind.TAPE) 15.0 else 35.0), shown, 100.0 + i % 6 * 60, 20.0 + i / 6 * 60, rotDeg = i % 5 * 4f - 8, scale = 1f + i % 3 * 0.1f, taped = i % 7 == 0).looking(shown)
                doc.does(scraps, Op.AddObject(o), ink(o.id, 6.0, 8.0))
            }
            LetterTreatment.entries.forEachIndexed { i, t ->
                val l = LetterTypesetter(measurer).set(TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run("Harvest"))))), LetterSetting(LetterStyle("lexend", 9f, LetterStyle.GOLD, 600, italic = i == 1, spacing = 0.05f, align = LetterAlign.entries[i % 3], treatment = t)))
                val row = PastedText(Id.new(), scraps.id, l.text.encode(), l.layout.encode(), l.setting.encode())
                store.insertPastedText(row)
                doc.does(scraps, Op.AddObject(PlacedObject(surface(scraps, SurfaceKind.LETTERING, canvas.id, l.widthMm, l.heightMm), ObjectLook(letters = row.id), 20.0 + i * 70, 420.0)))
            }
            // Bound books changed afterwards (CREATE-12): the scrapbook light with its pale ink readable, and a Bible dark.
            Rebinding.change(store, scraps.id, NotebookShelf.binding(store, scraps.id)!!.copy(paperArgb = 0xFFFBF7EC.toInt(), rulingArgb = 0x553A6EA5, pageNumbers = false, inkReads = true), now++)
            Rebinding.change(store, chapters.id, BibleShelf.binding(store, chapters.id)!!.withLook(night = true).copy(inkReads = true, marginRuling = "dots", pageLeftMm = 12.0, pageRightMm = 40.0), now++)
            // Things lie in the Bible and its margin too.
            val scroll = BibleShelf.scrolls(store, bible)[0].surface
            val section = store.annotations(scroll.id).first { it.trashedAt == null }.section
            for ((kind, on) in listOf(SurfaceKind.PHOTO to scroll.id, SurfaceKind.STICKER to scroll.id, SurfaceKind.TAPE to scroll.id, SurfaceKind.STICKY_NOTE to section)) {
                val look = when (kind) { SurfaceKind.TAPE -> ObjectLook(tapeEnd = TapeEnd.SQUARE).madeOf(Material.WASHI); SurfaceKind.STICKY_NOTE -> ObjectLook(); else -> ObjectLook(picture = hash) }
                val o = PlacedObject(surface(bible, kind, on, 25.0, if (kind == SurfaceKind.TAPE) 12.0 else 25.0), look, if (on == section) 10.0 else 60.0, if (on == section) 14.0 else 190.0 + kind.ordinal * 8, 5f).looking(look)
                bibleDoc.does(bible, Op.AddObject(o), ink(o.id, 4.0, 6.0))
            }
        }

        /** Stickers, tape and lettering on a cover, a spine out, and one taken off again. */
        fun covers() {
            val sticker = Decor.Piece(Decor.item(Id.new(), bible.id, SurfaceKind.STICKER, ObjectLook(picture = hash, borderMm = 1.0), MmSize(20.0, 20.0), 30.0, 40.0, 10f), LabelInk.BLANK.plus(LabelInk.Stroke(0xFF102030.toInt(), 0.5f, floatArrayOf(2f, 2f, 9f, 6f))))
            val tape = Decor.Piece(Decor.item(Id.new(), bible.id, SurfaceKind.TAPE, ObjectLook(tapeEnd = TapeEnd.SKEW).madeOf(Material.WASHI), MmSize(40.0, 12.0), 20.0, 80.0))
            val title = LetterTypesetter(measurer).set(TypedText(listOf(TypedText.Paragraph(listOf(TypedText.Run("Sample"))))), LetterSetting(LetterStyle(sizeMm = 12f), stacked = true))
            workshop.setDecor(bible.id, Decor.NONE.plus(sticker).plus(tape).plus(Decor.lettering(Id.new(), bible.id, title, 30.0, 100.0, 0f, 1f)))
            workshop.setDecor(bible.id, Decor.decode(workshop.contents.decorOn(bible.id), bible.id).without(setOf(sticker.id)))
            workshop.standSpineOut(notes.id, true)
            workshop.setDecor(bag, Decor.NONE.plus(Decor.Piece(Decor.item(Id.new(), bag, SurfaceKind.STICKER, ObjectLook(picture = hash), MmSize(20.0, 20.0), 30.0, 20.0))))
            // Every kind of thing on a notebook's cover, with a Keepsake's mark; and something on a spine and a divider.
            val kept = LabelInk.BLANK.plus(LabelInk.Stroke(0xFFE8D9B5.toInt(), 2f, floatArrayOf(2f, 3f, 12f, 4f), highlighter, keepsake = keepsake))
            val kinds = listOf(SurfaceKind.PHOTO, SurfaceKind.STICKY_NOTE, SurfaceKind.SCRAP, SurfaceKind.STICKER)
            workshop.setDecor(scraps.id, kinds.foldIndexed(Decor.NONE) { i, d, k -> d.plus(Decor.Piece(Decor.item(Id.new(), scraps.id, k, if (k == SurfaceKind.PHOTO) ObjectLook(picture = hash) else ObjectLook(), MmSize(18.0, 18.0), 10.0 + i % 2 * 24, 14.0 + i / 2 * 30), kept)) })
            val pens = workshop.contents.liveDividers.first { it.icon == "pen" }.id
            for (on in listOf(BagInk.spineOf(scraps.id), BagInk.faceOf(pens))) workshop.setDecor(on, Decor.NONE.plus(Decor.Piece(Decor.item(Id.new(), on, SurfaceKind.STICKER, ObjectLook(paperArgb = 0xFFE0607E.toInt()), MmSize(9.0, 9.0), 2.0, 20.0))))
            workshop.setLabel(notes.id, LabelInk.BLANK.plus(LabelInk.Stroke(0xFFEDE3C8.toInt(), 0.6f, floatArrayOf(12f, 30f, 48f, 33f), pen)))
            workshop.setLabel(BagInk.spineOf(notes.id), LabelInk.BLANK.plus(LabelInk.Stroke(0xFFEDE3C8.toInt(), 0.5f, floatArrayOf(3f, 20f, 6f, 40f))))
            // Every kind of holder and tool; the bag's first things have most of them.
            workshop.run {
                for ((i, k) in listOf(ContainerKind.POCKET to "leather", ContainerKind.LOOP to "canvas", ContainerKind.POUCH to "mesh").withIndex()) {
                    val c = addContainer(k.first, k.second, 0xFF35524A.toInt(), Place(pens, 40.0 + i * 50, 120.0))
                    if (k.first == ContainerKind.POCKET) setLabel(c, LabelInk.BLANK.plus(LabelInk.Stroke(0xFF102030.toInt(), 0.5f, floatArrayOf(5f, 25f, 25f, 28f))))
                    putIn(create(ToolType.PEN, INKS[i], Place(pens, 20.0, 60.0)), c)
                }
                // The one ruler and the one eraser in every look they come in; each look stays in the style table.
                RulerMaterial.entries.forEachIndexed { i, m -> setStyle(contents.ruler!!.stationery.id, RulerStyle(m, finish = Finish.entries[i % 4], ticks = i != 1, lengthMm = if (i == 2) RulerStyle.LONG_MM else RulerStyle.SHORT_MM)) }
                EraserStyle.PATTERNS.forEachIndexed { i, p -> setStyle(contents.eraser!!.stationery.id, EraserStyle(EraserKind.entries[i % 3], pattern = p)) }
                keepSticker(Sheet(ObjectLook(picture = hash, borderMm = 1.5, finish = Finish.GLITTER), MmSize(22.0, 22.0)), Place(pens, 50.0, 50.0))
                create(ToolType.TAPE, Sheet(ObjectLook(picture = hash, pattern = SheetPattern.PICTURE, tapeEnd = TapeEnd.ROUND).madeOf(Material.WASHI), MmSize(60.0, 15.0)), Place(pens, 60.0, 60.0))
                // A Keepsake in the wastebasket with its pocket.
                val spare = makeKeepsake(create(ToolType.PEN, INKS[0], Place(pens, 20.0, 60.0)), Place(pens, 90.0, 60.0), 0xFFF3E9CF.toInt())!!
                trashContainer(spare)
                placeBook(notes.id, Place(pens, 120.0, 40.0, -7f), emptyList(), spineOut = false)
                standSpineOut(scraps.id, true); toggleQuickSlot(contents.items.first { it.stationery.tool == ToolType.STICKER && it.stationery.trashedAt == null }.stationery.id)
                addSwatch(0xFF654321.toInt()); undo()
            }
            sched.runAll()
        }

        /** A Bible in the wastebasket and one thrown away for good, both with verses cut from them in a notebook. */
        fun books() {
            val source = bible.textSource!!
            val doc = notesDoc
            val page = store.surfaces(notes.id).first { it.kind == SurfaceKind.PAGE }
            for (gone in listOf(false, true)) {
                val b = BibleShelf.bind(store, bag, source, BibleBinding.NIGHT.copy(verseNumbers = BibleBinding.VerseNumbers.MARGIN, verseLayout = BibleBinding.VerseLayout.VERSE_PER_LINE, redLetters = true, xrefLetters = true, bodyFamily = "literata"), measurer, now++, Id::new)
                store.insertPortionOf(BibleShelf.scrolls(store, b)[0].surface)
                doc.does(notes, Op.AddClipping(ScriptureClip(surface(notes, SurfaceKind.SCRIPTURE_CLIPPING, page.id, 60.0, 24.0), b.id, "GEN", 1, 6, 1, 7, if (gone) 80.0 else 10.0, 184.0)))
                BibleShelf.trash(store, b, null, now)
                if (gone) BibleShelf.dispose(store, store.books(bag).first { it.id == b.id })
            }
        }

        /** Where the owner was, as the study screen saves it. */
        fun places() {
            store.setMeta(Settings.LAST_BIBLE, bible.id.toString())
            store.setMeta(Settings.defaultBible(bag), bible.id.toString())
            store.setMeta(Settings.position(bible.id), "GEN,20.0,6.0,0.0")
            store.setMeta(Settings.notebookPlace(notes.id), "0,10.0,5.0,0.0")
            store.setMeta(Settings.history(bag), NavHistory().apply { push(NavLocation("${bible.id}:PSA", 30.0, 6f, 0.0)); push(NavLocation("${bible.id}:GEN", 60.0, 6f, 0.0, link = true)) }.encode())
            store.setMeta(Settings.split(portrait = false), "0.6,false")
            store.setMeta(Settings.HEADING_LEVEL, "2")
            store.setMeta(Settings.ERASER_DP, "14.0")
            store.setMeta(Settings.satchel(bag), SatchelLook(SatchelLook.Material.CANVAS, 0xFF2E4A62.toInt()).encode())
        }
    }
}
