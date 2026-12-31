package app.gumpaper.core.edit

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.MmSize
import app.gumpaper.core.bag.BagStroke
import app.gumpaper.core.bag.InkOn
import app.gumpaper.core.bag.KeptOn
import app.gumpaper.core.model.Annotation
import app.gumpaper.core.model.Container
import app.gumpaper.core.model.ContainerKind
import app.gumpaper.core.model.Divider
import app.gumpaper.core.model.Face
import app.gumpaper.core.model.Heading
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.LookCodec
import app.gumpaper.core.model.Mark
import app.gumpaper.core.model.ObjectLook
import app.gumpaper.core.model.Outline
import app.gumpaper.core.model.Place
import app.gumpaper.core.model.PlacedObject
import app.gumpaper.core.model.ScriptureClip
import app.gumpaper.core.model.Stationery
import app.gumpaper.core.model.Surface
import app.gumpaper.core.model.SurfaceKind
import app.gumpaper.core.model.ToolType
import app.gumpaper.core.model.codeOf
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Durable encoding of an [Edit] for the undo log. Format 1; op tags are fixed forever and new
 * ops get new tags. Stored ink inside an edit keeps its StrokeCodec bytes unchanged.
 */
object EditCodec {
    /** 2 adds the surface outline (ENG-15); 3 a clipping's taped flag (WU-23); 4 a pasted clipping's text (WU-33); 5 a clipping's shape, edge and frame (WU-26); 6 a placed object's Keepsake (WU-28); 7 whether a clipping is unfinished (CLIP-14, PASTE-03). 8 leaves the verses out of pasted text and adds a finished clipping's printed lines. 9 adds changes to a bound book (CREATE-12). Older edits still decode. */
    private const val FORMAT = 9
    private const val ADD_MARK = 1
    private const val REMOVE_MARK = 2
    private const val REPLACE_PORTIONS = 3
    private const val SET_MARK_ANNOTATION = 4
    private const val ADD_ANNOTATION = 5
    private const val REMOVE_ANNOTATION = 6
    private const val TRASH_ANNOTATION = 7
    private const val ADD_STATIONERY = 8
    private const val REMOVE_STATIONERY = 9
    private const val SET_STATIONERY_STYLE = 10
    private const val TRASH_STATIONERY = 11
    private const val MOVE_ITEM = 12
    private const val ADD_DIVIDER = 13
    private const val REMOVE_DIVIDER = 14
    private const val SET_DIVIDER = 15
    private const val ADD_SWATCH = 16
    private const val REMOVE_SWATCH = 17
    private const val SET_QUICK_SLOTS = 18
    private const val ADD_CONTAINER = 19
    private const val REMOVE_CONTAINER = 20
    private const val SET_CONTAINER = 21
    private const val SET_KEPT = 40
    private const val SET_INK = 41
    private const val SET_BINDING = 42
    // 22 was a value of the old label table, whose kind only its key told; its undo steps ended with it (schema 20).
    private const val ADD_SURFACE = 23
    private const val REMOVE_SURFACE = 24
    private const val SET_SURFACE_ORDER = 25
    private const val ADD_CLIPPING = 26
    private const val REMOVE_CLIPPING = 27
    private const val SET_CLIPPING = 28
    // 28 to 31: scripture clippings in notebooks (WU-23).
    private const val ADD_HEADING = 32
    private const val REMOVE_HEADING = 33
    private const val SET_HEADING = 34
    private const val ADD_OBJECT = 35
    private const val REMOVE_OBJECT = 36
    private const val SET_OBJECT = 37
    private const val SET_KEEPSAKE = 38
    private const val TRASH_SURFACE = 39

