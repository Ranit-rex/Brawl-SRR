package com.brawlssr.builder

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class BuildClient(private val token: String) {
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
    private val owner = "Ranit-rex"
    private val builderRepo = "Brawl-SRR"

    suspend fun start(repositoryUrl: String, branch: String): Triple<String, String, String?> = withContext(Dispatchers.IO) {
        try {
            val parsed = Regex("^https://github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?/?$").matchEntire(repositoryUrl.trim())
                ?: return@withContext Triple("Invalid repository URL", "Use a public https://github.com/owner/repository URL.", null)
            val source = "${parsed.groupValues[1]}/${parsed.groupValues[2]}"
            val payload = JSONObject().put("ref", "main").put("inputs", JSONObject().put("source_repo", source).put("source_ref", branch.ifBlank { "main" }))
            val request = Request.Builder().url("https://api.github.com/repos/$owner/$builderRepo/actions/workflows/build-source-apk.yml/dispatches")
                .header("Authorization", "Bearer $token").header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext Triple("Could not start build", "GitHub returned HTTP ${response.code}. Check token permissions and enable Actions for this repository.", null)
            }
            Triple("Build queued", "GitHub Actions accepted the request. Open the Actions tab in Brawl-SRR to follow logs and download the APK artifact.", "https://github.com/$owner/$builderRepo/actions")
        } catch (e: Exception) {
            Triple("Connection error", e.message ?: "Could not contact GitHub.", null)
        }
    }
}
