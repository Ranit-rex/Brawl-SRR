package com.brawlssr.builder

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.util.zip.ZipInputStream

private fun statusColor(status: String, conclusion: String?): Color = when {
    conclusion == "success" -> Accent
    conclusion == "failure" || conclusion == "timed_out" || conclusion == "startup_failure" -> Danger
    conclusion == "cancelled" || conclusion == "skipped" || conclusion == "neutral" -> Muted
    status == "in_progress" -> Warn
    status == "queued" || status == "waiting" || status == "pending" || status == "requested" -> Warn
    else -> Muted
}

private fun statusLabel(status: String, conclusion: String?): String = when {
    conclusion != null -> conclusion.replace('_', ' ')
    else -> status.replace('_', ' ')
}

/** Downloads an artifact into the cache and extracts APKs for preview. AABs and other files are saved straight to Downloads. */
private suspend fun artifactForPreview(context: android.content.Context, client: GitHubClient, repo: String, artifact: GhArtifact): Pair<List<File>, List<DownloadedApk>> =
    withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, "artifact-${artifact.id}.zip")
        val dir = File(context.cacheDir, "preview").apply { mkdirs() }
        val apks = mutableListOf<File>()
        val saved = mutableListOf<DownloadedApk>()
        try {
            client.downloadArtifact(repo, artifact.id, tmp)
            ZipInputStream(tmp.inputStream().buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val ext = entry.name.substringAfterLast('.', "").lowercase()
                    val name = entry.name.substringAfterLast('/')
                    if (!entry.isDirectory && ext == "apk") {
                        val out = File(dir, "${artifact.id}-$name")
                        out.outputStream().use { zip.copyTo(it) }
                        apks += out
                    } else if (!entry.isDirectory && ext == "aab") {
                        val uri = saveToDownloads(context, name, "application/octet-stream") { o -> zip.copyTo(o) }
                        saved += DownloadedApk(uri, name, installable = false)
                    }
                    zip.closeEntry()
                }
            }
            if (apks.isEmpty() && saved.isEmpty()) {
                val name = "${artifact.name}.zip"
                val uri = saveToDownloads(context, name, "application/zip") { o -> tmp.inputStream().use { it.copyTo(o) } }
                saved += DownloadedApk(uri, name, installable = false)
            }
            apks.toList() to saved.toList()
        } finally { tmp.delete() }
    }

