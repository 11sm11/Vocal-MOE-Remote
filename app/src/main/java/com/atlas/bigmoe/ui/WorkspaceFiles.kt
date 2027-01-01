package com.atlas.bigmoe.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.atlas.bigmoe.engine.Server
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class WorkspaceFile(val path: String, val size: Long)

/**
 * The open conversation's workspace files, newest first, as the web UI's Files list: each can be
 * downloaded to the phone's Downloads folder, and an HTML/SVG one opened in the phone's browser.
 */
@Composable
fun WorkspaceFilesDialog(conversationId: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<WorkspaceFile>?>(null) }
    var truncated by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var savedPath by remember { mutableStateOf<String?>(null) }
    var pendingPath by remember { mutableStateOf<String?>(null) }

    fun load() {
        loading = true
        error = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { Server.api().workspaceFiles(conversationId) } }
                .onSuccess { o ->
                    val a = o.optJSONArray("files")
                    files = (0 until (a?.length() ?: 0)).mapNotNull { i ->
                        a?.optJSONObject(i)?.let { f -> WorkspaceFile(f.optString("path"), f.optLong("size")) }
                    }.filter { it.path.isNotEmpty() }
                    truncated = o.optBoolean("truncated")
                }
                .onFailure { error = "Could not list the workspace files." + (it.message?.let { m -> " " + m } ?: "") }
            loading = false
        }
    }
    LaunchedEffect(conversationId) { load() }

    fun download(path: String) {
        scope.launch {
            runCatching {
                val bytes = withContext(Dispatchers.IO) { Server.api().workspaceDownload(conversationId, path) }
                CodeFiles.saveToDownloads(ctx, CodeFiles.baseName(path), bytes)
            }.onSuccess { savedPath = path; CodeFiles.toast(ctx, "Saved to Downloads: " + it) }
                .onFailure { CodeFiles.toast(ctx, "Couldn't download: " + (it.message ?: "unknown error")) }
        }
    }
    val askStorage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val p = pendingPath
        pendingPath = null
        if (granted && p != null) download(p) else if (!granted) CodeFiles.toast(ctx, "Storage permission is needed to save to Downloads.")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Workspace files, newest first") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                when {
                    error != null -> Text(error!!, style = MaterialTheme.typography.bodySmall, color = tokens.err)
                    files == null || loading -> Text("Loading\u2026", style = MaterialTheme.typography.bodySmall, color = tokens.muted)
                    files!!.isEmpty() -> Text("No files in this workspace yet.", style = MaterialTheme.typography.bodySmall, color = tokens.muted)
                    else -> files!!.forEach { f ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(f.path, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(formatSize(f.size), style = MaterialTheme.typography.bodySmall, color = tokens.muted, modifier = Modifier.weight(1f))
                                if (CodeFiles.isPagePath(f.path)) {
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                runCatching { CodeFiles.openWorkspacePage(ctx, conversationId, f.path) }
                                                    .onFailure { CodeFiles.toast(ctx, "Couldn't open the page: " + (it.message ?: "unknown error")) }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    ) { Text("Open", style = MaterialTheme.typography.labelMedium) }
                                }
                                TextButton(
                                    onClick = {
                                        if (CodeFiles.needsStoragePermission(ctx)) { pendingPath = f.path; askStorage.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) }
                                        else download(f.path)
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                ) { Text(if (savedPath == f.path) "Saved" else "Download", style = MaterialTheme.typography.labelMedium) }
                            }
                            HorizontalDivider(color = tokens.line)
                        }
                    }
                }
                if (truncated && files != null) {
                    Text("Only the first " + files!!.size + " files are listed.", style = MaterialTheme.typography.bodySmall, color = tokens.muted)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = { TextButton(onClick = { load() }, enabled = !loading) { Text("Refresh") } },
    )
}

private fun formatSize(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", n / 1024.0)
    else -> String.format(java.util.Locale.US, "%.1f MB", n / (1024.0 * 1024.0))
}
