package com.atlas.bigmoe.voice

import kotlin.math.exp
import kotlin.math.max

/**
 * Pure-Kotlin port of ATD-Nano split_decode.py + evidence.py, with embedded bundle_config.json defaults.
 */
internal data class AtdNanoConfig(
    val interruptThreshold: Float = 0.5f,
    val interruptBcGuard: Float = 0.5f,
    val interruptOnsetThreshold: Float = 0.4f,
    val interruptMinRise: Float = 0.35f,
    val endEarly: Float = 1.8f,
    val endNormal: Float = 0.55f,
    val endLate: Float = 0.2f,
    val endLateTick: Int = 6,
)

internal data class AtdNanoDecodeResult(
    val stopPlayback: Boolean,
    val commitTurn: Boolean,
    val decIdx: Int,
    val smCode: Int,
    val probs: FloatArray,
)

internal object AtdNanoScores {
    /** Softmax over 8 logits with index 5 (eager_end) masked to -infinity, matching split_decode.scores(). */
    fun scores(logits: FloatArray): FloatArray {
        require(logits.size == 8)
        var maxVal = Float.NEGATIVE_INFINITY
        for (i in 0 until 8) {
            if (i == 5) continue
            if (logits[i] > maxVal) maxVal = logits[i]
        }
        val out = FloatArray(8)
        var sum = 0.0
        for (i in 0 until 8) {
            if (i == 5) {
                out[i] = 0f
            } else {
                val e = exp((logits[i] - maxVal).toDouble())
                out[i] = e.toFloat()
                sum += e
            }
        }
        val inv = (1.0 / sum).toFloat()
        for (i in 0 until 8) out[i] *= inv
        return out
    }
}

internal class AtdNanoInterrupt(
    private val threshold: Float,
    private val bcGuard: Float,
    private val onsetThreshold: Float,
    private val minRise: Float,
) {
    private var prevBc = 0.0
    private var prevTaken = 0.0
    private var cooldown = 0

    fun reset() {
        prevBc = 0.0
        prevTaken = 0.0
        cooldown = 0
    }

    fun step(p: FloatArray): Boolean {
        val taken = p[3].toDouble()
        val adjusted = taken * 0.6065306597 / (1.0 - taken + 0.6065306597 * taken)
        val recentBc = prevBc + p[4].toDouble()
        val onset = (adjusted - prevTaken) >= minRise && recentBc < 0.15
        prevTaken = adjusted
        prevBc = p[4].toDouble()
        val blocked = cooldown > 0
        cooldown = max(0, cooldown - 1)
        val required = if (onset) onsetThreshold.toDouble() else threshold.toDouble()
        if (blocked || adjusted < required || (recentBc > bcGuard && adjusted < 0.7)) {
            return false
        }
        cooldown = 3
        return true
    }
}

internal class AtdNanoEvidenceEnd(
    private val early: Float,
    private val normal: Float,
    private val late: Float,
    private val lateTick: Int,
) {
    private var active = false
    private var quiet = 0
    private var total = 0.0

    fun reset() {
        active = false
        quiet = 0
        total = 0.0
    }

    /** Returns Pair(commit, timeout). */
    fun step(p: FloatArray): Pair<Boolean, Boolean> {
        if (p[1] + p[3] + p[6] >= 0.45f && p[4] < 0.35f) {
            active = true
            quiet = 0
            total = p[7].toDouble()
        } else if (active) {
            if (p[0] + p[7] < 0.55f) {
                quiet = 0
                total = 0.0
                return false to false
            }
            quiet += 1
            total += p[7].toDouble()
            if (quiet >= 7) {
                active = false
                return true to true
            }
            val threshold = when {
                quiet >= lateTick -> late.toDouble()
                quiet >= 4 -> normal.toDouble()
                else -> early.toDouble()
            }
            if (quiet >= 3 && total >= threshold) {
                active = false
                return true to false
            }
        }
        return false to false
    }
}

internal class AtdNanoSplitDecoder(cfg: AtdNanoConfig = AtdNanoConfig()) {
    private val interrupt = AtdNanoInterrupt(
        threshold = cfg.interruptThreshold,
        bcGuard = cfg.interruptBcGuard,
        onsetThreshold = cfg.interruptOnsetThreshold,
        minRise = cfg.interruptMinRise,
    )
    private val endpoint = AtdNanoEvidenceEnd(
        early = cfg.endEarly,
        normal = cfg.endNormal,
        late = cfg.endLate,
        lateTick = cfg.endLateTick,
    )

    fun reset() {
        interrupt.reset()
        endpoint.reset()
    }

    fun stepLogits(logits: FloatArray, playing: Boolean): AtdNanoDecodeResult {
        val p = AtdNanoScores.scores(logits)
        val taken = interrupt.step(p)
        val (commit, timeout) = endpoint.step(p)
        val idx = when {
            taken -> 3
            commit -> 7
            p[4] >= 0.5f -> 4
            else -> if (p[1] + p[3] + p[6] > p[0] + p[7]) 1 else 0
        }
        return AtdNanoDecodeResult(
            stopPlayback = playing && taken,
            commitTurn = commit,
            decIdx = idx,
            smCode = if (timeout) 8 else 0,
            probs = p,
        )
    }
}
