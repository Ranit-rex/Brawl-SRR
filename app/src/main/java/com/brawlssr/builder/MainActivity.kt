package com.brawlssr.builder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.io.File
import java.util.zip.ZipFile

internal val Ink = Color(0xFF0D1117)
internal val Panel = Color(0xFF161B22)
internal val Accent = Color(0xFFB8F36B)
internal val Muted = Color(0xFF8B949E)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiFeel.init(this)
        window.statusBarColor = android.graphics.Color.rgb(13, 17, 23)
        window.navigationBarColor = android.graphics.Color.rgb(22, 27, 34)
        setContent {
            val base = LocalDensity.current
            val density = if (UiFeel.compact) Density(base.density * 0.9f, base.fontScale * 0.94f) else base
            CompositionLocalProvider(LocalDensity provides density) {
                MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Ink, surface = Panel)) {
                    BrawlApp()
                }
            }
        }
    }

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L

    /** Light tick (haptic and sound) for every clean tap anywhere in the app. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y; downTime = ev.eventTime }
            MotionEvent.ACTION_UP -> {
                val slop = ViewConfiguration.get(this).scaledTouchSlop
                if (kotlin.math.abs(ev.x - downX) < slop && kotlin.math.abs(ev.y - downY) < slop && ev.eventTime - downTime < 300) {
                    UiFeel.tick(window.decorView)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }
}

/** Opens the system installer for [uri], or sends the person to the "install unknown apps" setting first. Returns a message to show, if any. */
internal fun launchInstall(context: android.content.Context, uri: Uri): String? {
    if (android.os.Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
        return "Allow installing from this app, then tap the download again."
    }
    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    return null
}

@Composable
private fun BrawlApp() {
    val context = LocalContext.current
    val secure = remember { SecureStore(context) }
    val session = remember { GitHubSession(secure.get("github_token").orEmpty()) }
    val buildClient = remember { BuildClient(context) }
    var tab by remember { mutableStateOf("GitHub") }
    var message by remember { mutableStateOf<String?>(null) }
    val view = LocalView.current
    LaunchedEffect(message) {
        message?.let { m ->
            val bad = listOf("failed", "error", "could not", "denied", "rejected", "not found", "conflict", "cannot").any { m.contains(it, ignoreCase = true) }
            if (bad) UiFeel.error(view) else UiFeel.success(view)
        }
    }

    Scaffold(
        containerColor = Ink,
        bottomBar = {
            NavigationBar(containerColor = Panel) {
                listOf("GitHub" to Icons.Default.Code, "Device" to Icons.Default.PhoneAndroid).forEach { (name, navIcon) ->
                    NavigationBarItem(
                        selected = tab == name,
                        onClick = { tab = name },
                        icon = {
                            val bounce by animateFloatAsState(if (tab == name) 1.2f else 1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium), label = "navBounce")
                            Icon(navIcon, null, Modifier.graphicsLayer { scaleX = bounce; scaleY = bounce })
                        },
                        label = { Text(name, fontWeight = FontWeight.SemiBold) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Ink, selectedTextColor = Accent, indicatorColor = Accent,
                            unselectedIconColor = Muted, unselectedTextColor = Muted
                        )
                    )
                }
            }
        }
    ) { inner ->
        Box(Modifier.padding(inner)) {
          AnimatedContent(
            targetState = tab,
            transitionSpec = { (fadeIn(tween(240)) + slideInVertically(tween(280)) { it / 24 }) togetherWith fadeOut(tween(120)) },
            label = "tabs"
          ) { currentTab ->
            if (currentTab == "GitHub") {
                Surface(Modifier.fillMaxSize(), color = Ink) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
                        GitHubTab(
                            session = session,
                            onTokenChanged = { token ->
                                session.token = token
                                if (token.isBlank()) secure.remove("github_token") else secure.put("github_token", token)
                            },
                            onImportToDevice = { repoName, ref ->
                                val zip = buildClient.downloadRepositoryZip("https://github.com/$repoName", ref, session.token)
                                try {
                                    val dir = buildClient.importToWorkspace({ zip.inputStream() }, repoName.substringAfter('/'))
                                    "Imported as '${dir.name}'. Open the Device tab → Projects to edit it or build it on this phone."
                                } finally { zip.delete() }
                            },
                            onInstall = { uri -> launchInstall(context, uri)?.let { message = it } },
                            onMessage = { message = it }
                        )
                    }
                }
            } else {
                DeviceScreen()
            }
          }
        }
    }

    message?.let { text ->
        AlertDialog(
            onDismissRequest = { message = null },
            containerColor = Panel,
            text = { Text(text, color = Color(0xFFD7D9DE), fontSize = 13.sp, lineHeight = 19.sp) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK", color = Accent) } }
        )
    }
}

