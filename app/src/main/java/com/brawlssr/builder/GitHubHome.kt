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
            listOf("Files", "Actions", "Commits", "Issues", "PRs").forEach { tab ->
                val on = session.repoTab == tab
                Surface(Modifier.clickable { session.repoTab = tab }, color = if (on) Accent else Color.Transparent, shape = RoundedCornerShape(9.dp)) {
                    Text(tab, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), color = if (on) Ink else Muted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }
        }

        when (session.repoTab) {
            "Files" -> FilesPane(client, repo.fullName, session.branch, onMessage)
            "Actions" -> ActionsPane(client, repo.fullName, session.branch, repo.defaultBranch, onInstall, onMessage)
            "Issues" -> IssuesPane(client, repo.fullName, repo.defaultBranch, session.branch, pulls = false, onMessage = onMessage)
            "PRs" -> IssuesPane(client, repo.fullName, repo.defaultBranch, session.branch, pulls = true, onMessage = onMessage)
            else -> CommitsPane(client, repo.fullName, session.branch)
        }
        Spacer(Modifier.width(1.dp))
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
