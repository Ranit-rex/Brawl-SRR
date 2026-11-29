package com.brawlssr.builder

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

data class ApkPreview(
    val file: File,
    val label: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val icon: Bitmap?,
    val sizeKb: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val permissions: List<String>,
    val activities: List<String>,
    val services: Int,
    val receivers: Int,
    val providers: Int,
    val abis: List<String>,
    val dexFiles: Int,
    val layoutFiles: Int,
    val layouts: List<Pair<String, UiNode>>,
    val signature: String,
    val conflict: String?
)

/** Reads an APK without installing it: manifest facts, icon, permissions, screens and decodable layouts. */
object ApkInspector {
    @Suppress("DEPRECATION")
    suspend fun load(context: Context, file: File): ApkPreview = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
            PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS
        val info = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: error("Android could not read this APK.")
        val app = info.applicationInfo ?: error("This APK has no application info.")
        app.sourceDir = file.absolutePath
        app.publicSourceDir = file.absolutePath

        val label = runCatching { app.loadLabel(pm).toString() }.getOrDefault(info.packageName)
        val icon = runCatching { app.loadIcon(pm).toBitmap(96, 96) }.getOrNull()

        var abis = emptyList<String>()
        var dex = 0
        var layoutFiles = 0
        ZipFile(file).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            abis = names.filter { it.startsWith("lib/") && it.count { c -> c == '/' } >= 2 }.map { it.split("/")[1] }.distinct()
            dex = names.count { it.matches(Regex("classes\\d*\\.dex")) }
            layoutFiles = names.count { it.startsWith("res/layout") && it.endsWith(".xml") }
        }

        // Compiled layouts can be decoded through the APK's own resource table when resource names were kept.
        val layouts = mutableListOf<Pair<String, UiNode>>()
        runCatching {
            val res = pm.getResourcesForApplication(app)
            val layoutNames = ZipFile(file).use { zip ->
                zip.entries().asSequence().map { it.name }
                    .filter { it.startsWith("res/layout") && it.endsWith(".xml") }
                    .map { it.substringAfterLast('/').removeSuffix(".xml") }
                    .distinct().toList()
            }
            for (name in layoutNames.take(14)) {
                val id = res.getIdentifier(name, "layout", info.packageName)
                if (id == 0) continue
                val parser = res.getLayout(id)
                val root = UiParsers.parseLayout(parser) { value ->
                    if (value.startsWith("@") && value.drop(1).all { it.isDigit() } && value.length > 1) {
                        runCatching { res.getText(value.drop(1).toInt()).toString() }.getOrDefault("")
                    } else value
                }
                if (root != null) layouts += name to root
            }
        }

        val analyzer = runCatching { ApkAnalyzer.analyze(context, file) }.getOrNull()
        val signature = when {
            analyzer == null -> "unknown"
            !analyzer.signed -> "unsigned"
            analyzer.debugSigned -> "debug key"
            else -> "release key"
        }
        ApkPreview(
            file = file,
            label = label,
            packageName = info.packageName,
            versionName = info.versionName ?: "?",
            versionCode = PackageInfoCompat.getLongVersionCode(info),
            icon = icon,
            sizeKb = file.length() / 1024,
            minSdk = app.minSdkVersion,
            targetSdk = app.targetSdkVersion,
            permissions = info.requestedPermissions?.toList().orEmpty(),
            activities = info.activities?.map { it.name.substringAfterLast('.') }.orEmpty(),
            services = info.services?.size ?: 0,
            receivers = info.receivers?.size ?: 0,
            providers = info.providers?.size ?: 0,
            abis = abis,
            dexFiles = dex,
            layoutFiles = layoutFiles,
            layouts = layouts,
            signature = signature,
            conflict = analyzer?.conflict
        )
    }
}

/** Preview before saving or installing. [onSave] and [onInstall] receive the extracted APK. */
@Composable
internal fun ApkInspectorDialog(
    file: File,
    onSave: (File) -> Unit,
    onInstall: (File) -> Unit,
    onClose: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var preview by remember(file) { mutableStateOf<ApkPreview?>(null) }
    var error by remember(file) { mutableStateOf<String?>(null) }
    var openLayout by remember(file) { mutableStateOf<String?>(null) }

    LaunchedEffect(file) {
        try { preview = ApkInspector.load(context, file) } catch (e: Exception) { error = e.message ?: "Could not inspect this APK." }
    }

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Panel,
        title = { Text("Preview before install", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp) },
        text = {
            val p = preview
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (p == null) {
                    Text(error ?: "Reading the APK…", color = if (error != null) Danger else Muted, fontSize = 12.sp)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (p.icon != null) Image(p.icon.asImageBitmap(), null, Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)))
                        Column {
                            Text(p.label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(p.packageName, color = Muted, fontSize = 11.sp)
                            Text("v${p.versionName} (${p.versionCode}) · ${p.sizeKb} KB", color = Muted, fontSize = 11.sp)
                        }
                    }
                    p.conflict?.let { Text("⚠ $it", color = Warn, fontSize = 12.sp) }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Pill("min SDK ${p.minSdk}", Accent)
                        Pill("target ${p.targetSdk}", Accent)
                        Pill(p.signature, if (p.signature == "release key") Accent else Warn)
                    }
                    Text(
                        "Technology: ${p.dexFiles} DEX file(s)" + (if (p.abis.isNotEmpty()) " · native code: ${p.abis.joinToString()}" else " · no native code") +
                            (if (p.abis.isEmpty() && p.dexFiles > 0) "" else ""),
                        color = Color(0xFFC9D1D9), fontSize = 12.sp
                    )
                    Text("Components: ${p.activities.size} screens · ${p.services} services · ${p.receivers} receivers · ${p.providers} providers", color = Color(0xFFC9D1D9), fontSize = 12.sp)
                    if (p.activities.isNotEmpty()) {
                        Text("SCREENS", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                        Text(p.activities.take(24).joinToString("  ·  "), color = Color(0xFFC9D1D9), fontSize = 12.sp)
                    }
                    Text("PERMISSIONS (${p.permissions.size})", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                    Text(
                        if (p.permissions.isEmpty()) "none" else p.permissions.take(30).joinToString("\n") { "• " + it.substringAfterLast('.') },
                        color = Color(0xFFC9D1D9), fontSize = 11.sp, lineHeight = 16.sp
                    )
                    Text("LAYOUT PREVIEW", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                    if (p.layouts.isEmpty()) {
                        Text(
                            if (p.layoutFiles == 0) "This app has no XML layouts (likely Jetpack Compose or a game engine), so there is nothing to draw without running it."
                            else "${p.layoutFiles} layout files found, but their names were removed by resource shrinking, so they cannot be drawn.",
                            color = Muted, fontSize = 12.sp
                        )
                    }
                    p.layouts.forEach { (name, root) ->
                        TextButton(onClick = { openLayout = if (openLayout == name) null else name }) {
                            Text((if (openLayout == name) "▾ " else "▸ ") + name, color = Accent, fontSize = 12.sp)
                        }
                        if (openLayout == name) PhonePreview(root)
                    }
                    Text("This is a static preview. The app is not run, so it cannot show data, animations or logic.", color = Muted, fontSize = 10.sp)
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(enabled = preview != null, onClick = { preview?.let { onSave(it.file) } }) { Text("Save", color = Accent) }
                TextButton(enabled = preview != null, onClick = { preview?.let { onInstall(it.file) } }) { Text("Install", color = Accent, fontWeight = FontWeight.Bold) }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close", color = Muted) } }
    )
}
