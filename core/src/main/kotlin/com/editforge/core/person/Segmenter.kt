package com.editforge.core.person

import java.io.DataInputStream
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Finds the person in a picture: MediaPipe's selfie segmentation network (Apache 2.0, see
 * `editforge/NOTICE-selfie.txt`) run by a small pure-Kotlin interpreter, so Windows and Android get
 * the same masks with no native ML runtime. The model is packed by `tools/segmodel/convert.py`.
 *
 * One instance holds its own working buffers: use one per thread. The weights are shared.
 */
class Segmenter(private val model: Model = Model.shared) {
    private val values = arrayOfNulls<FloatArray>(model.tensors.size)
    private val pool = HashMap<Int, ArrayDeque<FloatArray>>()

    /** Sees each op's output (tensor index, values) as it is computed; for checking against the reference. */
    internal var trace: ((Int, FloatArray) -> Unit)? = null

    /**
     * The person mask for an RGB picture ([rgb]: 3 bytes a pixel, [width]×[height]), stretched to
     * [SIZE]×[SIZE] like the model sees it: 0 = background, 255 = person.
     */
    fun mask(rgb: ByteArray, width: Int, height: Int): ByteArray {
        require(rgb.size >= width * height * 3)
        val input = take(model.input)
        resizeRgb(rgb, width, height, input)
        values[model.input] = input
        for (op in model.ops) run(op)
        val out = values[model.output]!!
        val m = ByteArray(SIZE * SIZE)
        for (i in m.indices) m[i] = (out[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
        for (i in values.indices) values[i]?.let { if (!model.tensors[i].const) give(it) }
        values.fill(null)
        return m
    }

    private fun take(t: Int): FloatArray {
        val n = model.tensors[t].size
        return pool[n]?.removeLastOrNull() ?: FloatArray(n)
    }

    private fun give(a: FloatArray) { pool.getOrPut(a.size) { ArrayDeque() }.addLast(a) }

    private fun v(t: Int): FloatArray = model.tensors[t].data ?: values[t]!!

    private fun run(op: Op) {
        val out = take(op.out)
        val o = model.tensors[op.out]
        val a = model.tensors[op.ins[0]]
        when (op.code) {
            CONV -> conv(op, v(op.ins[0]), a, o, out)
            DEPTHWISE -> depthwise(op, v(op.ins[0]), a, o, out)
            ADD, MUL -> {
                val x = v(op.ins[0]); val y = v(op.ins[1])
                val c = o.shape[3]
                val bx = x.size != out.size; val by = y.size != out.size
                for (i in out.indices) {
                    val p = if (bx) x[if (x.size == 1) 0 else i % c] else x[i]
                    val q = if (by) y[if (y.size == 1) 0 else i % c] else y[i]
                    out[i] = if (op.code == ADD) p + q else p * q
                }
                activate(out, op.act)
            }
            RELU -> { val x = v(op.ins[0]); for (i in out.indices) out[i] = max(x[i], 0f) }
            HARD_SWISH -> { val x = v(op.ins[0]); for (i in out.indices) { val s = x[i]; out[i] = s * min(max(s + 3f, 0f), 6f) / 6f } }
            LOGISTIC -> { val x = v(op.ins[0]); for (i in out.indices) out[i] = (1.0 / (1.0 + exp(-x[i].toDouble()))).toFloat() }
            AVERAGE_POOL -> {
                // Only global pooling occurs in this model (the filter covers the whole input).
                val x = v(op.ins[0]); val c = a.shape[3]; val n = a.shape[1] * a.shape[2]
                java.util.Arrays.fill(out, 0f)
                for (p in 0 until n) for (k in 0 until c) out[k] += x[p * c + k]
                for (k in 0 until c) out[k] /= n
            }
            RESIZE -> resize(v(op.ins[0]), a.shape[1], a.shape[2], a.shape[3], out, o.shape[1], o.shape[2])
            TRANSPOSE -> transpose(op, v(op.ins[0]), a, o, out)
            else -> error("op ${op.code}")
        }
        values[op.out] = out
        trace?.invoke(op.out, out)
        // Free inputs no later op reads.
        for (t in op.ins) if (model.lastUse[t] == op.index && !model.tensors[t].const && t != model.output) values[t]?.let { give(it); values[t] = null }
    }

    private fun activate(x: FloatArray, act: Int) {
        when (act) {
            0 -> {}
            1 -> for (i in x.indices) x[i] = max(x[i], 0f)
            3 -> for (i in x.indices) x[i] = min(max(x[i], 0f), 6f)
            else -> error("activation $act")
        }
    }

    /** Padding before the first row/column (TFLite SAME: the extra goes after). */
    private fun padBefore(n: Int, k: Int, s: Int, outN: Int, same: Boolean) =
        if (!same) 0 else max((outN - 1) * s + k - n, 0) / 2

    private fun conv(op: Op, x: FloatArray, a: Tensor, o: Tensor, out: FloatArray) {
        val w = model.convWeights(op)
        val bias = v(op.ins[2])
        val ih = a.shape[1]; val iw = a.shape[2]; val ic = a.shape[3]
        val oh = o.shape[1]; val ow = o.shape[2]; val oc = o.shape[3]
        val kh = model.tensors[op.ins[1]].shape[1]; val kw = model.tensors[op.ins[1]].shape[2]
        val s = op.stride
        val pt = padBefore(ih, kh, s, oh, op.pad == 0); val pl = padBefore(iw, kw, s, ow, op.pad == 0)
        val acc = FloatArray(oc)
        for (y in 0 until oh) for (xo in 0 until ow) {
            bias.copyInto(acc)
            for (i in 0 until kh) {
                val yy = y * s + i - pt
                if (yy < 0 || yy >= ih) continue
                for (j in 0 until kw) {
                    val xx = xo * s + j - pl
                    if (xx < 0 || xx >= iw) continue
                    val base = (yy * iw + xx) * ic
                    var wb = ((i * kw + j) * ic) * oc
                    for (c in 0 until ic) {
                        val p = x[base + c]
                        if (p != 0f) for (k in 0 until oc) acc[k] += p * w[wb + k]
                        wb += oc
                    }
                }
            }
            acc.copyInto(out, (y * ow + xo) * oc)
        }
        activate(out, op.act)
    }

    private fun depthwise(op: Op, x: FloatArray, a: Tensor, o: Tensor, out: FloatArray) {
        val w = v(op.ins[1]); val bias = v(op.ins[2])
        val ih = a.shape[1]; val iw = a.shape[2]; val c = a.shape[3]
        val oh = o.shape[1]; val ow = o.shape[2]
        val kh = model.tensors[op.ins[1]].shape[1]; val kw = model.tensors[op.ins[1]].shape[2]
        val s = op.stride
        val pt = padBefore(ih, kh, s, oh, op.pad == 0); val pl = padBefore(iw, kw, s, ow, op.pad == 0)
        for (y in 0 until oh) for (xo in 0 until ow) {
            val ob = (y * ow + xo) * c
            bias.copyInto(out, ob)
            for (i in 0 until kh) {
                val yy = y * s + i - pt
                if (yy < 0 || yy >= ih) continue
                for (j in 0 until kw) {
                    val xx = xo * s + j - pl
                    if (xx < 0 || xx >= iw) continue
                    val base = (yy * iw + xx) * c; val wb = (i * kw + j) * c
                    for (k in 0 until c) out[ob + k] += x[base + k] * w[wb + k]
                }
            }
        }
        activate(out, op.act)
    }

    /** Bilinear with half-pixel centres, not corner-aligned (TFLite's flags in this model). */
    private fun resize(x: FloatArray, ih: Int, iw: Int, c: Int, out: FloatArray, oh: Int, ow: Int) {
        for (y in 0 until oh) {
            val sy = max((y + 0.5f) * ih / oh - 0.5f, 0f)
            val y0 = sy.toInt(); val y1 = min(y0 + 1, ih - 1); val fy = sy - y0
            for (xo in 0 until ow) {
                val sx = max((xo + 0.5f) * iw / ow - 0.5f, 0f)
                val x0 = sx.toInt(); val x1 = min(x0 + 1, iw - 1); val fx = sx - x0
                val a = (y0 * iw + x0) * c; val b = (y0 * iw + x1) * c; val d = (y1 * iw + x0) * c; val e = (y1 * iw + x1) * c
                val ob = (y * ow + xo) * c
                for (k in 0 until c) {
                    val top = x[a + k] + (x[b + k] - x[a + k]) * fx
                    val bot = x[d + k] + (x[e + k] - x[d + k]) * fx
                    out[ob + k] = top + (bot - top) * fy
                }
            }
        }
    }

    /** MediaPipe's Convolution2DTransposeBias where kernel = stride (outputs don't overlap). */
    private fun transpose(op: Op, x: FloatArray, a: Tensor, o: Tensor, out: FloatArray) {
        val w = v(op.ins[1]); val bias = v(op.ins[2])
        val wt = model.tensors[op.ins[1]].shape // [oc, kh, kw, ic]
        val oc = wt[0]; val kh = wt[1]; val kw = wt[2]; val ic = wt[3]
        val s = op.stride
        check(kh == s && kw == s) { "transpose conv kernel ≠ stride" }
        val ih = a.shape[1]; val iw = a.shape[2]; val ow = o.shape[2]
        for (y in 0 until ih) for (xi in 0 until iw) {
            val base = (y * iw + xi) * ic
            for (i in 0 until kh) for (j in 0 until kw) {
                val ob = ((y * s + i) * ow + xi * s + j) * oc
                for (k in 0 until oc) {
                    var sum = bias[k]
                    val wb = ((k * kh + i) * kw + j) * ic
                    for (c in 0 until ic) sum += x[base + c] * w[wb + c]
                    out[ob + k] = sum
                }
            }
        }
    }

    class Tensor(val shape: IntArray, val data: FloatArray?) {
        val const get() = data != null
        val size = shape.fold(1) { p, d -> p * d }
    }

    class Op(val index: Int, val code: Int, val ins: IntArray, val out: Int, val stride: Int, val pad: Int, val act: Int)

    /** The network: tensors (weights decoded from fp16) and ops in run order. Immutable, shareable. */
    class Model(val tensors: List<Tensor>, val input: Int, val output: Int, val ops: List<Op>) {
        val lastUse = IntArray(tensors.size) { -1 }.also { l -> for (op in ops) for (t in op.ins) l[t] = op.index }
        private val reordered = HashMap<Int, FloatArray>()

        /** CONV weights reordered from [oc, kh, kw, ic] to [kh, kw, ic, oc], so the inner loop runs over outputs. */
        @Synchronized
        fun convWeights(op: Op): FloatArray = reordered.getOrPut(op.ins[1]) {
            val t = tensors[op.ins[1]]; val w = t.data!!
            val oc = t.shape[0]; val kh = t.shape[1]; val kw = t.shape[2]; val ic = t.shape[3]
            val r = FloatArray(w.size)
            for (k in 0 until oc) for (i in 0 until kh) for (j in 0 until kw) for (c in 0 until ic)
                r[((i * kw + j) * ic + c) * oc + k] = w[((k * kh + i) * kw + j) * ic + c]
            r
        }

        companion object {
            val shared: Model by lazy {
                val s = Segmenter::class.java.getResourceAsStream("/editforge/selfie.seg") ?: error("person model missing")
                s.use { read(DataInputStream(it.buffered())) }
            }

            fun read(d: DataInputStream): Model {
                val magic = ByteArray(6).also { d.readFully(it) }
                require(String(magic) == "EFSEG1") { "not a person model" }
                val tensors = List(d.readInt()) {
                    val shape = IntArray(d.readInt()) { d.readInt() }
                    val n = shape.fold(1) { p, x -> p * x }
                    val data = if (d.readByte().toInt() != 0) FloatArray(n) { half(d.readShort().toInt()) } else null
                    Tensor(shape, data)
                }
                val input = d.readInt(); val output = d.readInt()
                val ops = List(d.readInt()) { i ->
                    val code = d.readByte().toInt()
                    val ins = IntArray(d.readInt()) { d.readInt() }
                    Op(i, code, ins, d.readInt(), d.readInt(), d.readInt(), d.readInt())
                }
                // Make sure every computed tensor has a fixed size and the model holds only ops we run.
                for (op in ops) require(op.code in CONV..TRANSPOSE) { "unsupported op ${op.code}" }
                return Model(tensors, input, output, ops)
            }

            /** IEEE half → float (Android has no Float.float16ToFloat). */
            fun half(bits: Int): Float {
                val h = bits and 0xFFFF
                val sign = (h ushr 15) and 1; val e = (h ushr 10) and 0x1F; val m = h and 0x3FF
                val v = when (e) {
                    0 -> m / 1024f * 6.1035156e-5f
                    31 -> if (m == 0) Float.POSITIVE_INFINITY else Float.NaN
                    else -> java.lang.Float.intBitsToFloat(((e - 15 + 127) shl 23) or (m shl 13))
                }
                return if (sign == 1) -v else v
            }
        }
    }

    companion object {
        /** The model's input and output size (it sees every picture stretched to a square). */
        const val SIZE = 256
        private const val CONV = 1; private const val DEPTHWISE = 2; private const val ADD = 3; private const val MUL = 4
        private const val RELU = 5; private const val HARD_SWISH = 6; private const val LOGISTIC = 7
        private const val AVERAGE_POOL = 8; private const val RESIZE = 9; private const val TRANSPOSE = 10

        /** Bilinear (half-pixel) resize of 8-bit RGB to the SIZE×SIZE float input, 0–1. */
        fun resizeRgb(rgb: ByteArray, w: Int, h: Int, out: FloatArray) {
            for (y in 0 until SIZE) {
                val sy = max((y + 0.5f) * h / SIZE - 0.5f, 0f)
                val y0 = sy.toInt().coerceAtMost(h - 1); val y1 = min(y0 + 1, h - 1); val fy = sy - y0
                for (x in 0 until SIZE) {
                    val sx = max((x + 0.5f) * w / SIZE - 0.5f, 0f)
                    val x0 = sx.toInt().coerceAtMost(w - 1); val x1 = min(x0 + 1, w - 1); val fx = sx - x0
                    for (k in 0..2) {
                        fun p(xx: Int, yy: Int) = (rgb[(yy * w + xx) * 3 + k].toInt() and 0xFF).toFloat()
                        val top = p(x0, y0) + (p(x1, y0) - p(x0, y0)) * fx
                        val bot = p(x0, y1) + (p(x1, y1) - p(x0, y1)) * fx
                        out[(y * SIZE + x) * 3 + k] = (top + (bot - top) * fy) / 255f
                    }
                }
            }
        }
    }
}
