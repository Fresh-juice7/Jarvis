package com.example.voicecmd

import android.content.Context
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Recordings live in app storage: files/commands/<function key>/<time>.pcm (16 kHz, 16-bit mono). */
object Store {
    /** Special key for the "Hey Jarvis" wake word recordings. */
    const val WAKE = "_wake"

    private fun dir(ctx: Context, key: String) = File(ctx.filesDir, "commands/$key").also { it.mkdirs() }

    fun save(ctx: Context, key: String, pcm: ShortArray) {
        val bb = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.asShortBuffer().put(pcm)
        File(dir(ctx, key), "${System.currentTimeMillis()}.pcm").writeBytes(bb.array())
    }

    fun list(ctx: Context, key: String): List<File> =
        dir(ctx, key).listFiles()?.filter { it.extension == "pcm" }?.sortedBy { it.name } ?: emptyList()

    fun clear(ctx: Context, key: String) { list(ctx, key).forEach { it.delete() } }

    fun readPcm(f: File): ShortArray {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val s = ShortArray(b.remaining() / 2); b.asShortBuffer().get(s); return s
    }

    // ---------- matching model (rebuilt only when recordings change) ----------
    private val featCache = HashMap<String, Feat>()
    private var cachedModel: Model? = null
    private var cachedSig = ""

    @Synchronized
    private fun feat(f: File): Feat = featCache.getOrPut("${f.path}:${f.lastModified()}") { Mfcc.extract(readPcm(f)) }

    @Synchronized
    fun model(ctx: Context): Model {
        val keys = Actions.all.keys.toList() + WAKE
        val files = keys.associateWith { list(ctx, it) }
        val sig = files.entries.joinToString("|") { e -> e.key + e.value.joinToString(",") { it.name + it.lastModified() } }
        val old = cachedModel
        if (old != null && sig == cachedSig) return old

        val feats = files.mapValues { (_, fl) -> fl.map { feat(it) } }
        val full = HashMap<String, Group>()
        for (k in Actions.all.keys) {
            val fs = feats[k] ?: continue
            if (fs.isNotEmpty()) full[k] = Group(k, fs)
        }
        val wf = feats[WAKE] ?: emptyList()
        val wake = if (wf.isNotEmpty()) Group(WAKE, wf) else null

        // "command only" versions of your phrases (the "Hey Jarvis" part cut off) for the wake-word flow
        val cmd = HashMap<String, Group>()
        if (wake != null) {
            val len = wf.map { it.n }.sorted()[wf.size / 2]
            val cut = (len * 0.9f).toInt()
            for ((k, g) in full) {
                val d = g.feats.filter { it.n - cut >= 25 }.map { Mfcc.cut(it, cut) }.filter { it.n >= 20 }
                if (d.isNotEmpty()) cmd[k] = Group(k, d)
            }
        }
        val m = Model(full, cmd, wake)
        cachedModel = m; cachedSig = sig
        return m
    }

    // ---------- export / import ----------
    /** Writes every recording into a zip. Returns how many were written. */
    fun exportZip(ctx: Context, out: OutputStream): Int {
        var n = 0
        ZipOutputStream(out).use { z ->
            for (key in Actions.all.keys + WAKE) for (f in list(ctx, key)) {
                z.putNextEntry(ZipEntry("$key/${f.name}"))
                z.write(f.readBytes())
                z.closeEntry()
                n++
            }
        }
        return n
    }

    private val nameRe = Regex("[A-Za-z0-9_.-]+\\.pcm")

    /** Adds recordings from a zip made by exportZip. Returns (added, skipped). Existing ones are kept. */
    fun importZip(ctx: Context, input: InputStream): Pair<Int, Int> {
        var added = 0; var skipped = 0
        val valid = Actions.all.keys + WAKE
        ZipInputStream(input).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                val parts = e.name.replace('\\', '/').split('/')
                val key = parts.getOrNull(parts.size - 2)
                val name = parts.last()
                if (key == null || key !in valid || !nameRe.matches(name)) { skipped++; continue }
                val bytes = z.readBytes()
                if (bytes.size < 6400 || bytes.size > 400_000) { skipped++; continue }
                val target = File(dir(ctx, key), name)
                if (target.exists()) { skipped++; continue }
                target.writeBytes(bytes)
                added++
            }
        }
        return Pair(added, skipped)
    }
}
