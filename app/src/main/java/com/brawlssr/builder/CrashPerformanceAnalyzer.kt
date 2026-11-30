package com.brawlssr.builder

import android.content.Context
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.io.File

private data class RuntimeFinding(val title: String, val detail: String, val severity: String)

private object RuntimeLogAnalyzer {
    fun analyze(log: String, packageName: String): List<RuntimeFinding> {
        val findings = mutableListOf<RuntimeFinding>()
        val lower = log.lowercase(Locale.ROOT)
        if (Regex("FATAL EXCEPTION|Fatal signal \\d+", RegexOption.IGNORE_CASE).containsMatchIn(log)) {
            val line = log.lineSequence().firstOrNull { it.contains("FATAL EXCEPTION", true) || it.contains("Fatal signal", true) }.orEmpty()
            val process = log.lineSequence().firstOrNull { it.contains("Process:", true) }.orEmpty()
            findings += RuntimeFinding("App crash detected", listOf(line, process).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "A fatal runtime error appears in the captured log." }, "Critical")
        }
        if (lower.contains("anr in ") || lower.contains("application not responding")) {
            findings += RuntimeFinding("Application Not Responding (ANR)", "The log contains an ANR marker. Check the main-thread stack and long-running work around the timestamp.", "Critical")
        }
        if (lower.contains("outofmemoryerror") || lower.contains("failed to allocate")) {
            findings += RuntimeFinding("Memory allocation failure", "The process may have exhausted its heap or native memory. Inspect large images, retained references and background allocations.", "Critical")
        }
        val skipped = Regex("Skipped (\\d+) frames").find(log)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (skipped != null && skipped >= 10) {
            findings += RuntimeFinding("UI frame drops", "Android reported $skipped skipped frames. Move expensive work off the main thread and reduce heavy layout or drawing work.", "Warning")
        }
        if (lower.contains("strictmode") || lower.contains("disk read") || lower.contains("disk write")) {
            findings += RuntimeFinding("Possible main-thread I/O", "StrictMode or disk I/O warnings were found. Move file and network operations to background dispatchers.", "Warning")
        }
        val gcCount = Regex("GC_FOR_ALLOC|Background concurrent copying GC|Explicit concurrent mark").findAll(log).count()
        if (gcCount >= 8) {
            findings += RuntimeFinding("Frequent garbage collection", "$gcCount GC-related log entries were captured. Check temporary object creation and memory churn.", "Info")
        }
        if (findings.isEmpty()) {
            findings += RuntimeFinding("No known crash/performance pattern found", "The available log did not match the built-in crash, ANR, memory or frame-drop rules. This does not prove the app is crash-free.", "Info")
        }
        if (packageName.isNotBlank() && !lower.contains(packageName.lowercase(Locale.ROOT))) {
            findings += RuntimeFinding("Log package not confirmed", "The captured text does not clearly identify $packageName. It may include system or other-app messages.", "Info")
        }
        return findings
    }
}

private data class RuntimeSnapshot(
    val pssMb: String,
    val javaHeapMb: String,
    val nativeHeapMb: String,
    val cpuSeconds: String,
    val processAge: String
)

private fun readRuntimeSnapshot(context: Context): RuntimeSnapshot {
    val pssMb = Debug.getPss() / 1024.0
    val runtime = Runtime.getRuntime()
    val javaHeapMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024.0 * 1024.0)
    val nativeHeapMb = Debug.getNativeHeapAllocatedSize() / (1024.0 * 1024.0)
    val cpuSeconds = Process.getElapsedCpuTime() / 1000.0
    val ageSeconds = ((SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 1000).coerceAtLeast(0)
    return RuntimeSnapshot(
        String.format(Locale.US, "%.1f MB", pssMb),
        String.format(Locale.US, "%.1f / %.1f MB", javaHeapMb, runtime.maxMemory() / (1024.0 * 1024.0)),
        String.format(Locale.US, "%.1f MB", nativeHeapMb),
        String.format(Locale.US, "%.1f s", cpuSeconds),
        if (ageSeconds < 60) "$ageSeconds s" else "${ageSeconds / 60}m ${ageSeconds % 60}s"
    )
}

