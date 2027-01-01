package com.atlas.bigmoe.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.atlas.bigmoe.R
import com.atlas.bigmoe.voice.Voice
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.dp
import com.atlas.bigmoe.chat.Chat
import com.atlas.bigmoe.chat.ChatItem
import com.atlas.bigmoe.chat.GeneratedImages

/**
 * One item of a conversation, by its kind (docs/agent.md). [answerAgain]: this is the last answer,
 * which offers Answer again; [running]: an answer is being written, so nothing is resent meanwhile.
 */
@Composable
fun ItemView(
    item: ChatItem,
    answerAgain: Boolean,
    running: Boolean,
) {
    when (item.kind) {
        ChatItem.KIND_USER -> UserMessage(item, editable = !running)
        ChatItem.KIND_ASSISTANT -> if (item.text.isNotEmpty() || item.reasoning.isNotEmpty() || item.streaming) {
            AssistantMessage(item, answerAgain = answerAgain, enabled = !running)
        }
        ChatItem.KIND_NOTICE -> NoticeRow(item)
        // A tool call's card: its title and state, what it was given and answered, and Allow / Deny
        // while it waits for approval. An image the model's generate_image tool made on the PC,
        // named in its result, stays under it.
        ChatItem.KIND_TOOL -> {
            val images = GeneratedImages.toolImages(item)
            val (screenshots, others) = images.partition { GeneratedImages.isBrowserScreenshot(item, it) }
            ToolCard(item)
            if (screenshots.isNotEmpty()) BrowserScreenshots(item.id, screenshots)
            others.forEach { GeneratedImage(it) }
        }
        else -> {}
    }
}

/**
 * One tool call (docs/agent.md, "Items"), as the web UI's tool card: its title and state, and on
 * demand what it was given and what it answered. Waiting, it is the approval card: nothing has
 * happened yet, and Allow or Deny is the person's answer. A workspace file it wrote can be
 * downloaded, and an HTML/SVG one opened in the phone's browser.
 */
@Composable
private fun ToolCard(item: ChatItem) {
    val chat by Chat.state.collectAsStateWithLifecycle()
    val conversationId = chat.open?.id
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    var answering by remember(item.id) { mutableStateOf(false) }
    var saved by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(saved) {
        if (saved) {
            kotlinx.coroutines.delay(1500)
            saved = false
        }
    }
    val waiting = item.state == "waiting"
    val stateWord = when (item.state) {
        "composing" -> "Writing"
        "running" -> "Running"
        "waiting" -> "Waiting for you"
        "denied" -> "Not allowed"
        "error" -> "Failed"
        "done", "" -> ""
        else -> item.state
    }
    val stateColor = when (item.state) {
        "waiting" -> tokens.warn
        "error" -> tokens.err
        else -> tokens.muted
    }
    val detail = toolDetail(item)
    val hasDetails = item.state != "composing" && (detail.isNotEmpty() || item.diff.isNotEmpty() || item.result.isNotEmpty() || item.args.isNotEmpty())
    val file = item.file.takeIf { it.isNotEmpty() && item.state == "done" && conversationId != null }

    fun download() {
        val id = conversationId ?: return
        val path = file ?: return
        scope.launch {
            runCatching {
                val bytes = withContext(Dispatchers.IO) { com.atlas.bigmoe.engine.Server.api().workspaceDownload(id, path) }
                CodeFiles.saveToDownloads(ctx, CodeFiles.baseName(path), bytes)
            }.onSuccess { saved = true }
                .onFailure { CodeFiles.toast(ctx, "Couldn't download: " + (it.message ?: "unknown error")) }
        }
    }
    val askStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) download() else CodeFiles.toast(ctx, "Storage permission is needed to save to Downloads.")
    }

    Surface(
        color = tokens.surface2, shape = SmallCorner, modifier = Modifier.fillMaxWidth(),
        border = if (waiting) BorderStroke(1.dp, tokens.warn) else null,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
                    .then(if (!waiting && hasDetails) Modifier.clickable(role = Role.Button) { expanded = !expanded } else Modifier)
                    .semantics { if (!waiting && hasDetails) stateDescription = if (expanded) "Expanded" else "Collapsed" },
            ) {
                if (!waiting && hasDetails) {
                    Icon(if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowRight, null, tint = tokens.muted, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    item.title.ifEmpty { item.tool }, style = MaterialTheme.typography.labelLarge, color = tokens.text,
                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                if (stateWord.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    Text(stateWord, style = MaterialTheme.typography.labelMedium, color = stateColor)
                }
            }
            if (item.state == "composing" && item.draft.isNotEmpty()) {
                CodeText(item.draft.takeLast(4000))
            }
            if (waiting) {
                Text("Nothing has happened yet. The agent wants to do this:", style = MaterialTheme.typography.bodySmall, color = tokens.text)
                if (detail.isNotEmpty()) CodeText(detail)
                if (item.diff.isNotEmpty()) CodeText(item.diff)
                else if (item.tool == "write_file") toolArg(item, "content").takeIf { it.isNotEmpty() }?.let { CodeText(it) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !answering,
                        onClick = { answering = true; Chat.answerApproval(item.id, true) { ok -> if (!ok) answering = false } },
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                    ) { Text("Allow") }
                    OutlinedButton(
                        enabled = !answering,
                        onClick = { answering = true; Chat.answerApproval(item.id, false) { ok -> if (!ok) answering = false } },
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                    ) { Text("Deny") }
                }
                Text("Deny tells the agent no; it carries on without it.", style = MaterialTheme.typography.bodySmall, color = tokens.muted)
            } else if (expanded) {
                if (detail.isNotEmpty()) CodeText(detail)
                else if (item.args.isNotEmpty()) CodeText(item.args)
                if (item.diff.isNotEmpty()) CodeText(item.diff)
                if (item.result.isNotEmpty()) CodeText(item.result)
            }
            if (file != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (CodeFiles.isPagePath(file)) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    runCatching { CodeFiles.openWorkspacePage(ctx, conversationId!!, file) }
                                        .onFailure { CodeFiles.toast(ctx, "Couldn't open the page: " + (it.message ?: "unknown error")) }
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) { Text("Open in browser", style = MaterialTheme.typography.labelMedium) }
                    }
                    TextButton(
                        onClick = { if (CodeFiles.needsStoragePermission(ctx)) askStorage.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) else download() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) { Text(if (saved) "Saved" else "Download", style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
    }
}

