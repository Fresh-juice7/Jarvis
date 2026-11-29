package com.example.voicecmd

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlin.concurrent.thread

class ListenService : Service() {
    companion object { @Volatile var running = false }
    @Volatile private var alive = false
    private val prefs: SharedPreferences get() = getSharedPreferences("p", MODE_PRIVATE)

    private sealed class Decision {
        object None : Decision()
        object Wake : Decision()
        class Cmd(val act: Action) : Decision()
    }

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
        if (Build.VERSION.SDK_INT >= 29) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            val hasLoc = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (hasLoc) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            startForeground(1, n, type)
        } else startForeground(1, n)
        Speaker.init(this)
        if (!alive) { alive = true; running = true; thread { loop() } }
        return START_STICKY
    }

    override fun onDestroy() { alive = false; running = false; super.onDestroy() }

    /** Non-null = the app should be OFF right now. */
    private fun blockReason(): String? {
        if (prefs.getBoolean("pauseSilent", true)) {
            val am = getSystemService(AudioManager::class.java)
            if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return "silent/vibrate mode"
        }
        if (prefs.getBoolean("pauseDnd", true)) {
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
                Bus.log("Listening...")
            }
            listenUntilBlocked()
        }
    }

    private fun readChunk(ar: AudioRecord, buf: ShortArray): Boolean {
        var got = 0
        while (got < 160 && alive) {
            val r = ar.read(buf, got, 160 - got)
            if (r <= 0) return false
            got += r
        }
        return alive
    }

    /** Listens with the mic until stopped or silent/DND turns on, then releases the mic. */
    private fun listenUntilBlocked() {
        try { Store.model(this) } catch (e: Exception) { Bus.log("Model error: ${e.message}") } // warm up
        val ar = try { Mic.open(this) } catch (e: Exception) {
            Bus.log("Mic error: ${e.message}"); Thread.sleep(3000); return
        }
        val cap = UtteranceCapturer()
        val buf = ShortArray(160)
        var last = 0L
        var tick = 0
        ar.startRecording()
        try {
            while (alive) {
                if (++tick % 100 == 0 && blockReason() != null) return
                if (!readChunk(ar, buf)) { Thread.sleep(500); return }
                val utt = cap.feed(buf) ?: continue
                if (System.currentTimeMillis() - last < 1200) continue
                val playing = Media.playing(this)
                val d = try { decide(utt, playing) } catch (e: Exception) { Bus.log("Match error: ${e.message}"); Decision.None }
                when (d) {
                    is Decision.Wake -> wakeFlow(ar, cap, playing)
                    is Decision.Cmd -> { runCommand(ar, d.act, playing, false); cap.reset(); cap.forgetNoise() }
                    else -> {}
                }
                last = System.currentTimeMillis()
            }
        } finally { ar.stop(); ar.release() }
    }

    private fun ratioLimit(playing: Boolean): Float {
        val r = prefs.getFloat("ratio", 1.7f)
        return if (playing) r * 0.85f else r
    }

    /** Is this really YOUR voice (and not someone in a video)? Returns null if fine, else the reason. */
    private fun gateWhy(model: Model, g: Group, feat: Feat, playing: Boolean): String? {
        if (!prefs.getBoolean("voiceGate", true)) return null
        val vLimit = if (playing) 2.5f else 3.2f
        val pLimit = if (playing) 0.22f else 0.30f
        val vg = model.voiceGap(g, feat)
        if (vg != null && vg > vLimit) return "not your voice (%.1f > %.1f)".format(vg, vLimit)
        val pg = model.pitchGap(g, feat)
        if (pg != null && pg > pLimit) return "pitch differs from yours"
        return null
    }

    private fun describe(tag: String, h: Hit, verdict: String): String =
        "%s %s %.2f | next %s %.2f -> %s".format(
            tag, h.key ?: "-", minOf(h.ratio, 99f), h.key2 ?: "-", minOf(h.ratio2, 99f), verdict)

    /** Idle listening: is it the wake phrase, a full command, or nothing? */
    private fun decide(utt: ShortArray, playing: Boolean): Decision {
        val model = Store.model(this)
        if (model.full.isEmpty() && model.wake == null) { Bus.log("No recordings yet"); return Decision.None }
        val feat = Mfcc.extract(utt)
        if (feat.n < 20) return Decision.None
        val q = Mfcc.norm(feat)
        val limit = ratioLimit(playing)
        val cmd = model.best(q, model.full.values)
        val wg = model.wake
        val wake = if (wg != null) model.best(q, listOf(wg)) else null

        if (wake != null && wg != null && wake.ratio <= limit &&
            (cmd.key == null || cmd.ratio > limit || wake.ratio < cmd.ratio)) {
            val why = gateWhy(model, wg, feat, playing)
            Bus.log(describe("WAKE", wake, why ?: "OK"))
            return if (why == null) Decision.Wake else Decision.None
        }
        val act = verdict(model, cmd, model.full, feat, playing, limit, "heard")
        return if (act != null) Decision.Cmd(act) else Decision.None
    }

    private fun verdict(model: Model, hit: Hit, groups: Map<String, Group>, feat: Feat,
                        playing: Boolean, limit: Float, tag: String): Action? {
        val key = hit.key
        val act = if (key != null) Actions.all[key] else null
        val g = if (key != null) groups[key] else null
        if (key == null || act == null || g == null) return null
        val why = when {
            hit.ratio > limit -> "too different (limit %.1f)".format(limit)
            hit.ratio2 < hit.ratio * 1.06f -> "too close to ${hit.key2}, record more samples"
            else -> gateWhy(model, g, feat, playing)
        }
        Bus.log(describe(tag, hit, why ?: "OK"))
        return if (why == null) act else null
    }

    /** After "Hey Jarvis": pause the video, beep, and wait for the command itself. */
    private fun wakeFlow(ar: AudioRecord, cap: UtteranceCapturer, wasPlaying: Boolean) {
        if (wasPlaying) { Media.pause(this); Thread.sleep(300) }
        ar.stop()
        Player.beep()
        ar.startRecording()
        cap.reset(); cap.forgetNoise()
        Bus.log("Yes? Say your command...")
        val utt = waitUtterance(ar, cap, 6000)
        var ran = false
        if (utt != null) {
            val act = try { matchCommand(utt) } catch (e: Exception) { Bus.log("Match error: ${e.message}"); null }
            if (act != null) {
                runCommand(ar, act, wasPlaying, true)
                ran = true
            } else {
                ar.stop()
                Speaker.say(this, "Sorry sir, I didn't catch that.")
                Speaker.waitDone()
                ar.startRecording()
            }
        } else Bus.log("No command heard")
        if (!ran && wasPlaying && prefs.getBoolean("resume", true)) Media.play(this)
        cap.reset(); cap.forgetNoise()
    }

    private fun waitUtterance(ar: AudioRecord, cap: UtteranceCapturer, ms: Long): ShortArray? {
        val buf = ShortArray(160)
        val end = System.currentTimeMillis() + ms
        while (alive && System.currentTimeMillis() < end) {
            if (!readChunk(ar, buf)) return null
            val u = cap.feed(buf)
            if (u != null) return u
        }
        return null
    }

    /** The command after the wake word: matches both "command only" and full-phrase recordings. */
    private fun matchCommand(utt: ShortArray): Action? {
        val model = Store.model(this)
        val feat = Mfcc.extract(utt)
        if (feat.n < 12) return null
        val q = Mfcc.norm(feat)
        val limit = ratioLimit(false)
        val hc = model.best(q, model.cmd.values)
        val hf = model.best(q, model.full.values)
        return if (hc.ratio <= hf.ratio) verdict(model, hc, model.cmd, feat, false, limit, "cmd")
        else verdict(model, hf, model.full, feat, false, limit, "cmd")
    }

    private fun runCommand(ar: AudioRecord, act: Action, wasPlaying: Boolean, fromWake: Boolean) {
        val isAsk = act.cat == "Ask Jarvis"
        val resume = prefs.getBoolean("resume", true)
        var paused = fromWake && wasPlaying
        if (!paused && wasPlaying && isAsk && resume) { Media.pause(this); paused = true; Thread.sleep(250) }
        ar.stop() // mic off while Jarvis talks so it can't hear itself
        if (!act.speaks) Speaker.ack(this)
        Handler(Looper.getMainLooper()).post {
            try { act.exec(this) } catch (e: Exception) { Bus.log("Error: ${e.message}") }
        }
        Speaker.waitDone()
        if (paused && isAsk && resume) Media.play(this)
        ar.startRecording()
    }
}
