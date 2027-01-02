package com.atlas.bigmoe

import com.atlas.bigmoe.chat.ChatItem
import com.atlas.bigmoe.chat.ChatUi
import com.atlas.bigmoe.chat.ConversationSummary
import com.atlas.bigmoe.chat.ItemReducer
import com.atlas.bigmoe.chat.ToolInstallApproval
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolInstallAndBusyTest {
    @Test fun parsesPendingToolApproval() {
        val state = JSONObject("""{"available":true,"approval":{"id":7,"origin":"created by the model","replaces":2,"tool":{"name":"weather","description":"Gets the weather","hosts":["example.com",3],"code":"return 1"}}}""")
        val a = ToolInstallApproval.of(state)!!
        assertEquals(7, a.id)
        assertEquals("weather", a.name)
        assertEquals("Gets the weather", a.description)
        assertEquals("created by the model", a.origin)
        assertEquals(listOf("example.com"), a.hosts)
        assertEquals(2, a.replaces)
        assertEquals("return 1", a.code)
    }

    @Test fun noApprovalWhenAbsentOrIncomplete() {
        assertNull(ToolInstallApproval.of(JSONObject("""{"available":false}""")))
        assertNull(ToolInstallApproval.of(JSONObject("""{"approval":null}""")))
        assertNull(ToolInstallApproval.of(JSONObject("""{"approval":{"id":1}}""")))
        val offline = ToolInstallApproval.of(JSONObject("""{"approval":{"id":3,"replaces":null,"tool":{"name":"calc"}}}"""))!!
        assertEquals(emptyList<String>(), offline.hosts)
        assertNull(offline.replaces)
    }

    @Test fun busyIndicatorNamesCurrentAndOtherChatters() {
        val mine = ConversationSummary.of(JSONObject("""{"id":"a","title":"First","state":"running","chatter":"Alex"}"""))
        val other = ConversationSummary.of(JSONObject("""{"id":"b","title":"Second","state":"running","chatter":"Blair"}"""))
        val idle = ConversationSummary("c", "Third", chatter = "Casey")
        assertEquals("Alex", mine.chatter)
        assertEquals("Writing to Alex…", ChatUi(conversations = listOf(mine, idle), open = mine).writingStatus)
        assertEquals("Writing to Blair…", ChatUi(conversations = listOf(other, idle), open = idle, profile = "Casey").writingStatus)
        assertEquals("Writing to Alex, Blair…", ChatUi(conversations = listOf(mine, other), open = mine).writingStatus)
        assertNull(ChatUi(conversations = listOf(idle), open = idle).writingStatus)
    }

    @Test fun busyIndicatorFallbacksAndEvents() {
        val unnamed = ConversationSummary("a", "Hello", state = "running")
        assertEquals("Writing an answer…", ChatUi(conversations = listOf(unnamed)).writingStatus)
        val tagged = ConversationSummary("b", "Blair · Hello", state = "running")
        assertEquals("Writing to Blair…", ChatUi(open = tagged).writingStatus)

        var list = listOf(ConversationSummary("a", "Hello"))
        list = ItemReducer.conversation(list, JSONObject("""{"id":"a","state":"running","chatter":"Alex","updated":100}"""))
        assertEquals("Writing to Alex…", ChatUi(conversations = list).writingStatus)
        list = ItemReducer.conversation(list, JSONObject("""{"id":"a","title":"Renamed"}"""))
        assertEquals("Alex", list[0].chatter)
        list = ItemReducer.conversation(list, JSONObject("""{"id":"a","state":"idle"}"""))
        assertNull(ChatUi(conversations = list).writingStatus)

        val streaming = ChatUi(
            conversations = listOf(ConversationSummary("a", "Hello", chatter = "Alex")),
            open = ConversationSummary("a", "Hello"),
            items = listOf(ChatItem("m", ChatItem.KIND_ASSISTANT, streaming = true)),
        )
        assertEquals("Writing to Alex…", streaming.writingStatus)
    }
}
