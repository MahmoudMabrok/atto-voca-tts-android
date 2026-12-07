package com.mabrok.attovoca.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper

/**
 * Plays a PCM16 mono WAV (any header length) using a static-mode [AudioTrack],
 * which makes pause/seek trivial. A single instance serves the result card
 * (with its own UI) or a shared "preview" slot (voice chips, compare rows).
 */
class AudioPlayer(onDone: (() -> Unit)? = null) {

    @Volatile private var track: AudioTrack? = null
    @Volatile private var trackPlaying = false
    @Volatile private var rate = 24000
    private val handler = Handler(Looper.getMainLooper())
    private var frames = 0

    val isPlaying: Boolean get() = trackPlaying

    private fun stopCurrent() {
        handler.removeCallbacks(pollRun)
        trackPlaying = false
        track?.release()
        track = null
        frames = 0
    }

    fun load(wav: ByteArray) {
        stopCurrent()
        val d = Wav.decode(wav)
        if (d.samples.isEmpty() || d.sampleRate <= 0) return
        frames = d.samples.size
        val at = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(d.sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(d.samples.size * 2)
            .build()
        at.write(d.samples, 0, d.samples.size)
        track = at
        rate = d.sampleRate
    }

    val durationMillis: Int
        get() = if (frames == 0) 0 else (frames * 1000L / rate).toInt()

    val positionMillis: Int
        get() = track?.let { t ->
            (t.playbackHeadPosition * 1000L / rate).toInt().coerceAtLeast(0)
        } ?: 0

    fun play() {
        val t = track ?: return
        // restart when the static buffer is exhausted
        if (positionMillis >= durationMillis - 60) t.setPlaybackHeadPosition(0)
        if (t.playState != AudioTrack.PLAYSTATE_PLAYING) {
            t.play()
        }
        trackPlaying = true
        poll()
    }

    fun pause() {
        trackPlaying = false
        handler.removeCallbacks(pollRun)
        track?.pause()
    }

    fun seekTo(millis: Int) {
        val t = track ?: return
        val wasPlaying = trackPlaying
        if (wasPlaying) t.pause()
        val framesPos = (millis * rate.toLong() / 1000).toInt().coerceIn(0, frames)
        t.setPlaybackHeadPosition(framesPos)
        if (wasPlaying) t.play()
        if (trackPlaying) poll()
    }

    fun stop() {
        stopCurrent()
    }

    /** release and clear (for teardown) */
    fun release() = stopCurrent()

    private val pollRun = object : Runnable {
        override fun run() {
            val t = track ?: return
            @Suppress("DEPRECATION")
            val playing = t.playState == AudioTrack.PLAYSTATE_PLAYING
            if (!playing) {
                trackPlaying = false
                if (onDone != null && frames > 0 && positionMillis >= durationMillis - 40) onDone?.invoke()
                return
            }
            handler.postDelayed(this, 80)
        }
    }

    private fun poll() {
        handler.removeCallbacks(pollRun)
        handler.postDelayed(pollRun, 80)
    }
}

/** minimal RIFF/WAVE PCM16 (mono or stereo->mono) parser; returns short samples + rate */
object Wav {
    data class Decoded(val samples: ShortArray, val sampleRate: Int, val channels: Int)

    fun decode(wav: ByteArray): Decoded {
        if (wav.size < 44 || wav[0] != 0x52.toByte() || wav[1] != 0x49.toByte() || wav[2] != 0x46.toByte() || wav[3] != 0x46.toByte())
            return Decoded(ShortArray(0), 0, 1)
        var off = 12
        var rate = 0
        var channels = 1
        var bits = 16
        var dataOff = -1
        var dataLen = 0
        while (off + 8 <= wav.size) {
            val id = str(wav, off, 4)
            val size = i32(wav, off + 4)
            off += 8
            when (id) {
                "fmt " -> {
                    channels = if (off + 2 < wav.size) u16(wav, off + 2) else 1
                    rate = if (off + 8 < wav.size) i32(wav, off + 4) else 24000
                    bits = if (off + 16 < wav.size) u16(wav, off + 14) else 16
                }
                "data" -> {
                    dataOff = off
                    dataLen = size
                }
            }
            off += size + (size and 1)
        }
        if (dataOff < 0 || rate <= 0) return Decoded(ShortArray(0), 0, 1)
        val end = minOf(wav.size, dataOff + dataLen)
        val n = (end - dataOff) / 2
        val pcm = ShortArray(n)
        for (i in 0 until n) pcm[i] = (w16(wav, dataOff + i * 2)).toShort()
        return if (channels > 1 && channels > 0) pcm.mixToMono(channels, rate) else Decoded(pcm, rate, 1)
    }

    private fun ShortArray.mixToMono(channels: Int, rate: Int): Decoded {
        val full = size / channels
        val out = ShortArray(full)
        for (c in 0 until full) {
            var s = 0
            for (k in 0 until channels) s += this[c * channels + k]
            out[c] = (s / channels).toShort()
        }
        return Decoded(out, rate, 1)
    }

    private fun str(b: ByteArray, off: Int, n: Int) =
        String(b, off.coerceAtLeast(0), (off + n).coerceAtMost(b.size) - off.coerceAtLeast(0))
    private fun u16(b: ByteArray, off: Int) = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
    private fun w16(b: ByteArray, off: Int) = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
    private fun i32(b: ByteArray, off: Int) =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
                ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)
}
