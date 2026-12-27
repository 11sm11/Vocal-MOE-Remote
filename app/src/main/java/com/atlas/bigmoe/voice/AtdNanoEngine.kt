package com.atlas.bigmoe.voice

import java.io.Closeable

/**
 * Streaming ATD-Nano engine: feed 5,120-sample (320 ms) 16 kHz mono PCM16 chunks via [step].
 * Not thread-safe: drive from a single audio capture/inference thread.
 */
internal class AtdNanoEngine(
    modelPath: String,
    intraOpThreads: Int = 2,
    config: AtdNanoConfig = AtdNanoConfig(),
) : Closeable {
    data class StepResult(
        val stopPlayback: Boolean,
        val commitTurn: Boolean,
        val decIdx: Int,
        val smCode: Int,
        val inferMs: Float,
        val totalMs: Float,
    )

    private var handle: Long
    private val tracker = AtdNanoFeatures.BotStateTracker()
    private val decoder = AtdNanoSplitDecoder(config)
    private val scratch = AtdNanoFeatures.Scratch()

    private val history = FloatArray(AtdNanoFeatures.SMART_TURN_WINDOW)
    private val mel = FloatArray(AtdNanoFeatures.N_MEL * AtdNanoFeatures.N_MEL_FRAMES)
    private val botFeatures = FloatArray(4)
    private val hidden = FloatArray(256)
    private val m0 = FloatArray(64)
    private val m1 = FloatArray(64)
    private val m2 = FloatArray(64)
    private val logits = FloatArray(8)
    private var tick = 0

    init {
        AtdNanoBridge.ensureLoaded()
        handle = AtdNanoBridge.nativeCreate(modelPath, intraOpThreads)
        if (handle == 0L) error("Failed to initialize ATD-Nano ONNX session")
    }

    fun reset() {
        tracker.reset()
        decoder.reset()
        history.fill(0f)
        hidden.fill(0f)
        m0.fill(0f)
        m1.fill(0f)
        m2.fill(0f)
        botFeatures.fill(0f)
        logits.fill(0f)
        tick = 0
    }

    fun step(pcm16Chunk: ShortArray, assistantPlaying: Boolean): StepResult {
        require(pcm16Chunk.size == AtdNanoFeatures.TICK_SAMPLES) {
            "Expected ${AtdNanoFeatures.TICK_SAMPLES} samples, got ${pcm16Chunk.size}"
        }
        val h = handle
        check(h != 0L) { "AtdNanoEngine is closed" }

        val t0 = System.nanoTime()
        // Shift history left by 5,120 samples and append scaled chunk
        val keep = AtdNanoFeatures.SMART_TURN_WINDOW - AtdNanoFeatures.TICK_SAMPLES
        System.arraycopy(history, AtdNanoFeatures.TICK_SAMPLES, history, 0, keep)
        for (i in 0 until AtdNanoFeatures.TICK_SAMPLES) {
            history[keep + i] = pcm16Chunk[i] / 32768.0f
        }

        val tS = (tick + 1) * AtdNanoFeatures.TICK_SAMPLES.toDouble() / AtdNanoFeatures.SR
        tracker.setBotSpeaking(assistantPlaying, tS)
        tracker.features(tS, botFeatures)
        AtdNanoFeatures.smartTurnLogMel(history, mel, scratch)
        val aux = AtdNanoFeatures.computeProsodyTick(
            history,
            windowOffset = AtdNanoFeatures.SMART_TURN_WINDOW - AtdNanoFeatures.PROSODY_WINDOW,
            scratch = scratch,
        )

        val t1 = System.nanoTime()
        AtdNanoBridge.nativeRun(h, mel, botFeatures, aux, hidden, m0, m1, m2, logits)
        val t2 = System.nanoTime()

        val dec = decoder.stepLogits(logits, assistantPlaying)
        tick++
        return StepResult(
            stopPlayback = dec.stopPlayback,
            commitTurn = dec.commitTurn,
            decIdx = dec.decIdx,
            smCode = dec.smCode,
            inferMs = (t2 - t1) / 1_000_000f,
            totalMs = (t2 - t0) / 1_000_000f,
        )
    }

    override fun close() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            AtdNanoBridge.nativeDestroy(h)
        }
    }
}
