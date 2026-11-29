package com.brawlssr.builder

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** Issues (pulls = false) or pull requests (pulls = true) of a repository. */
@Composable
internal fun IssuesPane(
    client: GitHubClient,
    repo: String,
    defaultBranch: String,
    branch: String,
    pulls: Boolean,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var state by remember(pulls) { mutableStateOf("open") }
    var items by remember { mutableStateOf<List<GhIssue>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var openNumber by remember { mutableStateOf<Int?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf("") }
    var newBody by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(repo, pulls, state, reload) {
        loading = true
        error = null
        try { items = if (pulls) client.listPulls(repo, state) else client.listIssues(repo, state) } catch (e: Exception) { error = e.message; items = emptyList() } finally { loading = false }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("open", "closed").forEach { s ->
                OutlinedButton(onClick = { state = s }, shape = RoundedCornerShape(50)) {
                    Text(s.replaceFirstChar { it.uppercase() }, color = if (state == s) Accent else Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Button(
                onClick = { newTitle = ""; newBody = ""; creating = true },
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
            ) { Text(if (pulls) "＋ New PR" else "＋ New issue", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
        }
        if (loading) Text("Loading…", color = Muted, fontSize = 12.sp)
        error?.let { Text(it, color = Danger, fontSize = 12.sp) }
        if (!loading && items.isEmpty() && error == null) Text(if (pulls) "No $state pull requests." else "No $state issues.", color = Muted, fontSize = 12.sp)
        items.forEach { item ->
            val color = when {
                item.merged -> Color(0xFFA371F7)
                item.state == "open" -> Accent
                else -> Danger
            }
            RowCard(onClick = { openNumber = if (openNumber == item.number) null else item.number }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, modifier = Modifier.weight(1f))
                    Pill(if (item.merged) "merged" else item.state, color)
                }
                Text(
                    "#${item.number} · ${item.author} · ${relativeTime(item.createdAt)}" +
                        (if (item.isPull) " · ${item.head} → ${item.base}" else "") +
                        (if (item.comments > 0) " · 💬 ${item.comments}" else ""),
                    color = Muted, fontSize = 10.sp
                )
                if (item.labels.isNotEmpty()) Text(item.labels.joinToString("  ") { "#$it" }, color = Accent, fontSize = 10.sp)
                if (openNumber == item.number) ItemDetail(client, repo, item, onMessage) { openNumber = null; reload++ }
            }
        }
    }

    if (creating) {
        AlertDialog(
            onDismissRequest = { if (!busy) creating = false },
            containerColor = Panel,
            title = { Text(if (pulls) "New pull request" else "New issue", color = Color.White, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (pulls) Text("$branch → $defaultBranch", color = Accent, fontSize = 12.sp)
                    GhField("Title", newTitle, { newTitle = it })
                    GhField("Description", newBody, { newBody = it }, singleLine = false)
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && newTitle.isNotBlank(), onClick = {
                    scope.launch {
                        busy = true
                        try {
                            if (pulls) client.createPull(repo, newTitle.trim(), newBody, branch, defaultBranch) else client.createIssue(repo, newTitle.trim(), newBody)
                            onMessage(if (pulls) "Pull request created." else "Issue created.")
                            creating = false
                            reload++
                        } catch (e: Exception) { onMessage(e.message ?: "Could not create it.") } finally { busy = false }
                    }
                }) { Text(if (busy) "Creating…" else "Create", color = Accent) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { creating = false }) { Text("Cancel", color = Muted) } }
        )
    }
}

@Composable
private fun ItemDetail(client: GitHubClient, repo: String, item: GhIssue, onMessage: (String) -> Unit, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var comments by remember { mutableStateOf<List<GhComment>>(emptyList()) }
    var reply by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var reloadComments by remember { mutableIntStateOf(0) }
    var mergeMethod by remember { mutableStateOf("merge") }

    LaunchedEffect(item.number, reloadComments) {
        try { comments = client.listComments(repo, item.number) } catch (e: Exception) { onMessage(e.message ?: "Could not load comments.") }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (item.body.isNotBlank()) Text(item.body.take(2500), color = Color(0xFFC9D1D9), fontSize = 12.sp, lineHeight = 18.sp)
        comments.forEach { c ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("${c.author} · ${relativeTime(c.createdAt)}", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                Text(c.body.take(1500), color = Color(0xFFC9D1D9), fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
        GhField("Write a comment", reply, { reply = it }, singleLine = false)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(enabled = !busy && reply.isNotBlank(), onClick = {
                scope.launch {
                    busy = true
                    try { client.addComment(repo, item.number, reply.trim()); reply = ""; reloadComments++ } catch (e: Exception) { onMessage(e.message ?: "Could not comment.") } finally { busy = false }
                }
            }, shape = RoundedCornerShape(10.dp)) { Text("Comment", color = Accent, fontSize = 11.sp) }
            if (!item.merged) OutlinedButton(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    try { client.setState(repo, item.number, open = item.state != "open"); onChanged() } catch (e: Exception) { onMessage(e.message ?: "Could not change the state.") } finally { busy = false }
                }
            }, shape = RoundedCornerShape(10.dp)) { Text(if (item.state == "open") "Close" else "Reopen", color = Color.White, fontSize = 11.sp) }
        }
        if (item.isPull && item.state == "open") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { mergeMethod = when (mergeMethod) { "merge" -> "squash"; "squash" -> "rebase"; else -> "merge" } }, shape = RoundedCornerShape(10.dp)) {
                    Text("Method: $mergeMethod", color = Color.White, fontSize = 11.sp)
                }
                Button(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            try { client.mergePull(repo, item.number, mergeMethod); onMessage("Pull request #${item.number} merged."); onChanged() } catch (e: Exception) { onMessage(e.message ?: "Merge failed.") } finally { busy = false }
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                ) { Text(if (busy) "Merging…" else "Merge", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
            }
        }
    }
}