/** One string argument of a tool call, from its stored arguments JSON. */
private fun toolArg(item: ChatItem, key: String): String =
    runCatching { org.json.JSONObject(item.args).opt(key) as? String }.getOrNull().orEmpty()

/**
 * What the call would do, in the form a person checks it in: the command, the address, the text.
 * An MCP server's tool has arguments of its own: the card shows them whole.
 */
private fun toolDetail(item: ChatItem): String =
    toolArg(item, "command").ifEmpty { toolArg(item, "url") }.ifEmpty { toolArg(item, "query") }
        .ifEmpty { if (item.mcp.isNotEmpty()) item.args else "" }

/** Code, arguments or output on a tool card: monospace, scrolling sideways, capped in height. */
@Composable
private fun CodeText(text: String) {
    Surface(color = tokens.surface, shape = SmallCorner, modifier = Modifier.fillMaxWidth()) {
        SelectionContainer {
            Text(
                text.trimEnd(), style = CodeStyle, color = tokens.text, softWrap = false,
                modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState()).padding(8.dp),
            )
        }
    }
}

/** Browser screenshots load only when the person opens them for debugging. */
@Composable
private fun BrowserScreenshots(id: String, files: List<String>) {
    var expanded by remember(id) { mutableStateOf(false) }
    Surface(color = tokens.surface2, shape = SmallCorner, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
            ) {
                Icon(if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowRight, null, tint = tokens.muted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Screenshot", style = MaterialTheme.typography.labelLarge, color = tokens.muted)
            }
            if (expanded) {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    files.forEach { GeneratedImage(it) }
                }
            }
        }
    }
}

