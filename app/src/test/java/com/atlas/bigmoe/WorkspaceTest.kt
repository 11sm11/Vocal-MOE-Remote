package com.atlas.bigmoe

import com.atlas.bigmoe.chat.Chat
import com.atlas.bigmoe.chat.ChatUi
import com.atlas.bigmoe.chat.ConversationSummary
import com.atlas.bigmoe.chat.Workspace
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceTest {
    @Test fun parsesWorkspaceList() {
        val list = Workspace.list(JSONArray("""[{"id":"w1","name":"test","path":"C:\\Models\\test"},{"id":"w2","name":"","path":"C:\\Models\\Docs\\Work"},{"name":"no id"}]"""))
        assertEquals(2, list.size)
        assertEquals("test", list[0].label)
        assertEquals("C:\\Models\\test", list[0].path)
        // No name: the folder's own name.
        assertEquals("Work", list[1].label)
        assertTrue(Workspace.list(null).isEmpty())
    }

    @Test fun newChatBodyCarriesPickedWorkspace() {
        val plain = Chat.newConversationBody("Hi", "", "")
        assertFalse(plain.has("workspace"))
        val picked = Chat.newConversationBody("Hi", "", "", "w1")
        assertEquals("w1", picked.getString("workspace"))
    }

    @Test fun activeWorkspaceIsOpenOrDraft() {
        assertEquals("w2", ChatUi(draftWorkspace = "w2").workspace)
        assertEquals("w1", ChatUi(open = ConversationSummary("c", "t", workspace = "w1"), draftWorkspace = "w2").workspace)
        assertEquals("", ChatUi(open = ConversationSummary("c", "t"), draftWorkspace = "w2").workspace)
        assertEquals("w1", ConversationSummary.of(JSONObject("""{"id":"c","workspace":"w1"}""")).workspace)
    }
}
