package com.brawlssr.builder

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** Edit state for the file dialog: [sha] is null for a file that does not exist yet. */
private class EditorState(val path: String, val sha: String?, val binaryNote: String?, initial: String) {
    var text by mutableStateOf(initial)
    var pathInput by mutableStateOf(path)
}

@Composable
internal fun FilesPane(client: GitHubClient, repo: String, branch: String, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var path by remember(repo, branch) { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<GhEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var editor by remember { mutableStateOf<EditorState?>(null) }
    var commitMessage by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(repo, branch, path, reload) {
        loading = true
        error = null
        try { entries = client.listDirectory(repo, path, branch) } catch (e: Exception) { error = e.message; entries = emptyList() } finally { loading = false }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("root", Modifier.clickable { path = "" }, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            var acc = ""
            path.split("/").filter { it.isNotEmpty() }.forEach { part ->
                acc = if (acc.isEmpty()) part else "$acc/$part"
                val target = acc
                Text("/", color = Muted, fontSize = 12.sp)
                Text(part, Modifier.clickable { path = target }, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                commitMessage = "Add file via Brawl SSR"
                editor = EditorState(path = if (path.isBlank()) "" else "$path/", sha = null, binaryNote = null, initial = "")
            }, shape = RoundedCornerShape(10.dp)) { Text("＋ New file", color = Accent, fontSize = 11.sp) }
            OutlinedButton(onClick = { reload++ }, shape = RoundedCornerShape(10.dp)) { Text("Reload", color = Color.White, fontSize = 11.sp) }
        }
        if (loading) Text("Loading…", color = Muted, fontSize = 12.sp)
        error?.let { Text(it, color = Danger, fontSize = 12.sp) }
        if (path.isNotEmpty()) {
            RowCard(onClick = { path = path.substringBeforeLast('/', "") }) { Text("⬆  ..", color = Color.White, fontSize = 13.sp) }
        }
        entries.forEach { e ->
            RowCard(onClick = {
                if (e.isDir) path = e.path else scope.launch {
                    try {
                        val file = client.readFile(repo, e.path, branch)
                        commitMessage = "Update ${e.name} via Brawl SSR"
                        editor = EditorState(
                            path = file.path, sha = file.sha,
                            binaryNote = if (file.text == null) "This file is binary or larger than 1 MB, so it cannot be edited here." else null,
                            initial = file.text.orEmpty()
                        )
                    } catch (ex: Exception) { onMessage(ex.message ?: "Could not open the file.") }
                }
            }) {
                Text((if (e.isDir) "📁  " else "📄  ") + e.name, color = Color.White, fontSize = 13.sp)
                if (!e.isDir) Text("${maxOf(1L, e.size / 1024)} KB", color = Muted, fontSize = 10.sp)
            }
        }
        if (!loading && entries.isEmpty() && error == null) Text("Empty folder", color = Muted, fontSize = 12.sp)
    }

    editor?.let { state ->
        val isNew = state.sha == null
        AlertDialog(
            onDismissRequest = { if (!saving) editor = null },
            containerColor = Panel,
            title = { Text(if (isNew) "New file" else state.path.substringAfterLast('/'), color = Color.White, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isNew) GhField("File path (e.g. docs/notes.md)", state.pathInput, { state.pathInput = it })
                    else Text(state.path, color = Muted, fontSize = 11.sp)
                    if (state.binaryNote != null) {
                        Text(state.binaryNote, color = Warn, fontSize = 12.sp)
                    } else {
                        OutlinedTextField(
                            value = state.text,
                            onValueChange = { state.text = it },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 340.dp),
                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color.White),
                            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Accent, unfocusedBorderColor = Line, cursorColor = Accent)
                        )
                    }
                    GhField("Commit message", commitMessage, { commitMessage = it })
                    Text("Commits directly to $branch.", color = Muted, fontSize = 10.sp)
                }
            },
            confirmButton = {
                if (state.binaryNote == null) {
                    TextButton(enabled = !saving, onClick = {
                        val target = (if (isNew) state.pathInput else state.path).trim().trimStart('/')
                        if (target.isBlank() || target.endsWith("/")) { onMessage("Enter a file name."); return@TextButton }
                        scope.launch {
                            saving = true
                            try {
                                client.commitFile(repo, target, branch, commitMessage.ifBlank { "Update $target" }, state.text, state.sha)
                                onMessage("Committed $target to $branch")
                                editor = null
                                reload++
                            } catch (ex: Exception) { onMessage(ex.message ?: "Commit failed.") } finally { saving = false }
                        }
                    }) { Text(if (saving) "Committing…" else "Commit", color = Accent) }
                }
            },
            dismissButton = {
                Row {
                    if (!isNew) TextButton(enabled = !saving, onClick = {
                        scope.launch {
                            saving = true
                            try {
                                client.deleteFile(repo, state.path, branch, "Delete ${state.path.substringAfterLast('/')} via Brawl SSR", state.sha!!)
                                onMessage("Deleted ${state.path}")
                                editor = null
                                reload++
                            } catch (ex: Exception) { onMessage(ex.message ?: "Delete failed.") } finally { saving = false }
                        }
                    }) { Text("Delete", color = Danger) }
                    TextButton(enabled = !saving, onClick = { editor = null }) { Text("Cancel", color = Muted) }
                }
            }
        )
    }
}