@Composable
internal fun CrashPerformanceScreen() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var logText by remember { mutableStateOf("") }
    var findings by remember { mutableStateOf<List<RuntimeFinding>>(emptyList()) }
    var snapshot by remember { mutableStateOf(readRuntimeSnapshot(context)) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Paste a crash log or capture the device logcat to begin.") }

    fun analyze() {
        findings = RuntimeLogAnalyzer.analyze(logText, context.packageName)
        status = "Analysis complete · ${findings.size} finding(s)"
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Crash & Performance", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.SemiBold)
                Text("Runtime diagnostics for this device and app process", color = Muted, fontSize = 11.sp)
            }
            Icon(Icons.Default.Analytics, null, tint = Accent)
        }

        SectionCard("LIVE PROCESS METRICS", "Current process snapshot. Values are measurements at refresh time, not historical performance benchmarks.") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile("PSS memory", snapshot.pssMb, Modifier.weight(1f))
                MetricTile("Java heap", snapshot.javaHeapMb, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile("Native heap", snapshot.nativeHeapMb, Modifier.weight(1f))
                MetricTile("CPU time", snapshot.cpuSeconds, Modifier.weight(1f))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Process age · ${snapshot.processAge}", color = Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { snapshot = readRuntimeSnapshot(context) }) {
                    Icon(Icons.Default.Refresh, null, tint = Accent)
                    Text("Refresh", color = Accent)
                }
            }
        }

        SectionCard("CRASH LOG ANALYZER", "Paste Logcat, a crash stack trace, or use Capture logcat. Android may limit access to older or other-app logs; only the log text available to this app can be analyzed.") {
            OutlinedTextField(
                value = logText,
                onValueChange = { logText = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 6,
                maxLines = 12,
                placeholder = { Text("Paste FATAL EXCEPTION, ANR, OutOfMemoryError or Logcat output…") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                    focusedBorderColor = Accent, unfocusedBorderColor = Muted,
                    focusedLabelColor = Accent, unfocusedLabelColor = Muted
                )
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { analyze() },
                    enabled = logText.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Analyze logs", fontWeight = FontWeight.Bold) }
                TextButton(onClick = { clipboard.setText(AnnotatedString(logText)) }, enabled = logText.isNotBlank()) {
                    Icon(Icons.Default.ContentCopy, null, tint = Accent)
                    Text("Copy", color = Accent)
                }
            }
            Button(
                onClick = {
                    scope.launch {
                        busy = true
                        status = "Capturing accessible device logcat…"
                        try {
                            val captured = withContext(Dispatchers.IO) {
                                val outputFile = File(context.cacheDir, "runtime-logcat-capture.txt")
                                try {
                                    val process = ProcessBuilder("logcat", "-d", "-t", "4000")
                                        .redirectErrorStream(true)
                                        .redirectOutput(outputFile)
                                        .start()
                                    val finished = process.waitFor(8, TimeUnit.SECONDS)
                                    if (!finished) {
                                        process.destroyForcibly()
                                        error("Logcat capture timed out.")
                                    }
                                    outputFile.readText().takeLast(120000)
                                } finally { outputFile.delete() }
                            }
                            logText = captured
                            findings = RuntimeLogAnalyzer.analyze(captured, context.packageName)
                            status = "Captured accessible logcat · ${findings.size} finding(s)"
                        } catch (e: Exception) {
                            status = "Logcat capture unavailable: ${e.message ?: "permission or device restriction"}"
                        } finally { busy = false }
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Accent),
                shape = RoundedCornerShape(10.dp)
            ) { Text(if (busy) "Capturing…" else "Capture device logcat") }
            Text(status, color = Muted, fontSize = 10.sp)
        }

        if (findings.isNotEmpty()) {
            SectionCard("ANALYSIS RESULTS", "Rule-based hints. Confirm each finding against the full stack trace and reproduce the issue before changing code.") {
                findings.forEach { finding ->
                    val tint = when (finding.severity) {
                        "Critical" -> Color(0xFFFF7777)
                        "Warning" -> Color(0xFFFFC66D)
                        else -> Accent
                    }
                    Column(
                        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(10.dp)).padding(11.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(finding.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text(finding.severity.uppercase(), color = tint, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(finding.detail, color = Muted, fontSize = 11.sp, lineHeight = 16.sp)
                    }
                }
            }
        }
        Text("Limits: this is a local heuristic analyzer, not a full profiler or Play Console crash service. CPU time and memory are current-process snapshots; frame-drop and crash findings depend on accessible logs.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
    }
}

@Composable
private fun MetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier.background(Panel, RoundedCornerShape(10.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(label.uppercase(), color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        Text(value, color = Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
    }
}
