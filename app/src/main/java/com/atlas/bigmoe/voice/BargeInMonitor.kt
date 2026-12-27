package com.atlas.bigmoe.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max

/**
 * Runs ATD-Nano barge-in detection ONLY while TTS is actively speaking during Voice Call
 * or Always Listening replies, and ONLY when the user enabled Barge-in and downloaded the model.
 *
 * Uses VOICE_COMMUNICATION + AcousticEchoCanceler (and NoiseSuppressor if available) so
 * speakerphone playback bleed is suppressed as much as Android hardware allows.
 */
internal object BargeInMonitor {
    private const val TAG = "BargeInMonitor"
    private const val SAMPLE_RATE = AtdNanoFeatures.SR
    private const val CHUNK_SAMPLES = AtdNanoFeatures.TICK_SAMPLES // 5,120 samples = 320 ms
    private const val MAX_MIC_ATTEMPTS = 3
    private const val MIC_RETRY_DELAY_MS = 250L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engineLock = Any()
    private var engine: AtdNanoEngine? = null
    private var engineModelPath: String? = null

    @Volatile
    private var activeJob: Job? = null
    @Volatile
    private var activeTriggered: Boolean = false
    @Volatile
    private var sessionToken: Long = 0L

    /**
     * Starts monitoring mic PCM during TTS playback. Idempotent if already actively monitoring.
     * Returns false immediately without touching the microphone or ONNX if barge-in is off,
     * model is missing, or RECORD_AUDIO is not granted.
     */
    fun start(ctx: Context, onBargeIn: () -> Unit): Boolean {
        val app = ctx.applicationContext
        if (!AtdNanoModel.isReadyToMonitor(app)) return false
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        if (activeJob?.isActive == true && !activeTriggered) {
            return true
        }

        val token = ++sessionToken
        activeTriggered = false
        activeJob?.cancel()
        val modelPath = AtdNanoModel.modelFile(app).absolutePath

        activeJob = scope.launch {
            var triggered = false
            try {
                val eng = getOrCreateEngine(modelPath)
                if (!isActive || token != sessionToken) return@launch

                val chunk = ShortArray(CHUNK_SAMPLES)
                for (attempt in 1..MAX_MIC_ATTEMPTS) {
                    if (!isActive || token != sessionToken) break
                    var recorder: AudioRecord? = null
                    var aec: AcousticEchoCanceler? = null
                    var ns: NoiseSuppressor? = null
                    var retryMic = false
                    try {
                        val minBuf = AudioRecord.getMinBufferSize(
                            SAMPLE_RATE,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                        )
                        val bufBytes = max(minBuf, CHUNK_SAMPLES * 2 * 4)
                        val rec = AudioRecord(
                            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                            SAMPLE_RATE,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            bufBytes,
                        )
                        if (rec.state != AudioRecord.STATE_INITIALIZED) {
                            Log.w(TAG, "AudioRecord init failed (attempt $attempt/$MAX_MIC_ATTEMPTS)")
                            runCatching { rec.release() }
                            retryMic = true
                        } else {
                            recorder = rec
                            if (AcousticEchoCanceler.isAvailable()) {
                                aec = runCatching {
                                    AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                                }.getOrNull()
                            }
                            if (NoiseSuppressor.isAvailable()) {
                                ns = runCatching {
                                    NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
                                }.getOrNull()
                            }
                            synchronized(engineLock) {
                                if (engine !== eng) return@launch
                                eng.reset()
                            }
                            rec.startRecording()
                            Log.i(TAG, "Barge-in monitor started (attempt=$attempt, aec=${aec != null})")

                            var ticks = 0
                            var sumTotalMs = 0f
                            var sumInferMs = 0f

                            while (isActive && token == sessionToken) {
                                var offset = 0
                                while (offset < CHUNK_SAMPLES && isActive && token == sessionToken) {
                                    val n = rec.read(chunk, offset, CHUNK_SAMPLES - offset)
                                    if (n <= 0) {
                                        if (ticks == 0) {
                                            Log.w(TAG, "First AudioRecord.read returned $n (attempt $attempt/$MAX_MIC_ATTEMPTS)")
                                            retryMic = true
                                        }
                                        break
                                    }
                                    offset += n
                                }
                                if (offset < CHUNK_SAMPLES || !isActive || token != sessionToken) break

                                val res = synchronized(engineLock) {
                                    if (engine !== eng) return@launch
                                    eng.step(chunk, assistantPlaying = true)
                                }
                                ticks++
                                sumTotalMs += res.totalMs
                                sumInferMs += res.inferMs
                                if (ticks % 4 == 0 || res.stopPlayback) {
                                    val avgTotal = sumTotalMs / ticks
                                    val avgInfer = sumInferMs / ticks
                                    AtdNanoModel.reportAvgMs(avgTotal)
                                    Log.d(
                                        TAG,
                                        String.format(
                                            Locale.US,
                                            "tick=%d total=%.1fms (ort=%.1fms) idx=%d stop=%b",
                                            ticks, avgTotal, avgInfer, res.decIdx, res.stopPlayback,
                                        ),
                                    )
                                }
                                if (res.stopPlayback) {
                                    Log.i(TAG, "ATD-Nano barge-in triggered (tick=$ticks)")
                                    triggered = true
                                    activeTriggered = true
                                    break
                                }
                            }
                        }
                    } catch (e: Exception) {
                        if (isActive && token == sessionToken) {
                            Log.w(TAG, "Barge-in capture error (attempt $attempt/$MAX_MIC_ATTEMPTS): ${e.message}", e)
                            retryMic = true
                        }
                    } finally {
                        // Always release mic & audio effects BEFORE retrying or notifying caller.
                        runCatching { ns?.release() }
                        runCatching { aec?.release() }
                        runCatching {
                            recorder?.let { r ->
                                if (r.recordingState == AudioRecord.RECORDSTATE_RECORDING) r.stop()
                                r.release()
                            }
                        }
                    }

                    if (!retryMic || triggered || !isActive || token != sessionToken) break
                    if (attempt < MAX_MIC_ATTEMPTS) delay(MIC_RETRY_DELAY_MS)
                }
            } finally {
                if (token == sessionToken) {
                    activeJob = null
                }
            }

            if (triggered && token == sessionToken) {
                withContext(Dispatchers.Main) {
                    if (token == sessionToken) onBargeIn()
                }
            }
        }
        return true
    }

    /** Stops the active mic capture loop (keeps ONNX session warm until [releaseEngine]). */
    fun stop() {
        sessionToken++
        activeTriggered = false
        activeJob?.cancel()
        activeJob = null
    }

    /** Stops monitoring and closes the ONNX session to free memory. */
    fun releaseEngine() {
        stop()
        synchronized(engineLock) {
            runCatching { engine?.close() }
            engine = null
            engineModelPath = null
        }
    }

    private fun getOrCreateEngine(modelPath: String): AtdNanoEngine {
        synchronized(engineLock) {
            val existing = engine
            if (existing != null && engineModelPath == modelPath) return existing
            runCatching { existing?.close() }
            val created = AtdNanoEngine(modelPath, intraOpThreads = 2)
            engine = created
            engineModelPath = modelPath
            return created
        }
    }
}