/**
 * The person's message, on the right, its images above its words: long-press to copy it, or to
 * edit it and send again. An edit changes the words; the images go again as they were.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun UserMessage(item: ChatItem, editable: Boolean) {
    val clipboard = LocalClipboardManager.current
    var menu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Box {
            Surface(
                color = tokens.bubble, contentColor = tokens.onBubble, shape = BubbleCorner,
                modifier = Modifier.widthIn(max = 320.dp).clip(BubbleCorner).combinedClickable(onClick = {}, onLongClick = { menu = true }),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (item.images.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            item.images.forEach { src -> ImageThumb(src, MessageThumb) }
                        }
                    }
                    if (item.text.isNotEmpty()) Text(item.text, style = MaterialTheme.typography.bodyLarge, color = tokens.onBubble)
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                // Copy copies the words: an item of images alone has none to copy.
                if (item.text.isNotEmpty()) {
                    DropdownMenuItem(text = { Text("Copy") }, onClick = { clipboard.setText(AnnotatedString(item.text)); menu = false })
                }
                DropdownMenuItem(text = { Text("Edit and send again") }, enabled = editable, onClick = { editing = true; menu = false })
            }
        }
    }
    if (editing) {
        var text by remember(item.id) { mutableStateOf(item.text) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Edit and send again") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (item.images.isEmpty()) "Everything after this message is dropped, then the edited one is sent."
                        else "Everything after this message is dropped, then the edited one is sent, with the same images.",
                        style = MaterialTheme.typography.bodySmall, color = tokens.muted,
                    )
                    OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 8)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { Chat.editAndResend(item.id, text, item.images); editing = false },
                    enabled = text.isNotBlank() || item.images.isNotEmpty(),
                ) { Text("Send") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
}

/**
 * The model's answer on a sheet, full width, its thinking folded above it; Copy, Answer
 * again on the last one, and the Speak again icon.
 */
@Composable
private fun AssistantMessage(item: ChatItem, answerAgain: Boolean, enabled: Boolean) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    Surface(color = tokens.surface, shape = SheetCorner, border = sheetBorder, modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            // DarkProof: isNotBlank: a thinking span that holds only whitespace is not drawn.
            if (item.reasoning.isNotBlank()) ReasoningBlock(item.reasoning, openWhileStreaming = item.streaming && item.text.isEmpty())
            if (item.text.isNotEmpty()) {
                val chat by Chat.state.collectAsStateWithLifecycle()
                SelectionContainer { ChatMarkdown(item.text, conversationId = chat.open?.id) }
            }
            if (!item.streaming) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (item.text.isNotEmpty()) {
                        TextButton(
                            onClick = { clipboard.setText(AnnotatedString(item.text)) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) { Text("Copy", style = MaterialTheme.typography.labelMedium) }
                    }
                    if (answerAgain) {
                        TextButton(
                            onClick = { Chat.answerAgain() }, enabled = enabled,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) { Text("Answer again", style = MaterialTheme.typography.labelMedium) }
                    }
                    // DarkProof voice: Speak again reads this answer aloud through the voice output, stopping anything read now.
                    if (item.text.isNotEmpty()) {
                        IconButton(onClick = { Voice.speakAgain(context, item.text) }) {
                            Icon(painterResource(R.drawable.ic_volume_up), contentDescription = "Speak again", modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}

/** The model's reasoning, dimmed and folded: open while it streams, closed once the answer starts. */
@Composable
private fun ReasoningBlock(reasoning: String, openWhileStreaming: Boolean) {
    var expanded by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val open = expanded ?: openWhileStreaming
    Surface(color = tokens.surface2, shape = SmallCorner, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).animateContentSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { expanded = !open },
            ) {
                Icon(if (open) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowRight, null, tint = tokens.muted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Thinking", style = MaterialTheme.typography.labelLarge, color = tokens.muted)
            }
            if (open) {
                SelectionContainer {
                    Text(reasoning, style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

/** Why something did not happen, in plain words, coloured by how much it matters. */
@Composable
private fun NoticeRow(item: ChatItem) {
    val (fg, bg) = when (item.level) {
        "error" -> tokens.err to tokens.errTint
        "warn" -> tokens.warn to tokens.warnTint
        else -> tokens.muted to tokens.surface2
    }
    Surface(color = bg, shape = SmallCorner, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            Icon(if (item.level == "info" || item.level.isEmpty()) Icons.Filled.Info else Icons.Filled.Warning, null, tint = fg, modifier = Modifier.size(16.dp).padding(top = 2.dp))
            Text(item.text, style = MaterialTheme.typography.bodySmall, color = tokens.text)
        }
    }
}
