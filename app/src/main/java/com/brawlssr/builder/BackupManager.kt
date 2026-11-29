package com.brawlssr.builder

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class RestoreResult(val historyJson: String, val logs: Int, val artifacts: Int)

/**
 * Backs up build history, logs and generated APK/AAB files to a ZIP in
 * Downloads/Brawl SSR, and restores them. Signing keystores and passwords are
 * never included; export those separately from Tools → Signing.
 */
class BackupManager(private val context: Context) {
    private val root = File(context.filesDir, "local-builder")
    private val logs = File(root, "logs")
    private val outputs = File(root, "outputs")

    suspend fun export(historyJson: String, includeArtifacts: Boolean): DownloadedApk = withContext(Dispatchers.IO) {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "brawlssr-backup-$stamp.zip"
        val uri = saveToDownloads(context, name, "application/zip") { out ->
            ZipOutputStream(out.buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("history.json"))
                zip.write(historyJson.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                logs.listFiles()?.filter { it.isFile }?.forEach { addFile(zip, "logs/${it.name}", it) }
                if (includeArtifacts) outputs.listFiles()?.filter { it.isFile }?.forEach { addFile(zip, "outputs/${it.name}", it) }
            }
        }
        DownloadedApk(uri, name)
    }

    suspend fun restore(uri: Uri): RestoreResult = withContext(Dispatchers.IO) {
        logs.mkdirs()
        outputs.mkdirs()
        var history: String? = null
        var logCount = 0
        var artifactCount = 0
        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) {
                        when {
                            entry.name == "history.json" -> history = zip.readBytes().toString(Charsets.UTF_8)
                            entry.name.startsWith("logs/") && safeChild(logs, entry.name.removePrefix("logs/")) != null -> {
                                safeChild(logs, entry.name.removePrefix("logs/"))!!.outputStream().use { zip.copyTo(it) }
                                logCount++
                            }
                            entry.name.startsWith("outputs/") && safeChild(outputs, entry.name.removePrefix("outputs/")) != null -> {
                                safeChild(outputs, entry.name.removePrefix("outputs/"))!!.outputStream().use { zip.copyTo(it) }
                                artifactCount++
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }
        } ?: error("Could not open the selected backup.")
        val json = history ?: error("This ZIP is not a Brawl SSR backup (history.json is missing).")
        RestoreResult(json, logCount, artifactCount)
    }

    private fun addFile(zip: ZipOutputStream, entryName: String, file: File) {
        zip.putNextEntry(ZipEntry(entryName))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }

    /** Only plain file names directly inside [dir]; rejects paths such as ../x or a/b. */
    private fun safeChild(dir: File, name: String): File? {
        if (name.isBlank() || name.contains('/') || name.contains('\\') || name == "." || name == "..") return null
        val file = File(dir, name)
        return if (file.canonicalPath.startsWith(dir.canonicalPath + File.separator)) file else null
    }
}