@Composable
private fun DeviceScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("local_build_history", 0) }
    val client = remember { BuildClient(context) }
    val handler = remember { Handler(Looper.getMainLooper()) }
    val clipboardManager = LocalClipboardManager.current
    var selectedFile by remember { mutableStateOf<Uri?>(null) }
    var selectedName by remember { mutableStateOf("") }
    var repositoryUrl by remember { mutableStateOf("") }
    var repositoryBranch by remember { mutableStateOf("main") }
    val secure = remember { SecureStore(context) }
    val signingManager = remember { SigningManager(context) }
    var githubToken by remember { mutableStateOf(secure.get("github_token").orEmpty()) }
    var signingProfiles by remember { mutableStateOf(signingManager.list()) }
    var selectedTask by remember { mutableStateOf(BuildTask.DEBUG_APK) }
    var workspaceProject by remember { mutableStateOf<File?>(null) }
    var cleanFirst by remember { mutableStateOf(false) }
    var selectedProfileId by remember { mutableStateOf<String?>(null) }
    var sourceRepoLabel by remember { mutableStateOf("Local project ZIP") }
    var sourceRefLabel by remember { mutableStateOf("device") }
    var repositoryZip by remember { mutableStateOf<File?>(null) }
    var repositoryInfo by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("Local builder ready") }
    var details by remember { mutableStateOf("Install the build tools once, then compile Android projects directly on this phone.") }
    var busy by remember { mutableStateOf(false) }
    var setupReady by remember { mutableStateOf(client.toolchainReady()) }
    var selectedTab by remember { mutableStateOf("Build") }
    var history by remember { mutableStateOf(loadHistory(prefs.getString("runs", "[]").orEmpty())) }
    var logsText by remember { mutableStateOf<String?>(null) }
    var logTitle by remember { mutableStateOf("Build logs") }
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var liveLog by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val feelView = LocalView.current
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectedFile = uri
            repositoryZip = null
            sourceRepoLabel = "Local project ZIP"
            sourceRefLabel = "device"
            selectedName = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "android-project.zip"
            status = "Project selected"
            details = selectedName
        }
    }

    fun saveRun(run: BuildRun) {
        history = (listOf(run) + history).distinctBy { it.id }.sortedByDescending { it.createdAt }.take(200)
        prefs.edit().putString("runs", encodeHistory(history)).apply()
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
                        Text("DEVICE BUILDER", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    }
                }
                Spacer(Modifier.weight(1f))
                Surface(color = Color(0xFF263322), shape = RoundedCornerShape(50)) {
                    Text("ON-DEVICE", Modifier.padding(horizontal = 11.dp, vertical = 7.dp), color = Accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }

            Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("Build", "Projects", "History", "APKs", "Publish", "Health", "Tools", "Terminal").forEach { tab ->
                    val selected = selectedTab == tab
                    Surface(Modifier.weight(1f).clickable { selectedTab = tab }, color = if (selected) Accent else Color.Transparent, shape = RoundedCornerShape(11.dp)) {
                        Row(Modifier.padding(vertical = 11.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Icon(when (tab) { "Build" -> Icons.Default.Build; "Projects" -> Icons.Default.FolderOpen; "History" -> Icons.Default.History; "APKs" -> Icons.Default.Apps; "Publish" -> Icons.Default.Publish; "Terminal" -> Icons.Default.Terminal; "Health" -> Icons.Default.Analytics; else -> Icons.Default.Settings }, null, tint = if (selected) Ink else Muted, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(tab, color = if (selected) Ink else Muted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            if (tab == "History" && history.isNotEmpty()) Text(" ${history.size}", color = if (selected) Ink else Accent, fontSize = 10.sp)
                        }
                    }
                }
            }

            if (selectedTab == "APKs") {
                ApkLibraryScreen(onMessage = { message = it })
            } else if (selectedTab == "Publish") {
                PublishManagerScreen(onMessage = { message = it })
            } else if (selectedTab == "Build") {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("Build on your phone.", color = Color.White, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold)
                    Text("Gradle compilation runs locally on this Android device. To use GitHub Actions instead, open the GitHub tab and run a workflow.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
                }

                SectionCard("01  LOCAL BUILD TOOLS", if (setupReady) "JDK 17, Android SDK API 35 and ARM64 build-tools are installed in this app's private storage." else "One-time setup downloads the Android ARM64 toolchain (approximately 300 MB). Builds and APKs remain on this phone.") {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(if (setupReady) Icons.Default.CheckCircle else Icons.Default.Download, null, tint = if (setupReady) Accent else Color(0xFFFFC66D))
                        Text(if (setupReady) "Toolchain installed" else "Toolchain not installed", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                    if (!setupReady) {
                        Button(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    status = "Installing local build tools"
                                    details = "Downloading JDK, Android SDK and ARM64 build tools…"
                                    liveLog = ""
                                    try {
                                        client.installToolchain { line ->
                                            handler.post {
                                                status = "Setting up local toolchain"
                                                liveLog = (liveLog + line + "\n").takeLast(5000)
                                                details = line
                                            }
                                        }
                                        setupReady = client.toolchainReady()
                                        status = if (setupReady) "Local build engine ready" else "Toolchain setup incomplete"
                                        details = if (setupReady) "This phone is ready to compile Android projects." else "Setup did not complete. Open setup logs for details."
                                    } catch (e: Exception) {
                                        status = "Toolchain setup failed"
                                        details = e.message ?: "Could not install local build tools."
                                    } finally { busy = false }
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                        ) {
                            if (busy) CircularProgressIndicator(Modifier.size(17.dp), color = Ink, strokeWidth = 2.dp)
                            else Icon(Icons.Default.Download, null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (busy) "Installing tools…" else "Install Build Tools", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        OutlinedButton(onClick = { selectedTab = "Build" }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Verified, null, tint = Accent)
                            Spacer(Modifier.width(7.dp))
                            Text("Ready for local builds", color = Accent)
                        }
                    }
                    if (liveLog.isNotBlank()) {
                        Text(liveLog.takeLast(1600), color = Muted, fontSize = 10.sp, lineHeight = 14.sp, maxLines = 8)
                    }
                }

                SectionCard("02  CONNECT GITHUB REPOSITORY", "Paste a repository URL and branch. The source ZIP is downloaded to this phone; Gradle compilation stays on-device.") {
                    OutlinedTextField(
                        value = repositoryUrl,
                        onValueChange = { repositoryUrl = it; repositoryZip = null; repositoryInfo = null },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("GitHub repository URL") },
                        placeholder = { Text("https://github.com/owner/repo") },
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = Accent, unfocusedBorderColor = Muted, focusedLabelColor = Accent, unfocusedLabelColor = Muted)
                    )
                    OutlinedTextField(
                        value = repositoryBranch,
                        onValueChange = { repositoryBranch = it; repositoryZip = null; repositoryInfo = null },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Branch") },
                        placeholder = { Text("main") },
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = Accent, unfocusedBorderColor = Muted, focusedLabelColor = Accent, unfocusedLabelColor = Muted)
                    )
                    OutlinedTextField(
                        value = githubToken,
                        onValueChange = { githubToken = it; repositoryZip = null; repositoryInfo = null },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("GitHub token (private repos only)") },
                        placeholder = { Text("Optional for public repositories; saved encrypted") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = Accent, unfocusedBorderColor = Muted, focusedLabelColor = Accent, unfocusedLabelColor = Muted)
                    )
                    GitHubBrowser(
                        token = githubToken,
                        onTokenValidated = { secure.put("github_token", it) },
                        onPick = { repoName, ref ->
                            repositoryUrl = "https://github.com/$repoName"
                            repositoryBranch = ref
                            repositoryZip = null
                            repositoryInfo = null
                        }
                    )
                    if (githubToken.isNotBlank()) {
                        TextButton(onClick = { githubToken = ""; secure.remove("github_token") }) { Text("Forget saved token", color = Muted, fontSize = 11.sp) }
                    }
                    Button(
                        onClick = {
                            scope.launch {
                                busy = true
                                status = "Connecting to GitHub"
                                details = "Downloading selected branch source…"
                                try {
                                    repositoryZip = client.downloadRepositoryZip(repositoryUrl, repositoryBranch, githubToken) { line ->
                                        handler.post { details = line; liveLog = (liveLog + line + "\n").takeLast(5000) }
                                    }
                                    selectedFile = null
                                    if (githubToken.isNotBlank()) secure.put("github_token", githubToken)
                                    sourceRepoLabel = repositoryUrl.removePrefix("https://github.com/").trimEnd('/')
                                    sourceRefLabel = repositoryBranch.trim().ifBlank { "main" }.let { if (it.length >= 40) it.take(7) else it }
                                    selectedName = repositoryUrl.trimEnd('/').substringAfterLast('/').ifBlank { "github-project" } + "-" + repositoryBranch + ".zip"
                                    repositoryInfo = inspectRepositoryZip(repositoryZip!!)
                                    status = "GitHub repository connected"
                                    details = "Source ZIP saved on this phone. Project details detected below. Tap Build APK to compile this exact downloaded source locally."
                                } catch (e: Exception) {
                                    status = "GitHub connection failed"
                                    details = e.message ?: "Could not download repository."
                                } finally { busy = false }
                            }
                        },
                        enabled = !busy && repositoryUrl.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                    ) {
                        if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = Ink, strokeWidth = 2.dp)
                        else Icon(Icons.Default.Link, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (busy) "Connecting…" else "Connect GitHub Repository", fontWeight = FontWeight.Bold)
                    }
                    if (repositoryZip != null) {
                        Text("Downloaded to this phone: $selectedName", color = Accent, fontSize = 12.sp)
                        repositoryInfo?.let { info ->
                            Column(Modifier.fillMaxWidth().background(Color(0xFF111318), RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("REPOSITORY DETAILS", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                Text(info, color = Color.White, fontSize = 11.sp, lineHeight = 16.sp)
                            }
                        }
                    }
                }

                SectionCard("03  OR SELECT PROJECT ZIP", "Choose an Android project ZIP. Gradle Wrapper is optional — if it is missing, the builder downloads a compatible Gradle version automatically.") {
                    OutlinedButton(onClick = { picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Default.FolderOpen, null, tint = Accent)
                        Spacer(Modifier.width(8.dp))
                        Text(if (selectedFile == null) "Choose project ZIP" else "Change project ZIP", color = Color.White)
                    }
                    if (selectedFile != null) Text(selectedName, color = Accent, fontSize = 12.sp)
                }

                SectionCard("04  BUILD OPTIONS", "Choose what to build. Release builds are signed with your selected profile.") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        BuildTask.values().forEach { task ->
                            val on = selectedTask == task
                            Surface(Modifier.weight(1f).clickable { selectedTask = task }, color = if (on) Accent else Color(0xFF111318), shape = RoundedCornerShape(10.dp)) {
                                Text(task.label, Modifier.padding(vertical = 10.dp, horizontal = 4.dp), color = if (on) Ink else Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            }
                        }
                    }
                    TextButton(onClick = { cleanFirst = !cleanFirst }) {
                        Text(if (cleanFirst) "☑ Run clean first" else "☐ Run clean first", color = Accent, fontSize = 12.sp)
                    }
                    workspaceProject?.let { wp ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Building editable project: ${wp.name}", color = Accent, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { workspaceProject = null }) { Text("Use ZIP/GitHub instead", color = Muted, fontSize = 11.sp) }
                        }
                    }
                    if (selectedTask.releaseLike) {
                        if (signingProfiles.isEmpty()) {
                            Text("No signing profile yet. Open Tools → Signing to create or import one; otherwise the release output is unsigned.", color = Color(0xFFFFC66D), fontSize = 11.sp)
                        } else {
                            Text("Sign with:", color = Muted, fontSize = 11.sp)
                            signingProfiles.forEach { p ->
                                val on = (selectedProfileId ?: signingProfiles.first().id) == p.id
                                Surface(Modifier.fillMaxWidth().clickable { selectedProfileId = p.id }, color = if (on) Color(0xFF263322) else Color(0xFF111318), shape = RoundedCornerShape(10.dp)) {
                                    Text((if (on) "● " else "○ ") + p.name + "  (" + p.alias + ")", Modifier.padding(11.dp), color = if (on) Accent else Color.White, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = {
                        val uri = selectedFile
                        val sourceZip = repositoryZip
                        val workspace = workspaceProject
                        if (uri == null && sourceZip == null && workspace == null) return@Button
                        scope.launch {
                            busy = true
                            status = "Building locally on this phone"
                            details = "Extracting source and running Gradle ${selectedTask.gradleTask}…"
                            liveLog = ""
                            try {
                                val options = BuildOptions(
                                    task = selectedTask,
                                    signing = if (selectedTask.releaseLike) signingProfiles.firstOrNull { it.id == (selectedProfileId ?: signingProfiles.firstOrNull()?.id) } else null,
                                    sourceRepo = if (workspace != null) "Workspace project" else sourceRepoLabel,
                                    sourceRef = if (workspace != null) workspace.name else sourceRefLabel,
                                    workspace = workspace,
                                    cleanFirst = cleanFirst
                                )
                                val run = if (workspace != null) client.start({ null }, workspace.name, history.size + 1, options) { line ->
                                    handler.post {
                                        liveLog = (liveLog + line + "\n").takeLast(7000)
                                        details = line.take(180)
                                    }
                                } else if (sourceZip != null) client.start(sourceZip, selectedName.ifBlank { "github-project.zip" }, history.size + 1, options) { line ->
                                    handler.post {
                                        liveLog = (liveLog + line + "\n").takeLast(7000)
                                        details = line.take(180)
                                    }
                                } else client.start(uri!!, selectedName.ifBlank { "android-project.zip" }, history.size + 1, options) { line ->
                                    handler.post { liveLog = (liveLog + line + "\n").takeLast(7000); details = line.take(180) }
                                }
                                saveRun(run)
                                status = if (run.conclusion == "success") "Build successful" else "Build failed"
                                UiFeel.result(feelView, run.conclusion == "success")
                                details = if (run.conclusion == "success") "${selectedTask.label} built on this phone. Open History to save it to Downloads." else "Compilation failed. Open History → Logs to inspect the error and the diagnosis."
                                selectedTab = "History"
                            } catch (e: Exception) {
                                status = "Build failed"
                                details = e.message ?: "Local build failed."
                            } finally { busy = false }
                        }
                    },
                    enabled = !busy && setupReady && (selectedFile != null || repositoryZip != null || workspaceProject != null),
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ink) else Icon(Icons.Default.RocketLaunch, null)
                    Spacer(Modifier.width(9.dp))
                    Text(if (busy) "Working on device…" else "Build APK on this phone", fontWeight = FontWeight.Bold)
                }

                SectionCard("LOCAL BUILD STATUS", status) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        if (busy) CircularProgressIndicator(Modifier.size(17.dp), color = Accent, strokeWidth = 2.dp)
                        else Icon(Icons.Default.Info, null, tint = Accent)
                        Text(details, color = Color.White, fontSize = 12.sp, lineHeight = 18.sp)
                    }
                    if (liveLog.isNotBlank()) {
                        TextButton(onClick = { logTitle = "Live build output"; logsText = liveLog }) {
                            Icon(Icons.Default.Terminal, null, tint = Accent, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("View live output", color = Accent)
                        }
                    }
                }
            } else if (selectedTab == "Projects") {
                ProjectsTab(
                    client = client,
                    activeProject = workspaceProject,
                    onImportCurrent = {
                        val zip = repositoryZip
                        val uri = selectedFile
                        val label = selectedName.ifBlank { "project" }
                        val dir = when {
                            zip != null -> client.importToWorkspace({ zip.inputStream() }, label)
                            uri != null -> client.importToWorkspace({ context.contentResolver.openInputStream(uri) }, label)
                            else -> error("Select a ZIP or connect a GitHub repository on the Build tab first.")
                        }
                        "Imported as ${dir.name}"
                    },
                    onUseForBuild = { project ->
                        workspaceProject = project
                        if (project != null) { selectedTab = "Build"; message = "Build tab will now compile ${project.name} in place." }
                    },
                    onMessage = { message = it }
                )
            } else if (selectedTab == "Terminal") {
                TerminalTab(workspaceProject = workspaceProject)
            } else if (selectedTab == "Health") {
                CrashPerformanceScreen()
            } else if (selectedTab == "Tools") {
                ToolsTab(
                    profiles = signingProfiles,
                    onProfilesChanged = { signingProfiles = signingManager.list() },
                    historyJson = { encodeHistory(history) },
                    onHistoryRestored = { json ->
                        val restored = loadHistory(json)
                        history = (restored + history).distinctBy { it.id }.sortedByDescending { it.createdAt }.take(200)
                        prefs.edit().putString("runs", encodeHistory(history)).apply()
                    },
                    onMessage = { message = it }
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Build history", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
                        Text("Local build logs and APKs stored on this phone.", color = Muted, fontSize = 12.sp)
                    }
                    IconButton(onClick = { history = loadHistory(prefs.getString("runs", "[]").orEmpty()) }) {
                        Icon(Icons.Default.Refresh, null, tint = Accent)
                    }
                }
                if (history.isEmpty()) {
                    SectionCard("NO BUILDS YET", "Your phone's local build history will appear here.") {
                        Icon(Icons.Default.Inventory2, null, tint = Accent, modifier = Modifier.size(30.dp))
                        Text("Install tools, select a project ZIP and start your first local build.", color = Muted, fontSize = 12.sp)
                    }
                } else {
                    history.forEach { run ->
                        BuildHistoryCard(
                            run = run,
                            downloading = downloadingId == run.id,
                            onAskAi = {
                                scope.launch {
                                    val key = secure.get("anthropic_key")
                                    if (key.isNullOrBlank()) {
                                        message = "Add your Anthropic API key in Tools → AI assistant first."
                                        return@launch
                                    }
                                    downloadingId = run.id
                                    logTitle = "AI suggestion · build #${run.number}"
                                    logsText = try {
                                        val log = client.logs(run.id)
                                        AiAssistant(key).explainFailure(log, BuildDiagnostics.analyze(log))
                                    } catch (e: Exception) { e.message ?: "AI request failed." }
                                    downloadingId = null
                                }
                            },
                            onDetails = {
                                scope.launch {
                                    logTitle = "Build #${run.number} output details"
                                    logsText = try { client.analyze(run.id).toReport() } catch (e: Exception) { e.message ?: "Could not analyze the output." }
                                }
                            },
                            onLogs = {
                                scope.launch {
                                    logTitle = "Build #${run.number} logs"
                                    logsText = try { client.logs(run.id) } catch (e: Exception) { e.message ?: "Could not load logs." }
                                }
                            },
                            onDownload = {
                                scope.launch {
                                    downloadingId = run.id
                                    try {
                                        val apk = client.downloadApk(run.id)
                                        val conflict = if (apk.installable) runCatching { client.analyze(run.id) }.getOrNull()?.conflict else null
                                        message = "Saved to Downloads/Brawl SSR: ${apk.displayName}"
                                        if (!apk.installable) {
                                            message = "AAB saved to Downloads/Brawl SSR: ${apk.displayName}. Upload it to the Play Console; AABs cannot be installed directly."
                                        } else if (conflict != null) {
                                            message = "Saved to Downloads/Brawl SSR: ${apk.displayName}\n\n⚠ $conflict"
                                        } else if (android.os.Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                                            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                                            message = "Allow install unknown apps, then tap Download again."
                                        } else {
                                            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(apk.uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                        }
                                    } catch (e: Exception) { message = e.message ?: "APK download failed." }
                                    finally { downloadingId = null }
                                }
                            }
                        )
                    }
                }
            }
            Text("Connect a public or private GitHub repo (private repos need a token), or pick a ZIP. Source, build logs, history and APKs are handled on this phone; APK downloads go to Downloads/Brawl SSR.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
        }
    }

    logsText?.let { text ->
        AlertDialog(onDismissRequest = { logsText = null }, containerColor = Panel,
            title = { Text(logTitle, color = Color.White, fontWeight = FontWeight.SemiBold) },
            text = { Text(text, color = Color(0xFFD7D9DE), fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { clipboardManager.setText(AnnotatedString(text)) }) {
                        Icon(Icons.Default.ContentCopy, null, tint = Accent, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Copy logs", color = Accent)
                    }
                    TextButton(onClick = { logsText = null }) { Text("Close", color = Accent) }
                }
            })
    }
    message?.let { msg ->
        AlertDialog(onDismissRequest = { message = null }, containerColor = Panel,
            title = { Text("Brawl SSR Builder", color = Color.White) }, text = { Text(msg, color = Muted) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK", color = Accent) } })
    }
}

@Composable
private fun BuildHistoryCard(run: BuildRun, downloading: Boolean, onLogs: () -> Unit, onDetails: () -> Unit, onAskAi: () -> Unit, onDownload: () -> Unit) {
    val done = run.status == "completed"
    val success = run.conclusion == "success"
    val state = if (success) "SUCCESS" else if (done) "FAILED" else run.status.uppercase()
    val stateColor = if (success) Accent else Color(0xFFFF8585)
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(17.dp)).padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Build #${run.number}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(run.title, color = Muted, fontSize = 11.sp)
                val taskLabel = runCatching { BuildTask.valueOf(run.task).label }.getOrDefault("Debug APK")
                Text("$taskLabel · ${run.sourceRepo} @ ${run.sourceRef}", color = Muted, fontSize = 10.sp)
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
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onLogs, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
                Icon(Icons.Default.Terminal, null, modifier = Modifier.size(14.dp), tint = Accent)
                Spacer(Modifier.width(5.dp))
                Text("Logs", fontSize = 11.sp, color = Color.White)
            }
            OutlinedButton(onClick = if (success) onDetails else onAskAi, enabled = (success || done) && !downloading, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
                Icon(if (success) Icons.Default.Info else Icons.Default.Build, null, modifier = Modifier.size(14.dp), tint = Accent)
                Spacer(Modifier.width(5.dp))
                Text(if (success) "Details" else "Ask AI", fontSize = 11.sp, color = Color.White)
            }
            Button(onClick = onDownload, enabled = success && !downloading, modifier = Modifier.weight(1.35f), shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink, disabledContainerColor = Color(0xFF34373E), disabledContentColor = Muted)) {
                if (downloading) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Ink) else Icon(Icons.Default.Download, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(5.dp))
                Text(if (downloading) "Saving…" else "Download", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun SectionCard(title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(17.dp)).padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        Text(subtitle, color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
        content()
    }
}


private fun inspectRepositoryZip(file: File): String = try {
    ZipFile(file).use { zip ->
        val entries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
        val gradleFiles = entries.map { it.name.substringAfter('/', it.name) }
            .filter { it.endsWith("build.gradle") || it.endsWith("build.gradle.kts") || it.endsWith("settings.gradle") || it.endsWith("settings.gradle.kts") }
            .distinct()
        val manifests = entries.filter { it.name.endsWith("/src/main/AndroidManifest.xml") || it.name.endsWith("AndroidManifest.xml") }
        val modules = gradleFiles.filter { it.endsWith("build.gradle") || it.endsWith("build.gradle.kts") }
            .map { it.substringBeforeLast('/') }.filter { it.isNotBlank() }.distinct()
        val root = entries.firstOrNull { it.name.endsWith("/settings.gradle") || it.name.endsWith("/settings.gradle.kts") }
        val wrapperScript = entries.any { it.name.endsWith("/gradlew") }
        val wrapperJar = entries.any { it.name.endsWith("/gradle/wrapper/gradle-wrapper.jar") }
        val wrapper = wrapperScript && wrapperJar
        buildString {
            appendLine("Files in source ZIP: ${entries.size}")
            appendLine("Gradle build files: ${gradleFiles.size}")
            appendLine("Detected modules: ${modules.joinToString().ifBlank { "Not detected" }}")
            appendLine("Settings file: ${root?.name?.substringAfter('/', root.name) ?: "Not found"}")
            append("Gradle wrapper: ${if (wrapper) "Complete" else "Missing/incomplete — builder will download the compatible Gradle distribution automatically"}")
            if (manifests.isNotEmpty()) appendLine().append("Android manifest: Present")
            else appendLine().append("Android manifest: Not found")
        }.trim()
    }
} catch (e: Exception) {
    "ZIP downloaded, but project inspection failed: ${e.message ?: "unknown error"}"
}

private fun formatDate(value: String): String = try {
    val input = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
    SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(input.parse(value.substringBefore('.').removeSuffix("Z")) ?: Date())
} catch (_: Exception) { value.take(10) }

internal fun loadHistory(raw: String): List<BuildRun> = try {
    val array = JSONArray(raw)
    buildList {
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            add(BuildRun(o.optString("id"), o.optInt("number"), o.optString("title"), o.optString("status"), o.optString("conclusion").takeIf { it != "null" && it.isNotBlank() }, o.optString("createdAt"), o.optString("updatedAt"), o.optString("sourceRepo"), o.optString("sourceRef"), o.optString("task").ifBlank { BuildTask.DEBUG_APK.name }))
        }
    }
} catch (_: Exception) { emptyList() }

internal fun encodeHistory(runs: List<BuildRun>): String {
    val array = JSONArray()
    runs.forEach { r ->
        array.put(JSONObject().put("id", r.id).put("number", r.number).put("title", r.title).put("status", r.status).put("conclusion", r.conclusion).put("createdAt", r.createdAt).put("updatedAt", r.updatedAt).put("sourceRepo", r.sourceRepo).put("sourceRef", r.sourceRef).put("task", r.task))
    }
    return array.toString()
}
