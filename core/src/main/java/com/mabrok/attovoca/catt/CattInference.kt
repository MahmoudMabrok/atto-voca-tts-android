package com.mabrok.attovoca.catt

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.min

/**
 * Kotlin port of catt_tashkeel/models.py (CATTEncoderDecoder): encoder-decoder
 * diacritization with an autoregressive decode loop (batch of 1).
 *
 * ONNX graph (verified with onnxruntime.get_inputs):
 *   encoder: src int64 [1,L] + src_mask bool [1,1,L,L] -> [1,L,512] float
 *   decoder: trg int64 [1,T], enc_src float [1,L,512], trg_mask bool [1,1,T,T],
 *            src_trg_mask bool [1,1,T,L] -> [1,T,18] float logits
 */
class CattInference(
    private val env: OrtEnvironment,
    encoderPath: String,
    decoderPath: String,
    numThreads: Int = 0,
) : Closeable {

    val tokenizer = TashkeelTokenizer()
    private val encoder: OrtSession
    private val decoder: OrtSession

    private val srcPad = tokenizer.lettersMap.getValue("<PAD>")
    private val trgPad = tokenizer.tashkeelMap.getValue("<PAD>")
    private val spaceIdx = tokenizer.lettersMap.getValue(" ")
    private val ntIdx = tokenizer.tashkeelMap.getValue("<NT>")
    private val bosIdx = tokenizer.tashkeelMap.getValue("<BOS>")

    init {
        val opts = OrtSession.SessionOptions()
        if (numThreads > 0) opts.setIntraOpNumThreads(numThreads)
        opts.setInterOpNumThreads(1)
        encoder = env.createSession(encoderPath, opts)
        decoder = env.createSession(decoderPath, opts)
    }

    /** exact port of utils.remove_non_arabic (strip tashkeel, wasla, tatweel, non-arabic) */
    fun preprocess(text: String): String {
        val t = text
            .replace(Regex("[\u064B\u064C\u064D\u064E\u064F\u0650\u0652\u0651]"), "")
            .replace("\u0671", "")
            .replace("\u0640", "")
        val re = Regex("[^\u0621-\u063A\u0641-\u064A ]")
        return re.replace(t, " ").trim().split(Regex("\\s+")).joinToString(" ")
    }

    private fun longTensor(v: IntArray): OnnxTensor =
        OnnxTensor.createTensor(env, LongBuffer.wrap(v.map { it.toLong() }.toLongArray()), longArrayOf(1L, v.size.toLong()))

    private fun floatTensorFlat(data: FloatArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data.clone()), shape)

    private fun boolTensor(rows: Array<BooleanArray>, shape: LongArray): OnnxTensor {
        val n = rows.sumOf { it.size }
        val bb = ByteBuffer.allocate(n).order(ByteOrder.nativeOrder())
        for (r in rows) for (c in r) bb.put(if (c) 1 else 0)
        bb.rewind()
        return OnnxTensor.createTensor(env, bb, shape, OnnxJavaType.BOOL)
    }

    private fun floatOut(result: OrtSession.Result, index: Int): FloatArray {
        val t = result.get(index) as OnnxTensor
        val buf = t.floatBuffer
        val n = buf.remaining()
        val data = FloatArray(n)
        buf.get(data)
        t.close()
        return data
    }

    private fun runEncoder(src: IntArray): FloatArray {
        val L = src.size
        val mask = Array(L) { i ->
            BooleanArray(L) { j -> src[i] != srcPad && src[j] != srcPad }
        }
        val inputs = linkedMapOf<String, ai.onnxruntime.OnnxTensorLike>(
            "src" to longTensor(src),
            "src_mask" to boolTensor(mask, longArrayOf(1L, 1L, L.toLong(), L.toLong())),
        )
        val out = encoder.run(inputs)
        return floatOut(out, 0).also { out.close() }
    }

    private fun runDecoder(trg: IntArray, encFlat: FloatArray, src: IntArray): FloatArray {
        val T = trg.size
        val L = src.size
        val srcTrg = Array(T) { i ->
            BooleanArray(L) { j -> trg[i] != trgPad && src[j] != srcPad }
        }
        val trgMask = Array(T) { i ->
            BooleanArray(T) { j -> trg[i] != trgPad && trg[j] != trgPad && i >= j }
        }
        val inputs = linkedMapOf<String, ai.onnxruntime.OnnxTensorLike>(
            "trg" to longTensor(trg),
            "enc_src" to floatTensorFlat(encFlat, longArrayOf(1L, L.toLong(), H.toLong())),
            "trg_mask" to boolTensor(trgMask, longArrayOf(1L, 1L, T.toLong(), T.toLong())),
            "src_trg_mask" to boolTensor(srcTrg, longArrayOf(1L, 1L, T.toLong(), L.toLong())),
        )
        val out = decoder.run(inputs)
        return floatOut(out, 0).also { out.close() }
    }

    private fun srcJValid(src: IntArray, j: Int): Boolean = src[j] != srcPad

    /** run tashkeel over one non-empty text; returns the diacritized phrase */
    fun doTashkeel(text: String): String {
        val processed = preprocess(text)
        if (processed.isBlank()) return text
        val (inputIds, _) = tokenizer.encode(processed, testMatch = false)
        val src = inputIds
        val encFlat = runEncoder(src)
        var trg = intArrayOf(bosIdx)
        for (i in 0 until src.size - 1) {
            val preds = runDecoder(trg, encFlat, src)           // [1,T,18]
            val base = (trg.size - 1) * V
            var best = 0
            for (j in 1 until V) if (preds[base + j] > preds[base + best]) best = j
            val grown = trg.copyOf(trg.size + 1)
            grown[trg.size] = best
            trg = grown
            // space handling: positions aligned with source spaces must be <NT>
            val n = minOf(trg.size, src.size)
            for (t in 0 until n) if (src[t] == spaceIdx) trg[t] = ntIdx
        }
        return tokenizer.decode(arrayOf(src), arrayOf(trg)).first()
    }

    companion object {
        private const val V = 18 // tashkeel vocab size (model decoder output)
        private const val H = 512 // encoder hidden
    }

    override fun close() {
        try { encoder.close() } catch (_: Exception) {}
        try { decoder.close() } catch (_: Exception) {}
    }
}
