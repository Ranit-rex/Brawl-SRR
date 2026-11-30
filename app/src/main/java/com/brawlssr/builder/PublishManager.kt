package com.brawlssr.builder

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

private data class BundleCheck(val fileName: String, val size: Long, val hasManifest: Boolean, val hasDex: Boolean, val signed: Boolean, val signatureFiles: List<String>) {
    val structurallyValid: Boolean get() = hasManifest && hasDex
}

@Composable
internal fun PublishManagerScreen(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bundle by remember { mutableStateOf<BundleCheck?>(null) }
    var appId by remember { mutableStateOf("") }
    var versionName by remember { mutableStateOf("") }
    var versionCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf("Choose a release .aab file to run a local preflight check.") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val result = withContext(Dispatchers.IO) {
                    val temp = File(context.cacheDir, "publish-check-${System.currentTimeMillis()}.aab")
                    try {
                        context.contentResolver.openInputStream(uri)?.use { input -> temp.outputStream().use { input.copyTo(it) } }
                            ?: error("Could not read the selected bundle.")
                        ZipFile(temp).use { zip ->
                            val names = zip.entries().asSequence().map { it.name }.toList()
                            val sigs = names.filter { it.startsWith("META-INF/") && (it.endsWith(".RSA", true) || it.endsWith(".DSA", true) || it.endsWith(".EC", true) || it.endsWith(".SF", true)) }
                            BundleCheck(temp.name, temp.length(), names.contains("base/manifest/AndroidManifest.xml"), names.any { it.startsWith("base/dex/") && it.endsWith(".dex") }, sigs.any { it.endsWith(".RSA", true) || it.endsWith(".DSA", true) || it.endsWith(".EC", true) }, sigs)
                        }
                    } finally { temp.delete() }
                }
                bundle = result
                report = buildString {
                    appendLine(if (result.structurallyValid) "Bundle structure looks valid." else "Bundle is missing required Android App Bundle entries.")
                    appendLine("Manifest entry: ${if (result.hasManifest) "found" else "MISSING"}")
                    appendLine("DEX payload: ${if (result.hasDex) "found" else "MISSING"}")
                    appendLine("JAR signature files: ${if (result.signed) "found" else "not detected"}")
                    append("File size: ${"%.1f".format(result.size / 1048576.0)} MB")
                }
            } catch (e: Exception) { report = e.message ?: "Bundle inspection failed."; bundle = null }
            finally { busy = false }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("PLAY STORE RELEASE CENTER", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
            Text("Prepare and inspect an Android App Bundle before uploading it to Google Play. This tool does not publish to Play Console.", color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
        SectionCard("01  RELEASE DETAILS", "Keep these release identifiers consistent with your app's Gradle configuration and Play Console track.") {
            OutlinedTextField(value = appId, onValueChange = { appId = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Application ID (e.g. com.example.app)") })
            OutlinedTextField(value = versionName, onValueChange = { versionName = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Version name (e.g. 1.0.0)") })
            OutlinedTextField(value = versionCode, onValueChange = { versionCode = it.filter(Char::isDigit) }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Version code (integer)") })
            Text("Before every update, increase versionCode. Application ID must match the existing Play Store app.", color = Muted, fontSize = 11.sp)
        }
        SectionCard("02  APP BUNDLE PREFLIGHT", "Select the exact .aab file you plan to upload. The local check inspects ZIP structure and signature-file presence; it is not a substitute for Google's bundletool validation or Play Console checks.") {
            Button(onClick = { picker.launch(arrayOf("application/octet-stream", "application/zip", "*/*")) }, enabled = !busy, shape = RoundedCornerShape(10.dp)) {
                Text(if (busy) "Checking bundle…" else if (bundle == null) "Choose release AAB" else "Choose another AAB")
            }
            bundle?.let {
                Text(it.fileName, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(if (it.structurallyValid) "Required bundle entries found" else "Bundle structure check failed", color = if (it.structurallyValid) Accent else Danger, fontSize = 11.sp)
                Text(if (it.signed) "Signature files detected" else "No recognised JAR signature files detected", color = if (it.signed) Accent else Color(0xFFFFC66D), fontSize = 11.sp)
            }
            Text(report, color = Muted, fontSize = 11.sp, lineHeight = 17.sp)
        }
        SectionCard("03  RELEASE CHECKLIST", "Complete these checks in your project and Play Console before rollout.") {
            listOf(
                "Release AAB built with the intended release signing key",
                "Application ID matches the existing Play Store listing",
                "Version code is higher than the last uploaded release",
                "Store listing, screenshots, icon and feature graphic are ready",
                "Data safety, content rating and privacy policy are reviewed",
                "Internal testing track is checked before production rollout"
            ).forEach { item -> Text("•  $item", color = Color.White, fontSize = 11.sp, lineHeight = 17.sp) }
            val ready = appId.contains('.') && versionName.isNotBlank() && (versionCode.toLongOrNull() ?: 0L) > 0L && bundle?.structurallyValid == true && bundle?.signed == true
            Text(if (ready) "Local preflight: details entered and bundle structure/signature files detected. Final validation is still required in Play Console." else "Local preflight incomplete: add release details and select a structurally valid, signed AAB.", color = if (ready) Accent else Color(0xFFFFC66D), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
