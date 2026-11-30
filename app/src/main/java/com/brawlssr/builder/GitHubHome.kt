package com.brawlssr.builder

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.json.JSONArray
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.mutableStateListOf

/** State of the GitHub tab, hoisted so it survives switching between the GitHub and Device tabs. */
@Stable
class GitHubSession(initialToken: String) {
    var token by mutableStateOf(initialToken)
    var login by mutableStateOf<String?>(null)
    var repos by mutableStateOf<List<GitHubRepo>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var openRepo by mutableStateOf<GitHubRepo?>(null)
    var branch by mutableStateOf("")
    var branches by mutableStateOf<List<String>>(emptyList())
    var repoTab by mutableStateOf("Files")
}

internal val Line = Color(0xFF30363D)
internal val Danger = Color(0xFFFF7B72)
internal val Warn = Color(0xFFE3B341)

@Composable
internal fun Pill(text: String, color: Color, pulse: Boolean = false) {
    Surface(Modifier.pulse(pulse), color = color.copy(alpha = 0.16f), shape = RoundedCornerShape(50), border = BorderStroke(1.dp, color.copy(alpha = 0.45f))) {
        Text(text, Modifier.padding(horizontal = 9.dp, vertical = 3.dp), color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun RowCard(onClick: (() -> Unit)? = null, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth()
            .appear()
            .floatingCard()
            .background(Panel, shape)
            .border(1.dp, androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0xFF444C56), Line)), shape)
            .then(if (onClick != null) Modifier.pressable(onClick) else Modifier)
            .padding(if (UiFeel.compact) 10.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = content
    )
}

@Composable
internal fun GhField(label: String, value: String, onChange: (String) -> Unit, secret: Boolean = false, singleLine: Boolean = true) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = singleLine,
        label = { Text(label) },
        visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White, unfocusedTextColor = Color.White,
            focusedBorderColor = Accent, unfocusedBorderColor = Line,
            focusedLabelColor = Accent, unfocusedLabelColor = Muted, cursorColor = Accent
        )
    )
}

internal fun relativeTime(iso: String): String {
    if (iso.isBlank()) return ""
    return try {
        val parsed = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.parse(iso) ?: return iso.take(10)
        val seconds = (System.currentTimeMillis() - parsed.time) / 1000
        when {
            seconds < 60 -> "just now"
            seconds < 3600 -> "${seconds / 60} min ago"
            seconds < 86400 -> "${seconds / 3600} h ago"
            seconds < 86400 * 30 -> "${seconds / 86400} d ago"
            else -> iso.take(10)
        }
    } catch (_: Exception) {
        iso.take(10)
    }
}

/**
 * "GitHub 2.0": connect once, see every repository, browse and edit files, run workflows and
 * pull the finished APK back onto the phone.
 */
@Composable
internal fun GitHubTab(
    session: GitHubSession,
    onTokenChanged: (String) -> Unit,
    onImportToDevice: suspend (repo: String, ref: String) -> String,
    onInstall: (Uri) -> Unit,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var tokenInput by remember { mutableStateOf("") }

    fun loadAll() {
        scope.launch {
            session.loading = true
            session.error = null
            try {
                val client = GitHubClient(session.token)
                session.login = client.loginName()
                session.repos = client.listRepos()
            } catch (e: Exception) {
                session.error = e.message ?: "Could not reach GitHub."
            } finally {
                session.loading = false
            }
        }
    }

    LaunchedEffect(session.token) {
        if (session.token.isNotBlank() && session.repos.isEmpty()) loadAll()
    }

    val repo = session.openRepo
    BackHandler(enabled = repo != null) { session.openRepo = null }

    if (session.token.isBlank()) {
        ConnectScreen(
            value = tokenInput,
            onValue = { tokenInput = it },
            loading = session.loading,
            error = session.error,
            onConnect = {
                scope.launch {
                    session.loading = true
                    session.error = null
                    try {
                        val login = GitHubClient(tokenInput).loginName()
                        session.login = login
                        onTokenChanged(tokenInput.trim())
                        tokenInput = ""
                    } catch (e: Exception) {
                        session.error = e.message ?: "Could not connect."
                    } finally {
                        session.loading = false
                    }
                }
            }
        )
        return
    }

    androidx.compose.animation.AnimatedContent(
        targetState = repo,
        transitionSpec = {
            val forward = targetState != null
            val inFrom = if (forward) 1 else -1
            (androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.tween(300)) { it / 5 * inFrom } + androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(260))) togetherWith
                (androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(220)) { -it / 7 * inFrom } + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)))
        },
        label = "repoScreen"
    ) { shown ->
        if (shown == null) {
            RepoList(
                session = session,
                onRefresh = { loadAll() },
                onDisconnect = {
                    session.repos = emptyList()
                    session.login = null
                    onTokenChanged("")
                }
            )
        } else {
            RepoScreen(session, shown, onImportToDevice, onInstall, onMessage)
        }
    }
}

