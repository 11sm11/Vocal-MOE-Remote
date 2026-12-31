package com.atlas.bigmoe

import com.atlas.bigmoe.chat.WebViewChallengeLogic
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewChallengeTest {

    @Test
    fun parsesActiveAndInactiveStates() {
        assertFalse(WebViewChallengeLogic.parseState(null).active)
        assertFalse(WebViewChallengeLogic.parseState(JSONObject("""{"active":false}""")).active)
        val s = WebViewChallengeLogic.parseState(
            JSONObject("""{"active":true,"sessionId":9,"url":"https://example.com/login","title":"Sign in","reason":"login","viewportWidth":1024,"viewportHeight":768,"frameSeq":4}""")
        )
        assertTrue(s.active)
        assertEquals(9L, s.sessionId)
        assertEquals("example.com", WebViewChallengeLogic.displayHost(s.url))
        assertEquals("Browser sign-in", WebViewChallengeLogic.labelForReason(s.reason))
        assertEquals("Live browser", WebViewChallengeLogic.labelForReason("browse"))
    }

    @Test
    fun scalesTouchPointsWithLetterboxing() {
        // Wide box 800x300 showing 1024x768 (4:3) -> fitted image is 400x300 at x=[200..600]
        assertEquals(512.0 to 384.0, WebViewChallengeLogic.scaleTouchPoint(400f, 150f, 800f, 300f, 1024, 768))
        assertEquals(0.0 to 0.0, WebViewChallengeLogic.scaleTouchPoint(200f, 0f, 800f, 300f, 1024, 768))
        assertEquals(1024.0 to 768.0, WebViewChallengeLogic.scaleTouchPoint(600f, 300f, 800f, 300f, 1024, 768))
        assertEquals(0.0 to 384.0, WebViewChallengeLogic.scaleTouchPoint(50f, 150f, 800f, 300f, 1024, 768))

        // Tall phone box 360x640 showing 1024x768 -> fitted image is 360x270 at y=[185..455]
        assertEquals(512.0 to 384.0, WebViewChallengeLogic.scaleTouchPoint(180f, 320f, 360f, 640f, 1024, 768))
    }

    @Test
    fun buildsValidInputPayloads() {
        val m = WebViewChallengeLogic.mouseInput("mousePressed", 100.0, 200.0)
        assertEquals("mousePressed", m.getString("type"))
        assertEquals(1, m.getInt("clickCount"))

        val w = WebViewChallengeLogic.wheelInput(50.0, 60.0, 0.0, 120.0)
        assertEquals("mouseWheel", w.getString("type"))
        assertEquals(120.0, w.getDouble("deltaY"), 0.001)

        val k = WebViewChallengeLogic.keyInput("Enter", "keyDown")
        assertEquals(13, k.getInt("windowsVirtualKeyCode"))
    }
    @Test
    fun browserStateIsScopedToItsConversation() {
        val s = WebViewChallengeLogic.parseState(
            JSONObject("""{"active":true,"sessionId":9,"url":"https://example.com","conversation_id":"chat-a"}""")
        )
        assertEquals("chat-a", s.conversationId)
        assertEquals(s, WebViewChallengeLogic.forConversation(s, "chat-a"))
        assertFalse(WebViewChallengeLogic.forConversation(s, "chat-b").active)
        assertEquals("", WebViewChallengeLogic.forConversation(s, "chat-b").url)
        assertFalse(WebViewChallengeLogic.forConversation(s, null).active)
        assertFalse(WebViewChallengeLogic.forConversation(s, "").active)
        assertFalse(WebViewChallengeLogic.forConversation(s, "  ").active)
    }

    @Test
    fun browserStateWithoutConversationRemainsCompatible() {
        for (json in listOf("""{"active":true}""", """{"active":true,"conversation_id":""}""", """{"active":true,"conversation_id":null}""")) {
            val s = WebViewChallengeLogic.parseState(JSONObject(json))
            assertEquals("", s.conversationId)
            assertTrue(WebViewChallengeLogic.forConversation(s, "chat-a").active)
            assertTrue(WebViewChallengeLogic.forConversation(s, null).active)
        }
        val inactive = WebViewChallengeLogic.parseState(JSONObject("""{"active":false,"conversation_id":"chat-a"}"""))
        assertFalse(WebViewChallengeLogic.forConversation(inactive, "chat-a").active)
    }

}
