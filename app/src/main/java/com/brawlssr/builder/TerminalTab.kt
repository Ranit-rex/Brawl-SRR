package com.brawlssr.builder

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

@Composable
internal fun TerminalTab(workspaceProject: File?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var command by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("Brawl SSR local terminal\nType a command and tap Run.\n") }
    var running by remember { mutableStateOf(false) }
    val workingDir = remember(workspaceProject) {
        workspaceProject?.takeIf { it.isDirectory } ?: context.filesDir
    }

    fun runCommand(raw: String) {
        val value = raw.trim()
        if (value.isBlank() || running) return
        if (value == "clear") {
            output = ""
            command = ""
            return
        }
        command = ""
        output += "\n$ $value\n"
        running = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val log = File(context.cacheDir, "terminal-${System.currentTimeMillis()}.log")
                var process: Process? = null
                try {
                    process = ProcessBuilder("sh", "-c", value)
                        .directory(workingDir)
                        .redirectErrorStream(true)
                        .redirectOutput(log)
                        .start()
                    val finished = process.waitFor(2, TimeUnit.MINUTES)
                    if (!finished) {
                        process.destroyForcibly()
                        "Command timed out after 2 minutes."
                    } else {
                        val text = log.takeIf { it.exists() }?.readText()?.takeLast(24000).orEmpty()
                        (if (text.isBlank()) "(no output)\n" else text) + "\n[exit code: ${process.exitValue()}]"
                    }
                } catch (e: Exception) {
                    "Terminal error: ${e.message ?: e.javaClass.simpleName}"
                } finally {
                    process?.let { if (it.isAlive) it.destroyForcibly() }
                    log.delete()
                }
            }
            output = (output + result + "\n").takeLast(30000)
            running = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Terminal", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
                Text("Local shell · commands run on this Android device", color = Muted, fontSize = 12.sp)
            }
            Icon(Icons.Default.Terminal, null, tint = Accent, modifier = Modifier.size(28.dp))
        }
        SectionCard("WORKING DIRECTORY", workingDir.absolutePath) {
            Text(
                if (workspaceProject != null) "Commands run inside the selected editable project." else "No project selected. Commands run inside Brawl SSR's private app storage.",
                color = Muted, fontSize = 11.sp
            )
        }
        SectionCard("COMMAND", "Run shell commands using Android's app-private permissions. There is no root access or interactive TTY.") {
            OutlinedTextField(
                value = command,
                onValueChange = { command = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !running,
                label = { Text("Enter command") },
                placeholder = { Text("pwd, ls -la, git status…") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                    focusedBorderColor = Accent, unfocusedBorderColor = Muted,
                    focusedLabelColor = Accent, unfocusedLabelColor = Muted
                )
            )
            Button(
                onClick = { runCommand(command) },
                enabled = !running && command.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
            ) {
                if (running) CircularProgressIndicator(Modifier.size(17.dp), color = Ink, strokeWidth = 2.dp)
                else Icon(Icons.Default.PlayArrow, null)
                Spacer(Modifier.width(7.dp))
                Text(if (running) "Running…" else "Run command", fontWeight = FontWeight.Bold)
            }
            Text("Tip: type clear to clear output. Each command runs in a fresh shell; interactive programs and persistent cd are not supported.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
        }
        SectionCard("OUTPUT", "Latest terminal output") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("SESSION", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = { clipboard.setText(AnnotatedString(output)) }) {
                    Icon(Icons.Default.ContentCopy, "Copy output", tint = Accent)
                }
                TextButton(onClick = { output = "" }) { Text("Clear", color = Muted) }
            }
            Box(
                Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 440.dp)
                    .background(Color(0xFF090C10), RoundedCornerShape(10.dp)).padding(12.dp)
            ) {
                Text(output, color = Color(0xFFD7E0D0), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }
        Text(
            "Security: commands execute as the Brawl SSR app user, not as root. Only run commands and project scripts you trust.",
            color = Color(0xFFFFC66D), fontSize = 10.sp, lineHeight = 15.sp
        )
    }
}
