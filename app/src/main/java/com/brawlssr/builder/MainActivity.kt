package com.brawlssr.builder

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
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
        window.statusBarColor = android.graphics.Color.rgb(16, 17, 20)
        window.navigationBarColor = android.graphics.Color.rgb(16, 17, 20)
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
    val prefs = remember { context.getSharedPreferences("builder_engine_history", 0) }
    var apiKey by remember { mutableStateOf(prefs.getString("engine_key", "").orEmpty()) }
    var selectedFile by remember { mutableStateOf<Uri?>(null) }
    var selectedName by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Ready to build") }
    var details by remember { mutableStateOf("Select an Android project ZIP. Builds run on the Brawl SSR engine.") }
    var busy by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf("Build") }
    var history by remember { mutableStateOf(loadHistory(prefs.getString("runs", "[]").orEmpty())) }
    var logsText by remember { mutableStateOf<String?>(null) }
    var logTitle by remember { mutableStateOf("Build logs") }
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectedFile = uri
            selectedName = uri.lastPathSegment?.substringAfterLast('/') ?: "android-project.zip"
            status = "Project selected"
            details = selectedName
        }
    }

    fun saveRuns(runs: List<BuildRun>) {
        history = (history + runs).distinctBy { it.id }.sortedByDescending { it.createdAt }.take(200)
        prefs.edit().putString("runs", encodeHistory(history)).apply()
    }
    fun refreshRuns() {
        if (apiKey.isBlank()) return
        scope.launch {
            try {
                val latest = BuildClient(context, apiKey).listRuns()
                saveRuns(latest)
                latest.firstOrNull { it.status == "queued" || it.status == "in_progress" }?.let {
                    status = if (it.status == "queued") "Build queued" else "Building APK"
                    details = "Build #${it.number} • ${it.title}"
                }
            } catch (e: Exception) { message = e.message ?: "Could not sync build history." }
        }
    }

    LaunchedEffect(apiKey) {
        if (apiKey.isNotBlank()) {
            while (true) {
                try {
                    val latest = BuildClient(context, apiKey).listRuns()
                    saveRuns(latest)
                    val active = latest.firstOrNull { it.status == "queued" || it.status == "in_progress" }
                    if (active != null) {
                        status = if (active.status == "queued") "Build queued" else "Building APK"
                        details = "Build #${active.number} • ${active.title}"
                    }
                } catch (_: Exception) { }
                delay(5000)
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
                    Text("OWN BUILD ENGINE", Modifier.padding(horizontal = 11.dp, vertical = 7.dp), color = Accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }

            Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("Build", "History").forEach { tab ->
                    val selected = selectedTab == tab
                    Surface(Modifier.weight(1f).clickable { selectedTab = tab }, color = if (selected) Accent else Color.Transparent, shape = RoundedCornerShape(11.dp)) {
                        Row(Modifier.padding(vertical = 11.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (tab == "Build") Icons.Default.Build else Icons.Default.History, null, tint = if (selected) Ink else Muted, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(tab, color = if (selected) Ink else Muted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            if (tab == "History" && history.isNotEmpty()) Text(" ${history.size}", color = if (selected) Ink else Accent, fontSize = 10.sp)
                        }
                    }
                }
            }

            if (selectedTab == "Build") {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("Build your APK.", color = Color.White, fontSize = 29.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold)
                    Text("Upload your project once. Queue, logs, APKs and history are managed by Brawl SSR.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
                }

                SectionCard("01  ANDROID PROJECT", "Choose a ZIP containing your Gradle project, including gradlew and gradle/wrapper.") {
                    OutlinedButton(onClick = { picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Default.FolderOpen, null, tint = Accent)
                        Spacer(Modifier.width(8.dp))
                        Text(if (selectedFile == null) "Choose project ZIP" else "Change project ZIP", color = Color.White)
                    }
                    if (selectedFile != null) Text(selectedName, color = Accent, fontSize = 12.sp)
                }

                SectionCard("02  PRIVATE ENGINE ACCESS", "Enter the private key configured on your Brawl SSR Build Engine.") {
                    OutlinedTextField(apiKey, {
                        apiKey = it
                        prefs.edit().putString("engine_key", it).apply()
                    }, Modifier.fillMaxWidth(), label = { Text("Build Engine key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), colors = fieldColors())
                    Text("Stored locally on this device. No GitHub token or repository connection is used.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                }

                Button(
                    onClick = {
                        val uri = selectedFile ?: return@Button
                        scope.launch {
                            busy = true
                            status = "Uploading project"
                            details = "Sending ZIP to your private build engine…"
                            try {
                                val run = BuildClient(context, apiKey).start(uri, selectedName.ifBlank { "android-project.zip" })
                                saveRuns(listOf(run))
                                status = "Build queued"
                                details = "Build #${run.number} accepted. Follow it in History."
                                selectedTab = "History"
                            } catch (e: Exception) {
                                status = "Could not start build"
                                details = e.message ?: "Upload failed."
                            } finally { busy = false }
                        }
                    },
                    enabled = !busy && selectedFile != null && apiKey.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ink) else Icon(Icons.Default.RocketLaunch, null)
                    Spacer(Modifier.width(9.dp))
                    Text(if (busy) "Uploading…" else "Build APK", fontWeight = FontWeight.Bold)
                }

                SectionCard("LIVE BUILD STATUS", status) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        if (busy || history.any { it.status == "queued" || it.status == "in_progress" }) CircularProgressIndicator(Modifier.size(17.dp), color = Accent, strokeWidth = 2.dp)
                        else Icon(Icons.Default.Info, null, tint = Accent)
                        Text(details, color = Color.White, fontSize = 12.sp, lineHeight = 18.sp)
                    }
                    TextButton(onClick = { refreshRuns(); selectedTab = "History" }) {
                        Icon(Icons.Default.Refresh, null, tint = Accent, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Refresh builds", color = Accent)
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Build history", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
                        Text("Engine jobs, live logs and APK downloads.", color = Muted, fontSize = 12.sp)
                    }
                    IconButton(onClick = { refreshRuns() }) { Icon(Icons.Default.Refresh, null, tint = Accent) }
                }
                if (history.isEmpty()) {
                    SectionCard("NO BUILDS YET", "Your engine build jobs will appear here.") {
                        Icon(Icons.Default.Inventory2, null, tint = Accent, modifier = Modifier.size(30.dp))
                        Text("Choose a project ZIP to start your first build.", color = Muted, fontSize = 12.sp)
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
                                    try { logsText = BuildClient(context, apiKey).logs(run.id) }
                                    catch (e: Exception) { logsText = e.message ?: "Could not load logs." }
                                }
                            },
                            onDownload = {
                                scope.launch {
                                    downloadingId = run.id
                                    try {
                                        val apk = BuildClient(context, apiKey).downloadApk(run.id)
                                        message = "Saved to Downloads/Brawl SSR: ${apk.displayName}"
                                        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(apk.uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        if (android.os.Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                                            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                                            message = "Allow install unknown apps, then download the APK again."
                                        } else context.startActivity(intent)
                                    } catch (e: Exception) { message = e.message ?: "APK download failed." }
                                    finally { downloadingId = null }
                                }
                            }
                        )
                    }
                }
            }
            Text("APK files are saved in Downloads/Brawl SSR. Build history is cached on this phone; engine history stays on its persistent disk.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
        }
    }

    logsText?.let { text ->
        AlertDialog(onDismissRequest = { logsText = null }, containerColor = Panel,
            title = { Text(logTitle, color = Color.White, fontWeight = FontWeight.SemiBold) },
            text = { Text(text, color = Color(0xFFD7D9DE), fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { logsText = null }) { Text("Close", color = Accent) } })
    }
    message?.let { msg ->
        AlertDialog(onDismissRequest = { message = null }, containerColor = Panel,
            title = { Text("Build manager", color = Color.White) }, text = { Text(msg, color = Muted) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK", color = Accent) } })
    }
}

@Composable
private fun BuildHistoryCard(run: BuildRun, downloading: Boolean, onLogs: () -> Unit, onDownload: () -> Unit) {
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
                Text(run.title, color = Muted, fontSize = 11.sp)
            }
            Surface(color = stateColor.copy(alpha = 0.13f), shape = RoundedCornerShape(50)) {
                Text(state, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = stateColor, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Schedule, null, tint = Muted, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
            Text(formatDate(run.createdAt), color = Muted, fontSize = 10.sp)
        }
        if (run.status == "in_progress" || run.status == "queued") LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = Color(0xFF353840))
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onLogs, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
                Icon(Icons.Default.Terminal, null, modifier = Modifier.size(14.dp), tint = Accent)
                Spacer(Modifier.width(5.dp))
                Text("Logs", fontSize = 11.sp, color = Color.White)
            }
            Button(onClick = onDownload, enabled = success && !downloading, modifier = Modifier.weight(1.35f), shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink, disabledContainerColor = Color(0xFF34373E), disabledContentColor = Muted)) {
                if (downloading) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Ink) else Icon(Icons.Default.Download, null, modifier = Modifier.size(14.dp))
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
            add(BuildRun(o.optString("id"), o.optInt("number"), o.optString("title"), o.optString("status"), o.optString("conclusion").takeIf { it != "null" && it.isNotBlank() }, o.optString("createdAt"), o.optString("updatedAt"), o.optString("sourceRepo"), o.optString("sourceRef")))
        }
    }
} catch (_: Exception) { emptyList() }

private fun encodeHistory(runs: List<BuildRun>): String {
    val array = JSONArray()
    runs.forEach { r ->
        array.put(JSONObject().put("id", r.id).put("number", r.number).put("title", r.title).put("status", r.status).put("conclusion", r.conclusion).put("createdAt", r.createdAt).put("updatedAt", r.updatedAt).put("sourceRepo", r.sourceRepo).put("sourceRef", r.sourceRef))
    }
    return array.toString()
}
