package com.brawlssr.builder

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Optional AI build-error assistant. Uses the person's own Anthropic API key
 * (stored encrypted on the phone) and sends only the tail of the failed build log,
 * with obvious tokens redacted.
 */
class AiAssistant(private val apiKey: String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()

    suspend fun explainFailure(log: String, diagnosis: List<String>): String = withContext(Dispatchers.IO) {
        val tail = redact(log).takeLast(7000)
        val prompt = buildString {
            appendLine("An Android Gradle build failed while compiling on an ARM64 Android phone (JDK 17, Android SDK API 35 only, Gradle runs in-process).")
            if (diagnosis.isNotEmpty()) {
                appendLine("Automatic checks already suggested:")
                diagnosis.forEach { appendLine("- $it") }
            }
            appendLine()
            appendLine("End of the build log:")
            appendLine(tail)
        }
        val body = JSONObject()
            .put("model", MODEL)
            .put("max_tokens", 800)
            .put(
                "system",
                "You help fix Android Gradle build failures. Reply in the same language the log comments or user context suggest, " +
                    "default to simple English. Give the most likely root cause in one sentence, then at most 4 short numbered steps " +
                    "with the exact file and line to change when the log shows it. Do not invent file contents."
            )
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        val request = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey.trim())
            .header("anthropic-version", "2023-06-01")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                error(
                    when (response.code) {
                        401 -> "The API key was rejected (401). Check it in Tools → AI assistant."
                        429 -> "Rate limit or no credit on this API key (429). Try again later."
                        else -> "AI request failed: HTTP ${response.code}"
                    }
                )
            }
            val content = JSONObject(text).optJSONArray("content") ?: error("The AI returned no answer.")
            buildString {
                for (i in 0 until content.length()) {
                    val block = content.getJSONObject(i)
                    if (block.optString("type") == "text") append(block.optString("text"))
                }
            }.trim().ifBlank { error("The AI returned an empty answer.") }
        }
    }

    private fun redact(text: String): String =
        text.replace(Regex("""(ghp_|gho_|ghs_|github_pat_|sk-ant-)[A-Za-z0-9_\-]+"""), "[redacted]")

    private companion object {
        const val MODEL = "claude-sonnet-5-5"
    }
}
