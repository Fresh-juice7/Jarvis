package com.example.voicecmd

import kotlin.math.*

/** Voice features (MFCC) + DTW matching. Compares YOUR recordings to what is heard now. */
object Mfcc {
    const val SR = 16000
    private const val FRAME = 400
    private const val HOP = 160
    private const val NFFT = 512
    private const val NMEL = 26
    private const val NCEP = 13
    private val window = FloatArray(FRAME) { (0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1))).toFloat() }
    private val mel = buildMel()
    private val dct = Array(NCEP) { k -> FloatArray(NMEL) { n -> cos(PI * k * (n + 0.5) / NMEL).toFloat() } }

    private fun hz2mel(f: Double) = 2595 * log10(1 + f / 700)
    private fun mel2hz(m: Double) = 700 * (10.0.pow(m / 2595) - 1)

    private fun buildMel(): Array<FloatArray> {
        val lo = hz2mel(100.0); val hi = hz2mel(SR / 2.0 - 100)
        val pts = DoubleArray(NMEL + 2) { mel2hz(lo + (hi - lo) * it / (NMEL + 1)) }
        val bins = IntArray(NMEL + 2) { floor((NFFT + 1) * pts[it] / SR).toInt() }
        return Array(NMEL) { m ->
            val f = FloatArray(NFFT / 2 + 1)
            if (bins[m + 1] > bins[m]) for (k in bins[m] until bins[m + 1]) f[k] = (k - bins[m]).toFloat() / (bins[m + 1] - bins[m])
            if (bins[m + 2] > bins[m + 1]) for (k in bins[m + 1] until bins[m + 2]) f[k] = (bins[m + 2] - k).toFloat() / (bins[m + 2] - bins[m + 1])
            f
        }
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val t = re[i]; re[i] = re[j]; re[j] = t
                val u = im[i]; im[i] = im[j]; im[j] = u
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val tr = re[b] * cr - im[b] * ci
                    val ti = re[b] * ci + im[b] * cr
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] += tr; im[a] += ti
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** Returns frames x 12 coefficients, normalized per recording. */
    fun compute(pcm: ShortArray): Array<FloatArray> {
        val x = FloatArray(pcm.size) { pcm[it] / 32768f }
        for (i in x.size - 1 downTo 1) x[i] -= 0.97f * x[i - 1]
        val nFrames = if (x.size >= FRAME) (x.size - FRAME) / HOP + 1 else 0
        val out = Array(nFrames) { FloatArray(NCEP - 1) }
        val re = FloatArray(NFFT); val im = FloatArray(NFFT); val e = FloatArray(NMEL)
        for (f in 0 until nFrames) {
            re.fill(0f); im.fill(0f)
            for (i in 0 until FRAME) re[i] = x[f * HOP + i] * window[i]
            fft(re, im)
            for (m in 0 until NMEL) {
                var s = 0f
                for (k in 0..NFFT / 2) s += mel[m][k] * (re[k] * re[k] + im[k] * im[k])
                e[m] = ln(s + 1e-10f)
            }
            for (c in 1 until NCEP) {
                var s = 0f
                for (m in 0 until NMEL) s += dct[c][m] * e[m]
                out[f][c - 1] = s
            }
        }
        // mean/variance normalization (removes volume + mic differences)
        for (c in 0 until NCEP - 1) {
            var mean = 0f; for (f in out) mean += f[c]; mean /= max(1, nFrames)
            var v = 0f; for (f in out) v += (f[c] - mean) * (f[c] - mean); v = sqrt(v / max(1, nFrames)) + 1e-6f
            for (f in out) f[c] = (f[c] - mean) / v
        }
        return out
    }

    private fun dist(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) { val d = a[i] - b[i]; s += d * d }
        return sqrt(s)
    }

    /** Lower = more similar. */
    fun dtw(a: Array<FloatArray>, b: Array<FloatArray>): Float {
        val n = a.size; val m = b.size
        if (n == 0 || m == 0 || max(n, m) > 2 * min(n, m)) return Float.MAX_VALUE
        val inf = Float.MAX_VALUE / 4
        var prev = FloatArray(m + 1) { inf }; var cur = FloatArray(m + 1)
        prev[0] = 0f
        for (i in 1..n) {
            cur.fill(inf)
            for (j in 1..m) cur[j] = dist(a[i - 1], b[j - 1]) + min(prev[j - 1], min(prev[j], cur[j - 1]))
            val t = prev; prev = cur; cur = t
        }
        return prev[m] / (n + m)
    }
}

class MatchResult(val key: String?, val best: Float, val second: Float, val secondKey: String?)

object Matcher {
    /** Finds the closest command, and the runner-up (to tell if two commands sound too alike). */
    fun best(t: Map<String, List<Array<FloatArray>>>, q: Array<FloatArray>): MatchResult {
        var bk: String? = null; var b1 = Float.MAX_VALUE
        var k2: String? = null; var b2 = Float.MAX_VALUE
        for ((k, list) in t) {
            val s = list.minOf { Mfcc.dtw(q, it) }
            if (s < b1) { b2 = b1; k2 = bk; b1 = s; bk = k }
            else if (s < b2) { b2 = s; k2 = k }
        }
        return MatchResult(bk, b1, b2, k2)
    }
}