    fun encode(e: Edit): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { o ->
            o.writeByte(FORMAT)
            o.id(e.action); o.id(e.workspace)
            o.writeInt(e.ops.size)
            for (op in e.ops) when (op) {
                is Op.AddMark -> { o.writeByte(ADD_MARK); o.mark(op.mark); o.portions(op.portions) }
                is Op.RemoveMark -> { o.writeByte(REMOVE_MARK); o.mark(op.mark); o.portions(op.portions) }
                is Op.ReplacePortions -> { o.writeByte(REPLACE_PORTIONS); o.portions(op.removed); o.portions(op.added) }
                is Op.SetMarkAnnotation -> { o.writeByte(SET_MARK_ANNOTATION); o.id(op.mark); o.idOrNull(op.from); o.idOrNull(op.to) }
                is Op.AddAnnotation -> { o.writeByte(ADD_ANNOTATION); o.note(op.note); o.surface(op.section) }
                is Op.RemoveAnnotation -> { o.writeByte(REMOVE_ANNOTATION); o.note(op.note); o.surface(op.section) }
                is Op.TrashAnnotation -> { o.writeByte(TRASH_ANNOTATION); o.id(op.note); o.longOrNull(op.from); o.longOrNull(op.to) }
                is Op.AddStationery -> { o.writeByte(ADD_STATIONERY); o.stationery(op.item); o.place(op.place) }
                is Op.RemoveStationery -> { o.writeByte(REMOVE_STATIONERY); o.stationery(op.item); o.place(op.place) }
                is Op.SetStationeryStyle -> { o.writeByte(SET_STATIONERY_STYLE); o.id(op.item); o.idOrNull(op.from); o.idOrNull(op.to) }
                is Op.SetKeepsake -> { o.writeByte(SET_KEEPSAKE); o.id(op.bag); o.id(op.item); o.idOrNull(op.from); o.idOrNull(op.to) }
                is Op.TrashStationery -> { o.writeByte(TRASH_STATIONERY); o.id(op.item); o.longOrNull(op.from); o.longOrNull(op.to) }
                is Op.MoveItem -> { o.writeByte(MOVE_ITEM); o.id(op.item); o.place(op.from); o.place(op.to) }
                is Op.AddDivider -> { o.writeByte(ADD_DIVIDER); o.divider(op.divider) }
                is Op.RemoveDivider -> { o.writeByte(REMOVE_DIVIDER); o.divider(op.divider) }
                is Op.SetDivider -> { o.writeByte(SET_DIVIDER); o.divider(op.from); o.divider(op.to) }
                is Op.AddSwatch -> { o.writeByte(ADD_SWATCH); o.id(op.bag); o.writeInt(op.index); o.writeInt(op.argb) }
                is Op.RemoveSwatch -> { o.writeByte(REMOVE_SWATCH); o.id(op.bag); o.writeInt(op.index); o.writeInt(op.argb) }
                is Op.SetQuickSlots -> { o.writeByte(SET_QUICK_SLOTS); o.id(op.bag); o.ids(op.from); o.ids(op.to) }
                is Op.AddContainer -> { o.writeByte(ADD_CONTAINER); o.container(op.container); o.place(op.place) }
                is Op.RemoveContainer -> { o.writeByte(REMOVE_CONTAINER); o.container(op.container); o.place(op.place) }
                is Op.SetContainer -> { o.writeByte(SET_CONTAINER); o.container(op.from); o.container(op.to) }
                is Op.SetInk, is Op.SetKept -> o.onBag(op)
                is Op.AddClipping -> { o.writeByte(ADD_CLIPPING); o.clip(op.clip) }
                is Op.RemoveClipping -> { o.writeByte(REMOVE_CLIPPING); o.clip(op.clip) }
                is Op.SetClipping -> { o.writeByte(SET_CLIPPING); o.clip(op.from); o.clip(op.to) }
                is Op.AddObject -> { o.writeByte(ADD_OBJECT); o.placed(op.item) }
                is Op.RemoveObject -> { o.writeByte(REMOVE_OBJECT); o.placed(op.item) }
                is Op.SetObject -> { o.writeByte(SET_OBJECT); o.placed(op.from); o.placed(op.to) }
                is Op.AddSurface -> { o.writeByte(ADD_SURFACE); o.surface(op.surface) }
                is Op.RemoveSurface -> { o.writeByte(REMOVE_SURFACE); o.surface(op.surface) }
                is Op.SetSurfaceOrder -> { o.writeByte(SET_SURFACE_ORDER); o.id(op.surface); o.writeUTF(op.from); o.writeUTF(op.to) }
                is Op.TrashSurface -> { o.writeByte(TRASH_SURFACE); o.surface(op.surface); o.longOrNull(op.from); o.longOrNull(op.to) }
                is Op.AddHeading, is Op.RemoveHeading, is Op.SetHeading -> o.onHeading(op)
                is Op.SetBinding -> { o.writeByte(SET_BINDING); o.id(op.book); o.choices(op.from); o.choices(op.to) }
            }
        }
        return bytes.toByteArray()
    }

    fun decode(b: ByteArray): Edit = DataInputStream(ByteArrayInputStream(b)).use { i ->
        val format = i.readUnsignedByte()
        require(format in 1..FORMAT) { "unknown edit format $format" }
        val outlines = format >= 2
        val action = i.id(); val workspace = i.id()
        val n = i.readInt()
        val ops = List(n) {
            when (val tag = i.readUnsignedByte()) {
                ADD_MARK -> Op.AddMark(i.mark(), i.portions())
                REMOVE_MARK -> Op.RemoveMark(i.mark(), i.portions())
                REPLACE_PORTIONS -> Op.ReplacePortions(i.portions(), i.portions())
                SET_MARK_ANNOTATION -> Op.SetMarkAnnotation(i.id(), i.idOrNull(), i.idOrNull())
                ADD_ANNOTATION -> Op.AddAnnotation(i.note(), i.surface(outlines))
                REMOVE_ANNOTATION -> Op.RemoveAnnotation(i.note(), i.surface(outlines))
                TRASH_ANNOTATION -> Op.TrashAnnotation(i.id(), i.longOrNull(), i.longOrNull())
                ADD_STATIONERY -> Op.AddStationery(i.stationery(), i.place())
                REMOVE_STATIONERY -> Op.RemoveStationery(i.stationery(), i.place())
                SET_STATIONERY_STYLE -> Op.SetStationeryStyle(i.id(), i.idOrNull(), i.idOrNull())
                SET_KEEPSAKE -> Op.SetKeepsake(i.id(), i.id(), i.idOrNull(), i.idOrNull())
                TRASH_STATIONERY -> Op.TrashStationery(i.id(), i.longOrNull(), i.longOrNull())
                MOVE_ITEM -> Op.MoveItem(i.id(), i.place(), i.place())
                ADD_DIVIDER -> Op.AddDivider(i.divider())
                REMOVE_DIVIDER -> Op.RemoveDivider(i.divider())
                SET_DIVIDER -> Op.SetDivider(i.divider(), i.divider())
                ADD_SWATCH -> Op.AddSwatch(i.id(), i.readInt(), i.readInt())
                REMOVE_SWATCH -> Op.RemoveSwatch(i.id(), i.readInt(), i.readInt())
                SET_QUICK_SLOTS -> Op.SetQuickSlots(i.id(), i.ids(), i.ids())
                ADD_CONTAINER -> Op.AddContainer(i.container(), i.place())
                REMOVE_CONTAINER -> Op.RemoveContainer(i.container(), i.place())
                SET_CONTAINER -> Op.SetContainer(i.container(), i.container())
                SET_INK -> Op.SetInk(i.id(), InkOn(i.id(), i.idOrNull()), i.bagStrokes(), i.bagStrokes())
                SET_KEPT -> Op.SetKept(i.id(), KeptOn(i.id(), codeOf(i.readUTF())), i.blob(), i.blob())
                ADD_CLIPPING -> Op.AddClipping(i.clip(format))
                REMOVE_CLIPPING -> Op.RemoveClipping(i.clip(format))
                SET_CLIPPING -> Op.SetClipping(i.clip(format), i.clip(format))
                ADD_OBJECT -> Op.AddObject(i.placed(format))
                REMOVE_OBJECT -> Op.RemoveObject(i.placed(format))
                SET_OBJECT -> Op.SetObject(i.placed(format), i.placed(format))
                ADD_SURFACE -> Op.AddSurface(i.surface(outlines))
                REMOVE_SURFACE -> Op.RemoveSurface(i.surface(outlines))
                SET_SURFACE_ORDER -> Op.SetSurfaceOrder(i.id(), i.readUTF(), i.readUTF())
                TRASH_SURFACE -> Op.TrashSurface(i.surface(outlines), i.longOrNull(), i.longOrNull())
                ADD_HEADING -> Op.AddHeading(i.heading(outlines))
                REMOVE_HEADING -> Op.RemoveHeading(i.heading(outlines))
                SET_HEADING -> Op.SetHeading(i.heading(outlines), i.heading(outlines))
                SET_BINDING -> Op.SetBinding(i.id(), i.choices(), i.choices())
                else -> error("unknown op tag $tag")
            }
        }
        require(i.read() == -1) { "trailing bytes in edit" }
        Edit(action, workspace, ops)
    }

    private fun DataOutputStream.str(v: String?) { writeBoolean(v != null); if (v != null) writeUTF(v) }
    private fun DataInputStream.str(): String? = if (readBoolean()) readUTF() else null
    private fun DataOutputStream.choices(m: Map<String, String?>) { writeInt(m.size); for ((k, v) in m) { writeUTF(k); str(v) } }
    private fun DataInputStream.choices(): Map<String, String?> = List(readInt()) { readUTF() to str() }.toMap()
    private fun DataOutputStream.blob(v: ByteArray?) { writeInt(v?.size ?: -1); if (v != null) write(v) }
    private fun DataInputStream.blob(): ByteArray? { val n = readInt(); return if (n < 0) null else ByteArray(n).also { readFully(it) } }
    private fun DataOutputStream.longOrNull(v: Long?) { writeBoolean(v != null); if (v != null) writeLong(v) }
    private fun DataInputStream.longOrNull(): Long? = if (readBoolean()) readLong() else null

    private fun DataOutputStream.container(c: Container) {
        id(c.id); id(c.bag); writeUTF(c.kind.code); writeUTF(c.material); writeInt(c.argb); writeLong(c.createdAt); longOrNull(c.trashedAt)
    }
    private fun DataInputStream.container() = Container(id(), id(), codeOf<ContainerKind>(readUTF()), readUTF(), readInt(), readLong(), longOrNull())

    private fun DataOutputStream.clip(c: ScriptureClip) {
        surface(c.surface); idOrNull(c.pasted)
        if (c.pasted == null) {
            id(c.sourceBook); writeUTF(c.bookCode)
            writeShort(c.fromChapter); writeShort(c.fromVerse); writeShort(c.toChapter); writeShort(c.toVerse); idOrNull(c.printed)
        }
        writeDouble(c.xMm); writeDouble(c.yMm); writeFloat(c.rotDeg); writeFloat(c.scale); longOrNull(c.trashedAt)
        writeBoolean(c.taped); blob(LookCodec.encode(c.look).toByteArray()); writeBoolean(c.unfinished)
    }
    private fun DataInputStream.clip(format: Int): ScriptureClip {
        if (format < 8) return olderClip(format)
        val surface = surface(true); val pasted = idOrNull()
        val c = if (pasted != null) ScriptureClip.ofPasted(surface, pasted, 0.0, 0.0)
            else ScriptureClip(surface, id(), readUTF(), readUnsignedShort(), readUnsignedShort(), readUnsignedShort(), readUnsignedShort(), 0.0, 0.0, printed = idOrNull())
        return c.copy(xMm = readDouble(), yMm = readDouble(), rotDeg = readFloat(), scale = readFloat(), trashedAt = longOrNull(), taped = readBoolean(),
            look = LookCodec.decode(String(blob()!!)), unfinished = readBoolean())
    }
    /** Format 3 and later store whether the clipping is taped (WU-23), 4 its pasted text (WU-33), 5 its look (WU-26), 7 whether it is unfinished: one from before that is finished (CLIP-14). */
    private fun DataInputStream.olderClip(format: Int) = ScriptureClip(
        surface(true), id(), readUTF(), readUnsignedShort(), readUnsignedShort(), readUnsignedShort(), readUnsignedShort(),
        readDouble(), readDouble(), readFloat(), readFloat(), longOrNull(), if (format >= 3) readBoolean() else false,
        if (format >= 4) idOrNull() else null,
        if (format >= 5) LookCodec.decode(String(blob()!!)) else ObjectLook(),
        if (format >= 7) readBoolean() else false,
    )
    // A look can hold a traced cut, longer than writeUTF allows, so it goes as bytes.
    private fun DataOutputStream.placed(p: PlacedObject) {
        surface(p.surface); blob(LookCodec.encode(p.look).toByteArray())
        writeDouble(p.xMm); writeDouble(p.yMm); writeFloat(p.rotDeg); writeFloat(p.scale); longOrNull(p.trashedAt); writeBoolean(p.taped); idOrNull(p.keepsake)
    }
    /** Format 6 and later store which Keepsake it came from (WU-28). */
    private fun DataInputStream.placed(format: Int) = PlacedObject(
        surface(true), LookCodec.decode(String(blob()!!)), readDouble(), readDouble(), readFloat(), readFloat(), longOrNull(), readBoolean(),
        if (format >= 6) idOrNull() else null,
    )

    private fun DataOutputStream.heading(h: Heading) { surface(h.surface); writeByte(h.level); writeDouble(h.xMm); writeDouble(h.yMm); longOrNull(h.trashedAt) }
    private fun DataInputStream.heading(outlines: Boolean) = Heading(surface(outlines), readUnsignedByte(), readDouble(), readDouble(), longOrNull())

    private fun DataOutputStream.onHeading(op: Op) = when (op) {
        is Op.AddHeading -> { writeByte(ADD_HEADING); heading(op.heading) }
        is Op.RemoveHeading -> { writeByte(REMOVE_HEADING); heading(op.heading) }
        is Op.SetHeading -> { writeByte(SET_HEADING); heading(op.from); heading(op.to) }
        else -> error("${op::class.simpleName} is not about a heading")
    }

    /** A change to what the bag wears. */
    private fun DataOutputStream.onBag(op: Op) = when (op) {
        is Op.SetInk -> { writeByte(SET_INK); id(op.bag); id(op.on.wearer); idOrNull(op.on.thing); bagStrokes(op.removed); bagStrokes(op.added) }
        is Op.SetKept -> { writeByte(SET_KEPT); id(op.bag); id(op.on.wearer); writeUTF(op.on.what.code); blob(op.from); blob(op.to) }
        else -> error("${op::class.simpleName} is not about what the bag wears")
    }

    private fun DataOutputStream.bagStrokes(l: List<BagStroke>) {
        writeInt(l.size)
        for (s in l) {
            id(s.id); writeLong(s.order); writeInt(s.argb); writeFloat(s.widthMm); idOrNull(s.style); idOrNull(s.keepsake)
            writeDouble(s.origin.x); writeDouble(s.origin.y); blob(s.points)
        }
    }
    private fun DataInputStream.bagStrokes(): List<BagStroke> =
        List(readInt()) { BagStroke(id(), readLong(), readInt(), readFloat(), idOrNull(), idOrNull(), MmPoint(readDouble(), readDouble()), blob()!!) }

    private fun DataOutputStream.ids(l: List<Id>) { writeInt(l.size); l.forEach { id(it) } }
    private fun DataInputStream.ids(): List<Id> = List(readInt()) { id() }

    private fun DataOutputStream.stationery(s: Stationery) {
        id(s.id); id(s.bag); writeUTF(s.tool.code); idOrNull(s.style); idOrNull(s.keepsake); writeLong(s.createdAt); longOrNull(s.trashedAt)
    }
    private fun DataInputStream.stationery() = Stationery(id(), id(), codeOf<ToolType>(readUTF()), idOrNull(), idOrNull(), readLong(), longOrNull())

    private fun DataOutputStream.place(p: Place) { id(p.divider); writeDouble(p.xMm); writeDouble(p.yMm); writeFloat(p.rotDeg); idOrNull(p.container) }
    private fun DataInputStream.place() = Place(id(), readDouble(), readDouble(), readFloat(), idOrNull())

    private fun DataOutputStream.divider(d: Divider) {
        id(d.id); id(d.bag); writeUTF(d.orderKey); writeInt(d.argb); writeUTF(d.icon); writeFloat(d.tabX); writeLong(d.createdAt); longOrNull(d.trashedAt)
    }
    private fun DataInputStream.divider() = Divider(id(), id(), readUTF(), readInt(), readUTF(), readFloat(), readLong(), longOrNull())

    private fun DataOutputStream.note(a: Annotation) {
        id(a.id); id(a.book); id(a.scroll); id(a.section); str(a.start); writeInt(a.argb); writeLong(a.createdAt); longOrNull(a.trashedAt)
    }
    private fun DataInputStream.note() = Annotation(id(), id(), id(), id(), str(), readInt(), readLong(), longOrNull())

    private fun DataOutputStream.surface(s: Surface) {
        id(s.id); id(s.book); writeUTF(s.kind.code); writeUTF(s.face.code); idOrNull(s.parent); writeUTF(s.orderKey)
        writeBoolean(s.size != null); s.size?.let { writeDouble(it.width); writeDouble(it.height) }
        writeLong(s.createdAt); writeLong(s.modifiedAt); str(s.division)
        val o = s.outline?.encode()
        writeBoolean(o != null); if (o != null) { writeInt(o.size); write(o) }
    }
    /** [outlines]: the edit stores surface outlines (format 2 and later). */
    private fun DataInputStream.surface(outlines: Boolean) = Surface(
        id(), id(), codeOf<SurfaceKind>(readUTF()), codeOf<Face>(readUTF()), idOrNull(), readUTF(),
        if (readBoolean()) MmSize(readDouble(), readDouble()) else null, readLong(), readLong(), str(),
        if (outlines && readBoolean()) Outline.decode(ByteArray(readInt()).also { readFully(it) }) else null,
    )

    private fun DataOutputStream.id(id: Id) { writeLong(id.hi); writeLong(id.lo) }
    private fun DataOutputStream.idOrNull(id: Id?) { writeBoolean(id != null); if (id != null) id(id) }
    private fun DataInputStream.id() = Id.of(readLong(), readLong())
    private fun DataInputStream.idOrNull() = if (readBoolean()) id() else null

    private fun DataOutputStream.mark(m: Mark) { id(m.id); id(m.action); id(m.style); idOrNull(m.annotation); idOrNull(m.keepsake) }
    private fun DataInputStream.mark() = Mark(id(), id(), id(), idOrNull(), idOrNull())

    private fun DataOutputStream.portions(ps: List<InkPortion>) {
        writeInt(ps.size)
        for (p in ps) {
            id(p.id); id(p.mark); id(p.surface)
            writeDouble(p.origin.x); writeDouble(p.origin.y)
            writeDouble(p.bounds.minX); writeDouble(p.bounds.minY); writeDouble(p.bounds.maxX); writeDouble(p.bounds.maxY)
            writeInt(p.points.size); write(p.points)
        }
    }

    private fun DataInputStream.portions(): List<InkPortion> = List(readInt()) {
        val id = id(); val mark = id(); val surface = id()
        val origin = MmPoint(readDouble(), readDouble())
        val bounds = MmRect(readDouble(), readDouble(), readDouble(), readDouble())
        val pts = ByteArray(readInt()).also { readFully(it) }
        InkPortion(id, mark, surface, origin, bounds, pts)
    }
}
