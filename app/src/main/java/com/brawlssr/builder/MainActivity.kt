package com.brawlssr.builder

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Ink = Color(0xFF101114)
private val Panel = Color(0xFF1B1D22)
private val Accent = Color(0xFFB8F36B)
private val Muted = Color(0xFF9297A3)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(16,17,20)
        window.navigationBarColor = android.graphics.Color.rgb(16,17,20)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Ink, surface = Panel)) {
                BuilderScreen()
            }
        }
    }
}

@Composable
private fun BuilderScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("builder_history", 0) }
    var repo by remember { mutableStateOf("https://github.com/Ranit-rex/StreamForge") }
    var branch by remember { mutableStateOf("feature/castdoo-admin-beta-platform") }
    var token by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Ready to build") }
    var details by remember { mutableStateOf("Your builds, logs and APK downloads stay inside this app.") }
    var busy by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf("Build") }
    var history by remember { mutableStateOf(loadHistory(prefs.getString("runs", "[]").orEmpty())) }
    var logsText by remember { mutableStateOf<String?>(null) }
    var logTitle by remember { mutableStateOf("Build logs") }
    var downloadingId by remember { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun saveRuns(runs: List<BuildRun>) {
        history = runs.distinctBy { it.id }.sortedByDescending { it.createdAt }.take(50)
        prefs.edit().putString("runs", encodeHistory(history)).apply()
    }

    fun refreshRuns() {
        if (token.isBlank()) return
        scope.launch {
            try {
                val latest = BuildClient(token).listRuns()
                saveRuns(latest)
                val active = latest.firstOrNull { it.status == "queued" || it.status == "in_progress" }
                if (active != null) {
                    status = if (active.status == "queued") "Build queued" else "Building APK"
                    details = "Build #${active.number} • ${active.sourceRepo} • ${active.sourceRef}"
                } else {
                    val last = latest.firstOrNull()
                    if (last != null) {
                        status = last.conclusion?.replaceFirstChar { it.uppercase() } ?: "Build history synced"
                        details = "Latest build #${last.number} • ${last.title}"
                    }
                }
            } catch (e: Exception) {
                message = e.message ?: "Could not sync build history."
            }
        }
    }

    LaunchedEffect(token) {
        if (token.isNotBlank()) {
            refreshRuns()
            while (true) {
                delay(7000)
                try {
                    val latest = BuildClient(token).listRuns()
                    saveRuns(latest)
                    val active = latest.firstOrNull { it.status == "queued" || it.status == "in_progress" }
                    if (active != null) {
                        status = if (active.status == "queued") "Build queued" else "Building APK"
                        details = "Build #${active.number} • ${active.sourceRepo} • ${active.sourceRef}"
                    }
                } catch (_: Exception) { }
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = Ink) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(42.dp).background(Accent, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Terminal, null, tint = Ink)
                    }
                    Column {
                        Text("BRAWL SSR", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text("APK BUILDER", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    }
                }
                Spacer(Modifier.weight(1f))
                Surface(color = Color(0xFF263322), shape = RoundedCornerShape(50)) {
                    Text("CLOUD BUILDS", Modifier.padding(horizontal = 11.dp, vertical = 7.dp), color = Accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }

            Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("Build", "History").forEach { tab ->
                    val selected = selectedTab == tab
                    Surface(
                        modifier = Modifier.weight(1f).clickable { selectedTab = tab },
                        color = if (selected) Accent else Color.Transparent,
                        shape = RoundedCornerShape(11.dp)
                    ) {
                        Row(Modifier.padding(vertical = 11.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (tab == "Build") Icons.Default.Build else Icons.Default.History, null, tint = if (selected) Ink else Muted, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(tab, color = if (selected) Ink else Muted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            if (tab == "History" && history.isNotEmpty()) {
                                Spacer(Modifier.width(5.dp))
                                Text(history.size.toString(), color = if (selected) Ink else Accent, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }

            if (selectedTab == "Build") {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("Build your APK.", color = Color.White, fontSize = 29.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold)
                    Text("Start a build and follow every step without leaving the app.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
                }

                SectionCard("01  SOURCE REPOSITORY", "Choose the GitHub project and branch to compile.") {
                    OutlinedTextField(repo, { repo = it }, Modifier.fillMaxWidth(), label = { Text("Repository URL") }, singleLine = true, colors = fieldColors())
                    OutlinedTextField(branch, { branch = it }, Modifier.fillMaxWidth(), label = { Text("Branch or tag") }, singleLine = true, colors = fieldColors())
                }

                SectionCard("02  GITHUB ACCESS", "Fine grained token: Brawl-SRR repository, Actions read and write, Contents read.") {
                    OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), label = { Text("GitHub token") }, placeholder = { Text("github_pat_…") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), colors = fieldColors())
                    Text("Token is kept only in app memory. Enter it again after reopening the app to sync history.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                }

                Button(
                    onClick = {
                        scope.launch {
                            busy = true
                            status = "Starting build"
                            details = "Sending your source and branch to the build runner."
                            val client = BuildClient(token)
                            val result = client.start(repo, branch)
                            status = result.first
                            details = result.second
                            if (result.first == "Build queued") {
                                delay(2500)
                                try {
                                    val latest = client.listRuns()
                                    saveRuns(latest)
                                    val sourceName = repo.trim().removeSuffix(".git").trimEnd('/').substringAfterLast("github.com/")
                                    val run = latest.firstOrNull { it.sourceRepo.equals(sourceName, true) && it.sourceRef == branch }
                                        ?: latest.firstOrNull()
                                    if (run != null) {
                                        status = "Build queued"
                                        details = "Build #${run.number} is now in your History tab."
                                    }
                                    selectedTab = "History"
                                } catch (e: Exception) {
                                    details = "Build was queued. History sync will retry automatically. ${e.message.orEmpty()}"
                                }
                            }
                            busy = false
                        }
                    },
                    enabled = !busy && repo.isNotBlank() && token.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ink) else Icon(Icons.Default.RocketLaunch, null)
                    Spacer(Modifier.width(9.dp))
                    Text(if (busy) "Starting build…" else "Build APK", fontWeight = FontWeight.Bold)
                }

                SectionCard("LIVE BUILD STATUS", status) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        if (history.any { it.status == "in_progress" || it.status == "queued" }) {
                            CircularProgressIndicator(Modifier.size(17.dp), color = Accent, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Info, null, tint = Accent)
                        }
                        Text(details, color = Color.White, fontSize = 12.sp, lineHeight = 18.sp)
                    }
                    TextButton(onClick = { refreshRuns(); selectedTab = "History" }) {
                        Icon(Icons.Default.Refresh, null, tint = Accent, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Sync build history", color = Accent)
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Build history", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
                        Text("Recent runs, results, logs and APK files.", color = Muted, fontSize = 12.sp)
                    }
                    IconButton(onClick = { refreshRuns() }) { Icon(Icons.Default.Refresh, null, tint = Accent) }
                }

                if (history.isEmpty()) {
                    SectionCard("NO BUILDS YET", "Your completed and running builds will appear here.") {
                        Icon(Icons.Default.Inventory2, null, tint = Accent, modifier = Modifier.size(30.dp))
                        Text("Start your first build from the Build tab. History syncs from GitHub when you enter your token.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
                        TextButton(onClick = { selectedTab = "Build" }) { Text("Create first build", color = Accent) }
                    }
                } else {
                    history.forEach { run ->
                        BuildHistoryCard(
                            run = run,
                            downloading = downloadingId == run.id,
                            onLogs = {
                                scope.launch {
                                    logTitle = "Build #${run.number} logs"
                                    logsText = "Loading logs…"
                                    try { logsText = BuildClient(token).logs(run.id) }
                                    catch (e: Exception) { logsText = e.message ?: "Could not load logs." }
                                }
                            },
                            onDownload = {
                                scope.launch {
                                    downloadingId = run.id
                                    try {
                                        val file = BuildClient(token).downloadApk(context, run.id)
                                        message = "APK saved: ${file.name}"
                                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                                        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        if (android.os.Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                                            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                                            message = "Allow install unknown apps, then tap Download APK again."
                                        } else context.startActivity(intent)
                                    } catch (e: Exception) {
                                        message = e.message ?: "APK download failed."
                                    } finally { downloadingId = null }
                                }
                            },
                            onOpen = {
                                try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(run.url))) } catch (_: Exception) { }
                            }
                        )
                    }
                }
            }

            Text("Builds run on a cloud runner. The app controls the build, tracks history, shows logs and downloads the APK. Your phone does not need to compile the source code.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
        }
    }

    logsText?.let { text ->
        AlertDialog(
            onDismissRequest = { logsText = null },
            containerColor = Panel,
            title = { Text(logTitle, color = Color.White, fontWeight = FontWeight.SemiBold) },
            text = { Text(text, color = Color(0xFFD7D9DE), fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { logsText = null }) { Text("Close", color = Accent) } }
        )
    }
    message?.let { msg ->
        AlertDialog(
            onDismissRequest = { message = null },
            containerColor = Panel,
            title = { Text("Build manager", color = Color.White) },
            text = { Text(msg, color = Muted) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK", color = Accent) } }
        )
    }
}

@Composable
private fun BuildHistoryCard(
    run: BuildRun,
    downloading: Boolean,
    onLogs: () -> Unit,
    onDownload: () -> Unit,
    onOpen: () -> Unit
) {
    val done = run.status == "completed"
    val success = run.conclusion == "success"
    val state = when {
        run.status == "queued" -> "QUEUED"
        run.status == "in_progress" -> "BUILDING"
        success -> "SUCCESS"
        done -> (run.conclusion ?: "FAILED").uppercase()
        else -> run.status.uppercase()
    }
    val stateColor = if (success) Accent else if (done) Color(0xFFFF8585) else Color(0xFFFFC66D)
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(17.dp)).padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Build #${run.number}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(run.sourceRepo.ifBlank { run.title }, color = Muted, fontSize = 11.sp)
            }
            Surface(color = stateColor.copy(alpha = 0.13f), shape = RoundedCornerShape(50)) {
                Text(state, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = stateColor, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.AccountTree, null, tint = Muted, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
            Text(run.sourceRef.ifBlank { "Source branch" }, color = Muted, fontSize = 11.sp)
            Spacer(Modifier.weight(1f))
            Text(formatDate(run.createdAt), color = Muted, fontSize = 10.sp)
        }
        if (run.status == "in_progress" || run.status == "queued") {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = Color(0xFF353840))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onLogs, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
                Icon(Icons.Default.Terminal, null, modifier = Modifier.size(14.dp), tint = Accent)
                Spacer(Modifier.width(5.dp))
                Text("Logs", fontSize = 11.sp, color = Color.White)
            }
            Button(
                onClick = onDownload,
                enabled = success && !downloading,
                modifier = Modifier.weight(1.35f),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink, disabledContainerColor = Color(0xFF34373E), disabledContentColor = Muted)
            ) {
                if (downloading) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Ink)
                else Icon(Icons.Default.Download, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(5.dp))
                Text(if (downloading) "Downloading" else "Download APK", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(17.dp)).padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        Text(subtitle, color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
        content()
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White, unfocusedTextColor = Color.White,
    focusedBorderColor = Accent, unfocusedBorderColor = Color(0xFF3A3D45),
    focusedLabelColor = Accent, unfocusedLabelColor = Muted,
    cursorColor = Accent, focusedContainerColor = Color(0xFF14161A),
    unfocusedContainerColor = Color(0xFF14161A)
)

private fun formatDate(value: String): String = try {
    val input = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
    val date = input.parse(value.substringBefore('.').removeSuffix("Z"))
    SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(date ?: Date())
} catch (_: Exception) { value.take(10) }

private fun loadHistory(raw: String): List<BuildRun> = try {
    val array = JSONArray(raw)
    buildList {
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            add(BuildRun(o.getLong("id"), o.optInt("number"), o.optString("title"), o.optString("status"), o.optString("conclusion").takeIf { it != "null" && it.isNotBlank() }, o.optString("createdAt"), o.optString("updatedAt"), o.optString("url"), o.optString("sourceRepo"), o.optString("sourceRef")))
        }
    }
} catch (_: Exception) { emptyList() }

private fun encodeHistory(runs: List<BuildRun>): String {
    val array = JSONArray()
    runs.forEach { r ->
        array.put(JSONObject().put("id", r.id).put("number", r.number).put("title", r.title).put("status", r.status).put("conclusion", r.conclusion).put("createdAt", r.createdAt).put("updatedAt", r.updatedAt).put("url", r.url).put("sourceRepo", r.sourceRepo).put("sourceRef", r.sourceRef))
    }
    return array.toString()
}
