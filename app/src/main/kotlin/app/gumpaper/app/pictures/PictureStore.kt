package app.gumpaper.app.pictures

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Log
import app.gumpaper.core.Id
import app.gumpaper.core.cache.ByteCache
import app.gumpaper.core.cache.CacheBudget
import app.gumpaper.core.debug.Watch
import app.gumpaper.core.debug.What
import app.gumpaper.core.model.Contour
import app.gumpaper.core.model.Picture
import app.gumpaper.core.model.PictureSizes
import app.gumpaper.store.SaveQueue
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The picture files of the bags (IMPORT-01 to IMPORT-03): each stored once under its content
 * hash, never inside the database, and the smaller display copies drawing uses. Copies are
 * decoded at halvings of the original, held in the shared byte budget (PERF-13), and the coarse
 * ones also kept on disk in the cache folder, where Android may throw them away at any time.
 *
 * Import and decoding run off the UI thread; every method may be called from any thread.
 */
class PictureStore(context: Context, private val budget: CacheBudget) {
    private val files = context.filesDir
    private val copies = File(context.cacheDir, "pictures")
    private val resolver: ContentResolver = context.contentResolver

    private data class Key(val bag: Id, val hash: String, val halving: Int)
    private val cache = ByteCache<Key, Bitmap>(budget, { it.allocationByteCount.toLong() })
    private val locks = ConcurrentHashMap<Key, Any>()
    private val sizes = ConcurrentHashMap<Pair<Id, String>, Pair<Int, Int>>()

    fun file(bag: Id, hash: String) = File(files, "pictures/$bag/$hash")

    /** Shows [original], another store's picture, as one of [bag]'s, without a copy. Throwing it away here leaves the original. */
    fun lend(bag: Id, original: File) {
        if (!original.exists()) return
        val here = file(bag, original.name)
        here.parentFile!!.mkdirs()
        Files.createSymbolicLink(here.toPath(), original.toPath())
    }

    /** [noRoom]: nothing is wrong with the picture, the tablet is full. */
    class ImportFailed(message: String, cause: Throwable? = null, val noRoom: Boolean = false) : Exception(message, cause)

    /**
     * Reads the picture at [uri] into [bag] (IMPORT-01): PNG, JPEG, WebP or HEIC. One that is
     * upright and small enough is kept byte for byte; others are turned upright, scaled to the
     * stored maximum, and kept as JPEG, or as lossless WebP when they have see-through parts.
     * The caller lists the result in the database.
     */
    fun import(bag: Id, uri: Uri, now: Long): Picture {
        val bytes = try {
            resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw ImportFailed("nothing to read")
        } catch (e: ImportFailed) { throw e } catch (e: Exception) { throw ImportFailed("cannot read it", e) }
        return import(bag, bytes, now)
    }