@Composable
private fun ConnectScreen(value: String, onValue: (String) -> Unit, loading: Boolean, error: String?, onConnect: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.aurora().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("GitHub,\nin your pocket.", color = Color.White, fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
            Text(
                "Connect once and every repository shows up here. Browse and edit files, commit, run your APK workflow and install the result without leaving the app.",
                color = Muted, fontSize = 14.sp, lineHeight = 21.sp
            )
        }
        RowCard {
            Text("HOW TO CONNECT", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Text("1. On github.com open Settings → Developer settings → Personal access tokens.\n2. Create a token (classic) with the repo and workflow scopes.\n3. Paste it below. It is stored encrypted on this phone only.", color = Color(0xFFC9D1D9), fontSize = 12.sp, lineHeight = 19.sp)
        }
        GhField("GitHub personal access token", value, onValue, secret = true)
        error?.let { Text(it, color = Danger, fontSize = 12.sp) }
        Button(
            onClick = onConnect,
            enabled = value.isNotBlank() && !loading,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
        ) { Text(if (loading) "Connecting…" else "Connect GitHub", fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp)) }
    }
}

@Composable
private fun RepoList(session: GitHubSession, onRefresh: () -> Unit, onDisconnect: () -> Unit) {
    var filter by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth().aurora().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(44.dp).background(Accent, CircleShape), contentAlignment = Alignment.Center) {
                Text((session.login ?: "?").take(1).uppercase(), color = Ink, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            Column(Modifier.weight(1f)) {
                Text("@${session.login ?: "…"}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text("${session.repos.size} repositories", color = Muted, fontSize = 12.sp)
            }
            TextButton(onClick = onRefresh) { Text(if (session.loading) "…" else "Refresh", color = Accent, fontSize = 12.sp) }
            TextButton(onClick = onDisconnect) { Text("Disconnect", color = Muted, fontSize = 12.sp) }
        }
        session.error?.let { Text(it, color = Danger, fontSize = 12.sp) }
        GhField("Search repositories", filter, { filter = it })
        val context = LocalContext.current
        val pinned = PinStore.list(context, PinStore.REPO)
        val visible = session.repos
            .filter { filter.isBlank() || it.fullName.contains(filter, ignoreCase = true) }
            .sortedByDescending { it.fullName in pinned }
        if (session.loading && session.repos.isEmpty()) repeat(4) { SkeletonCard() }
        if (visible.isEmpty() && !session.loading) Text("No repositories found.", color = Muted, fontSize = 13.sp)
        visible.forEach { r ->
            RowCard(onClick = {
                session.openRepo = r
                session.branch = r.defaultBranch
                session.branches = emptyList()
                session.repoTab = "Files"
            }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(r.fullName, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f, fill = false))
                    if (r.isPrivate) Icon(Icons.Default.Lock, null, tint = Muted, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.weight(1f))
                    PinToggle(PinStore.has(context, PinStore.REPO, r.fullName)) { PinStore.toggle(context, PinStore.REPO, r.fullName) }
                }
                if (r.description.isNotBlank()) Text(r.description, color = Muted, fontSize = 12.sp, maxLines = 2)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (r.language.isNotBlank()) Text("● ${r.language}", color = Accent, fontSize = 11.sp)
                    Text("⎇ ${r.defaultBranch}", color = Muted, fontSize = 11.sp)
                    if (r.pushedAt.isNotBlank()) Text("updated ${relativeTime(r.pushedAt)}", color = Muted, fontSize = 11.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RepoScreen(
    session: GitHubSession,
    repo: GitHubRepo,
    onImportToDevice: suspend (String, String) -> String,
    onInstall: (Uri) -> Unit,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    val client = remember(session.token) { GitHubClient(session.token) }
    val context = LocalContext.current

    LaunchedEffect(repo.fullName) {
        if (session.branches.isEmpty()) {
            try { session.branches = client.listBranches(repo.fullName) } catch (e: Exception) { onMessage(e.message ?: "Could not load branches.") }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(Modifier.clickable { session.openRepo = null }, color = Panel, shape = CircleShape, border = BorderStroke(1.dp, Line)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White, modifier = Modifier.padding(9.dp).size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(repo.fullName.substringAfter('/'), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                Text(repo.fullName.substringBefore('/'), color = Muted, fontSize = 11.sp)
            }
            if (repo.isPrivate) Pill("Private", Warn) else Pill("Public", Accent)
            PinToggle(PinStore.has(context, PinStore.REPO, repo.fullName)) { PinStore.toggle(context, PinStore.REPO, repo.fullName) }
        }

        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val names = (if (session.branches.isEmpty()) listOf(session.branch) else session.branches)
                .sortedByDescending { PinStore.has(context, PinStore.BRANCH, PinStore.branchKey(repo.fullName, it)) }
            names.forEach { name ->
                val on = name == session.branch
                val pin = PinStore.has(context, PinStore.BRANCH, PinStore.branchKey(repo.fullName, name))
                Surface(
                    Modifier.combinedClickable(
                        onClick = { session.branch = name },
                        onLongClick = { PinStore.toggle(context, PinStore.BRANCH, PinStore.branchKey(repo.fullName, name)); onMessage(if (pin) "Unpinned $name" else "Pinned $name") }
                    ),
                    color = if (on) Accent else Panel, shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, if (on) Accent else Line)
                ) { Text((if (pin) "★ " else "⎇ ") + name, Modifier.padding(horizontal = 12.dp, vertical = 7.dp), color = if (on) Ink else Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }

        OutlinedButton(
            enabled = !importing,
            onClick = {
                scope.launch {
                    importing = true
                    try { onMessage(onImportToDevice(repo.fullName, session.branch)) } catch (e: Exception) { onMessage(e.message ?: "Import failed.") } finally { importing = false }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Line)
        ) { Text(if (importing) "Importing…" else "⬇  Import to this phone (build on device)", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }

        Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).border(1.dp, Line, RoundedCornerShape(12.dp)).horizontalScroll(rememberScrollState()).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("Files", "AI", "Actions", "Git", "Commits", "Issues", "PRs").forEach { tab ->
                val on = session.repoTab == tab
                Surface(Modifier.clickable { session.repoTab = tab }, color = if (on) Accent else Color.Transparent, shape = RoundedCornerShape(9.dp)) {
                    Text(tab, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), color = if (on) Ink else Muted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }
        }

        when (session.repoTab) {
            "Files" -> FilesPane(client, repo.fullName, session.branch, onMessage)
            "AI" -> AiAssistantPane(client, repo.fullName, session.branch)
            "Actions" -> ActionsPane(client, repo.fullName, session.branch, repo.defaultBranch, onInstall, onMessage)
            "Git" -> GitManagerPane(client, repo.fullName, session.branch, repo.defaultBranch, session.branches, onBranchChanged = { newBranch -> session.branch = newBranch; onMessage("Switched to $newBranch") }, onMessage = onMessage, onBranchesChanged = { session.branches = it })
            "Issues" -> IssuesPane(client, repo.fullName, repo.defaultBranch, session.branch, pulls = false, onMessage = onMessage)
            "PRs" -> IssuesPane(client, repo.fullName, repo.defaultBranch, session.branch, pulls = true, onMessage = onMessage)
            else -> CommitsPane(client, repo.fullName, session.branch)
        }
        Spacer(Modifier.width(1.dp))
    }
}

@Composable
private fun GitManagerPane(
    client: GitHubClient,
    repo: String,
    currentBranch: String,
    defaultBranch: String,
    knownBranches: List<String>,
    onBranchChanged: (String) -> Unit,
    onMessage: (String) -> Unit,
    onBranchesChanged: (List<String>) -> Unit
) {
    val scope = rememberCoroutineScope()
    var branches by remember(repo, knownBranches) { mutableStateOf(knownBranches) }
    var newBranch by remember { mutableStateOf("") }
    var mergeSource by remember { mutableStateOf("") }
    var mergeTarget by remember(currentBranch) { mutableStateOf(currentBranch) }
    var mergeMessage by remember { mutableStateOf("Merge") }
    var busy by remember { mutableStateOf(false) }
    var confirmMerge by remember { mutableStateOf(false) }
    var confirmDeleteBranch by remember { mutableStateOf<String?>(null) }

    fun refreshBranches() {
        scope.launch {
            busy = true
            try {
                branches = client.listBranches(repo)
                onBranchesChanged(branches)
            } catch (e: Exception) { onMessage(e.message ?: "Could not refresh branches.") }
            finally { busy = false }
        }
    }

    LaunchedEffect(repo) { refreshBranches() }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RowCard {
            Text("BRANCH MANAGER", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            Text("Current branch: $currentBranch", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text("Switch branches from this list or create a new branch from the currently selected branch.", color = Muted, fontSize = 11.sp)
            GhField("New branch name", newBranch, { newBranch = it })
            Button(
                enabled = !busy && newBranch.isNotBlank(),
                onClick = {
                    scope.launch {
                        busy = true
                        try {
                            val createdName = newBranch.trim()
                            client.createBranch(repo, createdName, currentBranch)
                            branches = client.listBranches(repo)
                            onBranchesChanged(branches)
                            onBranchChanged(createdName)
                            onMessage("Created branch $createdName")
                            newBranch = ""
                        } catch (e: Exception) { onMessage(e.message ?: "Could not create branch.") }
                        finally { busy = false }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
            ) { Text(if (busy) "Working…" else "Create branch") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${branches.size} branches", color = Muted, fontSize = 10.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { refreshBranches() }, enabled = !busy) { Text("Refresh", color = Accent) }
            }
            branches.forEach { name ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, color = if (name == currentBranch) Accent else Color.White, fontSize = 11.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { onBranchChanged(name) }, enabled = !busy && name != currentBranch) {
                        Text(if (name == currentBranch) "Current" else "Switch", color = if (name == currentBranch) Muted else Accent, fontSize = 10.sp)
                    }
                    TextButton(
                        onClick = { confirmDeleteBranch = name },
                        enabled = !busy && name != currentBranch && name != defaultBranch
                    ) { Text("Delete", color = if (name == currentBranch || name == defaultBranch) Muted else Danger, fontSize = 10.sp) }
                }
            }
            Text("Default branch '$defaultBranch' and current branch '$currentBranch' are protected from deletion.", color = Muted, fontSize = 10.sp)
        }
        BranchCompareCard(client, repo, branches, busy)
        BranchSyncCard(client, repo, currentBranch, defaultBranch, busy, onBranchChanged, onMessage)
        RowCard {
            Text("MERGE BRANCH", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            Text("Merge source branch into target branch. GitHub rejects conflicting merges without applying them.", color = Muted, fontSize = 11.sp)
            Text("SOURCE (merge from)", color = Muted, fontSize = 10.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                branches.filter { it != mergeTarget }.forEach { name ->
                    OutlinedButton(onClick = { mergeSource = name }, enabled = !busy) {
                        Text(name, color = if (mergeSource == name) Accent else Color.White, fontSize = 10.sp)
                    }
                }
            }
            Text("TARGET (merge into)", color = Muted, fontSize = 10.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                branches.filter { it != mergeSource }.forEach { name ->
                    OutlinedButton(onClick = { mergeTarget = name }, enabled = !busy) {
                        Text(name, color = if (mergeTarget == name) Accent else Color.White, fontSize = 10.sp)
                    }
                }
            }
            GhField("Merge commit message", mergeMessage, { mergeMessage = it })
            Button(
                enabled = !busy && mergeSource.isNotBlank() && mergeTarget.isNotBlank() && mergeSource != mergeTarget,
                onClick = { confirmMerge = true },
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
            ) { Text("Review merge") }
        }
    }

    confirmDeleteBranch?.let { branchToDelete ->
        AlertDialog(
            onDismissRequest = { if (!busy) confirmDeleteBranch = null },
            title = { Text("Delete branch?") },
            text = { Text("Permanently delete '$branchToDelete' from $repo? This removes the remote branch reference. The default and currently selected branches cannot be deleted here.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    confirmDeleteBranch = null
                    scope.launch {
                        busy = true
                        try {
                            client.deleteBranch(repo, branchToDelete)
                            branches = client.listBranches(repo)
                            onBranchesChanged(branches)
                            onMessage("Deleted branch $branchToDelete")
                        } catch (e: Exception) {
                            onMessage(e.message ?: "Could not delete branch.")
                        } finally { busy = false }
                    }
                }) { Text("Delete branch", color = Danger) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { confirmDeleteBranch = null }) { Text("Cancel") } }
        )
    }

    if (confirmMerge) {
        AlertDialog(
            onDismissRequest = { confirmMerge = false },
            title = { Text("Confirm branch merge") },
            text = { Text("Merge '$mergeSource' into '$mergeTarget'? This creates a commit on the target branch.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmMerge = false
                    scope.launch {
                        busy = true
                        try {
                            val sha = client.mergeBranch(repo, mergeTarget, mergeSource, mergeMessage.ifBlank { "Merge $mergeSource into $mergeTarget" })
                            branches = client.listBranches(repo)
                            onBranchesChanged(branches)
                            onBranchChanged(mergeTarget)
                            onMessage("Merge completed · ${sha.take(7)}")
                        } catch (e: Exception) {
                            val detail = e.message.orEmpty()
                            onMessage(if (detail.contains("409")) "Merge conflict: resolve conflicts on GitHub, then retry. No merge was applied." else detail.ifBlank { "Merge failed." })
                        } finally { busy = false }
                    }
                }) { Text("Merge") }
            },
            dismissButton = { TextButton(onClick = { confirmMerge = false }) { Text("Cancel") } }
        )
    }
}


@Composable
private fun BranchSyncCard(
    client: GitHubClient,
    repo: String,
    currentBranch: String,
    defaultBranch: String,
    busy: Boolean,
    onBranchChanged: (String) -> Unit,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var loading by remember(repo, currentBranch) { mutableStateOf(false) }
    var comparison by remember(repo, currentBranch) { mutableStateOf<GhBranchCompare?>(null) }
    var error by remember(repo, currentBranch) { mutableStateOf<String?>(null) }
    var confirmUpdate by remember { mutableStateOf(false) }

    fun checkSync() {
        scope.launch {
            loading = true
            error = null
            comparison = null
            try {
                comparison = client.compareBranches(repo, currentBranch, defaultBranch)
            } catch (e: Exception) {
                error = e.message ?: "Could not check branch sync."
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(repo, currentBranch, defaultBranch) {
        if (currentBranch.isNotBlank() && defaultBranch.isNotBlank() && currentBranch != defaultBranch) checkSync()
        else comparison = null
    }

    RowCard {
        Text("SYNC WITH DEFAULT BRANCH", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        Text("Check whether '$currentBranch' is behind '$defaultBranch'. Updating merges the default branch into your current branch; it does not overwrite local files.", color = Muted, fontSize = 11.sp)
        if (currentBranch == defaultBranch) {
            Text("You are already on the default branch.", color = Color.White, fontSize = 12.sp)
        } else {
            error?.let { Text(it, color = Danger, fontSize = 11.sp) }
            comparison?.let { status ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Behind: ${status.behindBy}", color = if (status.behindBy > 0) Warn else Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("Ahead: ${status.aheadBy}", color = Color.White, fontSize = 12.sp)
                    Text("Commits: ${status.totalCommits}", color = Muted, fontSize = 12.sp)
                }
                Text(
                    when {
                        status.behindBy > 0 -> "An update is available from '$defaultBranch'."
                        status.aheadBy > 0 -> "Your branch has commits not present on '$defaultBranch'."
                        else -> "Branches are up to date."
                    },
                    color = Muted, fontSize = 11.sp
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { checkSync() }, enabled = !loading && !busy && currentBranch != defaultBranch) {
                Text(if (loading) "Checking…" else "Check sync", color = Accent)
            }
            Button(
                onClick = { confirmUpdate = true },
                enabled = !loading && !busy && (comparison?.behindBy ?: 0) > 0,
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
            ) { Text("Update current branch") }
        }
    }

    if (confirmUpdate) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirmUpdate = false },
            title = { Text("Update current branch?") },
            text = { Text("Merge '$defaultBranch' into '$currentBranch'? GitHub will reject the update if there are merge conflicts. No local working copy is changed.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    confirmUpdate = false
                    scope.launch {
                        try {
                            val sha = client.mergeBranch(repo, currentBranch, defaultBranch, "Merge $defaultBranch into $currentBranch")
                            onMessage("Branch updated · ${sha.take(7)}")
                            checkSync()
                        } catch (e: Exception) {
                            val detail = e.message.orEmpty()
                            onMessage(if (detail.contains("409")) "Update blocked by merge conflicts. Resolve them on GitHub, then retry." else detail.ifBlank { "Branch update failed." })
                        }
                    }
                }) { Text("Update branch") }
            },
            dismissButton = { TextButton(onClick = { confirmUpdate = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun BranchCompareCard(client: GitHubClient, repo: String, branches: List<String>, busy: Boolean) {
    val scope = rememberCoroutineScope()
    var base by remember(repo, branches) { mutableStateOf(branches.firstOrNull().orEmpty()) }
    var head by remember(repo, branches) { mutableStateOf(branches.getOrNull(1).orEmpty()) }
    var loading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<GhBranchCompare?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    RowCard {
        Text("COMPARE BRANCHES", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        Text("Preview commits and changed files between two branches. This is read-only; it does not merge or modify either branch.", color = Muted, fontSize = 11.sp)
        Text("BASE (target)", color = Muted, fontSize = 10.sp)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            branches.filter { it != head }.forEach { name ->
                OutlinedButton(onClick = { base = name; result = null }, enabled = !loading && !busy) {
                    Text(name, color = if (base == name) Accent else Color.White, fontSize = 10.sp)
                }
            }
        }
        Text("HEAD (source)", color = Muted, fontSize = 10.sp)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            branches.filter { it != base }.forEach { name ->
                OutlinedButton(onClick = { head = name; result = null }, enabled = !loading && !busy) {
                    Text(name, color = if (head == name) Accent else Color.White, fontSize = 10.sp)
                }
            }
        }
        Button(
            enabled = !loading && !busy && base.isNotBlank() && head.isNotBlank() && base != head,
            onClick = {
                scope.launch {
                    loading = true
                    error = null
                    result = null
                    try { result = client.compareBranches(repo, base, head) }
                    catch (e: Exception) { error = e.message ?: "Could not compare branches." }
                    finally { loading = false }
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
        ) { Text(if (loading) "Comparing…" else "Compare branches") }
        error?.let { Text(it, color = Danger, fontSize = 11.sp) }
        result?.let { comparison ->
            Text("${comparison.status.uppercase()} · ${comparison.aheadBy} ahead · ${comparison.behindBy} behind", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text("${comparison.totalCommits} commits · ${comparison.files.size} changed files", color = Muted, fontSize = 11.sp)
            comparison.files.forEach { file ->
                Column(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(file.path, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text("${file.status} · +${file.additions} / -${file.deletions}", color = if (file.deletions > 0) Warn else Accent, fontSize = 10.sp)
                    if (file.patch.isNotBlank()) Text(file.patch.take(900), color = Muted, fontSize = 9.sp, lineHeight = 13.sp, maxLines = 12)
                }
            }
            if (comparison.files.isEmpty()) Text("No changed files returned for this comparison.", color = Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun CommitsPane(client: GitHubClient, repo: String, branch: String) {
    var commits by remember { mutableStateOf<List<GitHubCommit>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(repo, branch) {
        loading = true
        error = null
        try { commits = client.listCommits(repo, branch, 40) } catch (e: Exception) { error = e.message } finally { loading = false }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (loading) Text("Loading commits…", color = Muted, fontSize = 12.sp)
        error?.let { Text(it, color = Danger, fontSize = 12.sp) }
        commits.forEach { c ->
            RowCard {
                Text(c.message.ifBlank { "(no message)" }, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                Text("${c.sha.take(7)} · ${c.author} · ${relativeTime(c.date)}", color = Muted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
internal fun PinToggle(pinned: Boolean, onToggle: () -> Unit) {
    Text(
        if (pinned) "★" else "☆",
        Modifier.clickable(onClick = onToggle).padding(horizontal = 6.dp, vertical = 2.dp),
        color = if (pinned) Accent else Muted, fontSize = 18.sp
    )
}


// AI coding assistant: uses a user-supplied OpenAI-compatible endpoint and never writes to GitHub.
private data class AiMessage(val role: String, val text: String)

private class BrawlAiClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(150, TimeUnit.SECONDS)
        .build()

    fun ask(baseUrl: String, key: String, model: String, messages: List<AiMessage>): String {
        val base = baseUrl.trim().trimEnd('/')
        require(base.startsWith("https://")) { "Use a secure HTTPS API URL." }
        require(key.isNotBlank()) { "Add your API key in AI settings." }
        require(model.isNotBlank()) { "Enter a model name." }
        val endpoint = if (base.endsWith("/v1")) "$base/chat/completions" else "$base/v1/chat/completions"
        val body = JSONObject().put("model", model).put("temperature", 0.2).put(
            "messages", JSONArray().apply {
                messages.forEach { put(JSONObject().put("role", it.role).put("content", it.text)) }
            }
        )
        val request = Request.Builder().url(endpoint)
            .header("Authorization", "Bearer ${key.trim()}")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return http.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }.getOrNull()
                error(detail?.takeIf { it.isNotBlank() } ?: "AI provider returned HTTP ${response.code}. Check URL, model and key.")
            }
            val choices = JSONObject(raw).optJSONArray("choices") ?: error("Invalid AI provider response.")
            choices.optJSONObject(0)?.optJSONObject("message")?.optString("content")
                ?.takeIf { it.isNotBlank() } ?: error("AI provider returned an empty response.")
        }
    }
}

@Composable
private fun AiAssistantPane(github: GitHubClient, repo: String, branch: String) {
    val context = LocalContext.current
    val secure = remember { SecureStore(context) }
    val scope = rememberCoroutineScope()
    val chat = remember(repo, branch) { mutableStateListOf<AiMessage>() }
    val client = remember { BrawlAiClient() }
    var prompt by remember { mutableStateOf("") }
    var sourceContext by remember { mutableStateOf("") }
    var key by remember { mutableStateOf(secure.get("ai_api_key").orEmpty()) }
    var baseUrl by remember { mutableStateOf(secure.get("ai_base_url") ?: "https://api.openai.com/v1") }
    var model by remember { mutableStateOf(secure.get("ai_model") ?: "gpt-4o-mini") }
    var settings by remember { mutableStateOf(key.isBlank()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RowCard {
            Text("BRAWL AI · CODING ASSISTANT", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp)
            Text("Generate code, explain project structure and troubleshoot build errors. Suggestions appear here first; AI never edits or commits repository files automatically.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { settings = !settings }) { Text(if (settings) "Hide settings" else "AI settings", color = Accent, fontSize = 11.sp) }
                TextButton(onClick = { chat.clear(); error = null }) { Text("Clear chat", color = Muted, fontSize = 11.sp) }
            }
        }
        if (settings) {
            RowCard {
                Text("PROVIDER SETTINGS", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Text("Connect an OpenAI-compatible chat-completions API. The key is encrypted with Android Keystore and stays on this phone.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                GhField("HTTPS API base URL", baseUrl, { baseUrl = it })
                GhField("Model name", model, { model = it })
                GhField("API key", key, { key = it }, secret = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = baseUrl.startsWith("https://") && model.isNotBlank() && key.isNotBlank(),
                        onClick = {
                            secure.put("ai_base_url", baseUrl.trim().trimEnd('/'))
                            secure.put("ai_model", model.trim())
                            secure.put("ai_api_key", key.trim())
                            settings = false
                            error = null
                        }
                    ) { Text("Save securely", color = Accent, fontSize = 11.sp) }
                    TextButton(onClick = {
                        secure.remove("ai_api_key"); secure.remove("ai_base_url"); secure.remove("ai_model")
                        key = ""; baseUrl = "https://api.openai.com/v1"; model = "gpt-4o-mini"; settings = true
                    }) { Text("Remove key", color = Danger, fontSize = 11.sp) }
                }
            }
        }
        RowCard {
            Text("PROJECT CONTEXT", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text("$repo · $branch", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text("Paste the relevant source file or build log below. Only text you provide is sent to your AI provider.", color = Muted, fontSize = 10.sp)
            OutlinedTextField(
                value = sourceContext, onValueChange = { sourceContext = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 85.dp, max = 170.dp),
                placeholder = { Text("Paste code or error log (optional)", color = Muted, fontSize = 11.sp) },
                textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 11.sp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Accent, unfocusedBorderColor = Line, cursorColor = Accent)
            )
        }
        if (chat.isEmpty()) {
            RowCard {
                Text("QUICK PROMPTS", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                listOf("Explain this Android project's architecture", "Create a Jetpack Compose login screen", "Help me fix this Gradle build error").forEach { sample ->
                    OutlinedButton(onClick = { prompt = sample }, modifier = Modifier.fillMaxWidth()) {
                        Text(sample, color = Color.White, fontSize = 11.sp)
                    }
                }
            }
        }
        chat.forEach { item ->
            RowCard {
                Text(if (item.role == "user") "YOU" else "BRAWL AI", color = if (item.role == "user") Muted else Accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                Text(item.text, color = Color(0xFFD7DDE5), fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
        chat.lastOrNull { it.role == "assistant" }?.text?.let { answer ->
            AiCodeApplyCard(github, repo, branch, answer)
        }
        error?.let { Text(it, color = Danger, fontSize = 11.sp) }
        RowCard {
            OutlinedTextField(
                value = prompt, onValueChange = { prompt = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 75.dp, max = 140.dp),
                placeholder = { Text("What do you want to build or fix?", color = Muted, fontSize = 12.sp) },
                textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 12.sp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Accent, unfocusedBorderColor = Line, cursorColor = Accent)
            )
            Button(
                enabled = !busy && prompt.isNotBlank() && key.isNotBlank(),
                onClick = {
                    val question = prompt.trim()
                    prompt = ""
                    error = null
                    chat.add(AiMessage("user", question))
                    val requestMessages = buildList {
                        add(AiMessage("system", "You are Brawl SSR's Android development assistant. Help with Android, Kotlin, Java, Jetpack Compose, Gradle and Git. Repository: $repo; branch: $branch. Be precise, explain file paths, and provide complete usable code when asked. Never claim to have inspected files unless their contents were included. You cannot directly edit this repository. For file changes, output one or more File: relative/path sections, each followed by a fenced block containing that file's complete contents. Include every changed file and no partial snippets. Warn about destructive changes and secrets."))
                        if (sourceContext.isNotBlank()) add(AiMessage("user", "Source/error context:\n${sourceContext.take(24000)}"))
                        addAll(chat.takeLast(12))
                    }
                    scope.launch {
                        busy = true
                        try {
                            val answer = withContext(Dispatchers.IO) { client.ask(baseUrl, key, model, requestMessages) }
                            chat.add(AiMessage("assistant", answer))
                        } catch (e: Exception) { error = e.message ?: "AI request failed." }
                        finally { busy = false }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
            ) { Text(if (busy) "Thinking…" else "Ask Brawl AI", fontWeight = FontWeight.Bold) }
            if (key.isBlank()) Text("Add an AI provider key in AI settings to start.", color = Warn, fontSize = 10.sp)
        }
    }
}


private data class AiFileDraft(val path: String, val code: String)

@Composable
private fun AiCodeApplyCard(github: GitHubClient, repo: String, branch: String, answer: String) {
    val scope = rememberCoroutineScope()
    val drafts = remember(answer) {
        val pattern = Regex("(?s)(?:^|\\n)\\s*File:\\s*([^\\n]+)\\s*\\n\\s*\\x60{3}[^\\n]*\\n(.*?)\\x60{3}")
        pattern.findAll(answer).mapNotNull { match ->
            val path = match.groupValues[1].trim()
            val code = match.groupValues[2].trimEnd()
            if (path.isBlank() || code.isBlank()) null else AiFileDraft(path, code)
        }.toList()
    }
    val files = remember(answer) { androidx.compose.runtime.mutableStateListOf<AiFileDraft>().apply { addAll(drafts) } }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var status by remember(answer) { mutableStateOf<String?>(null) }
    if (files.isEmpty()) return
    val pathsValid = files.all { file ->
        file.path.isNotBlank() && !file.path.startsWith("/") &&
            !file.path.contains("\\\\") && file.path.split("/").none { it.isBlank() || it == "." || it == ".." }
    }
    val noDuplicates = files.map { it.path }.distinct().size == files.size
    val totalBytes = files.sumOf { it.code.toByteArray(Charsets.UTF_8).size }
    RowCard {
        Text("AI MULTI-FILE REVIEW", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Text("${files.size} file(s) detected. Review every path and complete file before applying. All accepted changes are committed together in one Git commit.", color = Muted, fontSize = 11.sp)
        files.forEachIndexed { index, file ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("FILE ${index + 1} OF ${files.size}", color = Accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                GhField("Repository file path", file.path, { value ->
                    files[index] = files[index].copy(path = value)
                    status = null
                })
                OutlinedTextField(
                    value = file.code,
                    onValueChange = { value -> files[index] = files[index].copy(code = value); status = null },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 150.dp, max = 360.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 11.sp),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Accent, unfocusedBorderColor = Line)
                )
            }
        }
        Text("Target: $repo · $branch", color = Muted, fontSize = 10.sp)
        if (!pathsValid) Text("Fix invalid paths: absolute paths, empty segments, '.' and '..' are not allowed.", color = Danger, fontSize = 10.sp)
        if (!noDuplicates) Text("Each file path must be unique.", color = Danger, fontSize = 10.sp)
        if (totalBytes > 500_000) Text("Combined source is too large (maximum 500 KB).", color = Danger, fontSize = 10.sp)
        status?.let { Text(it, color = if (it.startsWith("Applied")) Accent else Danger, fontSize = 11.sp) }
        Button(
            enabled = !busy && pathsValid && noDuplicates && files.all { it.code.isNotBlank() } && totalBytes <= 500_000,
            onClick = { confirm = true },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
        ) { Text("Review & Apply ${files.size} file(s)", fontWeight = FontWeight.Bold) }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { if (!busy) confirm = false },
        title = { Text("Commit all file changes?") },
        text = { Text("This creates or updates ${files.size} file(s) on $branch in $repo in one Git commit. The branch will only be advanced after all file contents and the commit are prepared.") },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                confirm = false
                busy = true
                val snapshot = files.map { it.path.trim() to it.code }
                scope.launch {
                    try {
                        for ((path, _) in snapshot) {
                            val existing = try { github.readFile(repo, path, branch) }
                            catch (e: Exception) {
                                if (e.message.orEmpty().contains("Not found (404)")) null else throw e
                            }
                            if (existing != null && existing.text == null) error("$path is binary or too large to replace safely.")
                        }
                        val sha = github.commitFiles(repo, branch, "Apply Brawl AI multi-file changes", snapshot)
                        status = "Applied successfully. One commit created: " + sha.take(7)
                    } catch (e: Exception) {
                        status = e.message ?: "Could not apply files."
                    } finally {
                        busy = false
                    }
                }
            }) { Text("Apply all files") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }, enabled = !busy) { Text("Cancel") } }
    )
}
