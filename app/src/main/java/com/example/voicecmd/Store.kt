package com.example.voicecmd

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Recordings live in app storage: files/commands/<function key>/<time>.pcm (16 kHz, 16-bit mono). */
object Store {
    const val RESPONSE = "_response"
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

    private val cache = HashMap<String, Array<FloatArray>>()

    @Synchronized
    fun loadAll(ctx: Context): Map<String, List<Array<FloatArray>>> =
        Actions.all.keys.associateWith { k ->
            list(ctx, k).map { f -> cache.getOrPut("${f.path}:${f.lastModified()}") { Mfcc.compute(readPcm(f)) } }
        }.filterValues { it.isNotEmpty() }
}
