package com.brawlssr.builder

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
internal fun ApkLibraryScreen(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val library = remember { File(context.filesDir, "apk-library").apply { mkdirs() } }
    var apks by remember { mutableStateOf<List<Pair<File, ApkInfo>>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<ApkInfo?>(null) }

    fun refresh() {
        scope.launch {
            busy = true
            apks = withContext(Dispatchers.IO) {
                library.listFiles()?.filter { it.isFile && it.extension.equals("apk", true) }
                    ?.map { file -> file to ApkAnalyzer.analyze(context, file) }
                    ?.sortedWith(compareByDescending<Pair<File, ApkInfo>> { it.second.versionCode }.thenByDescending { it.first.lastModified() })
                    .orEmpty()
            }
            busy = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val name = (uri.lastPathSegment ?: "imported.apk").substringAfterLast('/').substringAfterLast(':')
                    .replace(Regex("[^A-Za-z0-9._-]"), "_").let { if (it.endsWith(".apk", true)) it else "$it.apk" }
                val destination = File(library, "${System.currentTimeMillis()}-$name")
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        destination.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("Could not read the selected APK.")
                }
                val info = withContext(Dispatchers.IO) { ApkAnalyzer.analyze(context, destination) }
                if (info.packageName == null) {
                    destination.delete()
                    onMessage("This file is not a readable Android APK.")
                } else {
                    onMessage("Added ${info.fileName} · ${info.versionName ?: "version unknown"}")
                    refresh()
                }
            } catch (e: Exception) {
                onMessage(e.message ?: "Could not import APK.")
            } finally { busy = false }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RowCard {
            Text("APK LIBRARY", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Text("Keep APK builds on this phone, inspect package/version/signature details, compare versions and install a saved build.", color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { picker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }, enabled = !busy, shape = RoundedCornerShape(10.dp)) {
                    androidx.compose.material3.Icon(Icons.Default.UploadFile, null)
                    Text(" Import APK")
                }
                OutlinedButton(onClick = ::refresh, enabled = !busy, shape = RoundedCornerShape(10.dp)) {
                    androidx.compose.material3.Icon(Icons.Default.Refresh, null)
                    Text(" Refresh")
                }
            }
            Text("${apks.size} APK file(s) stored locally", color = Muted, fontSize = 10.sp)
        }

        if (busy && apks.isEmpty()) Text("Loading APK library…", color = Muted, fontSize = 12.sp)
        if (!busy && apks.isEmpty()) {
            RowCard {
                Text("NO APKs SAVED", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text("Import an APK or download one from GitHub Cloud Builds. Imported files stay in this app's private storage.", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }

        apks.groupBy { it.second.packageName ?: it.first.name }.forEach { (packageName, versions) ->
            RowCard {
                Text(packageName, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                val highest = versions.maxByOrNull { it.second.versionCode }
                if (versions.size > 1) Text("VERSION COMPARISON · ${versions.size} builds", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                versions.forEach { (file, info) ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row {
                            Column(Modifier.weight(1f)) {
                                Text(info.versionName ?: "Unknown version", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text("versionCode ${info.versionCode} · ${String.format(Locale.US, "%.1f", info.sizeBytes / 1048576.0)} MB", color = Muted, fontSize = 10.sp)
                                Text(if (info.signed) if (info.debugSigned) "Debug signed" else "Release signed" else "Unsigned", color = if (info.signed) Accent else Danger, fontSize = 10.sp)
                                if (highest?.first == file) Text("Highest version code in library", color = Accent, fontSize = 9.sp)
                            }
                            OutlinedButton(onClick = { selected = info }, shape = RoundedCornerShape(9.dp)) { Text("Details", fontSize = 10.sp) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = {
                                try {
                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                                    launchInstall(context, uri)?.let(onMessage)
                                } catch (e: Exception) { onMessage(e.message ?: "Could not open installer.") }
                            }, enabled = info.signed && info.conflict == null, shape = RoundedCornerShape(9.dp)) {
                                androidx.compose.material3.Icon(Icons.Default.InstallMobile, null)
                                Text(" Install", fontSize = 10.sp)
                            }
                            OutlinedButton(onClick = {
                                if (file.delete()) { onMessage("APK deleted from library."); refresh() }
                                else onMessage("Could not delete APK.")
                            }, shape = RoundedCornerShape(9.dp)) {
                                androidx.compose.material3.Icon(Icons.Default.Delete, null, tint = Danger)
                                Text(" Delete", color = Danger, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    selected?.let { info ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { selected = null },
            containerColor = Panel,
            title = { Text("APK details", color = Color.White) },
            text = { Text(info.toReport(), color = Color(0xFFD7D9DE), fontSize = 12.sp, lineHeight = 18.sp) },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { selected = null }) { Text("Close", color = Accent) } }
        )
    }
}
