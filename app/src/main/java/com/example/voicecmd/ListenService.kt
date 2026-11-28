package com.example.voicecmd

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlin.concurrent.thread

class ListenService : Service() {
    companion object { @Volatile var running = false }
    @Volatile private var alive = false

    override fun onBind(i: Intent?): IBinder? = null

    private fun note(text: String): Notification =
        Notification.Builder(this, "listen")
            .setContentTitle("Voice commands")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("listen", "Listening", NotificationManager.IMPORTANCE_LOW))
        val n = note("Listening for your commands")
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(1, n)
        Speaker.init(this)
        if (!alive) { alive = true; running = true; thread { loop() } }
        return START_STICKY
    }

    override fun onDestroy() { alive = false; running = false; super.onDestroy() }

    /** Non-null = the app should be OFF right now. */
    private fun blockReason(): String? {
        val p = getSharedPreferences("p", MODE_PRIVATE)
        if (p.getBoolean("pauseSilent", true)) {
            val am = getSystemService(AudioManager::class.java)
            if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return "silent/vibrate mode"
        }
        if (p.getBoolean("pauseDnd", true)) {
            val f = getSystemService(NotificationManager::class.java).currentInterruptionFilter
            if (f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
                return "Do Not Disturb"
        }
        return null
    }

    private fun loop() {
        val nm = getSystemService(NotificationManager::class.java)
        var state: String? = "init"
        while (alive) {
            val reason = blockReason()
            if (reason != null) {
                if (state != reason) {
                    state = reason
                    nm.notify(1, note("Paused: $reason (mic off)"))
                    Bus.log("Paused: $reason, mic off")
                }
                Thread.sleep(1000)
                continue
            }
            if (state != null) {
                state = null
                nm.notify(1, note("Listening for your commands"))
                Bus.log("Listening…")
            }
            listenUntilBlocked()
        }
    }

    /** Listens with the mic until stopped or silent/DND turns on, then releases the mic. */
    private fun listenUntilBlocked() {
        val ar = try { Mic.open() } catch (e: Exception) {
            Bus.log("Mic error: ${e.message}"); Thread.sleep(3000); return
        }
        var cap = UtteranceCapturer()
        val buf = ShortArray(160)
        var last = 0L
        var tick = 0
        ar.startRecording()
        try {
            while (alive) {
                if (++tick % 100 == 0 && blockReason() != null) return
                var got = 0
                while (got < 160 && alive) {
                    val r = ar.read(buf, got, 160 - got)
                    if (r <= 0) { Thread.sleep(500); return }
                    got += r
                }
                val utt = cap.feed(buf) ?: continue
                if (System.currentTimeMillis() - last < 1500) continue
                val act = match(utt)
                if (act != null) {
                    // mic off while the reply plays so it doesn't hear itself
                    ar.stop()
                    try { Player.playRandom(this) } catch (e: Exception) { Bus.log("Reply error: ${e.message}") }
                    Handler(Looper.getMainLooper()).post {
                        try { act.exec(this) } catch (e: Exception) { Bus.log("Error: ${e.message}") }
                    }
                    Speaker.waitDone()
                    cap = UtteranceCapturer()
                    ar.startRecording()
                }
                last = System.currentTimeMillis()
            }
        } finally { ar.stop(); ar.release() }
    }

    private fun match(utt: ShortArray): Action? {
        val templates = Store.loadAll(this)
        if (templates.isEmpty()) { Bus.log("No recordings yet"); return null }
        val r = Matcher.best(templates, Mfcc.compute(utt))
        val thr = getSharedPreferences("p", MODE_PRIVATE).getFloat("thr", 3.8f)
        val act = r.key?.let { Actions.all[it] } ?: return null
        val verdict = when {
            r.best >= thr -> "NOT RUN: score is above the limit, raise the strictness slider"
            r.second <= r.best * 1.05f -> "NOT RUN: too close to ${r.secondKey}, record more samples of both"
            else -> "OK"
        }
        val sec = if (r.second > 100f) "-" else "%.2f".format(r.second)
        Bus.log("heard %s %.2f | next %s %s | limit %.1f -> %s".format(r.key, r.best, r.secondKey ?: "-", sec, thr, verdict))
        return if (verdict == "OK") act else null
    }
}
