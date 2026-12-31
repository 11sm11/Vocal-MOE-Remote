package com.atlas.bigmoe.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.atlas.bigmoe.chat.Chat
import com.atlas.bigmoe.chat.WebViewChallengeLogic
import com.atlas.bigmoe.chat.WebViewChallengeState
import com.atlas.bigmoe.chat.WebViewPointerMode
import com.atlas.bigmoe.engine.Server
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Compact inline interactive WebView2 window inside chat (with Full Screen, Look, and Close).
 * Appears automatically when the desktop server pauses for a website check/login or opens a
 * live co-browse session via browser_open.
 */
@Composable
fun WebViewChallengePanel(modifier: Modifier = Modifier, conversationId: String? = null) {
    // Dispose of the previous conversation's browser state and polling when the open chat changes.
    key(conversationId) {
        WebViewChallengePanelContent(modifier, conversationId)
    }
}

@Composable
private fun WebViewChallengePanelContent(modifier: Modifier, conversationId: String?) {
    val server by Server.state.collectAsStateWithLifecycle()
    val chat by Chat.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var challenge by remember { mutableStateOf(WebViewChallengeState()) }
    var frameBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var fullscreen by remember { mutableStateOf(false) }
    var showKeyboard by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(WebViewPointerMode.TAP) }
    var textDraft by remember { mutableStateOf("") }
    var closing by remember { mutableStateOf(false) }
    var minimized by remember { mutableStateOf(false) }

    // Poll /api/tools/webview/state while connected.
    LaunchedEffect(server.serverUp) {
        if (!server.serverUp) {
            challenge = WebViewChallengeState()
            frameBitmap = null
            fullscreen = false
            minimized = false
            return@LaunchedEffect
        }
        while (isActive) {
            val next = withContext(Dispatchers.IO) {
                runCatching { WebViewChallengeLogic.forConversation(WebViewChallengeLogic.parseState(Server.api().webviewState(conversationId)), conversationId) }.getOrNull()
            }
            if (next != null) {
                if (next.active) {
                    if (!challenge.active || next.sessionId != challenge.sessionId ||
                        (next.reason != challenge.reason && next.reason != "browse")) {
                        minimized = false
                    }
                    challenge = next
                    closing = false
                } else if (challenge.active) {
                    challenge = WebViewChallengeState()
                    frameBitmap = null
                    fullscreen = false
                    minimized = false
                    showKeyboard = false
                    closing = false
                }
            }
            delay(if (challenge.active) 2000L else 1000L)
        }
    }

    // Long-poll binary JPEG frames while active.
    LaunchedEffect(challenge.active, challenge.sessionId, minimized) {
        if (!challenge.active || minimized) return@LaunchedEffect
        var seq = 0L
        while (isActive) {
            val res = withContext(Dispatchers.IO) {
                runCatching { Server.api().webviewFrame(seq, 1500) }.getOrNull()
            }
            if (res == null) {
                delay(400L)
                continue
            }
            when (res.status) {
                200 -> {
                    seq = res.seq
                    val bytes = res.bytes
                    if (bytes != null && bytes.isNotEmpty()) {
                        val bmp = withContext(Dispatchers.Default) {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                        }
                        if (bmp != null) frameBitmap = bmp
                    }
                    if (res.width > 0 && res.height > 0) {
                        challenge = challenge.copy(
                            viewportWidth = res.width,
                            viewportHeight = res.height,
                            frameSeq = res.seq,
                        )
                    }
                }
                404 -> {
                    challenge = WebViewChallengeState()
                    frameBitmap = null
                    fullscreen = false
                    minimized = false
                    break
                }
                else -> Unit // 204 No Content -> immediately loop for next long-poll
            }
        }
    }

    if (!WebViewChallengeLogic.forConversation(challenge, conversationId).active) return

    fun sendInput(payload: JSONObject) {
        scope.launch(Dispatchers.IO) {
            runCatching { Server.api().webviewInput(payload) }
        }
    }

    fun sendText() {
        val text = textDraft
        if (text.isEmpty()) return
        textDraft = ""
        sendInput(WebViewChallengeLogic.textInput(text))
    }

    fun sendKey(key: String) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val api = Server.api()
                api.webviewInput(WebViewChallengeLogic.keyInput(key, "keyDown"))
                api.webviewInput(WebViewChallengeLogic.keyInput(key, "keyUp"))
            }
        }
    }

    fun lookAtPage() {
        if (chat.sending || chat.running) return
        fullscreen = false
        Chat.send("Look at the current browser page.")
    }

    fun closeSession() {
        if (closing) return
        closing = true
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { Server.api().webviewClose() }
            }
            challenge = WebViewChallengeState()
            frameBitmap = null
            fullscreen = false
            minimized = false
            showKeyboard = false
            closing = false
        }
    }

    fun minimize() {
        fullscreen = false
        minimized = true
    }

    val label = WebViewChallengeLogic.labelForReason(challenge.reason)
    val host = WebViewChallengeLogic.displayHost(challenge.url)
    val canLook = !chat.sending && !chat.running

    if (fullscreen) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true),
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
            ) {
                Column(Modifier.fillMaxSize()) {
                    WebViewHeaderBar(
                        label = label,
                        host = host,
                        mode = mode,
                        fullscreen = true,
                        showKeyboard = true,
                        canLook = canLook,
                        closing = closing,
                        onToggleMode = { mode = if (mode == WebViewPointerMode.TAP) WebViewPointerMode.SCROLL else WebViewPointerMode.TAP },
                        onToggleKeys = {},
                        onLook = { lookAtPage() },
                        onToggleFullscreen = { fullscreen = false },
                        onMinimize = { minimize() },
                        onClose = { closeSession() },
                    )
                    WebViewViewport(
                        bitmap = frameBitmap,
                        viewportWidth = challenge.viewportWidth,
                        viewportHeight = challenge.viewportHeight,
                        mode = mode,
                        onInput = ::sendInput,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    WebViewKeyboardBar(
                        text = textDraft,
                        onTextChange = { textDraft = it },
                        onSendText = ::sendText,
                        onKey = ::sendKey,
                    )
                }
            }
        }
    } else if (minimized) {
        Surface(
            modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            shape = SheetCorner,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    if (host.isNotEmpty()) "$label · $host" else label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { minimized = false },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text("Restore", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
                Button(
                    onClick = { closeSession() },
                    enabled = !closing,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text("Close", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
        }
    } else {
        Surface(
            modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            shape = SheetCorner,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(Modifier.fillMaxWidth()) {
                WebViewHeaderBar(
                    label = label,
                    host = host,
                    mode = mode,
                    fullscreen = false,
                    showKeyboard = showKeyboard,
                    canLook = canLook,
                    closing = closing,
                    onToggleMode = { mode = if (mode == WebViewPointerMode.TAP) WebViewPointerMode.SCROLL else WebViewPointerMode.TAP },
                    onToggleKeys = { showKeyboard = !showKeyboard },
                    onLook = { lookAtPage() },
                    onToggleFullscreen = { fullscreen = true },
                    onMinimize = { minimize() },
                    onClose = { closeSession() },
                )
                WebViewViewport(
                    bitmap = frameBitmap,
                    viewportWidth = challenge.viewportWidth,
                    viewportHeight = challenge.viewportHeight,
                    mode = mode,
                    onInput = ::sendInput,
                    modifier = Modifier.fillMaxWidth().aspectRatio(
                        frameBitmap?.takeIf { it.height > 0 }?.let { it.width.toFloat() / it.height.toFloat() }
                            ?: if (challenge.viewportWidth > 0 && challenge.viewportHeight > 0)
                                challenge.viewportWidth.toFloat() / challenge.viewportHeight.toFloat()
                            else 16f / 9f,
                    ),
                )
                if (showKeyboard) {
                    WebViewKeyboardBar(
                        text = textDraft,
                        onTextChange = { textDraft = it },
                        onSendText = ::sendText,
                        onKey = ::sendKey,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WebViewHeaderBar(
    label: String,
    host: String,
    mode: WebViewPointerMode,
    fullscreen: Boolean,
    showKeyboard: Boolean,
    canLook: Boolean,
    closing: Boolean,
    onToggleMode: () -> Unit,
    onToggleKeys: () -> Unit,
    onLook: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onMinimize: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            if (host.isNotEmpty()) {
                Text(
                    host,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedButton(
                onClick = onToggleMode,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Text(if (mode == WebViewPointerMode.TAP) "Tap" else "Scroll", style = MaterialTheme.typography.labelMedium)
            }
            if (!fullscreen) {
                OutlinedButton(
                    onClick = onToggleKeys,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text(if (showKeyboard) "Hide Keys" else "Keys", style = MaterialTheme.typography.labelMedium)
                }
            }
            OutlinedButton(
                onClick = onLook,
                enabled = canLook,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Text("Look", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = onToggleFullscreen,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Text(if (fullscreen) "Exit Full" else "Full Screen", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = onMinimize,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Text("Minimize", style = MaterialTheme.typography.labelMedium)
            }
            Button(
                onClick = onClose,
                enabled = !closing,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Text("Close", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun WebViewViewport(
    bitmap: ImageBitmap?,
    viewportWidth: Int,
    viewportHeight: Int,
    mode: WebViewPointerMode,
    onInput: (JSONObject) -> Unit,
    modifier: Modifier = Modifier,
) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val currentMode by rememberUpdatedState(mode)
    val currentVw by rememberUpdatedState(viewportWidth)
    val currentVh by rememberUpdatedState(viewportHeight)

    Box(
        modifier = modifier
            .background(Color(0xFF111111))
            .onSizeChanged { boxSize = it }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var down = false
                    var lastX = 0f
                    var lastY = 0f
                    var lastMoveMs = 0L
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        val pos = change.position
                        val bw = boxSize.width.toFloat()
                        val bh = boxSize.height.toFloat()
                        when (event.type) {
                            PointerEventType.Press -> {
                                change.consume()
                                down = true
                                lastX = pos.x
                                lastY = pos.y
                                if (currentMode == WebViewPointerMode.TAP) {
                                    val (vx, vy) = WebViewChallengeLogic.scaleTouchPoint(pos.x, pos.y, bw, bh, currentVw, currentVh)
                                    onInput(WebViewChallengeLogic.mouseInput("mouseMoved", vx, vy, "none", 0))
                                    onInput(WebViewChallengeLogic.mouseInput("mousePressed", vx, vy, "left", 1))
                                }
                            }
                            PointerEventType.Move -> {
                                if (!down) continue
                                change.consume()
                                val now = System.currentTimeMillis()
                                if (now - lastMoveMs < 40L) continue
                                lastMoveMs = now
                                if (currentMode == WebViewPointerMode.SCROLL) {
                                    val dx = lastX - pos.x
                                    val dy = lastY - pos.y
                                    lastX = pos.x
                                    lastY = pos.y
                                    if (kotlin.math.abs(dx) >= 1f || kotlin.math.abs(dy) >= 1f) {
                                        val (vx, vy) = WebViewChallengeLogic.scaleTouchPoint(pos.x, pos.y, bw, bh, currentVw, currentVh)
                                        val (sdx, sdy) = WebViewChallengeLogic.scaleScrollDelta(dx, dy, bw, bh, currentVw, currentVh)
                                        onInput(WebViewChallengeLogic.wheelInput(vx, vy, sdx, sdy))
                                    }
                                } else {
                                    val (vx, vy) = WebViewChallengeLogic.scaleTouchPoint(pos.x, pos.y, bw, bh, currentVw, currentVh)
                                    onInput(WebViewChallengeLogic.mouseInput("mouseMoved", vx, vy, "left", 0))
                                }
                            }
                            PointerEventType.Release -> {
                                if (!down) continue
                                change.consume()
                                down = false
                                if (currentMode == WebViewPointerMode.TAP) {
                                    val (vx, vy) = WebViewChallengeLogic.scaleTouchPoint(pos.x, pos.y, bw, bh, currentVw, currentVh)
                                    onInput(WebViewChallengeLogic.mouseInput("mouseReleased", vx, vy, "left", 1))
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "Interactive browser viewport",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text("Loading browser view…", style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
        }
    }
}

@Composable
private fun WebViewKeyboardBar(
    text: String,
    onTextChange: (String) -> Unit,
    onSendText: () -> Unit,
    onKey: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = onTextChange,
            placeholder = { Text("Type into focused field…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = {
                if (text.isNotEmpty()) onSendText() else onKey("Enter")
            }),
            modifier = Modifier.weight(1f),
        )
        Button(
            onClick = onSendText,
            enabled = text.isNotEmpty(),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        ) { Text("Send") }
        OutlinedButton(
            onClick = { onKey("Enter") },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        ) { Text("↵") }
        OutlinedButton(
            onClick = { onKey("Backspace") },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        ) { Text("⌫") }
    }
}
