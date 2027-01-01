package com.atlas.bigmoe

import com.atlas.bigmoe.chat.ChatItem
import com.atlas.bigmoe.chat.ConversationSummary
import com.atlas.bigmoe.chat.ItemReducer
import com.atlas.bigmoe.ui.CodeFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeFilesTest {
    @Test fun downloadNames() {
        assertEquals("code.py", CodeFiles.codeFileName("python"))
        assertEquals("index.html", CodeFiles.codeFileName("HTML"))
        assertEquals("script.js", CodeFiles.codeFileName("js"))
        assertEquals("data.json", CodeFiles.codeFileName("json"))
        assertEquals("script.ps1", CodeFiles.codeFileName("powershell"))
        assertEquals("script.sh", CodeFiles.codeFileName("bash"))
        assertEquals("snippet.txt", CodeFiles.codeFileName(null))
        assertEquals("snippet.txt", CodeFiles.codeFileName("unknown"))
    }

    @Test fun runnableBlocks() {
        assertTrue(CodeFiles.isPageBlock("html", "x"))
        assertTrue(CodeFiles.isPageBlock("svg", "<svg/>"))
        assertTrue(CodeFiles.isPageBlock(null, "  <!DOCTYPE html><html></html>"))
        assertTrue(CodeFiles.isPageBlock("", "<svg viewBox='0 0 1 1'></svg>"))
        assertFalse(CodeFiles.isPageBlock("python", "<html>"))
        assertFalse(CodeFiles.isPageBlock(null, "print(1)"))
        assertEquals("svg", CodeFiles.pageLanguage(null, "<svg></svg>"))
        assertEquals("html", CodeFiles.pageLanguage("html", "<svg></svg>"))
        assertTrue(CodeFiles.isPythonBlock("py"))
        assertTrue(CodeFiles.isPythonBlock("python3"))
        assertFalse(CodeFiles.isPythonBlock("js"))
        assertTrue(CodeFiles.isPagePath("site/Index.HTML"))
        assertFalse(CodeFiles.isPagePath("a.py"))
        assertEquals("a.html", CodeFiles.baseName("dir/a.html"))
    }

    @Test fun toolItemFields() {
        val o = JSONObject("""{"id":"t1","kind":"tool","tool":"srv_run","title":"Run","state":"waiting","mcp":"srv","file":"page.html","diff":"-a","args":{"command":"ls","n":1}}""")
        val item = ChatItem.of(o)
        assertEquals("waiting", item.state)
        assertEquals("page.html", item.file)
        assertEquals("srv", item.mcp)
        assertEquals("-a", item.diff)
        assertTrue(item.args.contains("\"command\": \"ls\""))
        assertEquals("", ChatItem.of(JSONObject("""{"id":"t2","kind":"tool","args":{}}""")).args)
    }

    @Test fun toolArgumentDeltas() {
        var items = listOf(ChatItem("t1", ChatItem.KIND_TOOL, state = "composing"))
        items = ItemReducer.delta(items, "t1", null, null, "{\"comm")
        items = ItemReducer.delta(items, "t1", null, null, "and\": 1}")
        assertEquals("{\"command\": 1}", items[0].draft)
        assertEquals(ChatItem.KIND_TOOL, items[0].kind)
        // A delta with nothing still changes nothing, and an unknown item is not started.
        assertEquals(items, ItemReducer.delta(items, "t1", null, null))
        assertEquals(items, ItemReducer.delta(items, "zz", null, null, "x"))
    }

    @Test fun workspaceOnSummary() {
        assertEquals("w1", ConversationSummary.of(JSONObject("""{"id":"c","title":"t","workspace":"w1"}""")).workspace)
        assertEquals("", ConversationSummary.of(JSONObject("""{"id":"c","title":"t","workspace":null}""")).workspace)
        val list = listOf(ConversationSummary("c", "t", workspace = "w1"))
        assertEquals("w1", ItemReducer.conversation(list, JSONObject("""{"id":"c","state":"running"}"""))[0].workspace)
    }
}
