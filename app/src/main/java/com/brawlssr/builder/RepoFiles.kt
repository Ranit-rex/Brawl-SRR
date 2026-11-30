package com.brawlssr.builder

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.viewinterop.AndroidView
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
    var fileFilter by remember(repo, branch, path) { mutableStateOf("") }
    var sortMode by remember { mutableStateOf("Name") }
    var editor by remember { mutableStateOf<EditorState?>(null) }
    var openEditors by remember(repo, branch) { mutableStateOf<List<EditorState>>(emptyList()) }
    var commitMessage by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var previewOf by remember { mutableStateOf<Pair<String, String>?>(null) }
    val context = LocalContext.current

    fun editorKey(state: EditorState): String = if (state.sha == null) state.pathInput else state.path

    fun activateEditor(state: EditorState) {
        val key = editorKey(state)
        openEditors = openEditors.filterNot { editorKey(it) == key } + state
        editor = state
    }

    fun closeEditor(state: EditorState) {
        val key = editorKey(state)
        openEditors = openEditors.filterNot { editorKey(it) == key }
        if (editor === state) editor = openEditors.lastOrNull()
    }

    fun openFile(filePath: String, name: String) {
        val alreadyOpen = openEditors.firstOrNull { it.sha != null && it.path == filePath }
        if (alreadyOpen != null) {
            editor = alreadyOpen
            return
        }
        scope.launch {
            try {
                val file = client.readFile(repo, filePath, branch)
                commitMessage = "Update $name via Brawl SSR"
                activateEditor(EditorState(
                    path = file.path, sha = file.sha,
                    binaryNote = if (file.text == null) "This file is binary or larger than 1 MB, so it cannot be edited here." else null,
                    initial = file.text.orEmpty()
                ))
            } catch (ex: Exception) { onMessage(ex.message ?: "Could not open the file.") }
        }
    }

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
                activateEditor(EditorState(path = if (path.isBlank()) "" else "$path/", sha = null, binaryNote = null, initial = ""))
            }, shape = RoundedCornerShape(10.dp)) { Text("＋ New file", color = Accent, fontSize = 11.sp) }
            OutlinedButton(onClick = { reload++ }, shape = RoundedCornerShape(10.dp)) { Text("Reload", color = Color.White, fontSize = 11.sp) }
        }
        if (openEditors.isNotEmpty()) {
            Text("OPEN FILES", color = Accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                openEditors.forEach { tab ->
                    val selected = editor === tab
                    RowCard(onClick = { editor = tab }) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                (if (selected) "● " else "") + editorKey(tab).substringAfterLast('/').ifBlank { "New file" },
                                color = if (selected) Accent else Color.White,
                                fontSize = 10.sp
                            )
                            TextButton(onClick = { closeEditor(tab) }) { Text("×", color = Muted, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
        OutlinedTextField(
            value = fileFilter,
            onValueChange = { fileFilter = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Search this folder") },
            placeholder = { Text("Filter files and folders by name") },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                focusedBorderColor = Accent, unfocusedBorderColor = Line,
                focusedLabelColor = Accent, unfocusedLabelColor = Muted
            )
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Name", "Type", "Size").forEach { mode ->
                TextButton(onClick = { sortMode = mode }) {
                    Text(if (sortMode == mode) "✓ $mode" else mode, color = if (sortMode == mode) Accent else Muted, fontSize = 10.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            Text("${entries.count { fileFilter.isBlank() || it.name.contains(fileFilter, ignoreCase = true) }} items", color = Muted, fontSize = 10.sp)
        }
        if (loading) Text("Loading…", color = Muted, fontSize = 12.sp)
        error?.let { Text(it, color = Danger, fontSize = 12.sp) }
        if (path.isNotEmpty()) {
            RowCard(onClick = { path = path.substringBeforeLast('/', "") }) { Text("⬆  ..", color = Color.White, fontSize = 13.sp) }
        }
        val pins = PinStore.list(context, PinStore.FILE).mapNotNull { k ->
            val parts = k.split("|")
            if (parts.size == 4 && parts[0] == repo && parts[1] == branch) parts[2] to (parts[3] == "d") else null
        }
        if (pins.isNotEmpty()) {
            Text("PINNED", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            pins.forEach { (pinPath, isDir) ->
                RowCard(onClick = { if (isDir) path = pinPath else openFile(pinPath, pinPath.substringAfterLast('/')) }) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text((if (isDir) "📁  " else "📄  ") + pinPath, color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        PinToggle(true) { PinStore.toggle(context, PinStore.FILE, PinStore.fileKey(repo, branch, pinPath, isDir)) }
                    }
                }
            }
        }
        val visibleEntries = entries
            .filter { fileFilter.isBlank() || it.name.contains(fileFilter.trim(), ignoreCase = true) }
            .sortedWith(
                when (sortMode) {
                    "Type" -> compareBy<GhEntry> { !it.isDir }.thenBy { if (it.isDir) "" else it.name.substringAfterLast('.', "").lowercase() }.thenBy { it.name.lowercase() }
                    "Size" -> compareBy<GhEntry> { !it.isDir }.thenByDescending { it.size }.thenBy { it.name.lowercase() }
                    else -> compareBy<GhEntry> { !it.isDir }.thenBy { it.name.lowercase() }
                }
            )
            .sortedByDescending { PinStore.has(context, PinStore.FILE, PinStore.fileKey(repo, branch, it.path, it.isDir)) }
        visibleEntries.forEach { e ->
            RowCard(onClick = { if (e.isDir) path = e.path else openFile(e.path, e.name) }) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((if (e.isDir) "📁  " else "📄  ") + e.name, color = Color.White, fontSize = 13.sp)
                        if (!e.isDir) Text("${maxOf(1L, e.size / 1024)} KB", color = Muted, fontSize = 10.sp)
                    }
                    val key = PinStore.fileKey(repo, branch, e.path, e.isDir)
                    PinToggle(PinStore.has(context, PinStore.FILE, key)) { PinStore.toggle(context, PinStore.FILE, key) }
                }
            }
        }
        if (!loading && entries.isEmpty() && error == null) Text("Empty folder", color = Muted, fontSize = 12.sp)
        else if (!loading && visibleEntries.isEmpty() && error == null) Text("No files match \"$fileFilter\".", color = Muted, fontSize = 12.sp)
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
                        val lineCount = state.text.count { it == '\n' } + 1
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Column(
                                Modifier.width(30.dp).heightIn(min = 200.dp, max = 340.dp)
                                    .verticalScroll(rememberScrollState()),
                                horizontalAlignment = androidx.compose.ui.Alignment.End
                            ) {
                                Text(
                                    (1..lineCount).joinToString("\n") { it.toString() },
                                    modifier = Modifier.padding(top = 14.dp),
                                    color = Muted,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp
                                )
                            }
                            OutlinedTextField(
                                value = state.text,
                                onValueChange = { state.text = it },
                                modifier = Modifier.weight(1f).heightIn(min = 200.dp, max = 340.dp),
                                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp, color = Color.White),
                                visualTransformation = CodeEditorStyle(),
                                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Accent, unfocusedBorderColor = Line, cursorColor = Accent)
                            )
                        }
                    }
                    GhField("Commit message", commitMessage, { commitMessage = it })
                    Text("Commits directly to $branch.", color = Muted, fontSize = 10.sp)
                }
            },
            confirmButton = {
                if (state.binaryNote == null) {
                    TextButton(enabled = !saving, onClick = {
                        val target = (if (isNew) state.pathInput else state.path).trim()
                        if (target.isBlank() || target.endsWith("/") || target.startsWith("/") ||
                            target.split("/").any { it.isBlank() || it == "." || it == ".." } ||
                            target.contains("\\")) {
                            onMessage("Enter a safe relative file path. '..', '.', empty segments and absolute paths are not allowed.")
                            return@TextButton
                        }
                        scope.launch {
                            saving = true
                            try {
                                client.commitFile(repo, target, branch, commitMessage.ifBlank { "Update $target" }, state.text, state.sha)
                                onMessage("Committed $target to $branch")
                                closeEditor(state)
                                reload++
                            } catch (ex: Exception) { onMessage(ex.message ?: "Commit failed.") } finally { saving = false }
                        }
                    }) { Text(if (saving) "Committing…" else "Commit", color = Accent) }
                }
            },
            dismissButton = {
                Row {
                    if (state.binaryNote == null && UiParsers.analyze(state.path.ifBlank { state.pathInput }, state.text) != null) {
                        TextButton(onClick = { previewOf = state.path.ifBlank { state.pathInput } to state.text }) { Text("Preview", color = Accent) }
                    }
                    if (!isNew) TextButton(enabled = !saving, onClick = {
                        scope.launch {
                            saving = true
                            try {
                                client.deleteFile(repo, state.path, branch, "Delete ${state.path.substringAfterLast('/')} via Brawl SSR", state.sha!!)
                                onMessage("Deleted ${state.path}")
                                closeEditor(state)
                                reload++
                            } catch (ex: Exception) { onMessage(ex.message ?: "Delete failed.") } finally { saving = false }
                        }
                    }) { Text("Delete", color = Danger) }
                    TextButton(enabled = !saving, onClick = { editor = null }) { Text("Cancel", color = Muted) }
                }
            }
        )
    }

    previewOf?.let { (name, text) -> CodePreviewDialog(name, text) { previewOf = null } }
}

