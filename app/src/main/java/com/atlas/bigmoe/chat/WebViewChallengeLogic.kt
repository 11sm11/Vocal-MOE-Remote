package com.atlas.bigmoe.chat

import org.json.JSONObject
import java.net.URI
import kotlin.math.max
import kotlin.math.round

data class WebViewChallengeState(
    val active: Boolean = false,
    val sessionId: Long = 0L,
    val url: String = "",
    val title: String = "",
    val reason: String = "",
    val viewportWidth: Int = 1024,
    val viewportHeight: Int = 768,
    val frameSeq: Long = 0L,
    val conversationId: String = "",
)

enum class WebViewPointerMode { TAP, SCROLL }

object WebViewChallengeLogic {

    private val specialKeys: Map<String, Pair<String, Int>> = mapOf(
        "Enter" to ("Enter" to 13),
        "Backspace" to ("Backspace" to 8),
        "Tab" to ("Tab" to 9),
        "Escape" to ("Escape" to 27),
        "ArrowUp" to ("ArrowUp" to 38),
        "ArrowDown" to ("ArrowDown" to 40),
        "ArrowLeft" to ("ArrowLeft" to 37),
        "ArrowRight" to ("ArrowRight" to 39),
    )

    fun parseState(obj: JSONObject?): WebViewChallengeState {
        if (obj == null || !obj.optBoolean("active", false)) return WebViewChallengeState()
        val vw = obj.optInt("viewportWidth", 1024).let { if (it > 0) it else 1024 }
        val vh = obj.optInt("viewportHeight", 768).let { if (it > 0) it else 768 }
        return WebViewChallengeState(
            active = true,
            sessionId = obj.optLong("sessionId", 0L),
            url = obj.optString("url", ""),
            title = obj.optString("title", ""),
            reason = obj.optString("reason", "challenge"),
            viewportWidth = vw,
            viewportHeight = vh,
            frameSeq = obj.optLong("frameSeq", 0L),
            conversationId = if (obj.isNull("conversation_id")) "" else obj.optString("conversation_id", ""),
        )
    }

    /** A browser session tied to a conversation is visible only while that conversation is open. */
    fun forConversation(state: WebViewChallengeState, conversationId: String?): WebViewChallengeState {
        if (state.conversationId.isNotEmpty() &&
            (conversationId.isNullOrBlank() || state.conversationId != conversationId)) {
            return WebViewChallengeState()
        }
        return state
    }

    fun displayHost(url: String): String {
        if (url.isBlank()) return ""
        return runCatching { URI(url).host?.takeIf { it.isNotBlank() } }.getOrNull() ?: url
    }

    fun labelForReason(reason: String): String = when (reason) {
        "browse" -> "Live browser"
        "login" -> "Browser sign-in"
        else -> "Browser check"
    }

    /**
     * Maps a touch point inside a ContentScale.Fit box into WebView2 CDP viewport coordinates,
     * accounting for horizontal or vertical letterboxing.
     */
    fun scaleTouchPoint(
        x: Float,
        y: Float,
        boxWidth: Float,
        boxHeight: Float,
        viewportWidth: Int,
        viewportHeight: Int,
    ): Pair<Double, Double> {
        val vw = if (viewportWidth > 0) viewportWidth.toDouble() else 1024.0
        val vh = if (viewportHeight > 0) viewportHeight.toDouble() else 768.0
        if (boxWidth <= 0f || boxHeight <= 0f) return 0.0 to 0.0

        val vpAspect = vw / vh
        val boxAspect = boxWidth.toDouble() / boxHeight.toDouble()
        val fitW: Double
        val fitH: Double
        val offsetX: Double
        val offsetY: Double
        if (boxAspect > vpAspect) {
            fitH = boxHeight.toDouble()
            fitW = fitH * vpAspect
            offsetX = (boxWidth.toDouble() - fitW) / 2.0
            offsetY = 0.0
        } else {
            fitW = boxWidth.toDouble()
            fitH = fitW / vpAspect
            offsetX = 0.0
            offsetY = (boxHeight.toDouble() - fitH) / 2.0
        }

        val relX = ((x.toDouble() - offsetX) / fitW).coerceIn(0.0, 1.0)
        val relY = ((y.toDouble() - offsetY) / fitH).coerceIn(0.0, 1.0)
        return (round(relX * vw * 10.0) / 10.0) to (round(relY * vh * 10.0) / 10.0)
    }

    fun scaleScrollDelta(
        dx: Float,
        dy: Float,
        boxWidth: Float,
        boxHeight: Float,
        viewportWidth: Int,
        viewportHeight: Int,
    ): Pair<Double, Double> {
        val vw = if (viewportWidth > 0) viewportWidth.toDouble() else 1024.0
        val vh = if (viewportHeight > 0) viewportHeight.toDouble() else 768.0
        val sx = if (boxWidth > 0f) vw / boxWidth.toDouble() else 1.0
        val sy = if (boxHeight > 0f) vh / boxHeight.toDouble() else 1.0
        val scale = max(1.0, max(sx, sy))
        return round(dx.toDouble() * scale) to round(dy.toDouble() * scale)
    }

    fun mouseInput(type: String, x: Double, y: Double, button: String = "left", clickCount: Int = 1): JSONObject =
        JSONObject()
            .put("type", type)
            .put("x", x)
            .put("y", y)
            .put("button", button)
            .put("clickCount", if (type == "mouseMoved") 0 else clickCount)

    fun wheelInput(x: Double, y: Double, deltaX: Double, deltaY: Double): JSONObject =
        JSONObject()
            .put("type", "mouseWheel")
            .put("x", x)
            .put("y", y)
            .put("deltaX", deltaX)
            .put("deltaY", deltaY)

    fun textInput(text: String): JSONObject =
        JSONObject()
            .put("type", "insertText")
            .put("text", text)

    fun keyInput(key: String, type: String = "keyDown"): JSONObject {
        val spec = specialKeys[key]
        return JSONObject()
            .put("type", type)
            .put("key", key)
            .put("code", spec?.first ?: key)
            .put("windowsVirtualKeyCode", spec?.second ?: 0)
    }
}
