package com.editforge.core.person

import com.editforge.core.model.EffectKind
import com.editforge.core.model.Look
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A media file's person masks: [Segmenter] run on its frames [FPS] times a second (frame n is source
 * time n / FPS), each mask [Segmenter.SIZE]² bytes, stored deflated. Every device works these out
 * for itself from the same footage with the same code, so nothing extra has to sync.
 *
 * File: "EFMASK1", count, then count × (length, deflated bytes).
 */
class PersonMasks private constructor(private val file: File, private val offsets: LongArray, private val lengths: IntArray) : AutoCloseable {
    val count: Int get() = offsets.size
    private val raf = RandomAccessFile(file, "r")
    private val cache = LinkedHashMap<Int, ByteArray>(8, 0.75f, true)

    /** Mask [n] (clamped to the ones there are), [Segmenter.SIZE]² bytes. */
    @Synchronized
    fun frame(n: Int): ByteArray {
        val i = n.coerceIn(0, count - 1)
        cache[i]?.let { return it }
        val packed = ByteArray(lengths[i])
        raf.seek(offsets[i]); raf.readFully(packed)
        val out = ByteArray(AREA)
        Inflater().apply { setInput(packed); inflate(out); end() }
        cache[i] = out
        if (cache.size > 6) cache.remove(cache.keys.first())
        return out
    }

    /** The mask at source time [sourceUs]: the two nearest masks blended, so the matte moves smoothly. */
    fun at(sourceUs: Long): ByteArray {
        val p = (sourceUs / 1e6 * FPS).coerceAtLeast(0.0)
        val n = floor(p).toInt()
        if (n >= count - 1) return frame(count - 1)
        val k = p - n
        if (k < 1e-3) return frame(n)
        val a = frame(n); val b = frame(n + 1)
        val w = (k * 256).toInt()
        return ByteArray(AREA) { i -> (((a[i].toInt() and 0xFF) * (256 - w) + (b[i].toInt() and 0xFF) * w + 128) shr 8).toByte() }
    }

    override fun close() = raf.close()

    companion object {
        /** Masks a second of footage (the matte is blended between them). */
        const val FPS = 12.0
        const val AREA = Segmenter.SIZE * Segmenter.SIZE
        private val MAGIC = "EFMASK1".toByteArray()

        /** How many masks a [durationUs] video gets (a picture: one). */
        fun countFor(durationUs: Long, still: Boolean): Int =
            if (still) 1 else max(1, (durationUs / 1e6 * FPS).toInt() + 1)

        fun open(file: File): PersonMasks? = runCatching {
            DataInputStream(file.inputStream().buffered()).use { d ->
                val magic = ByteArray(MAGIC.size).also { d.readFully(it) }
                if (!magic.contentEquals(MAGIC)) return null
                val n = d.readInt()
                val offsets = LongArray(n); val lengths = IntArray(n)
                var pos = MAGIC.size + 4L
                for (i in 0 until n) {
                    val len = d.readInt(); pos += 4
                    offsets[i] = pos; lengths[i] = len
                    var left = len; while (left > 0) { val k = d.skipBytes(left); if (k <= 0) return null; left -= k }
                    pos += len
                }
                PersonMasks(file, offsets, lengths)
            }
        }.getOrNull()

        /**
         * Works out [count] masks into [out]. [frame] gives frame n as RGB (bytes, width, height), or
         * null if the footage ran out (the last mask is repeated). Runs on [threads] threads, each with
         * its own [Segmenter]; [progress] gets 0–1; [cancelled] stops early (nothing is written).
         * [frame] is called in order, from one thread at a time.
         */
        fun build(
            out: File, count: Int, frame: (Int) -> Triple<ByteArray, Int, Int>?,
            threads: Int = max(1, min(4, Runtime.getRuntime().availableProcessors() - 1)),
            cancelled: () -> Boolean = { false }, progress: (Double) -> Unit = {},
        ): Boolean {
            val pool = Executors.newFixedThreadPool(threads)
            val segmenters = ThreadLocal.withInitial { Segmenter() }
            val results = arrayOfNulls<Future<ByteArray>>(count)
            try {
                var last: Triple<ByteArray, Int, Int>? = null
                var done = 0
                for (n in 0 until count) {
                    if (cancelled()) return false
                    val f = frame(n) ?: last ?: return false
                    last = f
                    results[n] = pool.submit<ByteArray> { pack(segmenters.get().mask(f.first, f.second, f.third)) }
                    // Keep at most a few frames in flight, so decoding doesn't race far ahead of the network.
                    while (done <= n - threads * 2) { results[done]!!.get(); done++; progress(done.toDouble() / count) }
                }
                while (done < count) { if (cancelled()) return false; results[done]!!.get(); done++; progress(done.toDouble() / count) }
                val tmp = File(out.path + ".part")
                DataOutputStream(tmp.outputStream().buffered()).use { d ->
                    d.write(MAGIC); d.writeInt(count)
                    for (r in results) { val b = r!!.get(); d.writeInt(b.size); d.write(b) }
                }
                out.delete()
                return tmp.renameTo(out)
            } finally {
                pool.shutdownNow()
            }
        }

        private fun pack(mask: ByteArray): ByteArray {
            val d = Deflater(6)
            d.setInput(mask); d.finish()
            val buf = ByteArray(AREA + 64)
            val n = d.deflate(buf); d.end()
            return buf.copyOf(n)
        }
    }
}