@Composable
private fun CodePreviewDialog(name: String, text: String, onClose: () -> Unit) {
    val ui = remember(name, text) { UiParsers.analyze(name, text) }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Panel,
        title = { Text("Preview · ${name.substringAfterLast('/')}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (ui == null) {
                    Text("No visual structure found in this file.", color = Muted, fontSize = 12.sp)
                } else {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ui.technology.forEach { Pill(it, Accent) }
                    }
                    if (ui.screens.isNotEmpty()) {
                        Text("SCREENS / COMPONENTS", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                        Text(ui.screens.take(30).joinToString("  ·  "), color = Color(0xFFC9D1D9), fontSize = 12.sp)
                    }
                    if (ui.counts.isNotEmpty()) {
                        Text("ELEMENTS", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                        Text(ui.counts.entries.joinToString("  ·  ") { "${it.key} ${it.value}" }, color = Color(0xFFC9D1D9), fontSize = 12.sp)
                    }
                    if (ui.html != null) {
                        AndroidView(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 320.dp, max = 420.dp),
                            factory = { c ->
                                android.webkit.WebView(c).apply {
                                    settings.javaScriptEnabled = false
                                    setBackgroundColor(android.graphics.Color.WHITE)
                                }
                            },
                            update = { it.loadDataWithBaseURL(null, ui.html, "text/html", "utf-8", null) }
                        )
                    } else if (ui.root != null) {
                        PhonePreview(ui.root)
                    } else {
                        Text("Structure detected, but there is no layout tree to draw for this technology.", color = Muted, fontSize = 12.sp)
                    }
                    Text("Approximate drawing from the source. Colors, data and logic are not run.", color = Muted, fontSize = 10.sp)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", color = Accent) } }
    )
}