    fun import(bag: Id, bytes: ByteArray, now: Long): Picture {
        val head = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, head)
        val mime = head.outMimeType ?: ""
        val plain = mime in KEPT && head.outWidth > 0 && head.outHeight > 0 &&
            head.outWidth.toLong() * head.outHeight <= PictureSizes.MAX_PIXELS && upright(bytes)
        if (plain) return keep(bag, bytes, mime, head.outWidth, head.outHeight, now)
        val bmp = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ ->
                val (w, h) = PictureSizes.stored(info.size.width, info.size.height)
                d.setTargetSize(w, h)
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.setTargetColorSpace(SRGB)
            }
        } catch (e: Throwable) { throw ImportFailed("not a picture this tablet can read", e) }
        return try { keepBitmap(bag, bmp, now) } finally { bmp.recycle() }
    }

    /** Keeps a drawn or cut-out picture (a sticker). */
    fun keepBitmap(bag: Id, bmp: Bitmap, now: Long): Picture {
        val clear = bmp.hasAlpha() && seeThrough(bmp)
        val out = ByteArrayOutputStream()
        @Suppress("DEPRECATION")
        val whole = if (!clear) bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        else if (Build.VERSION.SDK_INT >= 30) bmp.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 60, out)
        else bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        if (!whole) throw ImportFailed("the picture could not be packed")
        val mime = if (!clear) "image/jpeg" else if (Build.VERSION.SDK_INT >= 30) "image/webp" else "image/png"
        return keep(bag, out.toByteArray(), mime, bmp.width, bmp.height, now)
    }

    private fun keep(bag: Id, bytes: ByteArray, mime: String, w: Int, h: Int, now: Long): Picture {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val f = file(bag, hash)
        if (!f.exists() || f.length() != bytes.size.toLong()) {
            // Written beside its place and renamed, so a picture file is always whole.
            f.parentFile!!.mkdirs()
            val tmp = File(f.parentFile, "$hash.${Thread.currentThread().id}.part")
            try {
                FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
                if (!tmp.renameTo(f)) throw ImportFailed("cannot keep the picture")
            } catch (e: IOException) { throw ImportFailed("cannot keep the picture", e, noRoom = SaveQueue.isDiskFull(e)) } finally { tmp.delete() }
        }
        sizes[bag to hash] = w to h
        return Picture(bag, hash, mime, w, h, bytes.size.toLong(), now)
    }

    private fun upright(bytes: ByteArray): Boolean = try {
        ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1).let { it == 0 || it == 1 }
    } catch (e: Exception) { true }

    /** Whether any pixel lets something through (checked on a small copy). */
    private fun seeThrough(bmp: Bitmap): Boolean {
        val k = minOf(1f, 256f / maxOf(bmp.width, bmp.height))
        val s = if (k < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true) else bmp
        val px = IntArray(s.width * s.height); s.getPixels(px, 0, s.width, 0, 0, s.width, s.height)
        if (s !== bmp) s.recycle()
        return px.any { (it ushr 24) < 250 }
    }

    /**
     * The edge of the solid part of a picture with clear parts, as rings in shares of its width
     * and height, for cutting a sticker round it; empty when it is solid all over.
     */
    fun outline(bag: Id, hash: String): List<DoubleArray> {
        val (w, _) = size(bag, hash) ?: return emptyList()
        val b = copy(bag, hash, PictureSizes.halving(w, 400.0)) ?: return emptyList()
        if (!b.hasAlpha()) return emptyList()
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        for (i in px.indices) px[i] = px[i] ushr 24
        if (px.none { it < 128 }) return emptyList()
        return Contour.ofAlpha(px, b.width, b.height, 0f)
            .map { r -> Contour.simplify(r, 0.5) }.filter { it.size >= 6 }
            .map { r -> DoubleArray(r.size) { i -> (r[i] / if (i % 2 == 0) b.width else b.height).coerceIn(0.0, 1.0) } }
    }

    /** A stored picture's size in pixels, or null when its file is missing. */
    fun size(bag: Id, hash: String): Pair<Int, Int>? = sizes[bag to hash] ?: run {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file(bag, hash).path, o)
        if (o.outWidth > 0) (o.outWidth to o.outHeight).also { sizes[bag to hash] = it } else null
    }

    /**
     * The whole picture at 1/[halving] size (a power of two), from memory, the disk copies or the
     * original, or null when it cannot be read. Never recycle it: other drawings may share it.
     */
    fun copy(bag: Id, hash: String, halving: Int): Bitmap? {
        val key = Key(bag, hash, halving)
        cache[key]?.let { return it }
        // One decode at a time per copy: neighbouring tiles all want the same one.
        synchronized(locks.getOrPut(key) { Any() }) {
            cache[key]?.let { return it }
            val bmp = Watch.time(What.PICTURE_READ) { decode(key) } ?: return null
            cache.put(key, bmp)
            return bmp
        }
    }

    /** When memory is short, the pictures and pages drawn longest ago make room and it is tried once more. */
    private fun decode(key: Key): Bitmap? = try { read(key) } catch (e: OutOfMemoryError) {
        budget.trimTo(0.25)
        try { read(key) } catch (e: OutOfMemoryError) { Log.w("GumPaper", "no memory for a picture copy", e); null }
    }

    private fun read(key: Key): Bitmap? {
        val disk = File(copies, "${key.bag}-${key.hash}-${key.halving}")
        val kept = if (key.halving >= DISK_FROM && disk.exists()) BitmapFactory.decodeFile(disk.path, options(1)) else null
        return kept ?: BitmapFactory.decodeFile(file(key.bag, key.hash).path, options(key.halving))?.also { bmp -> if (key.halving >= DISK_FROM) spare(bmp, disk) }
    }

    /** Keeps a coarse copy on disk, so a page of photos opens without reading 12 MP files. */
    private fun spare(bmp: Bitmap, to: File) {
        copies.mkdirs()
        val tmp = File(copies, to.name + ".${Thread.currentThread().id}.part")
        try {
            // On a full disk Android's encoder only says so in its answer: half a picture must never be kept as the whole.
            val whole = FileOutputStream(tmp).use { bmp.compress(if (bmp.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, it) }
            if (!whole) Log.w("GumPaper", "no room for a display copy") else tmp.renameTo(to)
        } catch (e: IOException) { Log.w("GumPaper", "no display copy kept", e) } finally { tmp.delete() }
    }

    private fun options(halving: Int) = BitmapFactory.Options().apply { inSampleSize = halving; inPreferredColorSpace = SRGB }

    /**
     * Part [area] (in the original's pixels) of a picture at full detail, for deep zoom and
     * export (IMPORT-03): only that part is ever decoded. Null when the file cannot be read so.
     */
    fun part(bag: Id, hash: String, area: Rect): Bitmap? = try {
        val path = file(bag, hash).path
        @Suppress("DEPRECATION")
        val d = if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(path) else BitmapRegionDecoder.newInstance(path, false)
        d?.let { try { it.decodeRegion(area, options(1)) } finally { it.recycle() } }
    } catch (e: Exception) { Log.w("GumPaper", "part of a picture can't be read", e); null }
    catch (e: OutOfMemoryError) { Log.w("GumPaper", "no memory for part of a picture", e); null }

    /** Deletes a picture's file and copies. Only for one the database no longer lists (IMPORT-05). */
    fun delete(bag: Id, hash: String) {
        cache.removeIf { it.bag == bag && it.hash == hash }
        file(bag, hash).delete()
        copies.listFiles { f -> f.name.startsWith("$bag-$hash-") }?.forEach { it.delete() }
    }

    companion object {
        private val KEPT = setOf("image/jpeg", "image/png", "image/webp")
        private val SRGB: ColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        const val JPEG_QUALITY = 94
        /** Copies this coarse and coarser are kept on disk. */
        const val DISK_FROM = 4
    }
}
