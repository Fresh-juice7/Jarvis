package com.example.voicecmd

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.random.Random

class Action(val label: String, val cat: String, val phrase: String, val speaks: Boolean, val exec: (Context) -> Unit)

/**
 * ADD YOUR OWN COMMANDS in the init block below. One add(...) line = one command in the app:
 *   add(key, category, label, "phrase you will say", { context -> ...what it does... })
 * key must be unique and never changed later (recordings are stored under it).
 * Use say(c, "text") to make Jarvis speak an answer.
 */
object Actions {
    val all = LinkedHashMap<String, Action>()

    private const val ASK = "Ask Jarvis"
    private const val MEDIA = "Media & volume"
    private const val APPS = "Apps"
    private const val PHONE = "Phone"
    private const val SCRIPTS = "Scripts"

    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val dateFmt = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.ENGLISH)
    private val jokes = listOf(
        "Why don't scientists trust atoms? Because they make up everything.",
        "Why do programmers prefer dark mode? Because light attracts bugs.",
        "I would tell you a UDP joke, but you might not get it.",
        "There are only ten kinds of people: those who understand binary and those who don't.",
        "Why did the developer go broke? Because he used up all his cache.",
        "My phone battery and I have one thing in common. We both run out of energy by noon."
    )

    // commands that already talk by themselves (no "Right away, sir" before them)
    private val selfSpeaking = setOf("good_morning", "good_night", "timer5")

    private fun add(key: String, cat: String, label: String, phrase: String, exec: (Context) -> Unit) {
        all[key] = Action(label, cat, "Hey Jarvis, $phrase", cat == ASK || key in selfSpeaking, exec)
    }

    init {
        // ---------- ASK JARVIS (answers out loud) ----------
        add("time", ASK, "Time", "what time is it") { c -> say(c, "It's ${LocalTime.now().format(timeFmt)}, sir.") }
        add("date", ASK, "Date", "what's the date") { c -> say(c, "Today is ${LocalDate.now().format(dateFmt)}.") }
        add("weekday", ASK, "Day of the week", "what day is it") { c ->
            say(c, "It's ${LocalDate.now().dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}, sir.")
        }
        add("battery", ASK, "Battery level", "how's the battery") { c ->
            val (p, charging) = battery(c)
            say(c, "Battery is at $p percent${if (charging) " and charging" else ""}, sir.")
        }
        add("online", ASK, "Internet status", "am I online") { c ->
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            say(c, when {
                caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "You're offline, sir."
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "You're online over Wi-Fi."
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "You're online over mobile data."
                else -> "You're online."
            })
        }
        add("storage", ASK, "Free storage", "how much storage is free") { c ->
            val gb = StatFs(Environment.getDataDirectory().path).availableBytes / 1_000_000_000.0
            say(c, "You have %.0f gigabytes free.".format(Locale.ENGLISH, gb))
        }
        add("uptime", ASK, "Phone uptime", "how long has the phone been on") { c ->
            val m = SystemClock.elapsedRealtime() / 60000
            say(c, "Your phone has been on for ${m / 60} hours and ${m % 60} minutes.")
        }
        add("volume_level", ASK, "Volume level", "what's the volume") { c ->
            val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val pct = am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            say(c, "Volume is at $pct percent.")
        }
        add("coin", ASK, "Flip a coin", "flip a coin") { c -> say(c, if (Random.nextBoolean()) "Heads." else "Tails.") }
        add("dice", ASK, "Roll a dice", "roll a dice") { c -> say(c, "You rolled a ${Random.nextInt(1, 7)}.") }
        add("joke", ASK, "Tell a joke", "tell me a joke") { c -> say(c, jokes.random()) }
        add("are_you_there", ASK, "Are you there?", "are you there") { c -> say(c, "At your service, sir.") }
        add("status", ASK, "Status report", "status") { c -> Info.status(c) }
        add("weather", ASK, "Weather", "what's the weather") { c -> Info.weather(c) }
        add("where_am_i", ASK, "Where am I", "where am I") { c -> Info.where(c) }
        add("notifications", ASK, "Read notifications", "read my notifications") { c -> Info.notifications(c) }

        // ---------- MEDIA & VOLUME ----------
        add("play_pause", MEDIA, "Play / pause", "play or pause") { c -> mediaKey(c, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
        add("next_track", MEDIA, "Next track", "next song") { c -> mediaKey(c, KeyEvent.KEYCODE_MEDIA_NEXT) }
        add("prev_track", MEDIA, "Previous track", "previous song") { c -> mediaKey(c, KeyEvent.KEYCODE_MEDIA_PREVIOUS) }
        add("vol_up", MEDIA, "Volume up", "volume up") { c -> vol(c, AudioManager.ADJUST_RAISE) }
        add("vol_down", MEDIA, "Volume down", "volume down") { c -> vol(c, AudioManager.ADJUST_LOWER) }
        add("mute", MEDIA, "Mute", "mute") { c -> vol(c, AudioManager.ADJUST_MUTE) }
        add("unmute", MEDIA, "Unmute", "unmute") { c -> vol(c, AudioManager.ADJUST_UNMUTE) }
        add("max_volume", MEDIA, "Max volume", "maximum volume") { c ->
            val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), AudioManager.FLAG_SHOW_UI)
        }
        add("youtube_music", MEDIA, "YouTube Music", "open YouTube Music") { c -> app(c, "com.google.android.apps.youtube.music") }

        // ---------- APPS ----------
        add("youtube", APPS, "YouTube", "turn on YouTube") { c -> app(c, "com.google.android.youtube") }
        add("spotify", APPS, "Spotify", "open Spotify") { c -> app(c, "com.spotify.music") }
        add("maps", APPS, "Google Maps", "open maps") { c -> app(c, "com.google.android.apps.maps") }
        add("google", APPS, "Google (web)", "open Google") { c -> url(c, "https://google.com") }
        add("chrome", APPS, "Chrome", "open Chrome") { c -> app(c, "com.android.chrome") }
        add("gmail", APPS, "Gmail", "open Gmail") { c -> app(c, "com.google.android.gm") }
        add("whatsapp", APPS, "WhatsApp", "open WhatsApp") { c -> app(c, "com.whatsapp") }
        add("instagram", APPS, "Instagram", "open Instagram") { c -> app(c, "com.instagram.android") }
        add("netflix", APPS, "Netflix", "open Netflix") { c -> app(c, "com.netflix.mediaclient") }

        // ---------- PHONE ----------
        add("flash_on", PHONE, "Flashlight on", "turn on the flashlight") { c -> torch(c, true) }
        add("flash_off", PHONE, "Flashlight off", "turn off the flashlight") { c -> torch(c, false) }
        add("home", PHONE, "Go to home screen", "go home") { c ->
            launch(c, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        }
        add("camera", PHONE, "Open camera", "open the camera") { c ->
            launch(c, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
        }
        add("calculator", PHONE, "Calculator", "open the calculator") { c ->
            launch(c, Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR))
        }
        add("wifi_settings", PHONE, "Wi-Fi settings", "open Wi-Fi settings") { c -> launch(c, Intent(Settings.ACTION_WIFI_SETTINGS)) }
        add("bluetooth_settings", PHONE, "Bluetooth settings", "open Bluetooth settings") { c -> launch(c, Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        add("timer5", PHONE, "5 minute timer", "set a five minute timer") { c ->
            launch(c, Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, 300)
                .putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvis")
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            say(c, "Five minute timer set, sir.")
        }

        // ---------- SCRIPTS (several steps in a row) ----------
        add("movie_mode", SCRIPTS, "Movie mode", "movie mode") { c ->
            vol(c, AudioManager.ADJUST_RAISE); vol(c, AudioManager.ADJUST_RAISE)
            Thread { Thread.sleep(500); app(c, "com.google.android.youtube") }.start()
        }
        add("good_morning", SCRIPTS, "Good morning briefing", "good morning") { c ->
            val (p, _) = battery(c)
            say(c, "Good morning, sir. It's ${LocalTime.now().format(timeFmt)} on ${LocalDate.now().format(dateFmt)}. Battery is at $p percent.")
        }
        add("good_night", SCRIPTS, "Good night", "good night") { c ->
            val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 5, 0)
            torch(c, false)
            say(c, "Good night, sir.")
        }
    }

    // ---------- helpers you can reuse in your own commands ----------
    fun say(c: Context, text: String) = Speaker.say(c, text)

    fun battery(c: Context): Pair<Int, Boolean> {
        val bm = c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return Pair(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), bm.isCharging)
    }

    fun launch(c: Context, i: Intent) {
        try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: Exception) { say(c, "I can't open that on this phone, sir.") }
    }

    fun app(c: Context, pkg: String) {
        val i = c.packageManager.getLaunchIntentForPackage(pkg)
        if (i == null) { say(c, "That app isn't installed, sir."); return }
        launch(c, i)
    }

    fun url(c: Context, u: String) = launch(c, Intent(Intent.ACTION_VIEW, Uri.parse(u)))

    fun torch(c: Context, on: Boolean) {
        try {
            val cm = c.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return
            cm.setTorchMode(id, on)
        } catch (e: Exception) { Bus.log("Flashlight error: ${e.message}") }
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