/**
 * Person effects (CapCut's body effects), worked out from the mask in Kotlin so both apps draw the
 * same thing; the renderers only scale these [Segmenter.SIZE]² layers up and composite:
 *  - CLONES: two copies of the person, either side, behind them;
 *  - BLUR_BG: the background blurred, the person sharp;
 *  - OUTLINE: a white stroke around the person;
 *  - CUTOUT: everything but the person transparent (and the stroke / clones, when those are on).
 */
object PersonFx {
    val KINDS = listOf(EffectKind.CLONES, EffectKind.BLUR_BG, EffectKind.OUTLINE, EffectKind.CUTOUT)
    const val SIZE = Segmenter.SIZE

    fun active(look: Look) = KINDS.any { look.effect(it) != null }

    /** The soft person matte, 0–1: the network's probability with its edge tightened. */
    fun matte(mask: ByteArray): FloatArray = FloatArray(PersonMasks.AREA) { i ->
        val t = (((mask[i].toInt() and 0xFF) / 255f - 0.3f) / 0.4f).coerceIn(0f, 1f)
        t * t * (3 - 2 * t)
    }

    /** Stroke width as a fraction of the picture height. */
    fun outlineWidth(amount: Double) = 0.006 + 0.024 * amount

    /** How far each clone sits from the person, as a fraction of the picture width. */
    fun cloneShift(amount: Double) = 0.16 + 0.18 * amount

    /** Bilinear sample of a SIZE² layer at mask coordinates (pixel centres at i + 0.5), 0 outside. */
    private fun sample(m: FloatArray, x: Float, y: Float): Float {
        val fx = x - 0.5f; val fy = y - 0.5f
        val x0 = floor(fx).toInt(); val y0 = floor(fy).toInt()
        val ax = fx - x0; val ay = fy - y0
        fun p(xx: Int, yy: Int) = if (xx < 0 || yy < 0 || xx >= SIZE || yy >= SIZE) 0f else m[yy * SIZE + xx]
        val top = p(x0, y0) + (p(x0 + 1, y0) - p(x0, y0)) * ax
        val bot = p(x0, y0 + 1) + (p(x0 + 1, y0 + 1) - p(x0, y0 + 1)) * ax
        return top + (bot - top) * ay
    }

