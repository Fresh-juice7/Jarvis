package com.example.voicecmd

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Speaks answers out loud (time, battery, jokes...) with the phone's built-in text-to-speech. */
object Speaker {
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private val pending = ArrayList<String>()

    @Synchronized
    fun init(ctx: Context) {
        if (tts != null) return
        tts = TextToSpeech(ctx.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.ENGLISH
                synchronized(this) {
                    ready = true
                    pending.forEach { tts?.speak(it, TextToSpeech.QUEUE_ADD, null, "j") }
                    pending.clear()
                }
            } else Bus.log("Text-to-speech not available on this phone")
        }
    }

    fun say(ctx: Context, text: String) {
        Bus.log("Jarvis: $text")
        init(ctx)
        synchronized(this) {
            if (ready) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "j") else pending.add(text)
        }
    }

    /** Lets the mic stay off until the spoken answer is finished (so it can't hear itself). */
    fun waitDone(maxMs: Long = 8000) {
        val end = System.currentTimeMillis() + maxMs
        Thread.sleep(400)
        while (System.currentTimeMillis() < end &&
            ((!ready && pending.isNotEmpty()) || tts?.isSpeaking == true)) Thread.sleep(100)
    }
}
