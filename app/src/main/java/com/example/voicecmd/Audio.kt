package com.example.voicecmd

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.view.KeyEvent
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object Bus {
    @Volatile var sink: ((String) -> Unit)? = null
    fun log(s: String) { sink?.invoke(s) }
}

/**
 * Cuts speech out of the mic stream (feed it 160-sample / 10 ms chunks).
 * The "how loud is quiet" level is learned continuously, so a noisy room or a playing video raises the bar.
 */
class UtteranceCapturer {
    private val hist = FloatArray(150) // loudness of the last 1.5 s of idle audio
    private var hn = 0
    private var hi = 0
    private var tick = 0
    private var noise = 150f
    private val pre = ArrayDeque<ShortArray>()
    private var buf = ArrayList<ShortArray>()
    private var active = false
    private var loud = 0
    private var quiet = 0

    fun reset() { active = false; loud = 0; quiet = 0; buf = ArrayList(); pre.clear() }

    /** Forget the learned noise level (e.g. right after a video was paused). */
    fun forgetNoise() { hn = 0; hi = 0; tick = 0; noise = 150f }

    fun feed(chunk: ShortArray): ShortArray? {
        var s = 0.0
        for (x in chunk) s += x.toDouble() * x
        val rms = sqrt(s / chunk.size).toFloat()
        val thr = max(noise * 2.6f, 350f)
        val copy = chunk.copyOf()
        if (!active) {
            hist[hi] = rms; hi = (hi + 1) % hist.size; if (hn < hist.size) hn++
            if (++tick % 25 == 0 && hn >= 50) {
                val tmp = hist.copyOf(hn); tmp.sort()
                noise = max(60f, tmp[(hn * 0.25f).toInt()])
            }
            pre.addLast(copy); if (pre.size > 25) pre.removeFirst()
            loud = if (rms > thr) loud + 1 else 0
            if (loud >= 3) { active = true; quiet = 0; buf = ArrayList(pre); pre.clear() }
            return null
        }
        buf.add(copy)
        quiet = if (rms < thr) quiet + 1 else 0
        if (quiet >= 60 || buf.size >= 400) {
            val keep = buf.size - max(0, quiet - 15)
            val chunks = buf.subList(0, max(0, keep)).toList()
            reset()
            if (chunks.size < 40) return null // shorter than 0.4 s = noise
            val out = ShortArray(chunks.size * 160)
            chunks.forEachIndexed { i, c -> System.arraycopy(c, 0, out, i * 160, 160) }
            return out
        }
        return null
    }
}

object Mic {
    private val effects = ArrayList<AudioEffect>()

    fun open(ctx: Context): AudioRecord {
        val aec = ctx.getSharedPreferences("p", Context.MODE_PRIVATE).getBoolean("aec", false)
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val src = if (aec) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC
        val ar = AudioRecord(src, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, 32000))
        check(ar.state == AudioRecord.STATE_INITIALIZED) { "mic init failed" }
        for (e in effects) try { e.release() } catch (ex: Exception) {}
        effects.clear()
        if (aec) {
            try {
                if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(ar.audioSessionId)?.let { it.enabled = true; effects.add(it) }
                if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(ar.audioSessionId)?.let { it.enabled = true; effects.add(it) }
            } catch (ex: Exception) { Bus.log("Echo cancel not available: ${ex.message}") }
        }
        return ar
    }

    /** Blocks until you say something (or timeout). Used when recording samples. */
    fun readUtterance(ctx: Context, timeoutMs: Long): ShortArray? {
        val ar = open(ctx); val cap = UtteranceCapturer(); val buf = ShortArray(160)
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

/** Pause / resume whatever video or music is playing, like the headset button does. */
object Media {
    private fun am(ctx: Context) = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    fun playing(ctx: Context): Boolean = am(ctx).isMusicActive
    fun pause(ctx: Context) = key(ctx, KeyEvent.KEYCODE_MEDIA_PAUSE)
    fun play(ctx: Context) = key(ctx, KeyEvent.KEYCODE_MEDIA_PLAY)
    private fun key(ctx: Context, code: Int) {
        val a = am(ctx)
        a.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        a.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }
}

/** Plays your recorded samples and a short "I'm listening" beep. */
object Player {
    fun beep() {
        try {
            val t = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            t.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            Thread.sleep(220)
            t.release()
        } catch (e: Exception) { }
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
