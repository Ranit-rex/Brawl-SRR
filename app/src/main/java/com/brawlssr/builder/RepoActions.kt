package com.brawlssr.builder

import android.net.Uri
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

/** Downloads a workflow artifact, extracts APK/AAB files into Downloads/Brawl SSR and returns them. */
private suspend fun fetchArtifact(context: android.content.Context, client: GitHubClient, repo: String, artifact: GhArtifact): List<DownloadedApk> =
    withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, "artifact-${artifact.id}.zip")
        try {
            client.downloadArtifact(repo, artifact.id, tmp)
            val saved = mutableListOf<DownloadedApk>()
            ZipInputStream(tmp.inputStream().buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val ext = entry.name.substringAfterLast('.', "").lowercase()
                    if (!entry.isDirectory && (ext == "apk" || ext == "aab")) {
                        val name = entry.name.substringAfterLast('/')
                        val mime = if (ext == "apk") "application/vnd.android.package-archive" else "application/octet-stream"
                        val uri = saveToDownloads(context, name, mime) { out -> zip.copyTo(out) }
                        saved += DownloadedApk(uri, name, installable = ext == "apk")
                    }
                    zip.closeEntry()
                }
            }
            if (saved.isEmpty()) {
                val name = "${artifact.name}.zip"
                val uri = saveToDownloads(context, name, "application/zip") { out -> tmp.inputStream().use { it.copyTo(out) } }
                saved += DownloadedApk(uri, name, installable = false)
            }
            saved
        } finally {
            tmp.delete()
        }
    }

@Composable
internal fun ActionsPane(client: GitHubClient, repo: String, branch: String, onInstall: (Uri) -> Unit, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var workflows by remember { mutableStateOf<List<GhWorkflow>>(emptyList()) }
    var runs by remember { mutableStateOf<List<GhRun>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var openRun by remember { mutableStateOf<Long?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var dispatching by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(repo, branch, reload) {
        loading = true
        error = null
        try {
            workflows = client.listWorkflows(repo)
            runs = client.listRuns(repo, null, 20)
        } catch (e: Exception) { error = e.message } finally { loading = false }
    }

    // Live refresh while anything is running.
    LaunchedEffect(repo) {
        while (isActive) {
            delay(8_000)
            if (runs.any { it.active }) {
                try { runs = client.listRuns(repo, null, 20) } catch (_: Exception) { }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
            Text("RECENT RUNS", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { reload++ }) { Text("Refresh", color = Muted, fontSize = 11.sp) }
        }
        runs.forEach { run ->
            val color = statusColor(run.status, run.conclusion)
            RowCard(onClick = { openRun = if (openRun == run.id) null else run.id }) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(run.title.ifBlank { "Run #${run.number}" }, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, modifier = Modifier.weight(1f))
                    Pill(statusLabel(run.status, run.conclusion), color, pulse = run.active)
                }
                Text("#${run.number} · ⎇ ${run.branch} · ${run.event} · ${run.sha.take(7)} · ${relativeTime(run.createdAt)}", color = Muted, fontSize = 10.sp)
                if (openRun == run.id) RunDetail(client, repo, run, onInstall, onMessage) { reload++ }
            }
        }
    }
}

@Composable
private fun RunDetail(client: GitHubClient, repo: String, run: GhRun, onInstall: (Uri) -> Unit, onMessage: (String) -> Unit, onChanged: () -> Unit) {
    val context = LocalContext.current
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
                                val files = fetchArtifact(context, client, repo, art)
                                val apk = files.firstOrNull { it.installable }
                                if (apk != null) {
                                    onMessage("Saved ${apk.displayName} to Downloads/Brawl SSR")
                                    onInstall(apk.uri)
                                } else onMessage("Saved ${files.joinToString { it.displayName }} to Downloads/Brawl SSR")
                            } catch (e: Exception) { onMessage(e.message ?: "Download failed.") } finally { busy = false }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        (if (art.expired) "Expired · " else "⬇  ") + art.name + "  (${maxOf(1L, art.sizeBytes / 1024)} KB)" + if (!art.expired) "  → download & install" else "",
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
