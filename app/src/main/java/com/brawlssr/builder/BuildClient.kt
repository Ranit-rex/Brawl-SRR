package com.brawlssr.builder

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class BuildRun(
    val id: String,
    val number: Int,
    val title: String,
    val status: String,
    val conclusion: String?,
    val createdAt: String,
    val updatedAt: String,
    val sourceRepo: String,
    val sourceRef: String
)

data class DownloadedApk(val uri: Uri, val displayName: String)

class BuildClient(
    private val context: Context,
    private val apiKey: String,
    private val baseUrl: String = ENGINE_URL
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(5, TimeUnit.MINUTES)
        .callTimeout(6, TimeUnit.MINUTES)
        .build()

    private fun request(path: String): Request = Request.Builder()
        .url(baseUrl.trimEnd('/') + path)
        .header("x-builder-key", apiKey.trim())
        .build()

    suspend fun start(uri: Uri, filename: String): BuildRun = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "Enter your Build Engine key." }
        val body = object : RequestBody() {
            override fun contentType() = "application/zip".toMediaType()
            override fun contentLength(): Long = try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            } catch (_: Exception) { -1L }
            override fun writeTo(sink: BufferedSink) {
                val input = context.contentResolver.openInputStream(uri)
                    ?: error("Cannot read the selected ZIP file.")
                input.use { source -> sink.outputStream().use { output -> source.copyTo(output) } }
            }
        }
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("source", filename, body).build()
        val req = request("/api/builds").newBuilder().post(multipart).build()
        http.newCall(req).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) error(JSONObject(raw).optString("error", "Build request failed: HTTP ${response.code}"))
            parseRun(JSONObject(raw))
        }
    }

    suspend fun listRuns(): List<BuildRun> = withContext(Dispatchers.IO) {
        http.newCall(request("/api/builds")).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("Build engine history failed: HTTP ${response.code}")
            val array = JSONObject(raw).optJSONArray("builds")
            buildList {
                if (array != null) for (i in 0 until array.length()) add(parseRun(array.getJSONObject(i)))
            }
        }
    }

    suspend fun logs(id: String): String = withContext(Dispatchers.IO) {
        http.newCall(request("/api/builds/$id/logs")).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("Could not load logs: HTTP ${response.code}")
            raw
        }
    }

    suspend fun downloadApk(id: String): DownloadedApk = withContext(Dispatchers.IO) {
        http.newCall(request("/api/builds/$id/apk")).execute().use { response ->
            if (!response.isSuccessful) error("APK is not ready yet (HTTP ${response.code}).")
            val name = response.header("Content-Disposition")
                ?.substringAfter("filename=", "Brawl-SSR-$id.apk")
                ?.trim('"')?.replace(Regex("[^A-Za-z0-9._-]"), "_")
                ?: "Brawl-SSR-$id.apk"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Brawl SSR")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
            }
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                MediaStore.Downloads.EXTERNAL_CONTENT_URI else MediaStore.Files.getContentUri("external")
            val uri = context.contentResolver.insert(collection, values) ?: error("Could not create APK in Downloads.")
            try {
                context.contentResolver.openOutputStream(uri, "w")?.use { output ->
                    response.body!!.byteStream().use { it.copyTo(output) }
                } ?: error("Could not save APK.")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val ready = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                    context.contentResolver.update(uri, ready, null, null)
                }
            } catch (e: Exception) {
                context.contentResolver.delete(uri, null, null)
                throw e
            }
            DownloadedApk(uri, name)
        }
    }

    private fun parseRun(o: JSONObject) = BuildRun(
        id = o.optString("id"),
        number = o.optInt("number"),
        title = o.optString("title"),
        status = o.optString("status", "unknown"),
        conclusion = o.optString("conclusion").takeIf { it != "null" && it.isNotBlank() },
        createdAt = o.optString("createdAt"),
        updatedAt = o.optString("updatedAt"),
        sourceRepo = o.optString("sourceRepo"),
        sourceRef = o.optString("sourceRef")
    )

    companion object {
        // Set this to the deployed Brawl SSR Build Engine URL.
        const val ENGINE_URL = "https://brawl-ssr-build-engine.onrender.com"
    }
}
