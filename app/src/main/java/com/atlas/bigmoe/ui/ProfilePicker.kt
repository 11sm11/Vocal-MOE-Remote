package com.atlas.bigmoe.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.atlas.bigmoe.chat.Chat
import com.atlas.bigmoe.chat.ChatUi
import com.atlas.bigmoe.chat.Profile

/** "Who's chatting?" when no one is named, else "Chatting as Name", as Vocal MOE's profile chip. */
fun profileLabel(profile: String): String = if (profile.isEmpty()) "Who's chatting?" else "Chatting as $profile"

/** The compact "Who's chatting?" pill; [onClick] opens [ProfileDialog]. [onShell] for the drawer and top bar colours. */
@Composable
fun ProfileChip(profile: String, onClick: () -> Unit, modifier: Modifier = Modifier, onShell: Boolean = false) {
    val fg = if (onShell) tokens.onShell else MaterialTheme.colorScheme.onSurface
    val border = if (onShell) tokens.onShellMuted else MaterialTheme.colorScheme.outline
    Surface(
        onClick = onClick,
        shape = Corner,
        color = if (profile.isNotEmpty() && onShell) tokens.shellHi else androidx.compose.ui.graphics.Color.Transparent,
        contentColor = fg,
        border = BorderStroke(1.dp, border),
        modifier = modifier,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Filled.Person, contentDescription = null, Modifier.size(16.dp))
            Text(profileLabel(profile), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Shows and edits only the current user's own name. Changing the name switches to that user's chat.
 */
@Composable
fun ProfileDialog(chat: ChatUi, serverUp: Boolean, onDismiss: () -> Unit) {
    var name by remember(chat.profile) { mutableStateOf(chat.profile) }
    fun pick(p: String) {
        Chat.setProfile(p)
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Who's chatting?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (chat.profile.isEmpty()) {
                    Hint(if (serverUp) "No one yet. Type a name to start." else "The Vocal MOE server is not reachable; you can still type a name.")
                }
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(Profile.PROFILE_MAX_CHARS) }, singleLine = true,
                    label = { Text("Name") }, shape = Corner, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                Hint("New chats are titled \"Name · …\" and the assistant is told who is chatting, as in Vocal MOE.")
            }
        },
        confirmButton = {
            TextButton(onClick = { pick(name) }, enabled = Profile.normalize(name).isNotEmpty()) { Text("Switch") }
        },
        dismissButton = {
            Row {
                if (chat.profile.isNotEmpty()) TextButton(onClick = { pick("") }) { Text("No one") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
