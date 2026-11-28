package com.example.voicecmd

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private var logView: TextView? = null
    private val logLines = ArrayDeque<String>()
    @Volatile private var recordingKey: String? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val sv = ScrollView(this)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 64, 32, 48) }
        sv.addView(root); setContentView(sv)
        Bus.sink = { line -> runOnUiThread { addLog(line) } }
        askPermissions()
        render()
    }

    override fun onResume() { super.onResume(); if (recordingKey == null && ::root.isInitialized) render() }

    private fun askPermissions() {
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun addLog(s: String) {
        logLines.addFirst(s); while (logLines.size > 12) logLines.removeLast()
        logView?.text = logLines.joinToString("\n")
    }

    private fun render() {
        root.removeAllViews()
        root.addView(TextView(this).apply { text = "Voice Commands"; textSize = 26f })

        root.addView(Button(this).apply {
            text = if (ListenService.running) "Stop listening" else "Start listening"
            setOnClickListener {
                val i = Intent(context, ListenService::class.java)
                if (ListenService.running) stopService(i) else startForegroundService(i)
                postDelayed({ render() }, 500)
            }
        })

        if (!Settings.canDrawOverlays(this)) {
            root.addView(Button(this).apply {
                text = "Allow \"display over other apps\" (needed to open apps)"
                setOnClickListener {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            })
        }

        val prefs = getSharedPreferences("p", MODE_PRIVATE)
        val thr = prefs.getFloat("thr", 3.8f)
        val thrLabel = TextView(this).apply { text = "Strictness limit: %.1f (lower = stricter)".format(thr) }
        root.addView(thrLabel)
        root.addView(SeekBar(this).apply {
            max = 50; progress = ((thr - 1f) * 10).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    val v = 1f + p / 10f
                    prefs.edit().putFloat("thr", v).apply()
                    thrLabel.text = "Strictness limit: %.1f (lower = stricter)".format(v)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        fun box(label: String, key: String) = CheckBox(this).apply {
            text = label; isChecked = prefs.getBoolean(key, true)
            setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean(key, v).apply() }
        }
        root.addView(box("Turn off in silent / vibrate mode", "pauseSilent"))
        root.addView(box("Turn off in Do Not Disturb", "pauseDnd"))

        root.addView(TextView(this).apply {
            text = "\nTap Record, then say the full phrase (e.g. \"Hey Jarvis, turn on YouTube\"). Record 3+ times per command."
        })

        for ((key, act) in Actions.all) {
            val n = Store.list(this, key).size
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(this).apply {
                text = "${act.label}\n$n recordings"
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(Button(this).apply {
                text = if (recordingKey == key) "Say it…" else "Record"
                setOnClickListener { record(key) }
            })
            row.addView(Button(this).apply {
                text = "Clear"
                setOnClickListener { Store.clear(context, key); render() }
            })
            root.addView(row)
        }

        root.addView(TextView(this).apply {
            text = "\nReply voice: plays after a command is recognized (e.g. \"Yes sir\"). Record a few, one is picked at random."
        })
        val rn = Store.list(this, Store.RESPONSE).size
        val rrow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        rrow.addView(TextView(this).apply {
            text = "$rn replies"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        rrow.addView(Button(this).apply {
            text = if (recordingKey == Store.RESPONSE) "Say it…" else "Record"
            setOnClickListener { record(Store.RESPONSE) }
        })
        rrow.addView(Button(this).apply {
            text = "Play"
            setOnClickListener { thread { try { Player.playRandom(context) } catch (e: Exception) { Bus.log("Play error: ${e.message}") } } }
        })
        rrow.addView(Button(this).apply {
            text = "Clear"
            setOnClickListener { Store.clear(context, Store.RESPONSE); render() }
        })
        root.addView(rrow)

        logView = TextView(this).apply { text = logLines.joinToString("\n"); setPadding(0, 32, 0, 0) }
        root.addView(logView)
    }

    private fun record(key: String) {
        if (recordingKey != null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { askPermissions(); return }
        val wasRunning = ListenService.running
        if (wasRunning) stopService(Intent(this, ListenService::class.java))
        recordingKey = key
        render(); Bus.log("Say the phrase now…")
        thread {
            Thread.sleep(400)
            val pcm = try { Mic.readUtterance(12000) } catch (e: Exception) { Bus.log("Mic error: ${e.message}"); null }
            runOnUiThread {
                recordingKey = null
                if (pcm != null) { Store.save(this, key, pcm); Bus.log("Saved (${pcm.size * 1000 / 16000} ms)") }
                else Bus.log("Nothing heard, try again")
                if (wasRunning) startForegroundService(Intent(this, ListenService::class.java))
                render()
            }
        }
    }
}
