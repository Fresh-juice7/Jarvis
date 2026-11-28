package com.example.voicecmd

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object Bus {
    @Volatile var sink: ((String) -> Unit)? = null
    fun log(s: String) { sink?.invoke(s) }
}

/** Cuts speech out of the mic stream: starts when loud, ends after ~0.6s of quiet. Feed 160-sample (10 ms) chunks. */
class UtteranceCapturer {
    private var noise = 200f
    private val pre = ArrayDeque<ShortArray>()
    private var buf = ArrayList<ShortArray>()
    private var active = false
    private var loud = 0
    private var quiet = 0

    fun feed(chunk: ShortArray): ShortArray? {
        var s = 0.0
        for (x in chunk) s += x.toDouble() * x
        val rms = sqrt(s / chunk.size).toFloat()
        val thr = max(noise * 3f, 500f)
        val copy = chunk.copyOf()
        if (!active) {
            if (rms < thr) noise = max(100f, 0.97f * noise + 0.03f * rms)
            pre.addLast(copy); if (pre.size > 20) pre.removeFirst()
            loud = if (rms > thr) loud + 1 else 0
            if (loud >= 3) { active = true; quiet = 0; buf = ArrayList(pre); pre.clear() }
            return null
        }
        buf.add(copy)
        quiet = if (rms < thr) quiet + 1 else 0
        if (quiet >= 60 || buf.size >= 400) {
            val keep = buf.size - max(0, quiet - 15)
            val chunks = buf.subList(0, max(0, keep)).toList()
            active = false; loud = 0; quiet = 0; buf = ArrayList()
            if (chunks.size < 40) return null // shorter than 0.4 s = noise
            val out = ShortArray(chunks.size * 160)
            chunks.forEachIndexed { i, c -> System.arraycopy(c, 0, out, i * 160, 160) }
            return out
        }
        return null
    }
}

object Mic {
    fun open(): AudioRecord {
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val ar = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, max(min, 16000))
        check(ar.state == AudioRecord.STATE_INITIALIZED) { "mic init failed" }
        return ar
    }

    /** Blocks until you say something (or timeout). Used when recording samples. */
    fun readUtterance(timeoutMs: Long): ShortArray? {
        val ar = open(); val cap = UtteranceCapturer(); val buf = ShortArray(160)
        val end = System.currentTimeMillis() + timeoutMs
        ar.startRecording()
        try {
            while (System.currentTimeMillis() < end) {
                var got = 0
                while (got < 160) { val r = ar.read(buf, got, 160 - got); if (r <= 0) return null; got += r }
                val u = cap.feed(buf)
                if (u != null) return u
            }
        } finally { ar.stop(); ar.release() }
        return null
    }
}

/** Plays YOUR recorded replies / samples. */
object Player {
    fun playRandom(ctx: Context) {
        val f = Store.list(ctx, Store.RESPONSE).randomOrNull() ?: return
        playPcm(Store.readPcm(f))
    }

    /** Blocks until playback finishes. */
    fun playPcm(pcm: ShortArray) {
        if (pcm.isEmpty()) return
        var peak = 1
        for (x in pcm) peak = max(peak, abs(x.toInt()))
        val g = min(3f, 26000f / peak)
        val out = ShortArray(pcm.size) { (pcm[it] * g).toInt().coerceIn(-32768, 32767).toShort() }
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(16000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(out.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        try {
            track.write(out, 0, out.size)
            track.play()
            Thread.sleep(out.size * 1000L / 16000 + 150)
        } finally { track.release() }
    }
}
