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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
private fun ToolField(label: String, value: String, onChange: (String) -> Unit, secret: Boolean = false) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(label) },
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = Accent, unfocusedBorderColor = Muted, focusedLabelColor = Accent, unfocusedLabelColor = Muted)
    )
}

/** "Tools" tab: signing profiles (create / import / export / delete) and history backup & restore. */
@Composable
internal fun ToolsTab(
    profiles: List<SigningProfile>,
    onProfilesChanged: () -> Unit,
    historyJson: () -> String,
    onHistoryRestored: (String) -> Unit,
    onMessage: (String) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val signing = remember { SigningManager(context) }
    val backup = remember { BackupManager(context) }
    val secureStore = remember { SecureStore(context) }
    var busy by remember { mutableStateOf(false) }

    var name by remember { mutableStateOf("") }
    var alias by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var keyPassword by remember { mutableStateOf("") }
    var commonName by remember { mutableStateOf("") }
    var importUri by remember { mutableStateOf<Uri?>(null) }
    var importName by remember { mutableStateOf("") }
    var includeApks by remember { mutableStateOf(true) }

    val keystorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importUri = uri
            importName = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "keystore.jks"
            if (name.isBlank()) name = importName.substringBeforeLast('.')
        }
    }
    val restorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val result = backup.restore(uri)
                onHistoryRestored(result.historyJson)
                onMessage("Backup restored: ${result.logs} logs and ${result.artifacts} APK/AAB files.")
            } catch (e: Exception) { onMessage(e.message ?: "Restore failed.") } finally { busy = false }
        }
    }

    fun launchOp(block: suspend () -> String) {
        scope.launch {
            busy = true
            try { onMessage(block()) } catch (e: Exception) { onMessage(e.message ?: "Operation failed.") } finally { busy = false }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Tools", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
            Text("Release signing and backup. Everything stays on this phone.", color = Muted, fontSize = 12.sp)
        }

        SectionCard("SIGNING PROFILES", "Release APK/AAB builds are signed with the profile you pick on the Build tab. Passwords are encrypted with the Android Keystore. Export your keystore: uninstalling this app deletes it, and a lost key means you can never update your published app.") {
            if (profiles.isEmpty()) Text("No signing profiles yet.", color = Muted, fontSize = 12.sp)
            profiles.forEach { p ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${p.name}  ·  alias ${p.alias}  ·  ${p.storeType.uppercase()}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = !busy, onClick = { launchOp { "Keystore exported to Downloads/Brawl SSR: ${signing.exportKeystore(p).displayName}" } }, shape = RoundedCornerShape(10.dp)) {
                            Text("Export", color = Accent, fontSize = 11.sp)
                        }
                        TextButton(enabled = !busy, onClick = { signing.delete(p); onProfilesChanged() }) {
                            Text("Delete", color = Color(0xFFFF8585), fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        SectionCard("ADD SIGNING KEY", "Create a new key, or import an existing .jks / .p12 keystore. Needs the build tools installed (keytool).") {
            ToolField("Profile name", name, { name = it })
            ToolField("Key alias", alias, { alias = it })
            ToolField("Keystore password (min 6 chars)", password, { password = it }, secret = true)
            ToolField("Key password (import only; blank = same)", keyPassword, { keyPassword = it }, secret = true)
            ToolField("Certificate name (new keys only)", commonName, { commonName = it })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !busy,
                    onClick = {
                        launchOp {
                            signing.create(name, alias, password, commonName, 25)
                            onProfilesChanged()
                            password = ""
                            "Signing key created. Export it now and keep it safe."
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                ) { Text(if (busy) "Working…" else "Create new key", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                OutlinedButton(
                    enabled = !busy,
                    onClick = { keystorePicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) { Text(if (importUri == null) "Choose keystore…" else importName.take(18), color = Color.White, fontSize = 12.sp) }
            }
            if (importUri != null) {
                Button(
                    enabled = !busy,
                    onClick = {
                        val uri = importUri!!
                        launchOp {
                            signing.importKeystore(uri, importName, name, alias, password, keyPassword)
                            onProfilesChanged()
                            importUri = null
                            password = ""
                            keyPassword = ""
                            "Keystore imported and verified."
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                ) { Text("Import $importName", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
            }
        }

        var apiKey by remember { mutableStateOf("") }
        var hasKey by remember { mutableStateOf(!secureStore.get("anthropic_key").isNullOrBlank()) }
        SectionCard("AI ASSISTANT (OPTIONAL)", "Failed builds get an \"Ask AI\" button in History. It uses your own Anthropic API key, stored encrypted on this phone. Only the end of the build log is sent, with tokens removed. " + if (hasKey) "A key is saved." else "No key saved.") {
            ToolField("Anthropic API key", apiKey, { apiKey = it }, secret = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = apiKey.isNotBlank(),
                    onClick = { secureStore.put("anthropic_key", apiKey.trim()); apiKey = ""; hasKey = true; onMessage("API key saved.") },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                ) { Text("Save key", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                if (hasKey) TextButton(onClick = { secureStore.remove("anthropic_key"); hasKey = false }) { Text("Remove key", color = Color(0xFFFF8585), fontSize = 12.sp) }
            }
        }

        SectionCard("BACKUP & RESTORE", "Saves build history, logs and generated APK/AAB files to Downloads/Brawl SSR as a ZIP. Signing keys are not included; export them above.") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { includeApks = !includeApks }) {
                    Text(if (includeApks) "☑ Include APK/AAB files" else "☐ Include APK/AAB files", color = Accent, fontSize = 12.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !busy,
                    onClick = { launchOp { "Backup saved to Downloads/Brawl SSR: ${backup.export(historyJson(), includeApks).displayName}" } },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                ) { Text("Create backup", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                OutlinedButton(
                    enabled = !busy,
                    onClick = { restorePicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Restore backup", color = Color.White, fontSize = 12.sp) }
            }
        }
    }
}