    /**
     * The stroke: the matte grown by the outline width (round in picture pixels, though the mask is
     * stretched to a square, for a [pw]×[ph] picture), minus the matte.
     */
    fun outline(matte: FloatArray, amount: Double, pw: Int, ph: Int): FloatArray {
        val r = outlineWidth(amount) * ph // picture pixels
        val rx = r * SIZE / pw; val ry = r * SIZE / ph
        // Whole-pixel offsets on two rings (the matte is soft, so the result is smooth): fast enough per frame on a phone.
        val offs = LinkedHashSet<Int>()
        for (ring in listOf(1.0, 0.5)) for (k in 0 until 24) {
            val a = 2 * PI * (k + if (ring < 1.0) 0.5 else 0.0) / 24
            val ox = Math.round(cos(a) * rx * ring).toInt(); val oy = Math.round(sin(a) * ry * ring).toInt()
            if (ox != 0 || oy != 0) offs += (oy shl 16) or (ox and 0xFFFF)
        }
        val ox = IntArray(offs.size); val oy = IntArray(offs.size)
        offs.forEachIndexed { i, v -> ox[i] = (v shl 16) shr 16; oy[i] = v shr 16 }
        val out = FloatArray(PersonMasks.AREA)
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val c = matte[y * SIZE + x]
            var g = c
            for (i in ox.indices) {
                val xx = x + ox[i]; val yy = y + oy[i]
                if (xx < 0 || yy < 0 || xx >= SIZE || yy >= SIZE) continue
                val v = matte[yy * SIZE + xx]
                if (v > g) { g = v; if (g >= 1f) break }
            }
            out[y * SIZE + x] = g - c
        }
        return out
    }

    /** The matte moved [dx] mask pixels right. */
    fun shifted(matte: FloatArray, dx: Float): FloatArray = FloatArray(PersonMasks.AREA) { i ->
        sample(matte, i % SIZE + 0.5f - dx, i / SIZE + 0.5f)
    }

    /**
     * Everything one clip's person effects need for one moment, as SIZE² RGBA (straight alpha):
     * R = person matte, G = outline, B = cut-out alpha (matte, plus stroke and clones when on),
     * A = 255. Android uploads this as a texture; Windows feeds layers made from it ([layer]).
     */
    fun layers(look: Look, mask: ByteArray, pw: Int, ph: Int): ByteArray {
        val m = matte(mask)
        val line = look.effect(EffectKind.OUTLINE)?.let { outline(m, it.amount, pw, ph) }
        val cut = m.copyOf()
        line?.let { for (i in cut.indices) cut[i] = max(cut[i], it[i]) }
        look.effect(EffectKind.CLONES)?.let { e ->
            val dx = (cloneShift(e.amount) * SIZE).toFloat()
            val l = shifted(m, -dx); val r = shifted(m, dx)
            for (i in cut.indices) cut[i] = max(cut[i], max(l[i], r[i]))
        }
        val out = ByteArray(PersonMasks.AREA * 4)
        fun b(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
        for (i in 0 until PersonMasks.AREA) {
            out[i * 4] = b(m[i]); out[i * 4 + 1] = b(line?.get(i) ?: 0f); out[i * 4 + 2] = b(cut[i]); out[i * 4 + 3] = -1
        }
        return out
    }

    /**
     * [layers] for a clip over time: worked out once per mask (12 a second) and blended between them,
     * so a 30 or 60 fps render costs no more than the masks. Both renderers use this.
     */
    class Timeline(private val look: Look, private val masks: PersonMasks, private val pw: Int, private val ph: Int) {
        private val cache = LinkedHashMap<Int, ByteArray>(4, 0.75f, true)

        @Synchronized
        private fun frame(n: Int): ByteArray {
            val i = n.coerceIn(0, masks.count - 1)
            cache[i]?.let { return it }
            val l = layers(look, masks.frame(i), pw, ph)
            cache[i] = l
            if (cache.size > 4) cache.remove(cache.keys.first())
            return l
        }

        /** The layers at source time [sourceUs]. */
        fun at(sourceUs: Long): ByteArray {
            val p = (sourceUs / 1e6 * PersonMasks.FPS).coerceAtLeast(0.0)
            val n = floor(p).toInt()
            val w = ((p - n) * 256).toInt()
            if (w == 0 || n >= masks.count - 1) return frame(n)
            val a = frame(n); val b = frame(n + 1)
            return ByteArray(a.size) { i -> (((a[i].toInt() and 0xFF) * (256 - w) + (b[i].toInt() and 0xFF) * w + 128) shr 8).toByte() }
        }
    }

    /** One channel of [layers] ([channel] 0 = matte, 1 = outline, 2 = cut-out) as white RGBA with it as alpha. */
    fun layer(layers: ByteArray, channel: Int): ByteArray {
        val out = ByteArray(PersonMasks.AREA * 4) { -1 }
        for (i in 0 until PersonMasks.AREA) out[i * 4 + 3] = layers[i * 4 + channel]
        return out
    }
}
