package com.brawlssr.builder

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.io.File

/** "Projects" tab: editable workspace projects with a file browser, text editor, manifest shortcut and version bump. */
@Composable
internal fun ProjectsTab(
    client: BuildClient,
    activeProject: File?,
    onImportCurrent: suspend () -> String,
    onUseForBuild: (File?) -> Unit,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var projects by remember { mutableStateOf(client.listProjects()) }
    var openRoot by remember { mutableStateOf<File?>(null) }
    var dir by remember { mutableStateOf<File?>(null) }
    var editing by remember { mutableStateOf<File?>(null) }
    var editorText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var syncDialog by remember { mutableStateOf(false) }
    var syncRepo by remember { mutableStateOf("") }
    var syncBranch by remember { mutableStateOf("main") }
    var syncMessage by remember { mutableStateOf("Sync local changes via Brawl SSR") }
    var syncing by remember { mutableStateOf(false) }
    var pullDialog by remember { mutableStateOf(false) }
    var pulling by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var iconBackground by remember { mutableStateOf(IconBackground.AUTO) }
    val imagePicker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        val target = openRoot
        if (uri != null && target != null) scope.launch {
            try {
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) sample *= 2
                    val bitmap = context.contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                    } ?: error("Could not read the selected image.")
                    IconGenerator.generate(bitmap, target, iconBackground)
                }
                onMessage(result)
            } catch (e: Exception) { onMessage(e.message ?: "Icon generation failed.") }
        }
    }

    fun refresh() { projects = client.listProjects() }

    fun openFile(file: File) {
        try {
            editorText = client.readTextFile(file)
            editing = file
        } catch (e: Exception) { onMessage(e.message ?: "Could not open the file.") }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Projects", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
            Text("Edit project files on this phone, then build them in place from the Build tab.", color = Muted, fontSize = 12.sp)
        }

        val root = openRoot
        if (root == null) {
            SectionCard("IMPORT", "Turns the project currently selected on the Build tab (ZIP or downloaded GitHub repository) into an editable project.") {
                Button(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            try { onMessage(onImportCurrent()); refresh() } catch (e: Exception) { onMessage(e.message ?: "Import failed.") } finally { busy = false }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                ) { Text(if (busy) "Importing…" else "Import as editable project", fontWeight = FontWeight.Bold) }
            }
            if (projects.isEmpty()) {
                SectionCard("NO PROJECTS", "Imported projects appear here.") {}
            }
            projects.forEach { p ->
                Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(17.dp)).padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(p.name + if (activeProject?.absolutePath == p.absolutePath) "   ● selected for build" else "", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { openRoot = p; dir = p }, shape = RoundedCornerShape(10.dp)) { Text("Open", color = Color.White, fontSize = 11.sp) }
                        OutlinedButton(onClick = { onUseForBuild(p) }, shape = RoundedCornerShape(10.dp)) { Text("Use for build", color = Accent, fontSize = 11.sp) }
                        TextButton(onClick = {
                            if (activeProject?.absolutePath == p.absolutePath) onUseForBuild(null)
                            client.deleteProject(p)
                            refresh()
                        }) { Text("Delete", color = Color(0xFFFF8585), fontSize = 11.sp) }
                    }
                }
            }
        } else {
            val current = dir ?: root
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { openRoot = null; dir = null }, shape = RoundedCornerShape(10.dp)) { Text("Close", color = Color.White, fontSize = 11.sp) }
                OutlinedButton(onClick = { syncDialog = true }, shape = RoundedCornerShape(10.dp)) { Text("Push changes", color = Accent, fontSize = 11.sp) }
                OutlinedButton(onClick = { pullDialog = true }, shape = RoundedCornerShape(10.dp)) { Text("Pull new files", color = Accent, fontSize = 11.sp) }
                OutlinedButton(
                    onClick = {
                        val manifest = safeFind(root, "AndroidManifest.xml") { it.path.contains("src/main") } ?: safeFind(root, "AndroidManifest.xml") { true }
                        if (manifest != null) openFile(manifest) else onMessage("No AndroidManifest.xml found.")
                    },
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Manifest", color = Accent, fontSize = 11.sp) }
                OutlinedButton(
                    onClick = { scope.launch { try { onMessage("Version bumped: " + client.bumpVersion(root)) } catch (e: Exception) { onMessage(e.message ?: "Could not bump version.") } } },
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Bump version", color = Accent, fontSize = 11.sp) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { imagePicker.launch("image/*") }, shape = RoundedCornerShape(10.dp)) { Text("Icon & splash from image", color = Accent, fontSize = 11.sp) }
                OutlinedButton(onClick = { iconBackground = IconBackground.values()[(iconBackground.ordinal + 1) % IconBackground.values().size] }, shape = RoundedCornerShape(10.dp)) {
                    Text("Bg: ${iconBackground.label}", color = Color.White, fontSize = 11.sp)
                }
            }
            Text(current.absolutePath.removePrefix(root.parentFile?.absolutePath.orEmpty()), color = Muted, fontSize = 11.sp)
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (current.absolutePath != root.absolutePath) {
                    FileRow("⬆  ..", "Parent folder") { dir = current.parentFile }
                }
                val entries = current.listFiles().orEmpty()
                    .filter { it.name != ".git" }
                    .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
                    .take(300)
                entries.forEach { f ->
                    if (f.isDirectory) FileRow("📁  ${f.name}", "Folder") { dir = f }
                    else FileRow("📄  ${f.name}", "${f.length() / 1024} KB") { openFile(f) }
                }
                if (entries.isEmpty()) Text("Empty folder", color = Muted, fontSize = 12.sp)
            }
        }
    }



    if (pullDialog && openRoot != null) {
        val pullTarget = openRoot!!
        AlertDialog(
            onDismissRequest = { if (!pulling) pullDialog = false },
            containerColor = Panel,
            title = { Text("Pull new files from GitHub", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Only files missing locally are downloaded. Existing local files are never overwritten; differing files are reported as conflicts and preserved.", color = Muted, fontSize = 11.sp)
                    OutlinedTextField(value = syncRepo, onValueChange = { syncRepo = it }, label = { Text("Repository (owner/name)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = syncBranch, onValueChange = { syncBranch = it }, label = { Text("Source branch") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = !pulling && syncRepo.contains("/") && syncBranch.isNotBlank(), onClick = {
                    scope.launch {
                        pulling = true
                        try {
                            val token = SecureStore(context).get("github_token").orEmpty()
                            if (token.isBlank()) error("Connect GitHub first from the GitHub tab.")
                            val result = GitHubClient(token).pullMissingFiles(syncRepo.trim(), syncBranch.trim(), pullTarget)
                            refresh()
                            onMessage(result)
                            pullDialog = false
                        } catch (e: Exception) { onMessage(e.message ?: "Could not pull files.") }
                        finally { pulling = false }
                    }
                }) { Text(if (pulling) "Pulling…" else "Pull new files", color = Accent) }
            },
            dismissButton = { TextButton(enabled = !pulling, onClick = { pullDialog = false }) { Text("Cancel", color = Muted) } }
        )
    }

    if (syncDialog && openRoot != null) {
        val pushTarget = openRoot!!
        AlertDialog(
            onDismissRequest = { if (!syncing) syncDialog = false },
            containerColor = Panel,
            title = { Text("Push local changes", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Compare local text files with the selected GitHub branch and commit added/modified files together. Binary/large files and deletions are skipped.", color = Muted, fontSize = 11.sp)
                    OutlinedTextField(value = syncRepo, onValueChange = { syncRepo = it }, label = { Text("Repository (owner/name)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = syncBranch, onValueChange = { syncBranch = it }, label = { Text("Target branch") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = syncMessage, onValueChange = { syncMessage = it }, label = { Text("Commit message") }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = !syncing && syncRepo.contains("/") && syncBranch.isNotBlank(), onClick = {
                    scope.launch {
                        syncing = true
                        try {
                            val token = SecureStore(context).get("github_token").orEmpty()
                            if (token.isBlank()) error("Connect GitHub first from the GitHub tab.")
                            val result = GitHubClient(token).syncLocalProject(syncRepo.trim(), syncBranch.trim(), pushTarget, syncMessage)
                            onMessage(result)
                            syncDialog = false
                        } catch (e: Exception) { onMessage(e.message ?: "Could not push local changes.") }
                        finally { syncing = false }
                    }
                }) { Text(if (syncing) "Pushing…" else "Push changes", color = Accent) }
            },
            dismissButton = { TextButton(enabled = !syncing, onClick = { syncDialog = false }) { Text("Cancel", color = Muted) } }
        )
    }

    editing?.let { file ->
        AlertDialog(
            onDismissRequest = { editing = null },
            containerColor = Panel,
            title = { Text(file.name, color = Color.White, fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = editorText,
                    onValueChange = { editorText = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp, max = 420.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color.White),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Accent, unfocusedBorderColor = Muted)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    try {
                        file.writeText(editorText)
                        onMessage("Saved ${file.name}")
                        editing = null
                    } catch (e: Exception) { onMessage(e.message ?: "Could not save.") }
                }) { Text("Save", color = Accent) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel", color = Muted) } }
        )
    }
}

private fun safeFind(root: File, name: String, accept: (File) -> Boolean): File? {
    val pending = java.util.ArrayDeque<Pair<File, Int>>()
    pending.add(root to 0)
    while (pending.isNotEmpty()) {
        val (current, depth) = pending.removeFirst()
        val children = current.listFiles() ?: continue
        for (child in children) {
            if (child.isFile && child.name == name && accept(child)) return child
            if (child.isDirectory && depth < 6 && child.name != "build" && child.name != ".git") pending.add(child to depth + 1)
        }
    }
    return null
}

@Composable
private fun FileRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(title, color = Color.White, fontSize = 12.sp)
        Text(subtitle, color = Muted, fontSize = 10.sp)
    }
}
