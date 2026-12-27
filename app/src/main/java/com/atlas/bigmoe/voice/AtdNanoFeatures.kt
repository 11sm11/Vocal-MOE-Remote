package com.atlas.bigmoe.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin port of ATD-Nano audio feature extraction (features.py + prosody.py):
 * - 80-bin Slaney log-mel spectrogram over trailing 8.0 s (128,000 samples @ 16 kHz)
 * - 16 causal prosody/VAD features over trailing 2.0 s (32,000 samples @ 16 kHz)
 * - 4 causal assistant playback timing features (BotStateTracker)
 */
internal object AtdNanoFeatures {
    const val SR = 16000
    const val TICK_SAMPLES = 5120
    const val TICK_S = 0.32
    const val N_FFT = 400
    const val N_BINS = N_FFT / 2 + 1 // 201
    const val HOP = 160
    const val SMART_TURN_WINDOW = 128000 // 8.0 s
    const val N_MEL = 80
    const val N_MEL_FRAMES = 800
    const val PROSODY_WINDOW = 32000 // 2.0 s
    const val N_PROSODY_FEATURES = 16

    private val HANN_400_F: FloatArray = FloatArray(N_FFT) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / N_FFT)).toFloat()
    }
    private val HANN_400_D: DoubleArray = DoubleArray(N_FFT) { i ->
        0.5 - 0.5 * cos(2.0 * PI * i / N_FFT)
    }
    private val FREQS_400: DoubleArray = DoubleArray(N_BINS) { i ->
        i.toDouble() * SR / N_FFT
    }

    // Precomputed twiddle factors for radix-16 x radix-25 FFT of length 400
    private val TW400_RE = DoubleArray(400)
    private val TW400_IM = DoubleArray(400)
    private val TW16_RE = DoubleArray(8)
    private val TW16_IM = DoubleArray(8)
    private val TW25_RE = DoubleArray(25)
    private val TW25_IM = DoubleArray(25)
    private val TW5_RE = DoubleArray(5)
    private val TW5_IM = DoubleArray(5)

    // Precomputed twiddle factors & bit-reversal table for radix-2 FFT of length 1024
    private const val FFT1024_N = 1024
    private val BITREV_1024 = IntArray(FFT1024_N)
    private val TW1024_RE = DoubleArray(FFT1024_N / 2)
    private val TW1024_IM = DoubleArray(FFT1024_N / 2)

    init {
        for (k in 0 until 400) {
            val a = -2.0 * PI * k / 400.0
            TW400_RE[k] = cos(a)
            TW400_IM[k] = sin(a)
        }
        for (k in 0 until 8) {
            val a = -2.0 * PI * k / 16.0
            TW16_RE[k] = cos(a)
            TW16_IM[k] = sin(a)
        }
        for (k in 0 until 25) {
            val a = -2.0 * PI * k / 25.0
            TW25_RE[k] = cos(a)
            TW25_IM[k] = sin(a)
        }
        for (k in 0 until 5) {
            val a = -2.0 * PI * k / 5.0
            TW5_RE[k] = cos(a)
            TW5_IM[k] = sin(a)
        }
        for (i in 0 until FFT1024_N) {
            var x = i
            var r = 0
            for (b in 0 until 10) {
                r = (r shl 1) or (x and 1)
                x = x ushr 1
            }
            BITREV_1024[i] = r
        }
        for (k in 0 until FFT1024_N / 2) {
            val a = -2.0 * PI * k / FFT1024_N
            TW1024_RE[k] = cos(a)
            TW1024_IM[k] = sin(a)
        }
    }

    private fun hzToMelSlaney(f: Double): Double {
        val minLogHz = 1000.0
        val minLogMel = 15.0
        val logstep = 27.0 / ln(6.4)
        return if (f >= minLogHz) {
            minLogMel + ln(max(f, 1e-10) / minLogHz) * logstep
        } else {
            3.0 * f / 200.0
        }
    }

    private fun melToHzSlaney(m: Double): Double {
        val minLogHz = 1000.0
        val minLogMel = 15.0
        val logstep = ln(6.4) / 27.0
        return if (m >= minLogMel) {
            minLogHz * exp(logstep * (m - minLogMel))
        } else {
            200.0 * m / 3.0
        }
    }

    /**
     * Slaney mel filterbank flattened row-major as [N_MEL * N_BINS] (i.e. melBin * 201 + freqBin).
     */
    val melFilters: FloatArray by lazy {
        val fftFreqs = DoubleArray(N_BINS) { i -> i.toDouble() * (SR / 2) / (N_BINS - 1) }
        val mMin = hzToMelSlaney(0.0)
        val mMax = hzToMelSlaney(SR / 2.0)
        val filterFreqs = DoubleArray(N_MEL + 2) { i ->
            melToHzSlaney(mMin + (mMax - mMin) * i / (N_MEL + 1))
        }
        val fb = FloatArray(N_MEL * N_BINS)
        for (m in 0 until N_MEL) {
            val fLeft = filterFreqs[m]
            val fCenter = filterFreqs[m + 1]
            val fRight = filterFreqs[m + 2]
            val diffLeft = fCenter - fLeft
            val diffRight = fRight - fCenter
            val norm = 2.0 / (fRight - fLeft)
            val row = m * N_BINS
            for (f in 0 until N_BINS) {
                val freq = fftFreqs[f]
                val down = (freq - fLeft) / diffLeft
                val up = (fRight - freq) / diffRight
                val v = max(0.0, min(down, up)) * norm
                fb[row + f] = v.toFloat()
            }
        }
        fb
    }

    private val melBounds: IntArray by lazy {
        val fb = melFilters
        val bounds = IntArray(N_MEL * 2)
        for (m in 0 until N_MEL) {
            val row = m * N_BINS
            var lo = N_BINS
            var hi = -1
            for (f in 0 until N_BINS) {
                if (fb[row + f] != 0f) {
                    if (f < lo) lo = f
                    if (f > hi) hi = f
                }
            }
            bounds[m * 2] = if (hi >= lo) lo else 0
            bounds[m * 2 + 1] = if (hi >= lo) hi else -1
        }
        bounds
    }

    /** Scratch buffers reused per engine instance to avoid GC churn on every 320 ms tick. */
    class Scratch {
        val padded = FloatArray(SMART_TURN_WINDOW + N_FFT)
        val re400 = DoubleArray(N_FFT)
        val im400 = DoubleArray(N_FFT)
        val tmpRe400 = DoubleArray(N_FFT)
        val tmpIm400 = DoubleArray(N_FFT)
        val power201 = FloatArray(N_BINS)
        val re1024 = DoubleArray(FFT1024_N)
        val im1024 = DoubleArray(FFT1024_N)
    }

    /**
     * Exact 400-point complex FFT (Cooley-Tukey 16 x 25 with 25 = 5 x 5).
     * Input in [inRe] (imaginary assumed 0), output in [outRe]/[outIm] (first 201 bins used).
     */
    private fun fft400Real(
        inRe: DoubleArray,
        outRe: DoubleArray,
        outIm: DoubleArray,
        tmpRe: DoubleArray,
        tmpIm: DoubleArray,
    ) {
        // Step 1: 25 radix-16 FFTs over n = 25*n1 + n2 (n1 in 0..15, n2 in 0..24)
        val r16 = DoubleArray(16)
        val i16 = DoubleArray(16)
        for (n2 in 0 until 25) {
            for (n1 in 0 until 16) {
                r16[n1] = inRe[25 * n1 + n2]
                i16[n1] = 0.0
            }
            fft16InPlace(r16, i16)
            for (k1 in 0 until 16) {
                val twIdx = (k1 * n2) % 400
                val wr = TW400_RE[twIdx]
                val wi = TW400_IM[twIdx]
                val xr = r16[k1]
                val xi = i16[k1]
                tmpRe[k1 * 25 + n2] = xr * wr - xi * wi
                tmpIm[k1 * 25 + n2] = xr * wi + xi * wr
            }
        }
        // Step 2: 16 radix-25 FFTs over n2 in 0..24 -> k = 16*k2 + k1
        val r25 = DoubleArray(25)
        val i25 = DoubleArray(25)
        val o25r = DoubleArray(25)
        val o25i = DoubleArray(25)
        for (k1 in 0 until 16) {
            val base = k1 * 25
            for (n2 in 0 until 25) {
                r25[n2] = tmpRe[base + n2]
                i25[n2] = tmpIm[base + n2]
            }
            fft25(r25, i25, o25r, o25i)
            for (k2 in 0 until 25) {
                val k = 16 * k2 + k1
                outRe[k] = o25r[k2]
                outIm[k] = o25i[k2]
            }
        }
    }

    private fun fft16InPlace(re: DoubleArray, im: DoubleArray) {
        // Bit-reversal for N=16
        val rev = intArrayOf(0, 8, 4, 12, 2, 10, 6, 14, 1, 9, 5, 13, 3, 11, 7, 15)
        for (i in 0 until 16) {
            val j = rev[i]
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= 16) {
            val half = len ushr 1
            val step = 16 / len
            var i = 0
            while (i < 16) {
                for (j in 0 until half) {
                    val wr = TW16_RE[j * step]
                    val wi = TW16_IM[j * step]
                    val u = i + j
                    val v = u + half
                    val tr = re[v] * wr - im[v] * wi
                    val ti = re[v] * wi + im[v] * wr
                    re[v] = re[u] - tr
                    im[v] = im[u] - ti
                    re[u] = re[u] + tr
                    im[u] = im[u] + ti
                }
                i += len
            }
            len = len shl 1
        }
    }

    private fun fft5(
        r0: Double, i0: Double,
        r1: Double, i1: Double,
        r2: Double, i2: Double,
        r3: Double, i3: Double,
        r4: Double, i4: Double,
        outR: DoubleArray, outI: DoubleArray, offset: Int, stride: Int,
    ) {
        val rr = doubleArrayOf(r0, r1, r2, r3, r4)
        val ii = doubleArrayOf(i0, i1, i2, i3, i4)
        for (k in 0 until 5) {
            var sr = rr[0]
            var si = ii[0]
            for (n in 1 until 5) {
                val idx = (k * n) % 5
                val wr = TW5_RE[idx]
                val wi = TW5_IM[idx]
                sr += rr[n] * wr - ii[n] * wi
                si += rr[n] * wi + ii[n] * wr
            }
            outR[offset + k * stride] = sr
            outI[offset + k * stride] = si
        }
    }

    private fun fft25(inR: DoubleArray, inI: DoubleArray, outR: DoubleArray, outI: DoubleArray) {
        val tR = DoubleArray(25)
        val tI = DoubleArray(25)
        val tmp5R = DoubleArray(5)
        val tmp5I = DoubleArray(5)
        for (n2 in 0 until 5) {
            fft5(
                inR[n2], inI[n2],
                inR[5 + n2], inI[5 + n2],
                inR[10 + n2], inI[10 + n2],
                inR[15 + n2], inI[15 + n2],
                inR[20 + n2], inI[20 + n2],
                tmp5R, tmp5I, 0, 1,
            )
            for (k1 in 0 until 5) {
                val twIdx = (k1 * n2) % 25
                val wr = TW25_RE[twIdx]
                val wi = TW25_IM[twIdx]
                val xr = tmp5R[k1]
                val xi = tmp5I[k1]
                tR[k1 * 5 + n2] = xr * wr - xi * wi
                tI[k1 * 5 + n2] = xr * wi + xi * wr
            }
        }
        for (k1 in 0 until 5) {
            val base = k1 * 5
            fft5(
                tR[base], tI[base],
                tR[base + 1], tI[base + 1],
                tR[base + 2], tI[base + 2],
                tR[base + 3], tI[base + 3],
                tR[base + 4], tI[base + 4],
                outR, outI, k1, 5,
            )
        }
    }

    private fun fft1024InPlace(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until FFT1024_N) {
            val j = BITREV_1024[i]
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= FFT1024_N) {
            val half = len ushr 1
            val step = FFT1024_N / len
            var i = 0
            while (i < FFT1024_N) {
                for (j in 0 until half) {
                    val wr = TW1024_RE[j * step]
                    val wi = TW1024_IM[j * step]
                    val u = i + j
                    val v = u + half
                    val tr = re[v] * wr - im[v] * wi
                    val ti = re[v] * wi + im[v] * wr
                    re[v] = re[u] - tr
                    im[v] = im[u] - ti
                    re[u] = re[u] + tr
                    im[u] = im[u] + ti
                }
                i += len
            }
            len = len shl 1
        }
    }

    /**
     * Computes Smart Turn v3 log-mel spectrogram [80 * 800] (row-major [melBin * 800 + frame])
     * from a trailing 8 s PCM window (left-padded with zeros if shorter).
     */
    fun smartTurnLogMel(pcmWindow: FloatArray, out: FloatArray, scratch: Scratch = Scratch()) {
        require(out.size >= N_MEL * N_MEL_FRAMES)
        val pad = scratch.padded
        val padOffset = N_FFT / 2 // 200
        // Copy / left-pad into pad[200 .. 128199]
        if (pcmWindow.size < SMART_TURN_WINDOW) {
            val zeros = SMART_TURN_WINDOW - pcmWindow.size
            for (i in 0 until zeros) pad[padOffset + i] = 0f
            pcmWindow.copyInto(pad, destinationOffset = padOffset + zeros)
        } else if (pcmWindow.size > SMART_TURN_WINDOW) {
            pcmWindow.copyInto(pad, destinationOffset = padOffset, startIndex = pcmWindow.size - SMART_TURN_WINDOW)
        } else {
            pcmWindow.copyInto(pad, destinationOffset = padOffset)
        }

        // Mean and variance normalization
        var sum = 0.0
        for (i in 0 until SMART_TURN_WINDOW) sum += pad[padOffset + i]
        val mean = (sum / SMART_TURN_WINDOW).toFloat()
        var varSum = 0.0
        for (i in 0 until SMART_TURN_WINDOW) {
            val d = (pad[padOffset + i] - mean).toDouble()
            varSum += d * d
        }
        val invStd = (1.0 / sqrt((varSum / SMART_TURN_WINDOW).toFloat() + 1e-7f)).toFloat()
        for (i in 0 until SMART_TURN_WINDOW) {
            pad[padOffset + i] = (pad[padOffset + i] - mean) * invStd
        }

        // Reflect padding (200 samples on each side, matching np.pad(..., mode="reflect"))
        for (i in 0 until padOffset) {
            pad[i] = pad[padOffset + (padOffset - i)]
            pad[padOffset + SMART_TURN_WINDOW + i] = pad[padOffset + SMART_TURN_WINDOW - 2 - i]
        }

        val fb = melFilters
        val bounds = melBounds
        val frameIn = DoubleArray(N_FFT)
        val re = scratch.re400
        val im = scratch.im400
        val tRe = scratch.tmpRe400
        val tIm = scratch.tmpIm400
        val pwr = scratch.power201

        var maxLog = Float.NEGATIVE_INFINITY
        for (f in 0 until N_MEL_FRAMES) {
            val start = f * HOP
            for (j in 0 until N_FFT) {
                frameIn[j] = (pad[start + j] * HANN_400_F[j]).toDouble()
            }
            fft400Real(frameIn, re, im, tRe, tIm)
            for (b in 0 until N_BINS) {
                val r = re[b]
                val ii = im[b]
                pwr[b] = (r * r + ii * ii).toFloat()
            }
            for (m in 0 until N_MEL) {
                val row = m * N_BINS
                val lo = bounds[m * 2]
                val hi = bounds[m * 2 + 1]
                var acc = 0f
                for (b in lo..hi) {
                    acc += fb[row + b] * pwr[b]
                }
                val clamped = if (acc < 1e-10f) 1e-10f else acc
                val lg = log10(clamped.toDouble()).toFloat()
                out[m * N_MEL_FRAMES + f] = lg
                if (lg > maxLog) maxLog = lg
            }
        }

        val floorLog = maxLog - 8.0f
        for (i in 0 until N_MEL * N_MEL_FRAMES) {
            val v = if (out[i] < floorLog) floorLog else out[i]
            out[i] = (v + 4.0f) * 0.25f
        }
    }

    /** Linear-interpolation percentile matching numpy.percentile(x, q). */
    private fun percentile(values: DoubleArray, q: Double): Double {
        val sorted = values.copyOf()
        sorted.sort()
        val n = sorted.size
        if (n == 0) return 0.0
        if (n == 1) return sorted[0]
        val pos = (q / 100.0) * (n - 1)
        val lo = floor(pos).toInt()
        val hi = min(lo + 1, n - 1)
        val frac = pos - lo
        return sorted[lo] + frac * (sorted[hi] - sorted[lo])
    }

    /**
     * Computes 16 causal prosody/VAD features over the trailing 2.0 s window (exact length 32,000).
     */
    fun computeProsodyTick(
        pcmWindow: FloatArray,
        windowOffset: Int = 0,
        scratch: Scratch = Scratch(),
    ): FloatArray {
        require(pcmWindow.size - windowOffset >= PROSODY_WINDOW) {
            "Expected at least $PROSODY_WINDOW samples from offset $windowOffset"
        }
        val nFrames = 1 + (PROSODY_WINDOW - N_FFT) / HOP // 198
        val startOffset = PROSODY_WINDOW - nFrames * HOP - (N_FFT - HOP) // 80

        val f0 = DoubleArray(nFrames)
        val vstr = DoubleArray(nFrames)
        val rms = DoubleArray(nFrames)
        val power = Array(nFrames) { DoubleArray(N_BINS) }

        val frameIn = DoubleArray(N_FFT)
        val re4 = scratch.re400
        val im4 = scratch.im400
        val tRe4 = scratch.tmpRe400
        val tIm4 = scratch.tmpIm400
        val re1024 = scratch.re1024
        val im1024 = scratch.im1024

        for (fi in 0 until nFrames) {
            val s = windowOffset + startOffset + fi * HOP
            var sqSum = 0.0
            for (j in 0 until N_FFT) {
                val sample = pcmWindow[s + j].toDouble()
                sqSum += sample * sample
                val w = sample * HANN_400_D[j]
                frameIn[j] = w
                re1024[j] = w
                im1024[j] = 0.0
            }
            for (j in N_FFT until FFT1024_N) {
                re1024[j] = 0.0
                im1024[j] = 0.0
            }
            rms[fi] = sqrt(sqSum / N_FFT)

            // 400-point power spectrum
            fft400Real(frameIn, re4, im4, tRe4, tIm4)
            val pf = power[fi]
            for (b in 0 until N_BINS) {
                pf[b] = re4[b] * re4[b] + im4[b] * im4[b]
            }

            // 1024-point autocorrelation via FFT -> |X|^2 -> real(FFT(|X|^2)) / 1024
            fft1024InPlace(re1024, im1024)
            for (k in 0 until FFT1024_N) {
                re1024[k] = re1024[k] * re1024[k] + im1024[k] * im1024[k]
                im1024[k] = 0.0
            }
            fft1024InPlace(re1024, im1024)
            val ac0 = re1024[0] / FFT1024_N + 1e-9
            var bestLag = 40
            var bestCorr = Double.NEGATIVE_INFINITY
            for (lag in 40 until 214) {
                val acLag = re1024[lag] / FFT1024_N
                val c = (acLag / ac0) * (N_FFT.toDouble() / (N_FFT - lag))
                if (c > bestCorr) {
                    bestCorr = c
                    bestLag = lag
                }
            }
            f0[fi] = SR.toDouble() / bestLag
            vstr[fi] = bestCorr
        }

        val loge = DoubleArray(nFrames) { i ->
            max(-6.0, min(0.5, log10(rms[i] + 1e-6)))
        }
        val rmsThresh = max(2e-4, percentile(rms, 25.0) * 2.0)
        val act = BooleanArray(nFrames) { i -> rms[i] > 0.003 && rms[i] > rmsThresh }
        val voiced = BooleanArray(nFrames) { i -> vstr[i] >= 0.45 && act[i] }
        val invLn2 = 1.0 / ln(2.0)
        val f0Rel = DoubleArray(nFrames) { i -> ln(max(f0[i], 50.0) / 150.0) * invLn2 }

        val last32Start = nFrames - 32
        val prev32Start = nFrames - 64

        // f0_m_now over last 32 voiced
        var sumNow = 0.0
        var cntNow = 0
        for (i in last32Start until nFrames) {
            if (voiced[i]) { sumNow += f0Rel[i]; cntNow++ }
        }
        val f0MNow = if (cntNow > 0) sumNow / cntNow else 0.0

        // f0_m_prev over [-48:-16] voiced
        var sumPrev = 0.0
        var cntPrev = 0
        for (i in (nFrames - 48) until (nFrames - 16)) {
            if (voiced[i]) { sumPrev += f0Rel[i]; cntPrev++ }
        }
        val f0MPrev = if (cntPrev > 0) sumPrev / cntPrev else f0MNow
        val f0Slope = if (cntNow > 0 && cntPrev > 0) f0MNow - f0MPrev else 0.0

        // f0_std over last 48 voiced (population std, matching np.std)
        var sum48 = 0.0
        var cnt48 = 0
        for (i in (nFrames - 48) until nFrames) {
            if (voiced[i]) { sum48 += f0Rel[i]; cnt48++ }
        }
        val f0Std = if (cnt48 >= 2) {
            val m48 = sum48 / cnt48
            var v48 = 0.0
            for (i in (nFrames - 48) until nFrames) {
                if (voiced[i]) {
                    val d = f0Rel[i] - m48
                    v48 += d * d
                }
            }
            sqrt(v48 / cnt48)
        } else 0.0

        // f0_end_dir over all voiced in window
        val allV = ArrayList<Double>(nFrames)
        for (i in 0 until nFrames) if (voiced[i]) allV.add(f0Rel[i])
        val f0EndDir = if (allV.size >= 6) {
            val sz = allV.size
            val tail3 = (allV[sz - 3] + allV[sz - 2] + allV[sz - 1]) / 3.0
            val sliceStart = max(0, sz - 8)
            val sliceEnd = sz - 3
            val prev3Start = max(sliceStart, sliceEnd - 3)
            var s = 0.0
            val c = sliceEnd - prev3Start
            for (i in prev3Start until sliceEnd) s += allV[i]
            tail3 - (s / c)
        } else 0.0

        // Continuous speech/silence run at end of window
        var runAct = 0
        for (i in nFrames - 1 downTo 0) {
            if (!act[i]) break
            runAct++
        }
        var runSil = 0
        for (i in nFrames - 1 downTo 0) {
            if (act[i]) break
            runSil++
        }

        // Spectral centroid and low-frequency ratio over active frames in last32
        var centSum = 0.0
        var lowRSum = 0.0
        var actLastCnt = 0
        var vstrActSum = 0.0
        var voicedLastCnt = 0
        var logeLastSum = 0.0
        for (i in last32Start until nFrames) {
            if (voiced[i]) voicedLastCnt++
            logeLastSum += loge[i]
            if (act[i]) {
                actLastCnt++
                vstrActSum += vstr[i]
                val pf = power[i]
                var pSum = 0.0
                var pfSum = 0.0
                var pLow = 0.0
                for (b in 0 until N_BINS) {
                    val pb = pf[b]
                    pSum += pb
                    pfSum += pb * FREQS_400[b]
                    if (FREQS_400[b] < 500.0) pLow += pb
                }
                centSum += pfSum / (pSum + 1e-12)
                lowRSum += pLow / (pSum + 1e-12)
            }
        }
        val cent = if (actLastCnt > 0) (centSum / actLastCnt) / 4000.0 else 0.0
        val lowR = if (actLastCnt > 0) lowRSum / actLastCnt else 0.5

        var logePrevSum = 0.0
        var actPrevCnt = 0
        for (i in prev32Start until last32Start) {
            logePrevSum += loge[i]
            if (act[i]) actPrevCnt++
        }
        var voicedAllCnt = 0
        for (i in 0 until nFrames) if (voiced[i]) voicedAllCnt++

        val peakiness = (percentile(loge, 95.0) - percentile(loge, 20.0)) / 40.0
        val logeLastMean = logeLastSum / 32.0
        val logePrevMean = logePrevSum / 32.0

        return floatArrayOf(
            f0MNow.toFloat(),
            f0Slope.toFloat(),
            f0Std.toFloat(),
            f0EndDir.toFloat(),
            (voicedLastCnt / 32.0).toFloat(),
            (voicedAllCnt.toDouble() / nFrames).toFloat(),
            if (actLastCnt > 0) (vstrActSum / actLastCnt).toFloat() else 0f,
            logeLastMean.toFloat(),
            (logeLastMean - logePrevMean).toFloat(),
            (actLastCnt / 32.0).toFloat(),
            (actPrevCnt / 32.0).toFloat(),
            (min(runAct * 0.01, 2.0) / 2.0).toFloat(),
            (min(runSil * 0.01, 2.0) / 2.0).toFloat(),
            cent.toFloat(),
            lowR.toFloat(),
            peakiness.toFloat(),
        )
    }

    /** Causal assistant playback timing tracker (port of BotStateTracker in features.py). */
    class BotStateTracker {
        private var botSpeaking = false
        private var botOnsetS: Double? = null
        private var botStopS: Double? = null
        private var botPauseEndS: Double? = null

        fun reset() {
            botSpeaking = false
            botOnsetS = null
            botStopS = null
            botPauseEndS = null
        }

        fun setBotSpeaking(speaking: Boolean, tS: Double) {
            if (speaking && !botSpeaking) {
                val prevStop = botStopS
                if (prevStop != null && tS - prevStop >= 0.2 - 1e-9) {
                    botPauseEndS = tS
                }
                botOnsetS = tS
            } else if (!speaking && botSpeaking) {
                botStopS = tS
            }
            botSpeaking = speaking
        }

        fun features(tS: Double, out: FloatArray = FloatArray(4)): FloatArray {
            fun clip(x: Double): Float = (min(x, 5.0) / 5.0).toFloat()
            out[0] = 0f
            out[1] = 0f
            out[2] = botPauseEndS?.let { clip(tS - it) } ?: 1.0f
            if (botSpeaking && botOnsetS != null) {
                out[0] = 1.0f
                out[1] = clip(tS - botOnsetS!!)
                out[3] = 0.0f
            } else {
                out[3] = botStopS?.let { clip(tS - it) } ?: 1.0f
            }
            return out
        }
    }
}
