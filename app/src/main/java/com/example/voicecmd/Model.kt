package com.example.voicecmd

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

private const val BAD = 1e30f

private fun meanOf(v: List<FloatArray>): FloatArray {
    val out = FloatArray(Feat.NC)
    if (v.isEmpty()) return out
    for (a in v) for (d in out.indices) out[d] += a[d]
    for (d in out.indices) out[d] = out[d] / v.size.toFloat()
    return out
}

/** All recordings of one command (or of the wake word). */
class Group(val key: String, val feats: List<Feat>) {
    val frames: List<Array<FloatArray>> = feats.map { Mfcc.norm(it) }
    val mean: FloatArray = meanOf(feats.map { it.mean })
    val f0: Float = feats.map { it.f0 }.filter { it > 0f }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }

    /** How far your own samples of this command are from each other (nearest neighbour), 0 = unknown. */
    val self: Float = selfDistance()

    private fun selfDistance(): Float {
        if (frames.size < 2) return 0f
        var sum = 0f; var cnt = 0
        for (i in frames.indices) {
            var best = BAD
            for (j in frames.indices) if (i != j) {
                val d = Mfcc.dtw(frames[i], frames[j])
                if (d < best) best = d
            }
            if (best < BAD) { sum += best; cnt++ }
        }
        return if (cnt == 0) 0f else sum / cnt
    }
}

class Hit(val key: String?, val ratio: Float, val key2: String?, val ratio2: Float)

/** Everything the matcher needs, built from your recordings. */
class Model(val full: Map<String, Group>, val cmd: Map<String, Group>, val wake: Group?) {
    /** A typical "self distance" across commands, used when a command has too few samples to measure its own. */
    val baseSelf: Float = full.values.map { it.self }.filter { it > 0f }.sorted()
        .let { if (it.isEmpty()) 2.4f else it[it.size / 2] }

    private val sigma: FloatArray? = pooledSigma()

    /** Voice check possible? (needs a few commands with 2+ samples) */
    val voiceReady: Boolean get() = sigma != null

    private fun pooledSigma(): FloatArray? {
        val nd = Feat.NC
        val acc = FloatArray(nd)
        var dof = 0
        val gs = ArrayList<Group>(full.values)
        if (wake != null) gs.add(wake)
        for (g in gs) {
            if (g.feats.size < 2) continue
            for (f in g.feats) for (d in 0 until nd) { val x = f.mean[d] - g.mean[d]; acc[d] += x * x }
            dof += g.feats.size - 1
        }
        if (dof < 4) return null
        val sd = FloatArray(nd) { sqrt(acc[it] / dof) }
        val med = sd.sorted()[nd / 2]
        return FloatArray(nd) { max(sd[it], max(med * 0.5f, 1e-3f)) }
    }

    /** Closest group, and the runner-up. ratio = distance relative to how much YOU normally vary (1.0 = typical). */
    fun best(q: Array<FloatArray>, groups: Collection<Group>): Hit {
        var k1: String? = null; var r1 = Float.MAX_VALUE
        var k2: String? = null; var r2 = Float.MAX_VALUE
        for (g in groups) {
            val d = g.frames.map { Mfcc.dtw(q, it) }.sorted()
            if (d.isEmpty() || d[0] >= BAD) continue
            val s = if (d.size >= 2 && d[1] < BAD) 0.5f * (d[0] + d[1]) else d[0] * 1.15f
            val e = max(if (g.self > 0f) g.self else baseSelf, 0.7f * baseSelf)
            val r = s / e
            if (r < r1) { r2 = r1; k2 = k1; r1 = r; k1 = g.key }
            else if (r < r2) { r2 = r; k2 = g.key }
        }
        return Hit(k1, r1, k2, r2)
    }

    /** How different the voice/mic colour is from your recordings of this command (about 1 = same). */
    fun voiceGap(g: Group, f: Feat): Float? {
        val sd = sigma ?: return null
        var s = 0f
        for (d in sd.indices) { val z = (f.mean[d] - g.mean[d]) / sd[d]; s += z * z }
        return sqrt(s / sd.size)
    }

    /** Pitch difference as a log ratio (0.2 is roughly 3 semitones). */
    fun pitchGap(g: Group, f: Feat): Float? =
        if (g.f0 > 0f && f.f0 > 0f) abs(ln(f.f0 / g.f0)) else null
}
