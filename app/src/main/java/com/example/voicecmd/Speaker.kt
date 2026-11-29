package com.example.voicecmd

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** Speaks answers out loud (time, battery, jokes...) with a deep, British "Jarvis" style voice. */
object Speaker {
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private val pending = ArrayList<String>()
    private val busy = AtomicInteger(0)

    // Google voice codes that are male, best first. Phones differ in which voices are installed,
    // so the app also has a voice picker (PREV / NEXT) in the settings card.
    private val maleHints = listOf(
        "en-gb-x-gbb", "en-gb-x-gbd", "en-gb-x-rjs",
        "en-us-x-iom", "en-us-x-iol", "en-us-x-tpd"
    )

    @Synchronized
    fun init(ctx: Context) {
        if (tts != null) return
        val app = ctx.applicationContext
        tts = TextToSpeech(app) { status ->
            if (status == TextToSpeech.SUCCESS) {
                applyVoice(app)
                synchronized(this) {
                    ready = true
                    pending.forEach { tts?.speak(it, TextToSpeech.QUEUE_ADD, null, "j") }
                    pending.clear()
                }
            } else Bus.log("Text-to-speech not available on this phone")
        }
    }

    /** All English voices installed on the phone (offline ones first). */
    fun voices(): List<Voice> =
        (tts?.voices ?: emptySet<Voice>())
            .filter { it.locale.language == "en" }
            .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.locale.country }, { it.name }))

    /** Applies the saved (or best-guess male) voice, plus pitch and speed. */
    fun applyVoice(ctx: Context) {
        val t = tts ?: return
        val p = ctx.applicationContext.getSharedPreferences("p", Context.MODE_PRIVATE)
        t.language = Locale.UK
        t.setPitch(p.getFloat("pitch", 0.85f))
        t.setSpeechRate(0.95f)
        val all = voices()
        val saved = p.getString("voice", null)
        val pick = all.firstOrNull { it.name == saved }
            ?: maleHints.firstNotNullOfOrNull { h -> all.firstOrNull { it.name.startsWith(h) } }
        if (pick != null) t.voice = pick
    }

    private fun pretty(v: Voice): String {
        val code = if (v.name.contains("-x-")) v.name.substringAfter("-x-").substringBefore("-") else v.name
        val country = v.locale.getDisplayCountry(Locale.ENGLISH).ifEmpty { v.locale.language }
        return "$country - $code${if (v.isNetworkConnectionRequired) " (online)" else ""}"
    }

    fun label(): String {
        val v = tts?.voice ?: return "default voice"
        return pretty(v)
    }

    /** Switch to the next (+1) or previous (-1) voice and remember it. */
    fun cycle(ctx: Context, dir: Int): String {
        val all = voices()
        if (all.isEmpty()) return "No English voices found - install voice data in Text-to-speech settings"
        val cur = tts?.voice?.name
        val i = all.indexOfFirst { it.name == cur }
        val next = all[((if (i < 0) 0 else i) + dir + all.size) % all.size]
        ctx.applicationContext.getSharedPreferences("p", Context.MODE_PRIVATE)
            .edit().putString("voice", next.name).apply()
        applyVoice(ctx)
        return pretty(next)
    }

    private val acks = listOf(
        "Right away, sir.", "Yes, sir.", "Certainly, sir.",
        "On it, sir.", "As you wish, sir.", "Of course, sir."
    )

    /** Short spoken acknowledgement before an action runs. */
    fun ack(ctx: Context) = say(ctx, acks.random())

    fun say(ctx: Context, text: String) {
        Bus.log("Jarvis: $text")
        init(ctx)
        synchronized(this) {
            if (ready) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "j") else pending.add(text)
        }
    }

    /** Runs slow work (internet, location) off the main thread; waitDone() keeps the mic off until it has finished talking. */
    fun async(block: () -> Unit) {
        busy.incrementAndGet()
        Thread {
            try { block() } catch (e: Exception) { Bus.log("Error: ${e.message}") } finally { busy.decrementAndGet() }
        }.start()
    }

    /** Lets the mic stay off until the spoken answer is finished (so it can't hear itself). */
    fun waitDone(maxMs: Long = 25000) {
        val end = System.currentTimeMillis() + maxMs
        Thread.sleep(400)
        var idle = 0
        while (System.currentTimeMillis() < end) {
            val active = busy.get() > 0 || (!ready && pending.isNotEmpty()) || tts?.isSpeaking == true
            if (active) idle = 0 else if (++idle >= 3) break
            Thread.sleep(100)
        }
    }
}
