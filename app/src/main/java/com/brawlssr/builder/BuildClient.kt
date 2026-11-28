package com.brawlssr.builder

import android.content.Context
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

data class BuildRun(
    val id: Long,
    val number: Int,
    val title: String,
    val status: String,
    val conclusion: String?,
    val createdAt: String,
    val updatedAt: String,
    val url: String,
    val sourceRepo: String,
    val sourceRef: String
)

data class DownloadedApk(val uri: Uri, val displayName: String)

class BuildClient(private val token: String) {
    private val http = OkHttpClient.Builder()
        .callTimeout(90, TimeUnit.SECONDS)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()
    private val owner = "Ranit-rex"
    private val builderRepo = "Brawl-SRR"
    private val base = "https://api.github.com/repos/$owner/$builderRepo"

    private fun request(url: String): Request = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer $token")
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .build()

    suspend fun start(repositoryUrl: String, branch: String): Pair<String, String> = withContext(Dispatchers.IO) {
        try {
            val parsed = Regex("^https://github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?/?$")
                .matchEntire(repositoryUrl.trim())
                ?: return@withContext "Invalid repository URL" to "Use a public https://github.com/owner/repository URL."
            val source = "${parsed.groupValues[1]}/${parsed.groupValues[2]}"
            val payload = JSONObject()
                .put("ref", "main")
                .put("inputs", JSONObject().put("source_repo", source).put("source_ref", branch.ifBlank { "main" }))
            val req = request("$base/actions/workflows/build-source-apk.yml/dispatches").newBuilder()
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { response ->
                if (!response.isSuccessful) {
                    val message = response.body?.string()?.take(350).orEmpty()
                    return@withContext "Could not start build" to "GitHub HTTP ${response.code}. Check token permissions. $message"
                }
            }
            "Build queued" to "Build accepted. This screen will track it automatically."
        } catch (e: Exception) {
            "Connection error" to (e.message ?: "Could not contact GitHub.")
        }
    }

    suspend fun listRuns(): List<BuildRun> = withContext(Dispatchers.IO) {
        val req = request("$base/actions/workflows/build-source-apk.yml/runs?per_page=30")
        http.newCall(req).execute().use { response ->
            if (!response.isSuccessful) error("GitHub HTTP ${response.code}")
            val runs = JSONObject(response.body?.string().orEmpty()).optJSONArray("workflow_runs")
            buildList {
                if (runs != null) for (i in 0 until runs.length()) {
                    val r = runs.getJSONObject(i)
                    val title = r.optString("display_title", "APK build")
                    val pieces = title.split(" • ")
                    add(BuildRun(
                        id = r.optLong("id"),
                        number = r.optInt("run_number"),
                        title = title,
                        status = r.optString("status", "unknown"),
                        conclusion = r.optString("conclusion").takeIf { it != "null" && it.isNotBlank() },
                        createdAt = r.optString("created_at"),
                        updatedAt = r.optString("updated_at"),
                        url = r.optString("html_url"),
                        sourceRepo = pieces.getOrNull(1).orEmpty(),
                        sourceRef = pieces.getOrNull(2).orEmpty()
                    ))
                }
            }
        }
    }

    suspend fun logs(runId: Long): String = withContext(Dispatchers.IO) {
        val jobsReq = request("$base/actions/runs/$runId/jobs?per_page=20")
        http.newCall(jobsReq).execute().use { jobsResponse ->
            if (!jobsResponse.isSuccessful) error("Could not load build jobs: HTTP ${jobsResponse.code}")
            val jobs = JSONObject(jobsResponse.body?.string().orEmpty()).optJSONArray("jobs")
            if (jobs == null || jobs.length() == 0) return@withContext "No job logs are available yet."
            buildString {
                for (i in 0 until jobs.length()) {
                    val job = jobs.getJSONObject(i)
                    append("JOB: ").append(job.optString("name")).append("  [")
                        .append(job.optString("conclusion", job.optString("status"))).append("]\n")
                    val logReq = request("$base/actions/jobs/${job.optLong("id")}/logs")
                    http.newCall(logReq).execute().use { logResponse ->
                        if (logResponse.isSuccessful) append(logResponse.body?.string().orEmpty())
                        else append("Logs unavailable (HTTP ${logResponse.code}).")
                    }
                    append("\n\n")
                }
            }.takeLast(24000)
        }
    }

    suspend fun downloadApk(context: Context, runId: Long): DownloadedApk = withContext(Dispatchers.IO) {
        val artifactsReq = request("$base/actions/runs/$runId/artifacts")
        val artifactId = http.newCall(artifactsReq).execute().use { response ->
            if (!response.isSuccessful) error("Could not find APK artifact: HTTP ${response.code}")
            val artifacts = JSONObject(response.body?.string().orEmpty()).optJSONArray("artifacts")
            (0 until (artifacts?.length() ?: 0))
                .map { artifacts!!.getJSONObject(it) }
                .firstOrNull { it.optString("name") == "built-apk" && !it.optBoolean("expired") }
                ?.optLong("id") ?: error("APK artifact is missing or expired.")
        }
        val zipReq = request("$base/actions/artifacts/$artifactId/zip")
        http.newCall(zipReq).execute().use { response ->
            if (!response.isSuccessful) error("APK download failed: HTTP ${response.code}")
            ZipInputStream(response.body!!.byteStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)) {
                        val safeName = "Build-$runId-" + entry.name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
                        val resolver = context.contentResolver
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                            put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Brawl SSR")
                                put(MediaStore.Downloads.IS_PENDING, 1)
                            }
                        }
                        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI
                        else MediaStore.Files.getContentUri("external")
                        val apkUri = resolver.insert(collection, values) ?: error("Could not create APK in Downloads/Brawl SSR.")
                        try {
                            resolver.openOutputStream(apkUri, "w")?.use { output -> zip.copyTo(output) }
                                ?: error("Could not write APK to phone storage.")
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                val ready = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                                resolver.update(apkUri, ready, null, null)
                            }
                        } catch (e: Exception) {
                            resolver.delete(apkUri, null, null)
                            throw e
                        }
                        // Remove temporary GitHub artifact only after the phone copy is safely saved.
                        try {
                            val delete = request("$base/actions/artifacts/$artifactId").newBuilder().delete().build()
                            http.newCall(delete).execute().close()
                        } catch (_: Exception) { }
                        return@withContext DownloadedApk(apkUri, safeName)
                    }
                }
            }
        }
        error("No APK file was found inside the build artifact.")
    }
}
