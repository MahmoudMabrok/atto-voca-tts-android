package com.mabrok.attovoca

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Runs the atto-voca-arabic TTS ONNX model (3.8 MB, 24 kHz mono float output).
 *
 * Graph (verified with onnxruntime):
 *   tokens/stress int64 [1,T], voice int64 [1], speed/pitch_shift/pitch_range float32 [1]
 *   -> audio float [?, samples]
 */
class TtsModel(
    private val env: OrtEnvironment,
    modelPath: String,
    numThreads: Int,
) : Closeable {

    private val session: OrtSession

    init {
        val opts = OrtSession.SessionOptions()
        if (numThreads > 0) opts.setIntraOpNumThreads(numThreads)
        session = env.createSession(modelPath, opts)
    }

    /** synthesize one chunk; returns mono 24 kHz float32 audio */
    fun runChunk(
        ids: IntArray,
        stress: IntArray,
        voiceIdx: Int,
        speed: Double,
        pitchShiftSt: Double,
        pitchRange: Double,
    ): FloatArray {
        val pitchShift = (pitchShiftSt * 0.058).toFloat()
        val inputs = linkedMapOf<String, ai.onnxruntime.OnnxTensorLike>(
            "tokens" to OnnxTensor.createTensor(
                env, LongBuffer.wrap(ids.map { it.toLong() }.toLongArray()), longArrayOf(1L, ids.size.toLong())),
            "stress" to OnnxTensor.createTensor(
                env, LongBuffer.wrap(stress.map { it.toLong() }.toLongArray()), longArrayOf(1L, stress.size.toLong())),
            "voice" to OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(voiceIdx.toLong())), longArrayOf(1L)),
            "speed" to OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(speed.toFloat())), longArrayOf(1L)),
            "pitch_shift" to OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(pitchShift)), longArrayOf(1L)),
            "pitch_range" to OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(pitchRange.toFloat())), longArrayOf(1L)),
        )
        val result = session.run(inputs)
        val t = result.get(0) as OnnxTensor
        val buf = t.floatBuffer
        val data = FloatArray(buf.remaining())
        buf.get(data)
        t.close()
        result.close()
        return data
    }

    override fun close() {
        try { session.close() } catch (_: Exception) {}
    }
}
