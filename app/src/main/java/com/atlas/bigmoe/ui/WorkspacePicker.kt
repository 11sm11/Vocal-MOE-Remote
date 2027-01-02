package com.atlas.bigmoe.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.atlas.bigmoe.chat.Chat
import com.atlas.bigmoe.chat.Workspace

/**
 * Picks the workspace of the open conversation, or of a new chat before its first message: the PC's
 * workspaces (name and path), a check on the current one, None to clear it, and Refresh.
 */
@Composable
fun WorkspacePickerDialog(chat: com.atlas.bigmoe.chat.ChatUi, onDismiss: () -> Unit) {
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    fun load() {
        loading = true
        error = null
        Chat.refreshWorkspaces { why -> error = why; loading = false }
    }
    LaunchedEffect(Unit) { load() }
    val current = chat.workspace

    val locked = chat.open != null && (chat.running || chat.sending)
    fun pick(id: String?) {
        if (saving || locked) return
        saving = true
        Chat.setWorkspace(id) { saving = false; onDismiss() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Workspace") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                WorkspaceRow("None", "No workspace: plain chat", current.isEmpty()) { pick(null) }
                HorizontalDivider(color = tokens.line)
                when {
                    error != null -> Text(error!!, style = MaterialTheme.typography.bodySmall, color = tokens.err, modifier = Modifier.padding(vertical = 8.dp))
                    loading && chat.workspaces.isEmpty() -> Text("Loading\u2026", style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.padding(vertical = 8.dp))
                    chat.workspaces.isEmpty() -> Text("No workspaces on the PC yet.", style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.padding(vertical = 8.dp))
                    else -> chat.workspaces.forEach { w: Workspace ->
                        WorkspaceRow(w.label, w.path, w.id == current) { pick(w.id) }
                        HorizontalDivider(color = tokens.line)
                    }
                }
                if (chat.open != null && (chat.running || chat.sending)) {
                    Text("The workspace can't be changed while an answer is being written.", style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = { TextButton(onClick = { load() }, enabled = !loading) { Text("Refresh") } },
    )
}

@Composable
private fun WorkspaceRow(name: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = tokens.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Icon(Icons.Filled.Check, contentDescription = "Current", tint = tokens.accentInk, modifier = Modifier.size(20.dp))
    }
}
