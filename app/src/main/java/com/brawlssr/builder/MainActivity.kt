package com.brawlssr.builder

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val Ink = Color(0xFF101114)
private val Panel = Color(0xFF1B1D22)
private val Accent = Color(0xFFB8F36B)
private val Muted = Color(0xFF9297A3)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(16,17,20)
        window.navigationBarColor = android.graphics.Color.rgb(16,17,20)
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Ink, surface = Panel)) { BuilderScreen() } }
    }
}

@Composable
private fun BuilderScreen() {
    var repo by remember { mutableStateOf("") }
    var branch by remember { mutableStateOf("main") }
    var token by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Ready to build") }
    var details by remember { mutableStateOf("Connect GitHub to start a build.") }
    var busy by remember { mutableStateOf(false) }
    var runUrl by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Surface(modifier = Modifier.fillMaxSize(), color = Ink) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(42.dp).background(Accent, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Terminal, null, tint = Ink)
                }
                Column {
                    Text("BRAWL SSR", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    Text("APK BUILDER", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                }
                Spacer(Modifier.weight(1f))
                Surface(color = Color(0xFF263322), shape = RoundedCornerShape(50)) {
                    Text("ANDROID", Modifier.padding(horizontal = 12.dp, vertical = 7.dp), color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Build an APK\nfrom any GitHub repo.", color = Color.White, fontSize = 31.sp, lineHeight = 37.sp, fontWeight = FontWeight.SemiBold)
                Text("Paste a repository, choose its branch, and let the cloud runner compile the Android project.", color = Muted, fontSize = 14.sp, lineHeight = 21.sp)
            }

            SectionCard("01  SOURCE REPOSITORY", "Public GitHub repository URL") {
                OutlinedTextField(value = repo, onValueChange = { repo = it }, modifier = Modifier.fillMaxWidth(), placeholder = { Text("https://github.com/owner/repository") }, singleLine = true, colors = fieldColors())
                OutlinedTextField(value = branch, onValueChange = { branch = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Branch or tag") }, singleLine = true, colors = fieldColors())
            }

            SectionCard("02  GITHUB ACCESS", "A fine grained token with Actions read and write, and repository contents read permission is required.") {
                OutlinedTextField(value = token, onValueChange = { token = it }, modifier = Modifier.fillMaxWidth(), label = { Text("GitHub token") }, placeholder = { Text("github_pat_…") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), colors = fieldColors())
                Text("Token stays in memory for this session and is not uploaded to the build runner.", color = Muted, fontSize = 11.sp)
            }

            Button(onClick = {
                scope.launch {
                    busy = true
                    status = "Starting build"
                    details = "Validating repository and dispatching the cloud build."
                    val result = BuildClient(token).start(repo, branch)
                    status = result.first
                    details = result.second
                    runUrl = result.third
                    busy = false
                }
            }, enabled = !busy && repo.isNotBlank() && token.isNotBlank(), modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)) {
                if (busy) CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.dp, color = Ink) else Icon(Icons.Default.Build, null)
                Spacer(Modifier.width(9.dp))
                Text(if (busy) "Starting…" else "Build APK", fontWeight = FontWeight.Bold)
            }

            SectionCard("BUILD STATUS", status) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Icon(if (busy) Icons.Default.Sync else Icons.Default.Info, null, tint = Accent)
                    Text(details, color = Color.White, fontSize = 13.sp)
                }
                runUrl?.let { TextButton(onClick = { /* workflow URL shown below */ }) { Text(it, color = Accent, fontSize = 11.sp) } }
            }

            Text("V1 supports Android Gradle projects with a Gradle build file. Build runs on GitHub Actions; this app does not compile code on your phone.", color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
        }
    }
}

@Composable
private fun SectionCard(title: String, subtitle: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(18.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
        Text(title, color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp)
        Text(subtitle, color = Muted, fontSize = 12.sp)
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
