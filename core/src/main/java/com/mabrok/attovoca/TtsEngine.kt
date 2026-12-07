package com.mabrok.attovoca

import ai.onnxruntime.OrtEnvironment
import com.mabrok.attovoca.catt.CattInference
import kotlin.math.abs
import java.io.Closeable
import java.io.ByteArrayOutputStream

/**
 * Full synthesis pipeline (port of app.py synthesize() + the tiny-voca text pipeline).
 *
 * text -> numbers as words -> sentence split -> [CATT diacritize -> MSA phonemes]
 *      -> <= MAX_TOKENS chunking (clause, then word half, recursively) -> TTS ONNX per chunk
 *      -> 0.12 s silence gap between chunks -> 0.9 peak-normalize -> PCM16 24 kHz WAV
 */
class TtsEngine(
    private val env: OrtEnvironment,
    modelPath: String,
    private val catt: CattInference,
    private val numThreads: Int = 4,
) : Closeable {

    private val tts = TtsModel(env, modelPath, numThreads)
    private val frontend = ArFrontend(catt)

    companion object {
        const val SAMPLE_RATE = 24000
        const val GAP_SECONDS = 0.12
        const val MAX_CHARS = 3000
        const val MAX_TOKENS = 500 // model max_tokens 512 - 12
        const val PITCH_SHIFT_PER_SEMITONE = 0.058
        internal val SENTENCE_END = Regex("(?<=[.!?\u061F\u2026])\\s+(?=\\S)")
        internal val CLAUSE_END = Regex("(?<=[\u060C,;\u061B:])\\s+")
    }

    data class SynthesisResult(
        val wav: ByteArray,
        val diacritized: String,
        val seconds: Double,
    )

    private fun pieces(piece: String): List<String> {
        val byClause = CLAUSE_END.split(piece).filter { it.trim().isNotEmpty() }
        if (byClause.size > 1) return byClause
        val words = piece.trim().split(Regex("\\s+"))
        if (words.size < 2) return emptyList()
        val half = words.size / 2
        return listOf(words.take(half).joinToString(" "), words.drop(half).joinToString(" "))
    }

    private fun read(
        piece: String,
        voiceIdx: Int,
        speed: Double,
        pitchSt: Double,
        pitchRange: Double,
        waves: ArrayList<FloatArray>,
        diacritized: ArrayList<String>,
        gap: FloatArray,
    ) {
        val phones = frontend.phonemize(piece) ?: return
        if (phones.ids.size <= MAX_TOKENS) {
            val wav = tts.runChunk(phones.ids, phones.stress, voiceIdx, speed, pitchSt, pitchRange)
            waves.add(wav)
            waves.add(gap)
            diacritized.addAll(phones.diacritized)
            return
        }
        for (p in pieces(piece)) if (p.trim().isNotEmpty()) {
            read(p, voiceIdx, speed, pitchSt, pitchRange, waves, diacritized, gap)
        }
    }

    fun synthesize(
        text: String,
        voiceIdx: Int,
        speed: Double = 1.0,
        pitchShiftSt: Double = 0.0,
        pitchRange: Double = 1.0,
    ): SynthesisResult {
        var t = text.trim()
        if (t.isEmpty()) throw IllegalArgumentException("text required")
        if (t.length > MAX_CHARS) throw IllegalArgumentException("too long (max $MAX_CHARS chars)")
        if (!".!?؟…".contains(t[t.length - 1])) t += "."
        val expanded = Numbers.expandNumbers(t)

        val waves = ArrayList<FloatArray>()
        val diacritized = ArrayList<String>()
        val gap = FloatArray((GAP_SECONDS * SAMPLE_RATE).toInt())
        for (sentence in SENTENCE_END.split(expanded)) if (sentence.trim().isNotEmpty()) {
            read(sentence, voiceIdx, speed, pitchShiftSt, pitchRange, waves, diacritized, gap)
        }
        if (waves.isEmpty()) throw IllegalArgumentException("no Arabic text to read (لا يوجد نص عربي للقراءة)")

        val audio = waves.fold(0) { a, w -> a + w.size }
        val all = FloatArray(audio)
        var o = 0
        for (w in waves.dropLast(1)) {
            System.arraycopy(w, 0, all, o, w.size)
            o += w.size
        }
        val peak = all.maxOfOrNull { abs(it.toDouble()) } ?: 0.0
        val norm = if (peak > 0.0) (0.9 / peak).toFloat() else 1f
        for (i in all.indices) all[i] = all[i] * norm
        val wav = wavPcm16(all)
        return SynthesisResult(wav, diacritized.joinToString(" ").trim(), all.size / SAMPLE_RATE.toDouble())
    }

    /** pure-JVM PCM16 mono little-endian RIFF/WAVE/PCM writer */
    fun wavPcm16(samples: FloatArray): ByteArray {
        val n = samples.size
        val out = ByteArrayOutputStream(44 + n * 2)
        fun le16(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
        fun le32(v: Int) { le16(v and 0xFFFF); le16((v ushr 16) and 0xFFFF) }
        out.write('R'.code); out.write('I'.code); out.write('F'.code); out.write('F'.code)
        le32(36 + n * 2)
        out.write('W'.code); out.write('A'.code); out.write('V'.code); out.write('E'.code)
        out.write('f'.code); out.write('m'.code); out.write('t'.code); out.write(' '.code)
        le32(16); le16(1); le16(1)
        le32(SAMPLE_RATE); le32(SAMPLE_RATE * 2); le16(2); le16(16)
        out.write('d'.code); out.write('a'.code); out.write('t'.code); out.write('a'.code)
        le32(n * 2)
        var i = 0
        while (i < n) {
            val v = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
            le16(v)
            i++
        }
        return out.toByteArray()
    }

    override fun close() {
        tts.close()
    }
}
