package com.atlas.bigmoe.chat

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * A conversation's shapes as the server sends them (docs/agent.md). The app starts its server with
 * `--chat-only`, so a conversation here is plain chat: the person's messages, the model's answers
 * and the server's notices. Decoded tolerantly: a field the server leaves out reads as its empty
 * value, so a server a little older or newer than the app still draws a screen instead of failing
 * a parse, and a kind this app does not draw is skipped.
 */

/** One entry of a conversation, upserted by [id]. */
data class ChatItem(
    val id: String,
    val kind: String,
    val text: String = "",
    val reasoning: String = "",
    val streaming: Boolean = false,
    /** A notice's weight: info, warn or error. */
    val level: String = "",
    /** The images a user item carries, as the data URLs they were sent as. */
    val images: List<String> = emptyList(),
    /** DarkProof: a tool item's tool, its title as the server words it, and its state
     *  (composing, running, waiting, done, error, denied); its result, for the card that opens. */
    val tool: String = "",
    val title: String = "",
    val state: String = "",
    val result: String = "",
    /** A tool item's arguments as the server sent them (pretty JSON), its diff, the workspace file it
     *  touched (relative to the workspace), the MCP server it belongs to, and, while the model is
     *  still writing the call, the arguments written so far (from delta events). */
    val args: String = "",
    val diff: String = "",
    val file: String = "",
    val mcp: String = "",
    val draft: String = "",
) {
    companion object {
        const val KIND_USER = "user"
        const val KIND_ASSISTANT = "assistant"
        const val KIND_NOTICE = "notice"
        const val KIND_TOOL = "tool"

        fun of(o: JSONObject): ChatItem = ChatItem(
            id = o.optString("id"),
            kind = o.optString("kind"),
            text = o.str("text"),
            reasoning = o.str("reasoning"),
            streaming = o.optBoolean("streaming", false),
            level = o.str("level"),
            images = strings(o.optJSONArray("images")),
            tool = o.str("tool"),
            title = o.str("title"),
            state = o.str("state"),
            result = o.str("result"),
            args = argsText(o.opt("args")),
            diff = o.str("diff"),
            file = o.str("file"),
            mcp = o.str("mcp"),
            draft = o.str("draft"),
        )

        private fun argsText(v: Any?): String = when (v) {
            null, JSONObject.NULL -> ""
            is JSONObject -> if (v.length() == 0) "" else v.toString(2)
            is JSONArray -> if (v.length() == 0) "" else v.toString(2)
            else -> v.toString()
        }

        private fun strings(a: JSONArray?): List<String> =
            a?.let { arr -> (0 until arr.length()).mapNotNull { i -> arr.optString(i, "").takeIf { it.isNotEmpty() } } }.orEmpty()

        fun list(a: JSONArray?): List<ChatItem> =
            a?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::of) } }.orEmpty()
    }
}

/** A row of the conversation list. [state]: idle, running or error. */
data class ConversationSummary(
    val id: String,
    val title: String,
    val state: String = STATE_IDLE,
    /** Milliseconds since the epoch; 0 when the server sent none. */
    val updated: Long = 0,
    /** The person's own system prompt; "" for none. */
    val system: String = "",
    /** The workspace's id when the conversation has one, else "". */
    val workspace: String = "",
    /** Who this conversation is with, or "" when the server names no one. */
    val chatter: String = "",
) {
    val busy get() = state == STATE_RUNNING

    companion object {
        const val STATE_IDLE = "idle"
        const val STATE_RUNNING = "running"
        const val STATE_ERROR = "error"

        fun of(o: JSONObject): ConversationSummary = ConversationSummary(
            id = o.optString("id"),
            title = o.str("title"),
            state = o.str("state").ifEmpty { STATE_IDLE },
            updated = timeMs(o.opt("updated")),
            system = o.str("system"),
            workspace = o.str("workspace"),
            chatter = o.str("chatter"),
        )

        fun list(a: JSONArray?): List<ConversationSummary> =
            a?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::of) } }.orEmpty()
    }
}

/** The pending request in GET /api/tools/state: a tool the model wants to add or update. */
data class ToolInstallApproval(
    val id: Int,
    val name: String,
    val description: String = "",
    val origin: String = "",
    val hosts: List<String> = emptyList(),
    val replaces: Int? = null,
    val code: String = "",
) {
    companion object {
        fun of(state: JSONObject): ToolInstallApproval? {
            val a = state.optJSONObject("approval") ?: return null
            val id = a.opt("id") as? Number ?: return null
            val t = a.optJSONObject("tool") ?: return null
            val name = t.str("name")
            if (name.isEmpty()) return null
            val hosts = t.optJSONArray("hosts")
            return ToolInstallApproval(
                id = id.toInt(),
                name = name,
                description = t.str("description"),
                origin = a.str("origin"),
                hosts = if (hosts == null) emptyList() else (0 until hosts.length()).mapNotNull { hosts.opt(it) as? String },
                replaces = (a.opt("replaces") as? Number)?.toInt(),
                code = t.str("code"),
            )
        }
    }
}

/** A workspace on the PC: a row of GET /api/workspaces ({id, name, path}). */
data class Workspace(
    val id: String,
    val name: String,
    val path: String = "",
) {
    /** The name shown for it: its name, else its folder's own name. */
    val label: String get() = name.ifEmpty { path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\') }.ifEmpty { id }

    companion object {
        fun of(o: JSONObject): Workspace = Workspace(o.optString("id"), o.str("name"), o.str("path"))

        fun list(a: JSONArray?): List<Workspace> =
            a?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::of) } }.orEmpty().filter { it.id.isNotEmpty() }
    }
}

/** A conversation with its items: `GET /api/conversations/<id>`. */
data class ConversationFull(val summary: ConversationSummary, val items: List<ChatItem>) {
    companion object {
        fun of(o: JSONObject) = ConversationFull(ConversationSummary.of(o), ChatItem.list(o.optJSONArray("items")))
    }
}

/** A string field, with JSON null and absence both read as "". */
internal fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key, "")

/**
 * A time the server sent, as milliseconds since the epoch: epoch seconds, epoch milliseconds or an
 * ISO 8601 string are all taken, since the contract names the fields and not their encoding.
 */
fun timeMs(v: Any?): Long = when (v) {
    null, JSONObject.NULL -> 0L
    is Number -> v.toLong().let { if (it in 1..99_999_999_999L) it * 1000 else it }
    is String -> v.trim().let { s ->
        s.toLongOrNull()?.let { timeMs(it) }
            ?: runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(s).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
            ?: 0L
    }
    else -> 0L
}
