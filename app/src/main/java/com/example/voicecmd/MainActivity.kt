package com.example.voicecmd

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {
    // Nothing-style palette: near-black, white text, red accent
    private val BG = Color.parseColor("#0A0A0B")
    private val CARD = Color.parseColor("#151517")
    private val CARD2 = Color.parseColor("#222226")
    private val RED = Color.parseColor("#D71921")
    private val TXT = Color.parseColor("#F2F2F2")
    private val DIM = Color.parseColor("#8E8E93")
    private val GREEN = Color.parseColor("#22B35E")
    private val AMBER = Color.parseColor("#F5A623")

    private lateinit var listBox: LinearLayout
    private lateinit var dot: View
    private lateinit var statusText: TextView
    private lateinit var toggleBtn: TextView
    private lateinit var overlayBtn: TextView
    private lateinit var notifBtn: TextView
    private lateinit var logView: TextView
    private lateinit var voiceLabel: TextView
    private val logLines = ArrayDeque<String>()
    private val openCmds = mutableSetOf<String>()
    private val openCats = mutableSetOf<String>()
    private var query = ""
    @Volatile private var recordingKey: String? = null
    private val prefs by lazy { getSharedPreferences("p", MODE_PRIVATE) }
    private val reqExport = 101
    private val reqImport = 102

    // ---------- small UI helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun bg(color: Int, r: Int = 16, stroke: Int? = null, oval: Boolean = false) = GradientDrawable().apply {
        if (oval) shape = GradientDrawable.OVAL else cornerRadius = dp(r).toFloat()
        setColor(color)
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun lp(top: Int = 0, w: Int = MATCH_PARENT) =
        LinearLayout.LayoutParams(w, WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun label(t: String, size: Float, color: Int = TXT, bold: Boolean = false, mono: Boolean = false) =
        TextView(this).apply {
            text = t; textSize = size; setTextColor(color)
            typeface = when {
                mono -> Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
                bold -> Typeface.DEFAULT_BOLD
                else -> Typeface.DEFAULT
            }
        }

    private fun pill(t: String, fill: Int, color: Int = Color.WHITE, stroke: Int? = null, onClick: () -> Unit) =
        TextView(this).apply {
            text = t; setTextColor(color); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; background = bg(fill, 20, stroke)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setOnClickListener { onClick() }
        }

    // ---------- lifecycle ----------
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Speaker.init(this)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        val sv = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(44), dp(18), dp(40))
        }
        sv.addView(col); setContentView(sv)

        buildHeader(col)
        buildSettings(col)
        buildBackup(col)
        buildSearch(col)
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(listBox, lp(4))
        col.addView(label("LOG", 12f, DIM, true, true), lp(26))
        logView = label("", 11f, DIM, false, true)
        col.addView(logView, lp(4))

        Bus.sink = { line -> runOnUiThread { addLog(line) } }
        askPermissions()
        refreshHeader()
        renderList()
    }

    override fun onResume() {
        super.onResume()
        refreshHeader()
        voiceLabel.text = Speaker.label()
        overlayBtn.visibility = if (Settings.canDrawOverlays(this)) View.GONE else View.VISIBLE
        notifBtn.visibility = if (NotifyListener.enabled(this)) View.GONE else View.VISIBLE
        if (recordingKey == null) renderList()
    }

    override fun onDestroy() { Bus.sink = null; super.onDestroy() }

    private fun askPermissions() {
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        need += Manifest.permission.ACCESS_COARSE_LOCATION
        need += Manifest.permission.ACCESS_FINE_LOCATION
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun addLog(s: String) {
        logLines.addFirst(s); while (logLines.size > 14) logLines.removeLast()
        logView.text = logLines.joinToString("\n")
    }

    // ---------- header ----------
    private fun buildHeader(col: LinearLayout) {
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dot = View(this)
        top.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(10) })
        statusText = label("OFF", 12f, DIM, true, true)
        top.addView(statusText)
        col.addView(top)
        col.addView(label("JARVIS", 38f, TXT, true, true).apply { letterSpacing = 0.12f }, lp(4))
        col.addView(label("voice commands - matched to your voice", 13f, DIM, false, true))
        toggleBtn = pill("", RED) { toggleService() }.apply {
            textSize = 15f; setPadding(dp(14), dp(16), dp(14), dp(16))
        }
        col.addView(toggleBtn, lp(18))
    }

    private fun refreshHeader() {
        val on = ListenService.running
        val c = when { recordingKey != null -> AMBER; on -> GREEN; else -> RED }
        dot.background = bg(c, oval = true)
        statusText.text = when { recordingKey != null -> "RECORDING"; on -> "ON - LISTENING"; else -> "OFF" }
        statusText.setTextColor(c)
        toggleBtn.text = if (on) "ON  -  TAP TO STOP" else "OFF  -  TAP TO START"
        toggleBtn.background = bg(if (on) GREEN else RED, 28)
    }

    private fun toggleService() {
        val i = Intent(this, ListenService::class.java)
        if (ListenService.running) {
            stopService(i)
        } else {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                askPermissions(); return
            }
            startForegroundService(i)
        }
        toggleBtn.postDelayed({ refreshHeader() }, 500)
    }

    // ---------- settings card ----------
    private fun buildSettings(col: LinearLayout) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = bg(CARD, 16)
            setPadding(dp(16), dp(14), dp(16), dp(10))
        }
        overlayBtn = pill("Allow display over other apps (needed to open apps)", CARD2, RED) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        card.addView(overlayBtn, lp(0))
        notifBtn = pill("Allow notification access (so Jarvis can read your notifications)", CARD2, RED) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        card.addView(notifBtn, lp(8))

        val ratio = prefs.getFloat("ratio", 1.7f)
        val ratioLabel = label("Strictness  %.1f".format(ratio), 14f, TXT, true)
        card.addView(ratioLabel, lp(8))
        card.addView(label("lower = stricter, higher = more forgiving. The log shows each score.", 11f, DIM))
        card.addView(SeekBar(this).apply {
            max = 17; progress = ((ratio - 1.1f) * 10).toInt()
            progressTintList = ColorStateList.valueOf(RED)
            thumbTintList = ColorStateList.valueOf(RED)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    val v = 1.1f + p / 10f
                    prefs.edit().putFloat("ratio", v).apply()
                    ratioLabel.text = "Strictness  %.1f".format(v)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }, lp(6))

        fun sw(text: String, key: String, def: Boolean) = Switch(this).apply {
            this.text = text; setTextColor(TXT); textSize = 14f
            isChecked = prefs.getBoolean(key, def)
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean(key, v).apply() }
        }
        card.addView(sw("Off in silent / vibrate mode", "pauseSilent", true), lp(6))
        card.addView(sw("Off in Do Not Disturb", "pauseDnd", true), lp(0))
        card.addView(sw("Only react to my voice (ignores voices in videos)", "voiceGate", true), lp(0))
        card.addView(sw("Resume the video after Jarvis answers", "resume", true), lp(0))
        card.addView(sw("Echo cancel (try if videos still trigger it, then re-record your samples)", "aec", false), lp(0))

        card.addView(label("Jarvis voice", 14f, TXT, true), lp(16))
        voiceLabel = label(Speaker.label(), 12f, DIM, false, true)
        card.addView(voiceLabel, lp(2))
        val vrow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun step(d: Int) {
            voiceLabel.text = Speaker.cycle(this@MainActivity, d)
            Speaker.say(this@MainActivity, "Good morning, sir. At your service.")
        }
        vrow.addView(pill("PREV", CARD2, TXT) { step(-1) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        vrow.addView(pill("NEXT", CARD2, TXT) { step(1) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        vrow.addView(pill("TEST", RED) { Speaker.say(this@MainActivity, "Good morning, sir. It's eight a.m.") },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        card.addView(vrow, lp(8))

        val pitch = prefs.getFloat("pitch", 0.85f)
        val pitchLabel = label("Voice depth  %.2f".format(pitch), 13f, TXT)
        card.addView(pitchLabel, lp(12))
        card.addView(label("lower = deeper", 11f, DIM))
        card.addView(SeekBar(this).apply {
            max = 14; progress = ((pitch - 0.5f) * 20).toInt()
            progressTintList = ColorStateList.valueOf(RED)
            thumbTintList = ColorStateList.valueOf(RED)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    val v = 0.5f + p / 20f
                    prefs.edit().putFloat("pitch", v).apply()
                    pitchLabel.text = "Voice depth  %.2f".format(v)
                    Speaker.applyVoice(this@MainActivity)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    Speaker.say(this@MainActivity, "At your service, sir.")
                }
            })
        }, lp(6))
        col.addView(card, lp(18))
    }

    // ---------- backup card ----------
    private fun buildBackup(col: LinearLayout) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = bg(CARD, 16)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        card.addView(label("Backup", 14f, TXT, true))
        card.addView(label("Save all recordings to a .zip (keep it safe, or move to a new phone) and load them back.", 11f, DIM))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(pill("EXPORT", RED) { exportRecordings() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(pill("IMPORT", CARD2, TXT) { importRecordings() },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        card.addView(row, lp(10))
        col.addView(card, lp(12))
    }

    private fun exportRecordings() {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, "jarvis-recordings.zip")
        }
        startActivityForResult(i, reqExport)
    }

    private fun importRecordings() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(i, reqImport)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        thread {
            try {
                if (requestCode == reqExport) {
                    val n = contentResolver.openOutputStream(uri)?.use { Store.exportZip(this, it) } ?: 0
                    Bus.log("Exported $n recordings")
                } else if (requestCode == reqImport) {
                    val r = contentResolver.openInputStream(uri)?.use { Store.importZip(this, it) } ?: Pair(0, 0)
                    Bus.log("Imported ${r.first} recordings (${r.second} skipped)")
                    runOnUiThread { renderList() }
                }
            } catch (e: Exception) { Bus.log("Backup error: ${e.message}") }
        }
    }

    private fun buildSearch(col: LinearLayout) {
        val et = EditText(this).apply {
            hint = "Search commands"; setHintTextColor(DIM); setTextColor(TXT); textSize = 15f
            background = bg(CARD, 14); isSingleLine = true
            setPadding(dp(16), dp(12), dp(16), dp(12))
            doAfterTextChanged { query = it.toString().trim().lowercase(); renderList() }
        }
        col.addView(et, lp(18))
    }

    // ---------- command list ----------
    private fun renderList() {
        listBox.removeAllViews()
        if (query.isEmpty() || "wake word hey jarvis".contains(query)) {
            listBox.addView(label("WAKE WORD", 12f, DIM, true, true).apply { setPadding(dp(4), dp(14), 0, dp(4)) })
            listBox.addView(commandCard(Store.WAKE, "Hey Jarvis",
                "Say only: \"Hey Jarvis\" (pauses a playing video, then waits for your command)"))
        }
        val cats = Actions.all.entries.groupBy { it.value.cat }
        for ((cat, entries) in cats) {
            val shown = entries.filter {
                query.isEmpty() || it.value.label.lowercase().contains(query) || cat.lowercase().contains(query)
            }
            if (shown.isEmpty()) continue
            val done = entries.count { Store.list(this, it.key).isNotEmpty() }
            val open = query.isNotEmpty() || cat in openCats
            listBox.addView(catHeader(cat, done, entries.size, open))
            if (open) shown.forEach { listBox.addView(commandCard(it.key, it.value.label, it.value.phrase)) }
        }
    }

    private fun catHeader(cat: String, done: Int, total: Int, open: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(16), dp(4), dp(4))
        }
        row.addView(label((if (open) "v " else "> ") + cat.uppercase(), 12f, DIM, true, true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(label("$done/$total recorded", 12f, if (done == total) TXT else DIM, false, true))
        row.setOnClickListener { if (!openCats.add(cat)) openCats.remove(cat); renderList() }
        return row
    }

    private fun commandCard(key: String, title: String, phrase: String): View {
        val files = Store.list(this, key)
        val n = files.size
        val open = key in openCmds
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = bg(CARD, 16)
            setPadding(dp(14), dp(12), dp(14), dp(12)); layoutParams = lp(8)
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        names.addView(label(title, 16f, TXT, true))
        names.addView(label(phrase, 12f, DIM))
        head.addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(label(if (n == 0) "none" else "$n rec", 12f, if (n == 0) RED else TXT, false, true)
            .apply { setPadding(dp(10), 0, dp(10), 0) })
        head.addView(label(if (open) "-" else "+", 18f, DIM, true, true))
        head.setOnClickListener { if (!openCmds.add(key)) openCmds.remove(key); renderList() }
        card.addView(head)

        if (open) {
            files.forEachIndexed { i, f -> card.addView(sampleRow(i + 1, f), lp(8)) }
            if (n < 3) card.addView(label("Tip: record at least 3 samples for reliable matching.", 11f, DIM), lp(8))
            val rec = recordingKey == key
            card.addView(
                pill(if (rec) "SAY IT NOW..." else "RECORD SAMPLE", if (rec) CARD2 else RED, Color.WHITE,
                    if (rec) RED else null) { record(key) },
                lp(10)
            )
        }
        return card
    }

    private fun sampleRow(n: Int, f: File): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = bg(CARD2, 12); setPadding(dp(12), dp(6), dp(6), dp(6))
        }
        row.addView(label("Sample $n  -  %.1f s".format(f.length() / 32000f), 13f, TXT, false, true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(pill("PLAY", CARD, TXT) {
            thread { try { Player.playPcm(Store.readPcm(f)) } catch (e: Exception) { Bus.log("Play error: ${e.message}") } }
        })
        row.addView(pill("DELETE", CARD, RED) { f.delete(); renderList() },
            lp(0, WRAP_CONTENT).apply { leftMargin = dp(6) })
        return row
    }

    // ---------- recording a sample ----------
    private fun record(key: String) {
        if (recordingKey != null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermissions(); return
        }
        val wasRunning = ListenService.running
        if (wasRunning) stopService(Intent(this, ListenService::class.java))
        recordingKey = key
        openCmds.add(key)
        refreshHeader(); renderList()
        Bus.log("Say the phrase now...")
        thread {
            Thread.sleep(400)
            val pcm = try { Mic.readUtterance(this, 12000) } catch (e: Exception) { Bus.log("Mic error: ${e.message}"); null }
            runOnUiThread {
                recordingKey = null
                if (pcm != null) { Store.save(this, key, pcm); Bus.log("Saved (${pcm.size * 1000 / 16000} ms)") }
                else Bus.log("Nothing heard, try again")
                if (wasRunning) startForegroundService(Intent(this, ListenService::class.java))
                refreshHeader(); renderList()
            }
        }
    }
}
