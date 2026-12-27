package com.atlas.bigmoe.voice

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Preferences and on-demand model manager for ATD-Nano streaming barge-in.
 * Off by default so Voice Call and Always Listening behave identically when disabled.
 * Supports FP32 and INT8 variants coexisting on disk for instant A/B switching.
 */
object AtdNanoModel {
    private const val TAG = "AtdNanoModel"
    private const val PREFS = "bigmoe_voice"
    private const val KEY_BARGE_IN = "atd_nano_barge_in_enabled"
    private const val KEY_VARIANT = "atd_nano_barge_in_variant"
    private const val DIR_NAME = "atd-nano"

    enum class Variant(
        val id: String,
        val label: String,
        val fileName: String,
        val url: String,
        val minBytes: Long,
        val approxMb: Int,
    ) {
        FP32(
            id = "fp32",
            label = "FP32 (33 MB, original)",
            fileName = "model_fp32.onnx",
            url = "https://huggingface.co/anandh8x/ATD-Nano/resolve/main/models/model_fp32.onnx",
            minBytes = 20L * 1024L * 1024L,
            approxMb = 33,
        ),
        INT8(
            id = "int8",
            label = "INT8 (10 MB, faster)",
            fileName = "model_int8.onnx",
            url = "https://github.com/11sm11/Vocal-MOE-Remote/releases/download/v1.29/atd-nano-model-int8.onnx",
            minBytes = 5L * 1024L * 1024L,
            approxMb = 10,
        );

        companion object {
            fun fromId(id: String?): Variant = entries.firstOrNull { it.id == id } ?: FP32
        }
    }

    sealed interface ModelState {
        data object NotInstalled : ModelState
        data class Downloading(val detail: String) : ModelState
        data class Ready(val sizeMb: Float) : ModelState
        data class Error(val message: String) : ModelState
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _variant = MutableStateFlow(Variant.FP32)
    val variant: StateFlow<Variant> = _variant.asStateFlow()

    private val _modelState = MutableStateFlow<ModelState>(ModelState.NotInstalled)
    val modelState: StateFlow<ModelState> = _modelState.asStateFlow()

    private val _lastAvgMs = MutableStateFlow<Float?>(null)
    val lastAvgMs: StateFlow<Float?> = _lastAvgMs.asStateFlow()

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _enabled.value = prefs.getBoolean(KEY_BARGE_IN, false)
        _variant.value = Variant.fromId(prefs.getString(KEY_VARIANT, null))
        refreshStatus(app)
    }

    fun modelFile(ctx: Context, variant: Variant = _variant.value): File =
        File(File(ctx.applicationContext.filesDir, DIR_NAME), variant.fileName)

    fun isInstalled(ctx: Context, variant: Variant = _variant.value): Boolean {
        val f = modelFile(ctx, variant)
        return f.isFile && f.length() >= variant.minBytes
    }

    /** True only when the user opted in AND the selected ONNX variant is downloaded and intact. */
    fun isReadyToMonitor(ctx: Context): Boolean = _enabled.value && isInstalled(ctx, _variant.value)

    fun refreshStatus(ctx: Context) {
        if (downloadJob?.isActive == true) return
        val v = _variant.value
        val f = modelFile(ctx, v)
        _modelState.value = if (f.isFile && f.length() >= v.minBytes) {
            ModelState.Ready(f.length() / (1024f * 1024f))
        } else {
            ModelState.NotInstalled
        }
    }

    fun setVariant(ctx: Context, variant: Variant) {
        if (variant == _variant.value) return
        val app = ctx.applicationContext
        downloadJob?.cancel()
        downloadJob = null
        _variant.value = variant
        _lastAvgMs.value = null
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_VARIANT, variant.id)
            .apply()
        BargeInMonitor.releaseEngine()
        refreshStatus(app)
    }

    fun setEnabled(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        _enabled.value = on
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BARGE_IN, on)
            .apply()
        if (!on) {
            BargeInMonitor.releaseEngine()
            return
        }
        if (!isInstalled(app, _variant.value) && downloadJob?.isActive != true) {
            downloadModel(app)
        } else {
            refreshStatus(app)
        }
    }

    fun reportAvgMs(ms: Float) {
        _lastAvgMs.value = ms
    }

    fun downloadModel(ctx: Context) {
        val app = ctx.applicationContext
        if (downloadJob?.isActive == true) return
        val v = _variant.value
        downloadJob = scope.launch {
            val dir = File(app.filesDir, DIR_NAME)
            dir.mkdirs()
            val target = File(dir, v.fileName)
            val tmp = File(dir, "${v.fileName}.tmp")
            val hostLabel = if (v == Variant.FP32) "Hugging Face" else "GitHub"
            _modelState.value = ModelState.Downloading("Connecting to $hostLabel…")
            var conn: HttpURLConnection? = null
            try {
                conn = openFollowingRedirects(v.url)
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code downloading ATD-Nano ${v.name}")
                }
                val total = conn.contentLengthLong
                val buf = ByteArray(64 * 1024)
                var copied = 0L
                var lastReport = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(tmp).use { out ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            copied += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport >= 250L) {
                                lastReport = now
                                val mb = copied / (1024f * 1024f)
                                val detail = if (total > 0L) {
                                    val totalMb = total / (1024f * 1024f)
                                    val pct = ((copied * 100L) / total).toInt().coerceIn(0, 100)
                                    String.format(Locale.US, "Downloading ATD-Nano %s… %.1f / %.1f MB (%d%%)", v.name, mb, totalMb, pct)
                                } else {
                                    String.format(Locale.US, "Downloading ATD-Nano %s… %.1f MB", v.name, mb)
                                }
                                if (_variant.value == v) _modelState.value = ModelState.Downloading(detail)
                            }
                        }
                    }
                }
                if (copied < v.minBytes) {
                    tmp.delete()
                    throw IllegalStateException("Download incomplete ($copied bytes)")
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                if (_variant.value == v) {
                    _modelState.value = ModelState.Ready(target.length() / (1024f * 1024f))
                }
                Log.i(TAG, "ATD-Nano ${v.name} downloaded (${target.length()} bytes)")
            } catch (e: Exception) {
                tmp.delete()
                Log.w(TAG, "ATD-Nano ${v.name} download failed", e)
                if (_variant.value == v) {
                    _modelState.value = ModelState.Error("Download failed: ${e.message ?: "network error"}")
                }
            } finally {
                conn?.disconnect()
            }
        }
    }

    fun deleteModel(ctx: Context) {
        val app = ctx.applicationContext
        val v = _variant.value
        downloadJob?.cancel()
        downloadJob = null
        BargeInMonitor.releaseEngine()
        _enabled.value = false
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BARGE_IN, false)
            .apply()
        val f = modelFile(app, v)
        if (f.exists()) f.delete()
        File(f.parentFile, "${v.fileName}.tmp").delete()
        _lastAvgMs.value = null
        _modelState.value = ModelState.NotInstalled
    }

    private fun openFollowingRedirects(urlStr: String, maxRedirects: Int = 5): HttpURLConnection {
        var current = urlStr
        repeat(maxRedirects) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "BigMoeVoice/ATD-Nano")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 || code == 308
            ) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect without Location header")
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects downloading ATD-Nano")
    }
}
