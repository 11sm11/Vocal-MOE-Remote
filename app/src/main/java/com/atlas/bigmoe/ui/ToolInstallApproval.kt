package com.atlas.bigmoe.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.atlas.bigmoe.chat.ToolInstallApproval
import com.atlas.bigmoe.engine.ApiException
import com.atlas.bigmoe.engine.Server
import com.atlas.bigmoe.engine.catching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A tool the model wants to add (create_tool, install_tool), shown over any screen until answered.
 * Checks the server only while connected and in the foreground; chat-only users and older servers
 * see nothing and no errors.
 */
@Composable
fun ToolInstallApprovalDialog(connected: Boolean, serverUrl: String) {
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var approval by remember(serverUrl) { mutableStateOf<ToolInstallApproval?>(null) }
    var answering by remember(serverUrl) { mutableStateOf(false) }
    var generation by remember(serverUrl) { mutableIntStateOf(0) }
    var answeredId by remember(serverUrl) { mutableStateOf<Int?>(null) }

    LaunchedEffect(owner, connected, serverUrl) {
        if (!connected) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                if (!answering) {
                    val before = generation
                    val result = withContext(Dispatchers.IO) {
                        catching {
                            val api = Server.api()
                            api to ToolInstallApproval.of(api.getToolsState())
                        }
                    }
                    if (before == generation && !answering) {
                        result.onSuccess { (api, next) ->
                            if (catching { Server.api() }.getOrNull() === api) {
                                approval = next?.takeIf { it.id != answeredId }
                                if (next?.id != answeredId) answeredId = null
                            }
                        }.onFailure { e ->
                            val status = (e as? ApiException)?.status
                            if (status == 401 || status == 403 || status == 404) approval = null
                        }
                    }
                }
                delay(2500)
            }
        }
    }

    val a = approval ?: return
    if (!connected) return

    fun answer(yes: Boolean) {
        if (answering) return
        val api = catching { Server.api() }.getOrNull() ?: return
        answering = true
        generation++
        approval = null
        answeredId = a.id
        scope.launch {
            val result = withContext(Dispatchers.IO) { catching { api.answerToolApproval(a.id, yes) } }
            if (result.isFailure) {
                // Still waiting on the PC: the next check shows the request again.
                answeredId = null
            } else if (result.getOrNull()?.optBoolean("ok", true) == false) {
                answeredId = null
            }
            answering = false
        }
    }

    AlertDialog(
        // Only Decline or Allow answers the request, so a stray tap outside doesn't decide it.
        onDismissRequest = {},
        title = { Text((if (a.replaces != null) "Update the tool " else "Add the tool ") + a.name + "?") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(a.name, style = MaterialTheme.typography.titleSmall)
                if (a.description.isNotEmpty()) Text(a.description, style = MaterialTheme.typography.bodyMedium)
                if (a.origin.isNotEmpty()) Text("From: " + a.origin, style = MaterialTheme.typography.bodySmall, color = tokens.muted)
                if (a.hosts.isNotEmpty()) {
                    Text("May reach: " + a.hosts.joinToString(", "), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                } else {
                    Text("May reach: no website (works offline)", style = MaterialTheme.typography.bodyMedium)
                }
                a.replaces?.let { Text("It replaces version " + it + ".", style = MaterialTheme.typography.bodySmall, color = tokens.muted) }
                Text(
                    if (a.hosts.isNotEmpty()) "It runs in a sandbox: no access to your files or other apps; only the sites above."
                    else "It runs in a sandbox: no access to your files or other apps.",
                    style = MaterialTheme.typography.bodySmall, color = tokens.muted,
                )
                if (a.code.isNotEmpty()) {
                    Text(
                        a.code, style = CodeStyle, color = tokens.text, softWrap = false,
                        modifier = Modifier.fillMaxWidth().background(tokens.surface2, SmallCorner)
                            .horizontalScroll(rememberScrollState()).padding(8.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { answer(true) }) { Text("Allow") } },
        dismissButton = { TextButton(onClick = { answer(false) }) { Text("Decline") } },
    )
}
