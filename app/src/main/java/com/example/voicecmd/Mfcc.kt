package com.example.voicecmd

import kotlin.math.*

/** Features of one recording: cepstra per 10 ms frame, frame loudness, and average pitch. */
class Feat(val ceps: Array<FloatArray>, val logE: FloatArray, val f0: Float) {
    val n: Int get() = ceps.size

    /** Average cepstrum = rough "colour" of the voice + microphone in this recording. */
    val mean: FloatArray by lazy {
        val m = FloatArray(NC)
        if (ceps.isNotEmpty()) {
            for (f in ceps) for (d in 0 until NC) m[d] += f[d]
            for (d in 0 until NC) m[d] = m[d] / ceps.size.toFloat()
        }
        m
    }

    companion object { const val NC = 12 }
}

/** Voice features (MFCC + deltas) and DTW matching. */
object Mfcc {
    const val SR = 16000
    private const val FRAME = 400
    private const val HOP = 160
    private const val NFFT = 512
    private const val NMEL = 26
    private const val NCEP = 13
    private const val DROP = 4.6f // frames quieter than (loudest - this) at the edges are cut off

    private val window = FloatArray(FRAME) { (0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1))).toFloat() }
    private val mel = buildMel()
    private val dct = Array(NCEP) { k -> FloatArray(NMEL) { n -> cos(PI * k * (n + 0.5) / NMEL).toFloat() } }
    private val lifter = FloatArray(NCEP) { (1 + 11 * sin(PI * it / 22)).toFloat() }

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

    /** Pitch (Hz) of the 400-sample frame starting at [start], or 0 if not clearly voiced. */
    private fun pitch(x: FloatArray, start: Int): Float {
        val n = 200
        if (start + FRAME > x.size) return 0f
        var e0 = 0f
        for (i in 0 until n) e0 += x[start + i] * x[start + i]
        if (e0 < 1e-6f) return 0f
        val r = FloatArray(201)
        var best = 0f; var bestLag = 0
        for (lag in 32..200) {
            var s = 0f; var el = 1e-9f
            for (i in 0 until n) {
                val b = x[start + i + lag]
                s += x[start + i] * b; el += b * b
            }
            val nr = s / sqrt(e0 * el)
            r[lag] = nr
            if (nr > best) { best = nr; bestLag = lag }
        }
        if (best < 0.55f) return 0f
        var lag = bestLag
        val half = lag / 2
        if (half >= 32 && r[half] >= 0.9f * best) lag = half // avoid "one octave too low" mistakes
        return SR.toFloat() / lag
    }

    /** Cuts quiet frames off the start and end. */
    private fun trim(ceps: Array<FloatArray>, logE: FloatArray, f0: Float): Feat {
        if (ceps.isEmpty()) return Feat(ceps, logE, f0)
        var emax = logE[0]
        for (e in logE) if (e > emax) emax = e
        var first = 0
        while (first < logE.size - 1 && logE[first] < emax - DROP) first++
        var last = logE.size - 1
        while (last > first && logE[last] < emax - DROP) last--
        first = max(0, first - 2); last = min(logE.size - 1, last + 2)
        return Feat(ceps.copyOfRange(first, last + 1), logE.copyOfRange(first, last + 1), f0)
    }

    /** Drops the first [from] frames (used to cut the "Hey Jarvis" off a full phrase). */
    fun cut(f: Feat, from: Int): Feat {
        if (from >= f.n) return Feat(emptyArray(), FloatArray(0), f.f0)
        return trim(f.ceps.copyOfRange(from, f.n), f.logE.copyOfRange(from, f.n), f.f0)
    }

    fun extract(pcm: ShortArray): Feat {
        val orig = FloatArray(pcm.size) { pcm[it] / 32768f }
        val x = orig.copyOf()
        for (i in x.size - 1 downTo 1) x[i] -= 0.97f * x[i - 1]
        val nFrames = if (x.size >= FRAME) (x.size - FRAME) / HOP + 1 else 0
        val ceps = Array(nFrames) { FloatArray(Feat.NC) }
        val logE = FloatArray(nFrames)
        val re = FloatArray(NFFT); val im = FloatArray(NFFT); val e = FloatArray(NMEL)
        for (f in 0 until nFrames) {
            re.fill(0f); im.fill(0f)
            var en = 0f
            for (i in 0 until FRAME) {
                val v = x[f * HOP + i] * window[i]
                re[i] = v; en += v * v
            }
            logE[f] = ln(en + 1e-9f)
            fft(re, im)
            for (m in 0 until NMEL) {
                var s = 0f
                for (k in 0..NFFT / 2) s += mel[m][k] * (re[k] * re[k] + im[k] * im[k])
                e[m] = ln(s + 1e-10f)
            }
            for (c in 1 until NCEP) {
                var s = 0f
                for (m in 0 until NMEL) s += dct[c][m] * e[m]
                ceps[f][c - 1] = s * lifter[c]
            }
        }
        // average pitch over the loudest (voiced) frames
        var emax = -1e9f
        for (v in logE) if (v > emax) emax = v
        val pitches = ArrayList<Float>()
        for (f in 0 until nFrames) if (logE[f] > emax - 2.5f) {
            val p = pitch(orig, f * HOP)
            if (p > 0f) pitches.add(p)
        }
        val f0 = if (pitches.size >= 5) pitches.sorted()[pitches.size / 2] else 0f
        return trim(ceps, logE, f0)
    }

    /** Per-recording normalization (removes volume/mic differences) + delta features: frames x 24. */
    fun norm(f: Feat): Array<FloatArray> {
        val n = f.ceps.size
        val nc = Feat.NC
        if (n == 0) return emptyArray()
        val mean = FloatArray(nc); val sd = FloatArray(nc)
        for (fr in f.ceps) for (c in 0 until nc) mean[c] += fr[c]
        for (c in 0 until nc) mean[c] = mean[c] / n.toFloat()
        for (fr in f.ceps) for (c in 0 until nc) { val d = fr[c] - mean[c]; sd[c] += d * d }
        for (c in 0 until nc) sd[c] = sqrt(sd[c] / n) + 1e-6f
        val st = Array(n) { t -> FloatArray(nc) { c -> (f.ceps[t][c] - mean[c]) / sd[c] } }
        return Array(n) { t ->
            val out = FloatArray(2 * nc)
            for (c in 0 until nc) {
                out[c] = st[t][c]
                val p1 = st[min(t + 1, n - 1)][c]; val m1 = st[max(t - 1, 0)][c]
                val p2 = st[min(t + 2, n - 1)][c]; val m2 = st[max(t - 2, 0)][c]
                out[nc + c] = (p1 - m1 + 2 * (p2 - m2)) / 5f
            }
            out
        }
    }

    private fun dist(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) { val d = a[i] - b[i]; s += d * d }
        return sqrt(s)
    }

    /** Lower = more similar. Returns Float.MAX_VALUE when the lengths are too different to be the same phrase. */
    fun dtw(a: Array<FloatArray>, b: Array<FloatArray>): Float {
        val n = a.size; val m = b.size
        if (n < 8 || m < 8) return Float.MAX_VALUE
        if (max(n, m) > 2.2f * min(n, m)) return Float.MAX_VALUE
        val w = max(8, (0.3f * max(n, m)).toInt())
        val inf = Float.MAX_VALUE / 4
        var prev = FloatArray(m + 1) { inf }
        var cur = FloatArray(m + 1) { inf }
        prev[0] = 0f
        for (i in 1..n) {
            cur.fill(inf)
            val c = (i.toLong() * m / n).toInt()
            val lo = max(1, c - w); val hi = min(m, c + w)
            for (j in lo..hi) {
                val d = dist(a[i - 1], b[j - 1])
                val diag = prev[j - 1] + 2f * d
                val up = prev[j] + d
                val left = cur[j - 1] + d
                cur[j] = min(diag, min(up, left))
            }
            val t = prev; prev = cur; cur = t
        }
        val r = prev[m]
        return if (r >= inf) Float.MAX_VALUE else r / (n + m)
    }
}
