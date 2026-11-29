package com.brawlssr.builder

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * Repository → branch → commit picker backed by the GitHub API.
 * [onPick] receives "owner/name" and the chosen ref (branch name or commit SHA).
 */
@Composable
internal fun GitHubBrowser(token: String, onTokenValidated: (String) -> Unit, onPick: (String, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var login by remember { mutableStateOf<String?>(null) }
    var repos by remember { mutableStateOf<List<GitHubRepo>>(emptyList()) }
    var repo by remember { mutableStateOf<GitHubRepo?>(null) }
    var branches by remember { mutableStateOf<List<String>>(emptyList()) }
    var branch by remember { mutableStateOf<String?>(null) }
    var commits by remember { mutableStateOf<List<GitHubCommit>>(emptyList()) }
    var filter by remember { mutableStateOf("") }

    fun fail(e: Exception) { error = e.message ?: "GitHub request failed." }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                scope.launch {
                    loading = true
                    error = null
                    try {
                        val client = GitHubClient(token)
                        login = client.loginName()
                        onTokenValidated(token)
                        repos = client.listRepos()
                        repo = null
                        branch = null
                        branches = emptyList()
                        commits = emptyList()
                    } catch (e: Exception) { fail(e) } finally { loading = false }
                }
            },
            enabled = token.isNotBlank() && !loading,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
        ) { Text(if (loading) "Loading…" else if (repos.isEmpty()) "Sign in & load my repositories" else "Reload repositories", fontWeight = FontWeight.Bold) }

        if (token.isBlank()) {
            Text("Paste a GitHub personal access token above to browse your repositories, including private ones.", color = Muted, fontSize = 11.sp)
        }
        login?.let { Text("Signed in as $it · ${repos.size} repositories", color = Accent, fontSize = 11.sp) }
        error?.let { Text(it, color = Color(0xFFFF8585), fontSize = 11.sp) }

        val selected = repo
        if (selected == null) {
            if (repos.isNotEmpty()) {
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Filter repositories") },
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = Accent, unfocusedBorderColor = Muted, focusedLabelColor = Accent, unfocusedLabelColor = Muted)
                )
                repos.filter { filter.isBlank() || it.fullName.contains(filter, ignoreCase = true) }.take(40).forEach { r ->
                    PickRow(
                        title = r.fullName + if (r.isPrivate) "  🔒" else "",
                        subtitle = r.description.ifBlank { "Default branch: ${r.defaultBranch}" }
                    ) {
                        repo = r
                        branch = null
                        commits = emptyList()
                        branches = emptyList()
                        onPick(r.fullName, r.defaultBranch)
                        scope.launch {
                            loading = true
                            error = null
                            try { branches = GitHubClient(token).listBranches(r.fullName) } catch (e: Exception) { fail(e) } finally { loading = false }
                        }
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(selected.fullName, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
                TextButton(onClick = { repo = null; branch = null; branches = emptyList(); commits = emptyList() }) { Text("Change", color = Accent) }
            }
            Text("Branches", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            branches.take(30).forEach { name ->
                PickRow(title = name + if (name == selected.defaultBranch) "  (default)" else "", subtitle = if (branch == name) "Selected — pick a commit below or build the latest" else "Tap to build this branch") {
                    branch = name
                    onPick(selected.fullName, name)
                    scope.launch {
                        loading = true
                        error = null
                        try { commits = GitHubClient(token).listCommits(selected.fullName, name) } catch (e: Exception) { fail(e) } finally { loading = false }
                    }
                }
            }
            if (branch != null && commits.isNotEmpty()) {
                Text("Commits on $branch (tap to build that exact commit)", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                commits.forEach { c ->
                    PickRow(title = c.message.take(70).ifBlank { c.sha.take(7) }, subtitle = "${c.sha.take(7)} · ${c.author} · ${c.date.take(10)}") {
                        onPick(selected.fullName, c.sha)
                    }
                }
            }
        }
    }
}

@Composable
private fun PickRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF111318), RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Text(subtitle, color = Muted, fontSize = 10.sp)
    }
}
