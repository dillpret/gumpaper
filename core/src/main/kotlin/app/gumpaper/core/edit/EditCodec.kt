package app.gumpaper.core.edit

import app.gumpaper.core.Id
import app.gumpaper.core.MmPoint
import app.gumpaper.core.MmRect
import app.gumpaper.core.model.InkPortion
import app.gumpaper.core.model.Mark
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Durable encoding of an [Edit] for the undo log. Format 1; op tags are fixed forever and new
 * ops get new tags. Stored ink inside an edit keeps its StrokeCodec bytes unchanged.
 */
object EditCodec {
    private const val FORMAT = 1
    private const val ADD_MARK = 1
    private const val REMOVE_MARK = 2
    private const val REPLACE_PORTIONS = 3
    private const val SET_MARK_ANNOTATION = 4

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
            }
        }
        return bytes.toByteArray()
    }

    fun decode(b: ByteArray): Edit = DataInputStream(ByteArrayInputStream(b)).use { i ->
        val format = i.readUnsignedByte()
        require(format == FORMAT) { "unknown edit format $format" }
        val action = i.id(); val workspace = i.id()
        val n = i.readInt()
        val ops = List(n) {
            when (val tag = i.readUnsignedByte()) {
                ADD_MARK -> Op.AddMark(i.mark(), i.portions())
                REMOVE_MARK -> Op.RemoveMark(i.mark(), i.portions())
                REPLACE_PORTIONS -> Op.ReplacePortions(i.portions(), i.portions())
                SET_MARK_ANNOTATION -> Op.SetMarkAnnotation(i.id(), i.idOrNull(), i.idOrNull())
                else -> error("unknown op tag $tag")
            }
        }
        require(i.read() == -1) { "trailing bytes in edit" }
        Edit(action, workspace, ops)
    }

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
