package com.example.voicecmd

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent

class Action(val label: String, val exec: (Context) -> Unit)

/**
 * ADD YOUR OWN FUNCTIONS HERE. Each line = one command that shows up in the app.
 * Key (left) is a unique id, label is what you see, the lambda is what runs.
 * Then in the app tap Record next to it and say e.g. "Hey Jarvis, turn on YouTube" 3 times.
 */
object Actions {
    val all: LinkedHashMap<String, Action> = linkedMapOf(
        "youtube" to Action("Open YouTube") { app(it, "com.google.android.youtube") },
        "spotify" to Action("Open Spotify") { app(it, "com.spotify.music") },
        "maps" to Action("Open Google Maps") { app(it, "com.google.android.apps.maps") },
        "flash_on" to Action("Flashlight on") { torch(it, true) },
        "flash_off" to Action("Flashlight off") { torch(it, false) },
        "play_pause" to Action("Play / pause media") { mediaKey(it, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) },
        "next_track" to Action("Next track") { mediaKey(it, KeyEvent.KEYCODE_MEDIA_NEXT) },
        "vol_up" to Action("Volume up") { vol(it, AudioManager.ADJUST_RAISE) },
        "vol_down" to Action("Volume down") { vol(it, AudioManager.ADJUST_LOWER) },
        "google" to Action("Open google.com") { url(it, "https://google.com") },
        // Example "script": several steps in a row
        "movie_mode" to Action("Movie mode (example script)") { c ->
            vol(c, AudioManager.ADJUST_RAISE); vol(c, AudioManager.ADJUST_RAISE)
            Thread { Thread.sleep(500); app(c, "com.google.android.youtube") }.start()
        },
    )

    fun app(c: Context, pkg: String) {
        val i = c.packageManager.getLaunchIntentForPackage(pkg)
        if (i == null) { Bus.log("App not installed: $pkg"); return }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); c.startActivity(i)
    }

    fun url(c: Context, u: String) =
        c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    fun torch(c: Context, on: Boolean) {
        val cm = c.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return
        cm.setTorchMode(id, on)
    }

    fun mediaKey(c: Context, code: Int) {
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    fun vol(c: Context, dir: Int) {
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
    }
}
