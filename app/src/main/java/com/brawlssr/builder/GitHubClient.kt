package com.brawlssr.builder

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class GitHubRepo(
    val fullName: String,
    val isPrivate: Boolean,
    val defaultBranch: String,
    val description: String
)

data class GitHubCommit(val sha: String, val message: String, val author: String, val date: String)

/** Minimal GitHub REST client used for the in-app repository browser. */
class GitHubClient(private val token: String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun get(url: String): String {
        val request = Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .apply { if (token.isNotBlank()) header("Authorization", "Bearer ${token.trim()}") }
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                error(
                    when (response.code) {
                        401 -> "GitHub rejected the token (401). Create a new token with 'repo' (or read-only Contents) access."
                        403 -> "GitHub denied access or rate limit reached (403). Try again later or check token permissions."
                        404 -> "Not found (404). For private repositories the token must have access to them."
                        else -> "GitHub request failed: HTTP ${response.code}"
                    }
                )
            }
            return body
        }
    }

    suspend fun loginName(): String = withContext(Dispatchers.IO) {
        JSONObject(get("https://api.github.com/user")).optString("login")
    }

    suspend fun listRepos(): List<GitHubRepo> = withContext(Dispatchers.IO) {
        val result = mutableListOf<GitHubRepo>()
        for (page in 1..3) {
            val array = JSONArray(
                get("https://api.github.com/user/repos?per_page=100&page=$page&sort=pushed&affiliation=owner,collaborator,organization_member")
            )
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                result += GitHubRepo(
                    fullName = o.optString("full_name"),
                    isPrivate = o.optBoolean("private"),
                    defaultBranch = o.optString("default_branch", "main"),
                    description = if (o.isNull("description")) "" else o.optString("description")
                )
            }
            if (array.length() < 100) break
        }
        result
    }

    suspend fun listBranches(fullName: String): List<String> = withContext(Dispatchers.IO) {
        val array = JSONArray(get("https://api.github.com/repos/$fullName/branches?per_page=100"))
        List(array.length()) { array.getJSONObject(it).optString("name") }
    }

    suspend fun latestSha(fullName: String, branch: String): String = withContext(Dispatchers.IO) {
        val ref = URLEncoder.encode(branch, "UTF-8")
        val array = JSONArray(get("https://api.github.com/repos/$fullName/commits?sha=$ref&per_page=1"))
        if (array.length() == 0) error("No commits found on $fullName@$branch.")
        array.getJSONObject(0).optString("sha")
    }

    suspend fun listCommits(fullName: String, branch: String, limit: Int = 20): List<GitHubCommit> =
        withContext(Dispatchers.IO) {
            val ref = URLEncoder.encode(branch, "UTF-8")
            val array = JSONArray(get("https://api.github.com/repos/$fullName/commits?sha=$ref&per_page=$limit"))
            List(array.length()) {
                val o = array.getJSONObject(it)
                val commit = o.getJSONObject("commit")
                GitHubCommit(
                    sha = o.optString("sha"),
                    message = commit.optString("message").lineSequence().firstOrNull().orEmpty(),
                    author = commit.optJSONObject("author")?.optString("name").orEmpty(),
                    date = commit.optJSONObject("author")?.optString("date").orEmpty()
                )
            }
        }
}