@Composable
internal fun ActionsPane(client: GitHubClient, repo: String, branch: String, defaultBranch: String, onInstall: (Uri) -> Unit, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var workflows by remember { mutableStateOf<List<GhWorkflow>>(emptyList()) }
    var runs by remember { mutableStateOf<List<GhRun>>(emptyList()) }
    var runFilter by remember { mutableStateOf("All") }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var openRun by remember { mutableStateOf<Long?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var dispatching by remember { mutableStateOf<Long?>(null) }
    var latestBusy by remember { mutableStateOf<Long?>(null) }
    var cloudInstalling by remember { mutableStateOf(false) }
    var autoBuildBusy by remember { mutableStateOf(false) }
    var deviceTestBusy by remember { mutableStateOf(false) }
    var previewQueue by remember { mutableStateOf<List<File>>(emptyList()) }
    val context = LocalContext.current

    suspend fun openArtifact(art: GhArtifact) {
        val (apks, saved) = artifactForPreview(context, client, repo, art)
        if (saved.isNotEmpty()) onMessage("Saved ${saved.joinToString { it.displayName }} to Downloads/Brawl SSR")
        if (apks.isNotEmpty()) previewQueue = apks
    }

    fun closePreview() {
        previewQueue.forEach { it.delete() }
        previewQueue = emptyList()
    }

    previewQueue.firstOrNull()?.let { f ->
        ApkInspectorDialog(
            file = f,
            onSave = { file ->
                scope.launch {
                    try {
                        val uri = withContext(Dispatchers.IO) { saveToDownloads(context, file.name.substringAfter('-'), "application/vnd.android.package-archive") { o -> file.inputStream().use { it.copyTo(o) } } }
                        onMessage("Saved ${file.name.substringAfter('-')} to Downloads/Brawl SSR")
                        uri.hashCode()
                    } catch (e: Exception) { onMessage(e.message ?: "Could not save.") }
                }
            },
            onInstall = { file ->
                scope.launch {
                    try {
                        val uri = withContext(Dispatchers.IO) { saveToDownloads(context, file.name.substringAfter('-'), "application/vnd.android.package-archive") { o -> file.inputStream().use { it.copyTo(o) } } }
                        closePreview()
                        onInstall(uri)
                    } catch (e: Exception) { onMessage(e.message ?: "Could not prepare the install.") }
                }
            },
            onClose = { closePreview() }
        )
    }

    LaunchedEffect(repo, branch, reload) {
        loading = true
        error = null
        try {
            workflows = client.listWorkflows(repo)
            runs = client.listRuns(repo, null, 50)
        } catch (e: Exception) { error = e.message } finally { loading = false }
    }

    // Live refresh while anything is running.
    LaunchedEffect(repo) {
        while (isActive) {
            delay(8_000)
            if (runs.any { it.active }) {
                try { runs = client.listRuns(repo, null, 50) } catch (_: Exception) { }
            }
        }
    }

    val cloudWorkflow = workflows.firstOrNull { it.path.endsWith("brawl-ssr-cloud-build.yml") }
    val autoBuildWorkflow = workflows.firstOrNull { it.path.endsWith("brawl-ssr-auto-build.yml") }
    val deviceTestWorkflow = workflows.firstOrNull { it.path.endsWith("brawl-ssr-device-test.yml") }
    val exactCommitSelected = branch.matches(Regex("[0-9a-fA-F]{40}"))

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RowCard {
            Text("CLOUD BUILDS", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Text("Build this repository on GitHub Actions and download the APK/AAB here. One-time setup adds a workflow to the default branch ($defaultBranch).", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
            if (cloudWorkflow == null) {
                OutlinedButton(
                    enabled = !cloudInstalling && !loading,
                    onClick = {
                        scope.launch {
                            cloudInstalling = true
                            try {
                                val created = client.installCloudBuildWorkflow(repo, defaultBranch)
                                onMessage(if (created) "Cloud Build workflow installed on $defaultBranch. Refreshing workflows…" else "Cloud Build workflow already exists.")
                                delay(1_000)
                                reload++
                            } catch (e: Exception) {
                                onMessage(e.message ?: "Could not install Cloud Build workflow.")
                            } finally { cloudInstalling = false }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(if (cloudInstalling) "Installing…" else "＋ Set up Cloud Builds", color = Accent, fontWeight = FontWeight.SemiBold) }
            } else {
                Text("Workflow ready · ${cloudWorkflow.path}", color = Accent, fontSize = 10.sp)
                if (exactCommitSelected) {
                    Text("Select a branch (not an exact commit) to start a cloud build.", color = Warn, fontSize = 11.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("debug-apk" to "Debug APK", "release-apk" to "Release APK", "release-aab" to "Release AAB").forEach { (target, label) ->
                        OutlinedButton(
                            enabled = dispatching == null && !exactCommitSelected,
                            onClick = {
                                scope.launch {
                                    dispatching = cloudWorkflow.id
                                    try {
                                        client.dispatchWorkflow(repo, cloudWorkflow.id, branch, mapOf("build_target" to target))
                                        onMessage("$label cloud build started on $branch.")
                                        delay(2_000)
                                        reload++
                                    } catch (e: Exception) {
                                        onMessage(e.message ?: "Could not start cloud build.")
                                    } finally { dispatching = null }
                                }
                            },
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text(if (dispatching == cloudWorkflow.id) "Starting…" else label, color = Accent, fontSize = 10.sp, maxLines = 1) }
                    }
                }
            }
        }

        RowCard {
            Text("CLOUD DEVICE TESTING", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Text(
                "Run this Android app on a real Android Emulator hosted by GitHub Actions. The smoke test builds, installs and launches the app, then saves a screenshot and device logs as downloadable evidence. This is an emulator install/launch test, not a full manual UI or physical-device test.",
                color = Muted, fontSize = 11.sp, lineHeight = 16.sp
            )
            if (deviceTestWorkflow == null) {
                OutlinedButton(
                    enabled = !deviceTestBusy && !loading,
                    onClick = {
                        scope.launch {
                            deviceTestBusy = true
                            try {
                                val created = client.installDeviceTestWorkflow(repo, defaultBranch)
                                onMessage(if (created) "Cloud Device Test workflow installed on $defaultBranch." else "Cloud Device Test workflow already exists.")
                                delay(1_000)
                                reload++
                            } catch (e: Exception) {
                                onMessage(e.message ?: "Could not install Device Test workflow.")
                            } finally { deviceTestBusy = false }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(if (deviceTestBusy) "Setting up…" else "＋ Set up Cloud Emulator Testing", color = Accent, fontWeight = FontWeight.SemiBold) }
            } else {
                Text("Emulator workflow ready · API 35 / 33 / 30", color = Accent, fontSize = 10.sp)
                if (exactCommitSelected) {
                    Text("Select a branch before starting an emulator test.", color = Warn, fontSize = 11.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("35", "33", "30").forEach { apiLevel ->
                        OutlinedButton(
                            enabled = !deviceTestBusy && !exactCommitSelected && deviceTestWorkflow.state == "active",
                            onClick = {
                                scope.launch {
                                    deviceTestBusy = true
                                    try {
                                        client.dispatchWorkflow(repo, deviceTestWorkflow.id, branch, mapOf("api_level" to apiLevel))
                                        onMessage("Android Emulator smoke test started · API $apiLevel · $branch")
                                        delay(2_000)
                                        reload++
                                    } catch (e: Exception) {
                                        onMessage(e.message ?: "Could not start emulator test.")
                                    } finally { deviceTestBusy = false }
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(9.dp)
                        ) { Text(if (deviceTestBusy) "Starting…" else "Android $apiLevel", color = Accent, fontSize = 10.sp) }
                    }
                }
            }
        }

        RowCard {
            Text("AUTOMATIC PUSH BUILDS", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Text(
                "Automatically build a Debug APK when code or Android project files are pushed to a branch containing this workflow. Documentation-only changes are ignored. This is a separate workflow and does not change your existing Cloud Build workflow.",
                color = Muted, fontSize = 11.sp, lineHeight = 16.sp
            )
            if (autoBuildWorkflow == null) {
                OutlinedButton(
                    enabled = !autoBuildBusy && !loading,
                    onClick = {
                        scope.launch {
                            autoBuildBusy = true
                            try {
                                val created = client.installAutoBuildWorkflow(repo, defaultBranch)
                                onMessage(if (created) "Automatic push builds enabled. Refreshing workflows…" else "Automatic build workflow already exists.")
                                delay(1_000)
                                reload++
                            } catch (e: Exception) {
                                onMessage(e.message ?: "Could not enable automatic builds.")
                            } finally { autoBuildBusy = false }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(if (autoBuildBusy) "Enabling…" else "＋ Enable Automatic Builds", color = Accent, fontWeight = FontWeight.SemiBold) }
            } else {
                Text("Automatic builds enabled · ${autoBuildWorkflow.path}", color = Accent, fontSize = 10.sp)
                OutlinedButton(
                    enabled = !autoBuildBusy,
                    onClick = {
                        scope.launch {
                            autoBuildBusy = true
                            try {
                                client.disableAutoBuildWorkflow(repo, defaultBranch)
                                onMessage("Automatic push builds disabled. Refreshing workflows…")
                                delay(1_000)
                                reload++
                            } catch (e: Exception) {
                                onMessage(e.message ?: "Could not disable automatic builds.")
                            } finally { autoBuildBusy = false }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(if (autoBuildBusy) "Disabling…" else "Disable Automatic Builds", color = Danger, fontWeight = FontWeight.SemiBold) }
            }
        }

        Text("WORKFLOWS", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
        if (loading && workflows.isEmpty()) Text("Loading…", color = Muted, fontSize = 12.sp)
        error?.let { Text(it, color = Danger, fontSize = 12.sp) }
        if (!loading && workflows.isEmpty() && error == null) Text("No workflows in this repository yet. Add a .yml under .github/workflows (use the Files tab).", color = Muted, fontSize = 12.sp)
        workflows.forEach { wf ->
            RowCard {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(wf.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(wf.path, color = Muted, fontSize = 10.sp)
                    }
                    OutlinedButton(
                        enabled = latestBusy == null,
                        onClick = {
                            scope.launch {
                                latestBusy = wf.id
                                try {
                                    val run = client.latestSuccessfulRun(repo, wf.id, branch)
                                    if (run == null) onMessage("No successful run of ${wf.name} on $branch yet.")
                                    else {
                                        val art = client.listArtifacts(repo, run.id).firstOrNull { !it.expired }
                                        if (art == null) onMessage("The latest successful run has no downloadable artifact.") else openArtifact(art)
                                    }
                                } catch (e: Exception) { onMessage(e.message ?: "Download failed.") } finally { latestBusy = null }
                            }
                        },
                        shape = RoundedCornerShape(10.dp)
                    ) { Text(if (latestBusy == wf.id) "…" else "⬇ Latest", color = Accent, fontSize = 12.sp) }
                    Button(
                        enabled = dispatching == null && wf.state == "active",
                        onClick = {
                            scope.launch {
                                dispatching = wf.id
                                try {
                                    client.dispatchWorkflow(repo, wf.id, branch)
                                    onMessage("${wf.name} started on $branch.")
                                    delay(3_000)
                                    reload++
                                } catch (e: Exception) { onMessage(e.message ?: "Could not start the workflow.") } finally { dispatching = null }
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                    ) { Text(if (dispatching == wf.id) "Starting…" else "▶ Run", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                }
            }
        }

        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("BUILD HISTORY · LAST 50", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { reload++ }) { Text("Refresh", color = Muted, fontSize = 11.sp) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("All", "Running", "Failed", "Success").forEach { filter ->
                val selected = runFilter == filter
                OutlinedButton(
                    onClick = { runFilter = filter },
                    shape = RoundedCornerShape(18.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (selected) Accent.copy(alpha = 0.16f) else Color.Transparent,
                        contentColor = if (selected) Accent else Muted
                    )
                ) { Text(filter, fontSize = 10.sp, maxLines = 1) }
            }
        }
        val visibleRuns = runs.filter { run ->
            when (runFilter) {
                "Running" -> run.active
                "Failed" -> run.conclusion == "failure" || run.conclusion == "timed_out" || run.conclusion == "startup_failure"
                "Success" -> run.conclusion == "success"
                else -> true
            }
        }
        if (visibleRuns.isEmpty()) {
            Text(if (runs.isEmpty()) "No build runs found." else "No runs match '$runFilter'.", color = Muted, fontSize = 11.sp)
        }
        visibleRuns.forEach { run ->
            val color = statusColor(run.status, run.conclusion)
            RowCard {
                Column(Modifier.fillMaxWidth().clickable { openRun = if (openRun == run.id) null else run.id }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(run.title.ifBlank { "Run #${run.number}" }, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, modifier = Modifier.weight(1f))
                    Pill(statusLabel(run.status, run.conclusion), color, pulse = run.active)
                }
                Text("#${run.number} · ⎇ ${run.branch} · ${run.event} · ${run.sha.take(7)} · ${relativeTime(run.createdAt)}", color = Muted, fontSize = 10.sp)
                }
                if (openRun == run.id) RunDetail(client, repo, run, ::openArtifact, onMessage) { reload++ }
            }
        }
    }
}

@Composable
private fun RunDetail(client: GitHubClient, repo: String, run: GhRun, openArtifact: suspend (GhArtifact) -> Unit, onMessage: (String) -> Unit, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var jobs by remember { mutableStateOf<List<GhJob>>(emptyList()) }
    var artifacts by remember { mutableStateOf<List<GhArtifact>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var log by remember { mutableStateOf<String?>(null) }
    var logTitle by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(run.id, run.status, tick) {
        try {
            jobs = client.listJobs(repo, run.id)
            artifacts = if (run.status == "completed") client.listArtifacts(repo, run.id) else emptyList()
        } catch (e: Exception) { onMessage(e.message ?: "Could not load run details.") }
    }
    LaunchedEffect(run.id, run.status) {
        while (isActive && run.active) {
            delay(8_000)
            tick++
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        jobs.forEach { job ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(job.name, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Pill(statusLabel(job.status, job.conclusion), statusColor(job.status, job.conclusion))
                    TextButton(onClick = {
                        scope.launch {
                            try {
                                logTitle = job.name
                                log = "Loading log…"
                                log = client.jobLogTail(repo, job.id).ifBlank { "No log output yet." }
                            } catch (e: Exception) { log = e.message ?: "Could not load the log." }
                        }
                    }) { Text("Log", color = Accent, fontSize = 11.sp) }
                }
                job.steps.forEach { step ->
                    val mark = when {
                        step.conclusion == "success" -> "✓"
                        step.conclusion == "failure" -> "✗"
                        step.conclusion == "skipped" -> "–"
                        step.status == "in_progress" -> "…"
                        else -> "·"
                    }
                    Text("  $mark  ${step.name}", color = if (step.conclusion == "failure") Danger else Muted, fontSize = 11.sp)
                }
            }
        }

        if (run.status == "completed") {
            if (artifacts.isEmpty()) Text("No artifacts on this run.", color = Muted, fontSize = 11.sp)
            artifacts.forEach { art ->
                OutlinedButton(
                    enabled = !busy && !art.expired,
                    onClick = {
                        scope.launch {
                            busy = true
                            try {
                                openArtifact(art)
                            } catch (e: Exception) { onMessage(e.message ?: "Download failed.") } finally { busy = false }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        (if (art.expired) "Expired · " else "⬇  ") + art.name + "  (${maxOf(1L, art.sizeBytes / 1024)} KB)" + if (!art.expired) "  → preview & install" else "",
                        color = if (art.expired) Muted else Accent, fontSize = 11.sp
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (run.active) OutlinedButton(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    try { client.cancelRun(repo, run.id); onMessage("Cancel requested."); onChanged() } catch (e: Exception) { onMessage(e.message ?: "Cancel failed.") } finally { busy = false }
                }
            }, shape = RoundedCornerShape(10.dp)) { Text("Cancel run", color = Danger, fontSize = 11.sp) }
            if (run.status == "completed") OutlinedButton(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    try { client.rerun(repo, run.id); onMessage("Re-run started."); onChanged() } catch (e: Exception) { onMessage(e.message ?: "Re-run failed.") } finally { busy = false }
                }
            }, shape = RoundedCornerShape(10.dp)) { Text("Re-run", color = Color.White, fontSize = 11.sp) }
        }
    }

    log?.let { text ->
        AlertDialog(
            onDismissRequest = { log = null },
            containerColor = Panel,
            title = { Text("Log · $logTitle", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) },
            text = { Text(text, color = Color(0xFFD7D9DE), fontSize = 10.sp, lineHeight = 14.sp, modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { log = null }) { Text("Close", color = Accent) } }
        )
    }
}
