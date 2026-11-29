package com.brawlssr.builder

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class GitHubRepo(
    val fullName: String,
    val isPrivate: Boolean,
    val defaultBranch: String,
    val description: String,
    val pushedAt: String = "",
    val language: String = "",
    val stars: Int = 0
)

data class GitHubCommit(val sha: String, val message: String, val author: String, val date: String)

data class GhEntry(val name: String, val path: String, val isDir: Boolean, val size: Long, val sha: String)
data class GhFile(val path: String, val sha: String, val size: Long, val text: String?)
data class GhWorkflow(val id: Long, val name: String, val path: String, val state: String)
data class GhRun(
    val id: Long, val title: String, val number: Int, val status: String, val conclusion: String?,
    val branch: String, val event: String, val createdAt: String, val sha: String, val actor: String
) {
    val active: Boolean get() = status == "in_progress" || status == "queued" || status == "waiting" || status == "pending" || status == "requested"
}
data class GhStep(val name: String, val status: String, val conclusion: String?)
data class GhJob(val id: Long, val name: String, val status: String, val conclusion: String?, val steps: List<GhStep>)
data class GhIssue(
    val number: Int, val title: String, val body: String, val state: String, val author: String,
    val createdAt: String, val comments: Int, val labels: List<String>, val isPull: Boolean, val merged: Boolean = false,
    val head: String = "", val base: String = ""
)
data class GhComment(val author: String, val body: String, val createdAt: String)
data class GhArtifact(val id: Long, val name: String, val sizeBytes: Long, val expired: Boolean)

/** GitHub REST client behind the in-app GitHub browser (repos, files, commits, Actions). */
class GitHubClient(private val token: String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun enc(segment: String) = URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
    private fun encPath(path: String) = path.split("/").filter { it.isNotEmpty() }.joinToString("/") { enc(it) }

    private fun builder(url: String): Request.Builder = Request.Builder().url(url)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .apply { if (token.isNotBlank()) header("Authorization", "Bearer ${token.trim()}") }

    private fun errorMessage(code: Int, body: String): String {
        val detail = runCatching { JSONObject(body).optString("message") }.getOrDefault("")
        return when (code) {
            401 -> "GitHub rejected the token (401). Create a new token with 'repo' and 'workflow' access."
            403 -> "GitHub denied this (403). Check token permissions (repo, workflow) or the rate limit." + if (detail.isNotBlank()) " $detail" else ""
            404 -> "Not found (404). For private repositories or Actions the token needs 'repo' and 'workflow' access."
            409 -> "Conflict (409): the file changed on GitHub. Reload it and try again."
            422 -> detail.ifBlank { "GitHub could not process this request (422)." }
            else -> "GitHub request failed: HTTP $code" + if (detail.isNotBlank()) " – $detail" else ""
        }
    }

    private fun call(method: String, url: String, json: JSONObject? = null): String {
        val body = when {
            json != null -> json.toString().toRequestBody("application/json".toMediaType())
            method == "POST" || method == "PUT" || method == "PATCH" -> "".toRequestBody(null)
            else -> null
        }
        http.newCall(builder(url).method(method, body).build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) error(errorMessage(response.code, text))
            return text
        }
    }

    private fun get(url: String) = call("GET", url)
    private fun api(path: String) = "https://api.github.com$path"

    suspend fun loginName(): String = withContext(Dispatchers.IO) {
        JSONObject(get(api("/user"))).optString("login")
    }

    suspend fun listRepos(): List<GitHubRepo> = withContext(Dispatchers.IO) {
        val result = mutableListOf<GitHubRepo>()
        for (page in 1..5) {
            val array = JSONArray(get(api("/user/repos?per_page=100&page=$page&sort=pushed&affiliation=owner,collaborator,organization_member")))
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                result += GitHubRepo(
                    fullName = o.optString("full_name"),
                    isPrivate = o.optBoolean("private"),
                    defaultBranch = o.optString("default_branch", "main"),
                    description = if (o.isNull("description")) "" else o.optString("description"),
                    pushedAt = o.optString("pushed_at"),
                    language = if (o.isNull("language")) "" else o.optString("language"),
                    stars = o.optInt("stargazers_count")
                )
            }
            if (array.length() < 100) break
        }
        result
    }

    suspend fun listBranches(fullName: String): List<String> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/branches?per_page=100")))
        List(array.length()) { array.getJSONObject(it).optString("name") }
    }

    suspend fun latestSha(fullName: String, branch: String): String = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/commits?sha=${enc(branch)}&per_page=1")))
        if (array.length() == 0) error("No commits found on $fullName@$branch.")
        array.getJSONObject(0).optString("sha")
    }

    suspend fun listCommits(fullName: String, branch: String, limit: Int = 20): List<GitHubCommit> =
        withContext(Dispatchers.IO) {
            val array = JSONArray(get(api("/repos/$fullName/commits?sha=${enc(branch)}&per_page=$limit")))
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

    // ---- Files -------------------------------------------------------------------------

    suspend fun listDirectory(fullName: String, path: String, ref: String): List<GhEntry> = withContext(Dispatchers.IO) {
        val suffix = if (path.isBlank()) "" else "/${encPath(path)}"
        val array = JSONArray(get(api("/repos/$fullName/contents$suffix?ref=${enc(ref)}")))
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhEntry(o.optString("name"), o.optString("path"), o.optString("type") == "dir", o.optLong("size"), o.optString("sha"))
        }.sortedWith(compareBy<GhEntry>({ !it.isDir }, { it.name.lowercase() }))
    }

    /** Text content of a file, or null text for binary/too-large files. */
    suspend fun readFile(fullName: String, path: String, ref: String): GhFile = withContext(Dispatchers.IO) {
        val o = JSONObject(get(api("/repos/$fullName/contents/${encPath(path)}?ref=${enc(ref)}")))
        if (o.optString("type") != "file") error("$path is not a file.")
        val size = o.optLong("size")
        val encoded = o.optString("content")
        val text = if (size > 1_000_000L || encoded.isBlank()) null else {
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            if (bytes.any { it == 0.toByte() }) null else String(bytes, Charsets.UTF_8)
        }
        GhFile(o.optString("path"), o.optString("sha"), size, text)
    }

    /** Creates or updates a file with a commit on [branch]. [sha] is required when updating. */
    suspend fun commitFile(fullName: String, path: String, branch: String, message: String, text: String, sha: String?) =
        withContext(Dispatchers.IO) {
            val body = JSONObject()
                .put("message", message)
                .put("content", Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                .put("branch", branch)
            if (!sha.isNullOrBlank()) body.put("sha", sha)
            call("PUT", api("/repos/$fullName/contents/${encPath(path)}"), body)
            Unit
        }

    suspend fun deleteFile(fullName: String, path: String, branch: String, message: String, sha: String) =
        withContext(Dispatchers.IO) {
            call("DELETE", api("/repos/$fullName/contents/${encPath(path)}"), JSONObject().put("message", message).put("sha", sha).put("branch", branch))
            Unit
        }

    // ---- GitHub Actions ----------------------------------------------------------------

    suspend fun listWorkflows(fullName: String): List<GhWorkflow> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/workflows?per_page=100"))).optJSONArray("workflows") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhWorkflow(o.optLong("id"), o.optString("name"), o.optString("path"), o.optString("state"))
        }
    }

    suspend fun dispatchWorkflow(
        fullName: String,
        workflowId: Long,
        ref: String,
        inputs: Map<String, String> = emptyMap()
    ) = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("ref", ref)
        if (inputs.isNotEmpty()) payload.put("inputs", JSONObject(inputs))
        try {
            call("POST", api("/repos/$fullName/actions/workflows/$workflowId/dispatches"), payload)
        } catch (e: IllegalStateException) {
            val message = e.message.orEmpty()
            if (message.contains("workflow_dispatch", ignoreCase = true)) {
                error("This workflow has no manual trigger. Add 'workflow_dispatch:' under 'on:' in its YAML file (edit it in the Files tab), then run again.")
            }
            throw e
        }
        Unit
    }

    /** Installs a separate push-triggered debug workflow; never overwrites an existing file. */
    suspend fun installAutoBuildWorkflow(fullName: String, branch: String): Boolean = withContext(Dispatchers.IO) {
        val path = ".github/workflows/brawl-ssr-auto-build.yml"
        try {
            readFile(fullName, path, branch)
            return@withContext false
        } catch (e: Exception) {
            if (!e.message.orEmpty().contains("Not found (404)")) throw e
        }
        val workflow = """
# Managed by Brawl SSR. Safe to remove from the Actions tab to disable automatic builds.
name: Brawl SSR Auto Build

on:
  push:
    branches:
      - '**'
    paths:
      - 'gradlew'
      - 'gradle/**'
      - 'settings.gradle'
      - 'settings.gradle.kts'
      - 'build.gradle'
      - 'build.gradle.kts'
      - 'gradle.properties'
      - '**/*.gradle'
      - '**/*.gradle.kts'
      - '**/*.kt'
      - '**/*.java'
      - '**/AndroidManifest.xml'
      - '**/src/**/res/**'

permissions:
  contents: read

jobs:
  android-debug:
    runs-on: ubuntu-latest
    timeout-minutes: 45
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Install Android SDK packages
        run: |
          SDK_ROOT="${'
    suspend fun installCloudBuildWorkflow(fullName: String, branch: String): Boolean = withContext(Dispatchers.IO) {
        val path = ".github/workflows/brawl-ssr-cloud-build.yml"
        try {
            readFile(fullName, path, branch)
            return@withContext false
        } catch (e: Exception) {
            if (!e.message.orEmpty().contains("Not found (404)")) throw e
        }
        val workflow = """
name: Brawl SSR Cloud Build

on:
  workflow_dispatch:
    inputs:
      build_target:
        description: Build output
        required: true
        type: choice
        options:
          - debug-apk
          - release-apk
          - release-aab

permissions:
  contents: read

jobs:
  android-build:
    runs-on: ubuntu-latest
    timeout-minutes: 45
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Install Android SDK packages
        run: |
          SDK_ROOT="${'$'}{ANDROID_HOME:-/usr/local/lib/android/sdk}"
          SDKMANAGER="${'$'}(find "${'$'}SDK_ROOT/cmdline-tools" -type f -name sdkmanager | sort -V | tail -n 1)"
          test -x "${'$'}SDKMANAGER"
          yes | "${'$'}SDKMANAGER" --licenses >/dev/null
          "${'$'}SDKMANAGER" --install "platforms;android-35" "build-tools;35.0.0"

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Build selected target
        env:
          BUILD_TARGET: ${'$'}{{ inputs.build_target }}
        run: |
          test -f gradlew || { echo "::error::Gradle wrapper (gradlew) not found in repository root."; exit 1; }
          chmod +x gradlew
          case "${'$'}BUILD_TARGET" in
            debug-apk) TASK=assembleDebug ;;
            release-apk) TASK=assembleRelease ;;
            release-aab) TASK=bundleRelease ;;
            *) echo "::error::Unknown build target"; exit 1 ;;
          esac
          ./gradlew --no-daemon "${'$'}TASK"

      - name: Upload build outputs
        uses: actions/upload-artifact@v4
        with:
          name: brawl-ssr-${'$'}{{ inputs.build_target }}
          path: |
            **/build/outputs/apk/**/*.apk
            **/build/outputs/bundle/**/*.aab
          if-no-files-found: error
          retention-days: 7
        """.trimIndent()
        commitFile(fullName, path, branch, "Add Brawl SSR cloud build workflow", workflow, null)
        true
    }

    suspend fun listRuns(fullName: String, branch: String?, limit: Int = 20): List<GhRun> = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/runs?per_page=$limit$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        List(array.length()) { parseRun(array.getJSONObject(it)) }
    }

    suspend fun latestSuccessfulRun(fullName: String, workflowId: Long, branch: String?): GhRun? = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/workflows/$workflowId/runs?status=success&per_page=1$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        if (array.length() == 0) null else parseRun(array.getJSONObject(0))
    }

    private fun parseRun(o: JSONObject) = GhRun(
        id = o.optLong("id"),
        title = o.optString("display_title").ifBlank { o.optString("name") },
        number = o.optInt("run_number"),
        status = o.optString("status"),
        conclusion = if (o.isNull("conclusion")) null else o.optString("conclusion"),
        branch = o.optString("head_branch"),
        event = o.optString("event"),
        createdAt = o.optString("created_at"),
        sha = o.optString("head_sha"),
        actor = o.optJSONObject("actor")?.optString("login").orEmpty()
    )

    suspend fun listJobs(fullName: String, runId: Long): List<GhJob> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/jobs?per_page=50"))).optJSONArray("jobs") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            val steps = o.optJSONArray("steps") ?: JSONArray()
            GhJob(
                o.optLong("id"), o.optString("name"), o.optString("status"),
                if (o.isNull("conclusion")) null else o.optString("conclusion"),
                List(steps.length()) { s ->
                    val so = steps.getJSONObject(s)
                    GhStep(so.optString("name"), so.optString("status"), if (so.isNull("conclusion")) null else so.optString("conclusion"))
                }
            )
        }
    }

    suspend fun jobLogTail(fullName: String, jobId: Long, maxChars: Int = 9000): String = withContext(Dispatchers.IO) {
        get(api("/repos/$fullName/actions/jobs/$jobId/logs")).takeLast(maxChars)
    }

    suspend fun listArtifacts(fullName: String, runId: Long): List<GhArtifact> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/artifacts"))).optJSONArray("artifacts") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhArtifact(o.optLong("id"), o.optString("name"), o.optLong("size_in_bytes"), o.optBoolean("expired"))
        }
    }

    suspend fun downloadArtifact(fullName: String, artifactId: Long, target: File) = withContext(Dispatchers.IO) {
        // The API answers with a redirect to signed storage; OkHttp drops the auth header on the cross-host hop.
        http.newCall(builder(api("/repos/$fullName/actions/artifacts/$artifactId/zip")).build()).execute().use { response ->
            if (!response.isSuccessful) error(errorMessage(response.code, response.body?.string().orEmpty()))
            val body = response.body ?: error("Empty artifact download.")
            target.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        Unit
    }

    suspend fun cancelRun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/cancel")); Unit
    }

    suspend fun rerun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/rerun")); Unit
    }

    // ---- Issues and pull requests --------------------------------------------------------

    private fun parseIssue(o: JSONObject, pull: Boolean): GhIssue {
        val labels = o.optJSONArray("labels") ?: JSONArray()
        return GhIssue(
            number = o.optInt("number"),
            title = o.optString("title"),
            body = if (o.isNull("body")) "" else o.optString("body"),
            state = o.optString("state"),
            author = o.optJSONObject("user")?.optString("login").orEmpty(),
            createdAt = o.optString("created_at"),
            comments = o.optInt("comments"),
            labels = List(labels.length()) { labels.getJSONObject(it).optString("name") },
            isPull = pull,
            merged = o.has("merged_at") && !o.isNull("merged_at"),
            head = o.optJSONObject("head")?.optString("ref").orEmpty(),
            base = o.optJSONObject("base")?.optString("ref").orEmpty()
        )
    }

    suspend fun listIssues(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues?state=$state&per_page=50")))
        (0 until array.length()).map { array.getJSONObject(it) }.filter { !it.has("pull_request") }.map { parseIssue(it, false) }
    }

    suspend fun listPulls(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/pulls?state=$state&per_page=50")))
        List(array.length()) { parseIssue(array.getJSONObject(it), true) }
    }

    suspend fun listComments(fullName: String, number: Int): List<GhComment> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues/$number/comments?per_page=50")))
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhComment(o.optJSONObject("user")?.optString("login").orEmpty(), o.optString("body"), o.optString("created_at"))
        }
    }

    suspend fun addComment(fullName: String, number: Int, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues/$number/comments"), JSONObject().put("body", body)); Unit
    }

    suspend fun createIssue(fullName: String, title: String, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues"), JSONObject().put("title", title).put("body", body)); Unit
    }

    /** Opens or closes an issue or pull request. */
    suspend fun setState(fullName: String, number: Int, open: Boolean) = withContext(Dispatchers.IO) {
        call("PATCH", api("/repos/$fullName/issues/$number"), JSONObject().put("state", if (open) "open" else "closed")); Unit
    }

    suspend fun createPull(fullName: String, title: String, body: String, head: String, base: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/pulls"), JSONObject().put("title", title).put("body", body).put("head", head).put("base", base)); Unit
    }

    suspend fun mergePull(fullName: String, number: Int, method: String) = withContext(Dispatchers.IO) {
        call("PUT", api("/repos/$fullName/pulls/$number/merge"), JSONObject().put("merge_method", method)); Unit
    }
}
}{ANDROID_HOME:-/usr/local/lib/android/sdk}"
          SDKMANAGER="${'
    suspend fun installCloudBuildWorkflow(fullName: String, branch: String): Boolean = withContext(Dispatchers.IO) {
        val path = ".github/workflows/brawl-ssr-cloud-build.yml"
        try {
            readFile(fullName, path, branch)
            return@withContext false
        } catch (e: Exception) {
            if (!e.message.orEmpty().contains("Not found (404)")) throw e
        }
        val workflow = """
name: Brawl SSR Cloud Build

on:
  workflow_dispatch:
    inputs:
      build_target:
        description: Build output
        required: true
        type: choice
        options:
          - debug-apk
          - release-apk
          - release-aab

permissions:
  contents: read

jobs:
  android-build:
    runs-on: ubuntu-latest
    timeout-minutes: 45
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Install Android SDK packages
        run: |
          SDK_ROOT="${'$'}{ANDROID_HOME:-/usr/local/lib/android/sdk}"
          SDKMANAGER="${'$'}(find "${'$'}SDK_ROOT/cmdline-tools" -type f -name sdkmanager | sort -V | tail -n 1)"
          test -x "${'$'}SDKMANAGER"
          yes | "${'$'}SDKMANAGER" --licenses >/dev/null
          "${'$'}SDKMANAGER" --install "platforms;android-35" "build-tools;35.0.0"

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Build selected target
        env:
          BUILD_TARGET: ${'$'}{{ inputs.build_target }}
        run: |
          test -f gradlew || { echo "::error::Gradle wrapper (gradlew) not found in repository root."; exit 1; }
          chmod +x gradlew
          case "${'$'}BUILD_TARGET" in
            debug-apk) TASK=assembleDebug ;;
            release-apk) TASK=assembleRelease ;;
            release-aab) TASK=bundleRelease ;;
            *) echo "::error::Unknown build target"; exit 1 ;;
          esac
          ./gradlew --no-daemon "${'$'}TASK"

      - name: Upload build outputs
        uses: actions/upload-artifact@v4
        with:
          name: brawl-ssr-${'$'}{{ inputs.build_target }}
          path: |
            **/build/outputs/apk/**/*.apk
            **/build/outputs/bundle/**/*.aab
          if-no-files-found: error
          retention-days: 7
        """.trimIndent()
        commitFile(fullName, path, branch, "Add Brawl SSR cloud build workflow", workflow, null)
        true
    }

    suspend fun listRuns(fullName: String, branch: String?, limit: Int = 20): List<GhRun> = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/runs?per_page=$limit$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        List(array.length()) { parseRun(array.getJSONObject(it)) }
    }

    suspend fun latestSuccessfulRun(fullName: String, workflowId: Long, branch: String?): GhRun? = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/workflows/$workflowId/runs?status=success&per_page=1$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        if (array.length() == 0) null else parseRun(array.getJSONObject(0))
    }

    private fun parseRun(o: JSONObject) = GhRun(
        id = o.optLong("id"),
        title = o.optString("display_title").ifBlank { o.optString("name") },
        number = o.optInt("run_number"),
        status = o.optString("status"),
        conclusion = if (o.isNull("conclusion")) null else o.optString("conclusion"),
        branch = o.optString("head_branch"),
        event = o.optString("event"),
        createdAt = o.optString("created_at"),
        sha = o.optString("head_sha"),
        actor = o.optJSONObject("actor")?.optString("login").orEmpty()
    )

    suspend fun listJobs(fullName: String, runId: Long): List<GhJob> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/jobs?per_page=50"))).optJSONArray("jobs") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            val steps = o.optJSONArray("steps") ?: JSONArray()
            GhJob(
                o.optLong("id"), o.optString("name"), o.optString("status"),
                if (o.isNull("conclusion")) null else o.optString("conclusion"),
                List(steps.length()) { s ->
                    val so = steps.getJSONObject(s)
                    GhStep(so.optString("name"), so.optString("status"), if (so.isNull("conclusion")) null else so.optString("conclusion"))
                }
            )
        }
    }

    suspend fun jobLogTail(fullName: String, jobId: Long, maxChars: Int = 9000): String = withContext(Dispatchers.IO) {
        get(api("/repos/$fullName/actions/jobs/$jobId/logs")).takeLast(maxChars)
    }

    suspend fun listArtifacts(fullName: String, runId: Long): List<GhArtifact> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/artifacts"))).optJSONArray("artifacts") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhArtifact(o.optLong("id"), o.optString("name"), o.optLong("size_in_bytes"), o.optBoolean("expired"))
        }
    }

    suspend fun downloadArtifact(fullName: String, artifactId: Long, target: File) = withContext(Dispatchers.IO) {
        // The API answers with a redirect to signed storage; OkHttp drops the auth header on the cross-host hop.
        http.newCall(builder(api("/repos/$fullName/actions/artifacts/$artifactId/zip")).build()).execute().use { response ->
            if (!response.isSuccessful) error(errorMessage(response.code, response.body?.string().orEmpty()))
            val body = response.body ?: error("Empty artifact download.")
            target.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        Unit
    }

    suspend fun cancelRun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/cancel")); Unit
    }

    suspend fun rerun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/rerun")); Unit
    }

    // ---- Issues and pull requests --------------------------------------------------------

    private fun parseIssue(o: JSONObject, pull: Boolean): GhIssue {
        val labels = o.optJSONArray("labels") ?: JSONArray()
        return GhIssue(
            number = o.optInt("number"),
            title = o.optString("title"),
            body = if (o.isNull("body")) "" else o.optString("body"),
            state = o.optString("state"),
            author = o.optJSONObject("user")?.optString("login").orEmpty(),
            createdAt = o.optString("created_at"),
            comments = o.optInt("comments"),
            labels = List(labels.length()) { labels.getJSONObject(it).optString("name") },
            isPull = pull,
            merged = o.has("merged_at") && !o.isNull("merged_at"),
            head = o.optJSONObject("head")?.optString("ref").orEmpty(),
            base = o.optJSONObject("base")?.optString("ref").orEmpty()
        )
    }

    suspend fun listIssues(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues?state=$state&per_page=50")))
        (0 until array.length()).map { array.getJSONObject(it) }.filter { !it.has("pull_request") }.map { parseIssue(it, false) }
    }

    suspend fun listPulls(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/pulls?state=$state&per_page=50")))
        List(array.length()) { parseIssue(array.getJSONObject(it), true) }
    }

    suspend fun listComments(fullName: String, number: Int): List<GhComment> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues/$number/comments?per_page=50")))
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhComment(o.optJSONObject("user")?.optString("login").orEmpty(), o.optString("body"), o.optString("created_at"))
        }
    }

    suspend fun addComment(fullName: String, number: Int, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues/$number/comments"), JSONObject().put("body", body)); Unit
    }

    suspend fun createIssue(fullName: String, title: String, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues"), JSONObject().put("title", title).put("body", body)); Unit
    }

    /** Opens or closes an issue or pull request. */
    suspend fun setState(fullName: String, number: Int, open: Boolean) = withContext(Dispatchers.IO) {
        call("PATCH", api("/repos/$fullName/issues/$number"), JSONObject().put("state", if (open) "open" else "closed")); Unit
    }

    suspend fun createPull(fullName: String, title: String, body: String, head: String, base: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/pulls"), JSONObject().put("title", title).put("body", body).put("head", head).put("base", base)); Unit
    }

    suspend fun mergePull(fullName: String, number: Int, method: String) = withContext(Dispatchers.IO) {
        call("PUT", api("/repos/$fullName/pulls/$number/merge"), JSONObject().put("merge_method", method)); Unit
    }
}
}(find "${'
    suspend fun installCloudBuildWorkflow(fullName: String, branch: String): Boolean = withContext(Dispatchers.IO) {
        val path = ".github/workflows/brawl-ssr-cloud-build.yml"
        try {
            readFile(fullName, path, branch)
            return@withContext false
        } catch (e: Exception) {
            if (!e.message.orEmpty().contains("Not found (404)")) throw e
        }
        val workflow = """
name: Brawl SSR Cloud Build

on:
  workflow_dispatch:
    inputs:
      build_target:
        description: Build output
        required: true
        type: choice
        options:
          - debug-apk
          - release-apk
          - release-aab

permissions:
  contents: read

jobs:
  android-build:
    runs-on: ubuntu-latest
    timeout-minutes: 45
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Install Android SDK packages
        run: |
          SDK_ROOT="${'$'}{ANDROID_HOME:-/usr/local/lib/android/sdk}"
          SDKMANAGER="${'$'}(find "${'$'}SDK_ROOT/cmdline-tools" -type f -name sdkmanager | sort -V | tail -n 1)"
          test -x "${'$'}SDKMANAGER"
          yes | "${'$'}SDKMANAGER" --licenses >/dev/null
          "${'$'}SDKMANAGER" --install "platforms;android-35" "build-tools;35.0.0"

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Build selected target
        env:
          BUILD_TARGET: ${'$'}{{ inputs.build_target }}
        run: |
          test -f gradlew || { echo "::error::Gradle wrapper (gradlew) not found in repository root."; exit 1; }
          chmod +x gradlew
          case "${'$'}BUILD_TARGET" in
            debug-apk) TASK=assembleDebug ;;
            release-apk) TASK=assembleRelease ;;
            release-aab) TASK=bundleRelease ;;
            *) echo "::error::Unknown build target"; exit 1 ;;
          esac
          ./gradlew --no-daemon "${'$'}TASK"

      - name: Upload build outputs
        uses: actions/upload-artifact@v4
        with:
          name: brawl-ssr-${'$'}{{ inputs.build_target }}
          path: |
            **/build/outputs/apk/**/*.apk
            **/build/outputs/bundle/**/*.aab
          if-no-files-found: error
          retention-days: 7
        """.trimIndent()
        commitFile(fullName, path, branch, "Add Brawl SSR cloud build workflow", workflow, null)
        true
    }

    suspend fun listRuns(fullName: String, branch: String?, limit: Int = 20): List<GhRun> = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/runs?per_page=$limit$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        List(array.length()) { parseRun(array.getJSONObject(it)) }
    }

    suspend fun latestSuccessfulRun(fullName: String, workflowId: Long, branch: String?): GhRun? = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/workflows/$workflowId/runs?status=success&per_page=1$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        if (array.length() == 0) null else parseRun(array.getJSONObject(0))
    }

    private fun parseRun(o: JSONObject) = GhRun(
        id = o.optLong("id"),
        title = o.optString("display_title").ifBlank { o.optString("name") },
        number = o.optInt("run_number"),
        status = o.optString("status"),
        conclusion = if (o.isNull("conclusion")) null else o.optString("conclusion"),
        branch = o.optString("head_branch"),
        event = o.optString("event"),
        createdAt = o.optString("created_at"),
        sha = o.optString("head_sha"),
        actor = o.optJSONObject("actor")?.optString("login").orEmpty()
    )

    suspend fun listJobs(fullName: String, runId: Long): List<GhJob> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/jobs?per_page=50"))).optJSONArray("jobs") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            val steps = o.optJSONArray("steps") ?: JSONArray()
            GhJob(
                o.optLong("id"), o.optString("name"), o.optString("status"),
                if (o.isNull("conclusion")) null else o.optString("conclusion"),
                List(steps.length()) { s ->
                    val so = steps.getJSONObject(s)
                    GhStep(so.optString("name"), so.optString("status"), if (so.isNull("conclusion")) null else so.optString("conclusion"))
                }
            )
        }
    }

    suspend fun jobLogTail(fullName: String, jobId: Long, maxChars: Int = 9000): String = withContext(Dispatchers.IO) {
        get(api("/repos/$fullName/actions/jobs/$jobId/logs")).takeLast(maxChars)
    }

    suspend fun listArtifacts(fullName: String, runId: Long): List<GhArtifact> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/artifacts"))).optJSONArray("artifacts") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhArtifact(o.optLong("id"), o.optString("name"), o.optLong("size_in_bytes"), o.optBoolean("expired"))
        }
    }

    suspend fun downloadArtifact(fullName: String, artifactId: Long, target: File) = withContext(Dispatchers.IO) {
        // The API answers with a redirect to signed storage; OkHttp drops the auth header on the cross-host hop.
        http.newCall(builder(api("/repos/$fullName/actions/artifacts/$artifactId/zip")).build()).execute().use { response ->
            if (!response.isSuccessful) error(errorMessage(response.code, response.body?.string().orEmpty()))
            val body = response.body ?: error("Empty artifact download.")
            target.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        Unit
    }

    suspend fun cancelRun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/cancel")); Unit
    }

    suspend fun rerun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/rerun")); Unit
    }

    // ---- Issues and pull requests --------------------------------------------------------

    private fun parseIssue(o: JSONObject, pull: Boolean): GhIssue {
        val labels = o.optJSONArray("labels") ?: JSONArray()
        return GhIssue(
            number = o.optInt("number"),
            title = o.optString("title"),
            body = if (o.isNull("body")) "" else o.optString("body"),
            state = o.optString("state"),
            author = o.optJSONObject("user")?.optString("login").orEmpty(),
            createdAt = o.optString("created_at"),
            comments = o.optInt("comments"),
            labels = List(labels.length()) { labels.getJSONObject(it).optString("name") },
            isPull = pull,
            merged = o.has("merged_at") && !o.isNull("merged_at"),
            head = o.optJSONObject("head")?.optString("ref").orEmpty(),
            base = o.optJSONObject("base")?.optString("ref").orEmpty()
        )
    }

    suspend fun listIssues(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues?state=$state&per_page=50")))
        (0 until array.length()).map { array.getJSONObject(it) }.filter { !it.has("pull_request") }.map { parseIssue(it, false) }
    }

    suspend fun listPulls(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/pulls?state=$state&per_page=50")))
        List(array.length()) { parseIssue(array.getJSONObject(it), true) }
    }

    suspend fun listComments(fullName: String, number: Int): List<GhComment> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues/$number/comments?per_page=50")))
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhComment(o.optJSONObject("user")?.optString("login").orEmpty(), o.optString("body"), o.optString("created_at"))
        }
    }

    suspend fun addComment(fullName: String, number: Int, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues/$number/comments"), JSONObject().put("body", body)); Unit
    }

    suspend fun createIssue(fullName: String, title: String, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues"), JSONObject().put("title", title).put("body", body)); Unit
    }

    /** Opens or closes an issue or pull request. */
    suspend fun setState(fullName: String, number: Int, open: Boolean) = withContext(Dispatchers.IO) {
        call("PATCH", api("/repos/$fullName/issues/$number"), JSONObject().put("state", if (open) "open" else "closed")); Unit
    }

    suspend fun createPull(fullName: String, title: String, body: String, head: String, base: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/pulls"), JSONObject().put("title", title).put("body", body).put("head", head).put("base", base)); Unit
    }

    suspend fun mergePull(fullName: String, number: Int, method: String) = withContext(Dispatchers.IO) {
        call("PUT", api("/repos/$fullName/pulls/$number/merge"), JSONObject().put("merge_method", method)); Unit
    }
}
}SDK_ROOT/cmdline-tools" -type f -name sdkmanager | sort -V | tail -n 1)"
          test -x "${'
    suspend fun installCloudBuildWorkflow(fullName: String, branch: String): Boolean = withContext(Dispatchers.IO) {
        val path = ".github/workflows/brawl-ssr-cloud-build.yml"
        try {
            readFile(fullName, path, branch)
            return@withContext false
        } catch (e: Exception) {
            if (!e.message.orEmpty().contains("Not found (404)")) throw e
        }
        val workflow = """
name: Brawl SSR Cloud Build

on:
  workflow_dispatch:
    inputs:
      build_target:
        description: Build output
        required: true
        type: choice
        options:
          - debug-apk
          - release-apk
          - release-aab

permissions:
  contents: read

jobs:
  android-build:
    runs-on: ubuntu-latest
    timeout-minutes: 45
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Install Android SDK packages
        run: |
          SDK_ROOT="${'$'}{ANDROID_HOME:-/usr/local/lib/android/sdk}"
          SDKMANAGER="${'$'}(find "${'$'}SDK_ROOT/cmdline-tools" -type f -name sdkmanager | sort -V | tail -n 1)"
          test -x "${'$'}SDKMANAGER"
          yes | "${'$'}SDKMANAGER" --licenses >/dev/null
          "${'$'}SDKMANAGER" --install "platforms;android-35" "build-tools;35.0.0"

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Build selected target
        env:
          BUILD_TARGET: ${'$'}{{ inputs.build_target }}
        run: |
          test -f gradlew || { echo "::error::Gradle wrapper (gradlew) not found in repository root."; exit 1; }
          chmod +x gradlew
          case "${'$'}BUILD_TARGET" in
            debug-apk) TASK=assembleDebug ;;
            release-apk) TASK=assembleRelease ;;
            release-aab) TASK=bundleRelease ;;
            *) echo "::error::Unknown build target"; exit 1 ;;
          esac
          ./gradlew --no-daemon "${'$'}TASK"

      - name: Upload build outputs
        uses: actions/upload-artifact@v4
        with:
          name: brawl-ssr-${'$'}{{ inputs.build_target }}
          path: |
            **/build/outputs/apk/**/*.apk
            **/build/outputs/bundle/**/*.aab
          if-no-files-found: error
          retention-days: 7
        """.trimIndent()
        commitFile(fullName, path, branch, "Add Brawl SSR cloud build workflow", workflow, null)
        true
    }

    suspend fun listRuns(fullName: String, branch: String?, limit: Int = 20): List<GhRun> = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/runs?per_page=$limit$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        List(array.length()) { parseRun(array.getJSONObject(it)) }
    }

    suspend fun latestSuccessfulRun(fullName: String, workflowId: Long, branch: String?): GhRun? = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/workflows/$workflowId/runs?status=success&per_page=1$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        if (array.length() == 0) null else parseRun(array.getJSONObject(0))
    }

    private fun parseRun(o: JSONObject) = GhRun(
        id = o.optLong("id"),
        title = o.optString("display_title").ifBlank { o.optString("name") },
        number = o.optInt("run_number"),
        status = o.optString("status"),
        conclusion = if (o.isNull("conclusion")) null else o.optString("conclusion"),
        branch = o.optString("head_branch"),
        event = o.optString("event"),
        createdAt = o.optString("created_at"),
        sha = o.optString("head_sha"),
        actor = o.optJSONObject("actor")?.optString("login").orEmpty()
    )

    suspend fun listJobs(fullName: String, runId: Long): List<GhJob> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/jobs?per_page=50"))).optJSONArray("jobs") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            val steps = o.optJSONArray("steps") ?: JSONArray()
            GhJob(
                o.optLong("id"), o.optString("name"), o.optString("status"),
                if (o.isNull("conclusion")) null else o.optString("conclusion"),
                List(steps.length()) { s ->
                    val so = steps.getJSONObject(s)
                    GhStep(so.optString("name"), so.optString("status"), if (so.isNull("conclusion")) null else so.optString("conclusion"))
                }
            )
        }
    }

    suspend fun jobLogTail(fullName: String, jobId: Long, maxChars: Int = 9000): String = withContext(Dispatchers.IO) {
        get(api("/repos/$fullName/actions/jobs/$jobId/logs")).takeLast(maxChars)
    }

    suspend fun listArtifacts(fullName: String, runId: Long): List<GhArtifact> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/artifacts"))).optJSONArray("artifacts") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhArtifact(o.optLong("id"), o.optString("name"), o.optLong("size_in_bytes"), o.optBoolean("expired"))
        }
    }

    suspend fun downloadArtifact(fullName: String, artifactId: Long, target: File) = withContext(Dispatchers.IO) {
        // The API answers with a redirect to signed storage; OkHttp drops the auth header on the cross-host hop.
        http.newCall(builder(api("/repos/$fullName/actions/artifacts/$artifactId/zip")).build()).execute().use { response ->
            if (!response.isSuccessful) error(errorMessage(response.code, response.body?.string().orEmpty()))
            val body = response.body ?: error("Empty artifact download.")
            target.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        Unit
    }

    suspend fun cancelRun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/cancel")); Unit
    }

    suspend fun rerun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/rerun")); Unit
    }

    // ---- Issues and pull requests --------------------------------------------------------

    private fun parseIssue(o: JSONObject, pull: Boolean): GhIssue {
        val labels = o.optJSONArray("labels") ?: JSONArray()
        return GhIssue(
            number = o.optInt("number"),
            title = o.optString("title"),
            body = if (o.isNull("body")) "" else o.optString("body"),
            state = o.optString("state"),
            author = o.optJSONObject("user")?.optString("login").orEmpty(),
            createdAt = o.optString("created_at"),
            comments = o.optInt("comments"),
            labels = List(labels.length()) { labels.getJSONObject(it).optString("name") },
            isPull = pull,
            merged = o.has("merged_at") && !o.isNull("merged_at"),
            head = o.optJSONObject("head")?.optString("ref").orEmpty(),
            base = o.optJSONObject("base")?.optString("ref").orEmpty()
        )
    }

    suspend fun listIssues(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues?state=$state&per_page=50")))
        (0 until array.length()).map { array.getJSONObject(it) }.filter { !it.has("pull_request") }.map { parseIssue(it, false) }
    }

    suspend fun listPulls(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/pulls?state=$state&per_page=50")))
        List(array.length()) { parseIssue(array.getJSONObject(it), true) }
    }

    suspend fun listComments(fullName: String, number: Int): List<GhComment> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues/$number/comments?per_page=50")))
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhComment(o.optJSONObject("user")?.optString("login").orEmpty(), o.optString("body"), o.optString("created_at"))
        }
    }

    suspend fun addComment(fullName: String, number: Int, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues/$number/comments"), JSONObject().put("body", body)); Unit
    }

    suspend fun createIssue(fullName: String, title: String, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues"), JSONObject().put("title", title).put("body", body)); Unit
    }

    /** Opens or closes an issue or pull request. */
    suspend fun setState(fullName: String, number: Int, open: Boolean) = withContext(Dispatchers.IO) {
        call("PATCH", api("/repos/$fullName/issues/$number"), JSONObject().put("state", if (open) "open" else "closed")); Unit
    }

    suspend fun createPull(fullName: String, title: String, body: String, head: String, base: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/pulls"), JSONObject().put("title", title).put("body", body).put("head", head).put("base", base)); Unit
    }

    suspend fun mergePull(fullName: String, number: Int, method: String) = withContext(Dispatchers.IO) {
        call("PUT", api("/repos/$fullName/pulls/$number/merge"), JSONObject().put("merge_method", method)); Unit
    }
}
}SDKMANAGER"
          yes | "${'
    suspend fun installCloudBuildWorkflow(fullName: String, branch: String): Boolean = withContext(Dispatchers.IO) {
        val path = ".github/workflows/brawl-ssr-cloud-build.yml"
        try {
            readFile(fullName, path, branch)
            return@withContext false
        } catch (e: Exception) {
            if (!e.message.orEmpty().contains("Not found (404)")) throw e
        }
        val workflow = """
name: Brawl SSR Cloud Build

on:
  workflow_dispatch:
    inputs:
      build_target:
        description: Build output
        required: true
        type: choice
        options:
          - debug-apk
          - release-apk
          - release-aab

permissions:
  contents: read

jobs:
  android-build:
    runs-on: ubuntu-latest
    timeout-minutes: 45
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Install Android SDK packages
        run: |
          SDK_ROOT="${'$'}{ANDROID_HOME:-/usr/local/lib/android/sdk}"
          SDKMANAGER="${'$'}(find "${'$'}SDK_ROOT/cmdline-tools" -type f -name sdkmanager | sort -V | tail -n 1)"
          test -x "${'$'}SDKMANAGER"
          yes | "${'$'}SDKMANAGER" --licenses >/dev/null
          "${'$'}SDKMANAGER" --install "platforms;android-35" "build-tools;35.0.0"

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Build selected target
        env:
          BUILD_TARGET: ${'$'}{{ inputs.build_target }}
        run: |
          test -f gradlew || { echo "::error::Gradle wrapper (gradlew) not found in repository root."; exit 1; }
          chmod +x gradlew
          case "${'$'}BUILD_TARGET" in
            debug-apk) TASK=assembleDebug ;;
            release-apk) TASK=assembleRelease ;;
            release-aab) TASK=bundleRelease ;;
            *) echo "::error::Unknown build target"; exit 1 ;;
          esac
          ./gradlew --no-daemon "${'$'}TASK"

      - name: Upload build outputs
        uses: actions/upload-artifact@v4
        with:
          name: brawl-ssr-${'$'}{{ inputs.build_target }}
          path: |
            **/build/outputs/apk/**/*.apk
            **/build/outputs/bundle/**/*.aab
          if-no-files-found: error
          retention-days: 7
        """.trimIndent()
        commitFile(fullName, path, branch, "Add Brawl SSR cloud build workflow", workflow, null)
        true
    }

    suspend fun listRuns(fullName: String, branch: String?, limit: Int = 20): List<GhRun> = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/runs?per_page=$limit$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        List(array.length()) { parseRun(array.getJSONObject(it)) }
    }

    suspend fun latestSuccessfulRun(fullName: String, workflowId: Long, branch: String?): GhRun? = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/workflows/$workflowId/runs?status=success&per_page=1$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        if (array.length() == 0) null else parseRun(array.getJSONObject(0))
    }

    private fun parseRun(o: JSONObject) = GhRun(
        id = o.optLong("id"),
        title = o.optString("display_title").ifBlank { o.optString("name") },
        number = o.optInt("run_number"),
        status = o.optString("status"),
        conclusion = if (o.isNull("conclusion")) null else o.optString("conclusion"),
        branch = o.optString("head_branch"),
        event = o.optString("event"),
        createdAt = o.optString("created_at"),
        sha = o.optString("head_sha"),
        actor = o.optJSONObject("actor")?.optString("login").orEmpty()
    )

    suspend fun listJobs(fullName: String, runId: Long): List<GhJob> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/jobs?per_page=50"))).optJSONArray("jobs") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            val steps = o.optJSONArray("steps") ?: JSONArray()
            GhJob(
                o.optLong("id"), o.optString("name"), o.optString("status"),
                if (o.isNull("conclusion")) null else o.optString("conclusion"),
                List(steps.length()) { s ->
                    val so = steps.getJSONObject(s)
                    GhStep(so.optString("name"), so.optString("status"), if (so.isNull("conclusion")) null else so.optString("conclusion"))
                }
            )
        }
    }

    suspend fun jobLogTail(fullName: String, jobId: Long, maxChars: Int = 9000): String = withContext(Dispatchers.IO) {
        get(api("/repos/$fullName/actions/jobs/$jobId/logs")).takeLast(maxChars)
    }

    suspend fun listArtifacts(fullName: String, runId: Long): List<GhArtifact> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/artifacts"))).optJSONArray("artifacts") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhArtifact(o.optLong("id"), o.optString("name"), o.optLong("size_in_bytes"), o.optBoolean("expired"))
        }
    }

    suspend fun downloadArtifact(fullName: String, artifactId: Long, target: File) = withContext(Dispatchers.IO) {
        // The API answers with a redirect to signed storage; OkHttp drops the auth header on the cross-host hop.
        http.newCall(builder(api("/repos/$fullName/actions/artifacts/$artifactId/zip")).build()).execute().use { response ->
            if (!response.isSuccessful) error(errorMessage(response.code, response.body?.string().orEmpty()))
            val body = response.body ?: error("Empty artifact download.")
            target.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        Unit
    }

    suspend fun cancelRun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/cancel")); Unit
    }

    suspend fun rerun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/rerun")); Unit
    }

    // ---- Issues and pull requests --------------------------------------------------------

    private fun parseIssue(o: JSONObject, pull: Boolean): GhIssue {
        val labels = o.optJSONArray("labels") ?: JSONArray()
        return GhIssue(
            number = o.optInt("number"),
            title = o.optString("title"),
            body = if (o.isNull("body")) "" else o.optString("body"),
            state = o.optString("state"),
            author = o.optJSONObject("user")?.optString("login").orEmpty(),
            createdAt = o.optString("created_at"),
            comments = o.optInt("comments"),
            labels = List(labels.length()) { labels.getJSONObject(it).optString("name") },
            isPull = pull,
            merged = o.has("merged_at") && !o.isNull("merged_at"),
            head = o.optJSONObject("head")?.optString("ref").orEmpty(),
            base = o.optJSONObject("base")?.optString("ref").orEmpty()
        )
    }

    suspend fun listIssues(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues?state=$state&per_page=50")))
        (0 until array.length()).map { array.getJSONObject(it) }.filter { !it.has("pull_request") }.map { parseIssue(it, false) }
    }

    suspend fun listPulls(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/pulls?state=$state&per_page=50")))
        List(array.length()) { parseIssue(array.getJSONObject(it), true) }
    }

    suspend fun listComments(fullName: String, number: Int): List<GhComment> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues/$number/comments?per_page=50")))
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhComment(o.optJSONObject("user")?.optString("login").orEmpty(), o.optString("body"), o.optString("created_at"))
        }
    }

    suspend fun addComment(fullName: String, number: Int, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues/$number/comments"), JSONObject().put("body", body)); Unit
    }

    suspend fun createIssue(fullName: String, title: String, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues"), JSONObject().put("title", title).put("body", body)); Unit
    }

    /** Opens or closes an issue or pull request. */
    suspend fun setState(fullName: String, number: Int, open: Boolean) = withContext(Dispatchers.IO) {
        call("PATCH", api("/repos/$fullName/issues/$number"), JSONObject().put("state", if (open) "open" else "closed")); Unit
    }

    suspend fun createPull(fullName: String, title: String, body: String, head: String, base: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/pulls"), JSONObject().put("title", title).put("body", body).put("head", head).put("base", base)); Unit
    }

    suspend fun mergePull(fullName: String, number: Int, method: String) = withContext(Dispatchers.IO) {
        call("PUT", api("/repos/$fullName/pulls/$number/merge"), JSONObject().put("merge_method", method)); Unit
    }
}
}SDKMANAGER" --licenses >/dev/null
          "${'
    suspend fun installCloudBuildWorkflow(fullName: String, branch: String): Boolean = withContext(Dispatchers.IO) {
        val path = ".github/workflows/brawl-ssr-cloud-build.yml"
        try {
            readFile(fullName, path, branch)
            return@withContext false
        } catch (e: Exception) {
            if (!e.message.orEmpty().contains("Not found (404)")) throw e
        }
        val workflow = """
name: Brawl SSR Cloud Build

on:
  workflow_dispatch:
    inputs:
      build_target:
        description: Build output
        required: true
        type: choice
        options:
          - debug-apk
          - release-apk
          - release-aab

permissions:
  contents: read

jobs:
  android-build:
    runs-on: ubuntu-latest
    timeout-minutes: 45
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Install Android SDK packages
        run: |
          SDK_ROOT="${'$'}{ANDROID_HOME:-/usr/local/lib/android/sdk}"
          SDKMANAGER="${'$'}(find "${'$'}SDK_ROOT/cmdline-tools" -type f -name sdkmanager | sort -V | tail -n 1)"
          test -x "${'$'}SDKMANAGER"
          yes | "${'$'}SDKMANAGER" --licenses >/dev/null
          "${'$'}SDKMANAGER" --install "platforms;android-35" "build-tools;35.0.0"

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Build selected target
        env:
          BUILD_TARGET: ${'$'}{{ inputs.build_target }}
        run: |
          test -f gradlew || { echo "::error::Gradle wrapper (gradlew) not found in repository root."; exit 1; }
          chmod +x gradlew
          case "${'$'}BUILD_TARGET" in
            debug-apk) TASK=assembleDebug ;;
            release-apk) TASK=assembleRelease ;;
            release-aab) TASK=bundleRelease ;;
            *) echo "::error::Unknown build target"; exit 1 ;;
          esac
          ./gradlew --no-daemon "${'$'}TASK"

      - name: Upload build outputs
        uses: actions/upload-artifact@v4
        with:
          name: brawl-ssr-${'$'}{{ inputs.build_target }}
          path: |
            **/build/outputs/apk/**/*.apk
            **/build/outputs/bundle/**/*.aab
          if-no-files-found: error
          retention-days: 7
        """.trimIndent()
        commitFile(fullName, path, branch, "Add Brawl SSR cloud build workflow", workflow, null)
        true
    }

    suspend fun listRuns(fullName: String, branch: String?, limit: Int = 20): List<GhRun> = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/runs?per_page=$limit$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        List(array.length()) { parseRun(array.getJSONObject(it)) }
    }

    suspend fun latestSuccessfulRun(fullName: String, workflowId: Long, branch: String?): GhRun? = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/workflows/$workflowId/runs?status=success&per_page=1$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        if (array.length() == 0) null else parseRun(array.getJSONObject(0))
    }

    private fun parseRun(o: JSONObject) = GhRun(
        id = o.optLong("id"),
        title = o.optString("display_title").ifBlank { o.optString("name") },
        number = o.optInt("run_number"),
        status = o.optString("status"),
        conclusion = if (o.isNull("conclusion")) null else o.optString("conclusion"),
        branch = o.optString("head_branch"),
        event = o.optString("event"),
        createdAt = o.optString("created_at"),
        sha = o.optString("head_sha"),
        actor = o.optJSONObject("actor")?.optString("login").orEmpty()
    )

    suspend fun listJobs(fullName: String, runId: Long): List<GhJob> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/jobs?per_page=50"))).optJSONArray("jobs") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            val steps = o.optJSONArray("steps") ?: JSONArray()
            GhJob(
                o.optLong("id"), o.optString("name"), o.optString("status"),
                if (o.isNull("conclusion")) null else o.optString("conclusion"),
                List(steps.length()) { s ->
                    val so = steps.getJSONObject(s)
                    GhStep(so.optString("name"), so.optString("status"), if (so.isNull("conclusion")) null else so.optString("conclusion"))
                }
            )
        }
    }

    suspend fun jobLogTail(fullName: String, jobId: Long, maxChars: Int = 9000): String = withContext(Dispatchers.IO) {
        get(api("/repos/$fullName/actions/jobs/$jobId/logs")).takeLast(maxChars)
    }

    suspend fun listArtifacts(fullName: String, runId: Long): List<GhArtifact> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/artifacts"))).optJSONArray("artifacts") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhArtifact(o.optLong("id"), o.optString("name"), o.optLong("size_in_bytes"), o.optBoolean("expired"))
        }
    }

    suspend fun downloadArtifact(fullName: String, artifactId: Long, target: File) = withContext(Dispatchers.IO) {
        // The API answers with a redirect to signed storage; OkHttp drops the auth header on the cross-host hop.
        http.newCall(builder(api("/repos/$fullName/actions/artifacts/$artifactId/zip")).build()).execute().use { response ->
            if (!response.isSuccessful) error(errorMessage(response.code, response.body?.string().orEmpty()))
            val body = response.body ?: error("Empty artifact download.")
            target.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        Unit
    }

    suspend fun cancelRun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/cancel")); Unit
    }

    suspend fun rerun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/rerun")); Unit
    }

    // ---- Issues and pull requests --------------------------------------------------------

    private fun parseIssue(o: JSONObject, pull: Boolean): GhIssue {
        val labels = o.optJSONArray("labels") ?: JSONArray()
        return GhIssue(
            number = o.optInt("number"),
            title = o.optString("title"),
            body = if (o.isNull("body")) "" else o.optString("body"),
            state = o.optString("state"),
            author = o.optJSONObject("user")?.optString("login").orEmpty(),
            createdAt = o.optString("created_at"),
            comments = o.optInt("comments"),
            labels = List(labels.length()) { labels.getJSONObject(it).optString("name") },
            isPull = pull,
            merged = o.has("merged_at") && !o.isNull("merged_at"),
            head = o.optJSONObject("head")?.optString("ref").orEmpty(),
            base = o.optJSONObject("base")?.optString("ref").orEmpty()
        )
    }

    suspend fun listIssues(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues?state=$state&per_page=50")))
        (0 until array.length()).map { array.getJSONObject(it) }.filter { !it.has("pull_request") }.map { parseIssue(it, false) }
    }

    suspend fun listPulls(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/pulls?state=$state&per_page=50")))
        List(array.length()) { parseIssue(array.getJSONObject(it), true) }
    }

    suspend fun listComments(fullName: String, number: Int): List<GhComment> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues/$number/comments?per_page=50")))
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhComment(o.optJSONObject("user")?.optString("login").orEmpty(), o.optString("body"), o.optString("created_at"))
        }
    }

    suspend fun addComment(fullName: String, number: Int, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues/$number/comments"), JSONObject().put("body", body)); Unit
    }

    suspend fun createIssue(fullName: String, title: String, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues"), JSONObject().put("title", title).put("body", body)); Unit
    }

    /** Opens or closes an issue or pull request. */
    suspend fun setState(fullName: String, number: Int, open: Boolean) = withContext(Dispatchers.IO) {
        call("PATCH", api("/repos/$fullName/issues/$number"), JSONObject().put("state", if (open) "open" else "closed")); Unit
    }

    suspend fun createPull(fullName: String, title: String, body: String, head: String, base: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/pulls"), JSONObject().put("title", title).put("body", body).put("head", head).put("base", base)); Unit
    }

    suspend fun mergePull(fullName: String, number: Int, method: String) = withContext(Dispatchers.IO) {
        call("PUT", api("/repos/$fullName/pulls/$number/merge"), JSONObject().put("merge_method", method)); Unit
    }
}
}SDKMANAGER" --install "platforms;android-35" "build-tools;35.0.0"

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Build debug APK
        run: |
          test -f gradlew || { echo "::error::Gradle wrapper (gradlew) not found in repository root."; exit 1; }
          chmod +x gradlew
          ./gradlew --no-daemon assembleDebug

      - name: Upload debug APK
        uses: actions/upload-artifact@v4
        with:
          name: brawl-ssr-auto-debug-${'
    suspend fun installCloudBuildWorkflow(fullName: String, branch: String): Boolean = withContext(Dispatchers.IO) {
        val path = ".github/workflows/brawl-ssr-cloud-build.yml"
        try {
            readFile(fullName, path, branch)
            return@withContext false
        } catch (e: Exception) {
            if (!e.message.orEmpty().contains("Not found (404)")) throw e
        }
        val workflow = """
name: Brawl SSR Cloud Build

on:
  workflow_dispatch:
    inputs:
      build_target:
        description: Build output
        required: true
        type: choice
        options:
          - debug-apk
          - release-apk
          - release-aab

permissions:
  contents: read

jobs:
  android-build:
    runs-on: ubuntu-latest
    timeout-minutes: 45
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Install Android SDK packages
        run: |
          SDK_ROOT="${'$'}{ANDROID_HOME:-/usr/local/lib/android/sdk}"
          SDKMANAGER="${'$'}(find "${'$'}SDK_ROOT/cmdline-tools" -type f -name sdkmanager | sort -V | tail -n 1)"
          test -x "${'$'}SDKMANAGER"
          yes | "${'$'}SDKMANAGER" --licenses >/dev/null
          "${'$'}SDKMANAGER" --install "platforms;android-35" "build-tools;35.0.0"

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Build selected target
        env:
          BUILD_TARGET: ${'$'}{{ inputs.build_target }}
        run: |
          test -f gradlew || { echo "::error::Gradle wrapper (gradlew) not found in repository root."; exit 1; }
          chmod +x gradlew
          case "${'$'}BUILD_TARGET" in
            debug-apk) TASK=assembleDebug ;;
            release-apk) TASK=assembleRelease ;;
            release-aab) TASK=bundleRelease ;;
            *) echo "::error::Unknown build target"; exit 1 ;;
          esac
          ./gradlew --no-daemon "${'$'}TASK"

      - name: Upload build outputs
        uses: actions/upload-artifact@v4
        with:
          name: brawl-ssr-${'$'}{{ inputs.build_target }}
          path: |
            **/build/outputs/apk/**/*.apk
            **/build/outputs/bundle/**/*.aab
          if-no-files-found: error
          retention-days: 7
        """.trimIndent()
        commitFile(fullName, path, branch, "Add Brawl SSR cloud build workflow", workflow, null)
        true
    }

    suspend fun listRuns(fullName: String, branch: String?, limit: Int = 20): List<GhRun> = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/runs?per_page=$limit$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        List(array.length()) { parseRun(array.getJSONObject(it)) }
    }

    suspend fun latestSuccessfulRun(fullName: String, workflowId: Long, branch: String?): GhRun? = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/workflows/$workflowId/runs?status=success&per_page=1$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        if (array.length() == 0) null else parseRun(array.getJSONObject(0))
    }

    private fun parseRun(o: JSONObject) = GhRun(
        id = o.optLong("id"),
        title = o.optString("display_title").ifBlank { o.optString("name") },
        number = o.optInt("run_number"),
        status = o.optString("status"),
        conclusion = if (o.isNull("conclusion")) null else o.optString("conclusion"),
        branch = o.optString("head_branch"),
        event = o.optString("event"),
        createdAt = o.optString("created_at"),
        sha = o.optString("head_sha"),
        actor = o.optJSONObject("actor")?.optString("login").orEmpty()
    )

    suspend fun listJobs(fullName: String, runId: Long): List<GhJob> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/jobs?per_page=50"))).optJSONArray("jobs") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            val steps = o.optJSONArray("steps") ?: JSONArray()
            GhJob(
                o.optLong("id"), o.optString("name"), o.optString("status"),
                if (o.isNull("conclusion")) null else o.optString("conclusion"),
                List(steps.length()) { s ->
                    val so = steps.getJSONObject(s)
                    GhStep(so.optString("name"), so.optString("status"), if (so.isNull("conclusion")) null else so.optString("conclusion"))
                }
            )
        }
    }

    suspend fun jobLogTail(fullName: String, jobId: Long, maxChars: Int = 9000): String = withContext(Dispatchers.IO) {
        get(api("/repos/$fullName/actions/jobs/$jobId/logs")).takeLast(maxChars)
    }

    suspend fun listArtifacts(fullName: String, runId: Long): List<GhArtifact> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/artifacts"))).optJSONArray("artifacts") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhArtifact(o.optLong("id"), o.optString("name"), o.optLong("size_in_bytes"), o.optBoolean("expired"))
        }
    }

    suspend fun downloadArtifact(fullName: String, artifactId: Long, target: File) = withContext(Dispatchers.IO) {
        // The API answers with a redirect to signed storage; OkHttp drops the auth header on the cross-host hop.
        http.newCall(builder(api("/repos/$fullName/actions/artifacts/$artifactId/zip")).build()).execute().use { response ->
            if (!response.isSuccessful) error(errorMessage(response.code, response.body?.string().orEmpty()))
            val body = response.body ?: error("Empty artifact download.")
            target.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        Unit
    }

    suspend fun cancelRun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/cancel")); Unit
    }

    suspend fun rerun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/rerun")); Unit
    }

    // ---- Issues and pull requests --------------------------------------------------------

    private fun parseIssue(o: JSONObject, pull: Boolean): GhIssue {
        val labels = o.optJSONArray("labels") ?: JSONArray()
        return GhIssue(
            number = o.optInt("number"),
            title = o.optString("title"),
            body = if (o.isNull("body")) "" else o.optString("body"),
            state = o.optString("state"),
            author = o.optJSONObject("user")?.optString("login").orEmpty(),
            createdAt = o.optString("created_at"),
            comments = o.optInt("comments"),
            labels = List(labels.length()) { labels.getJSONObject(it).optString("name") },
            isPull = pull,
            merged = o.has("merged_at") && !o.isNull("merged_at"),
            head = o.optJSONObject("head")?.optString("ref").orEmpty(),
            base = o.optJSONObject("base")?.optString("ref").orEmpty()
        )
    }

    suspend fun listIssues(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues?state=$state&per_page=50")))
        (0 until array.length()).map { array.getJSONObject(it) }.filter { !it.has("pull_request") }.map { parseIssue(it, false) }
    }

    suspend fun listPulls(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/pulls?state=$state&per_page=50")))
        List(array.length()) { parseIssue(array.getJSONObject(it), true) }
    }

    suspend fun listComments(fullName: String, number: Int): List<GhComment> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues/$number/comments?per_page=50")))
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhComment(o.optJSONObject("user")?.optString("login").orEmpty(), o.optString("body"), o.optString("created_at"))
        }
    }

    suspend fun addComment(fullName: String, number: Int, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues/$number/comments"), JSONObject().put("body", body)); Unit
    }

    suspend fun createIssue(fullName: String, title: String, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues"), JSONObject().put("title", title).put("body", body)); Unit
    }

    /** Opens or closes an issue or pull request. */
    suspend fun setState(fullName: String, number: Int, open: Boolean) = withContext(Dispatchers.IO) {
        call("PATCH", api("/repos/$fullName/issues/$number"), JSONObject().put("state", if (open) "open" else "closed")); Unit
    }

    suspend fun createPull(fullName: String, title: String, body: String, head: String, base: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/pulls"), JSONObject().put("title", title).put("body", body).put("head", head).put("base", base)); Unit
    }

    suspend fun mergePull(fullName: String, number: Int, method: String) = withContext(Dispatchers.IO) {
        call("PUT", api("/repos/$fullName/pulls/$number/merge"), JSONObject().put("merge_method", method)); Unit
    }
}
}{{ github.run_number }}
          path: '**/build/outputs/apk/**/*.apk'
          if-no-files-found: error
          retention-days: 7
        """.trimIndent()
        commitFile(fullName, path, branch, "Enable Brawl SSR automatic push builds", workflow, null)
        true
    }

    /** Removes only the auto-build workflow created by Brawl SSR, never a user-owned file. */
    suspend fun disableAutoBuildWorkflow(fullName: String, branch: String): Boolean = withContext(Dispatchers.IO) {
        val path = ".github/workflows/brawl-ssr-auto-build.yml"
        val existing = try {
            readFile(fullName, path, branch)
        } catch (e: Exception) {
            if (e.message.orEmpty().contains("Not found (404)")) return@withContext false
            throw e
        }
        if (existing.text?.contains("# Managed by Brawl SSR.") != true) {
            error("This workflow was not created by Brawl SSR, so it was left untouched.")
        }
        deleteFile(fullName, path, branch, "Disable Brawl SSR automatic push builds", existing.sha)
        true
    }

    /** Installs the Brawl SSR cloud builder on the selected branch without overwriting an existing workflow. */
    suspend fun installCloudBuildWorkflow(fullName: String, branch: String): Boolean = withContext(Dispatchers.IO) {
        val path = ".github/workflows/brawl-ssr-cloud-build.yml"
        try {
            readFile(fullName, path, branch)
            return@withContext false
        } catch (e: Exception) {
            if (!e.message.orEmpty().contains("Not found (404)")) throw e
        }
        val workflow = """
name: Brawl SSR Cloud Build

on:
  workflow_dispatch:
    inputs:
      build_target:
        description: Build output
        required: true
        type: choice
        options:
          - debug-apk
          - release-apk
          - release-aab

permissions:
  contents: read

jobs:
  android-build:
    runs-on: ubuntu-latest
    timeout-minutes: 45
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Install Android SDK packages
        run: |
          SDK_ROOT="${'$'}{ANDROID_HOME:-/usr/local/lib/android/sdk}"
          SDKMANAGER="${'$'}(find "${'$'}SDK_ROOT/cmdline-tools" -type f -name sdkmanager | sort -V | tail -n 1)"
          test -x "${'$'}SDKMANAGER"
          yes | "${'$'}SDKMANAGER" --licenses >/dev/null
          "${'$'}SDKMANAGER" --install "platforms;android-35" "build-tools;35.0.0"

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Build selected target
        env:
          BUILD_TARGET: ${'$'}{{ inputs.build_target }}
        run: |
          test -f gradlew || { echo "::error::Gradle wrapper (gradlew) not found in repository root."; exit 1; }
          chmod +x gradlew
          case "${'$'}BUILD_TARGET" in
            debug-apk) TASK=assembleDebug ;;
            release-apk) TASK=assembleRelease ;;
            release-aab) TASK=bundleRelease ;;
            *) echo "::error::Unknown build target"; exit 1 ;;
          esac
          ./gradlew --no-daemon "${'$'}TASK"

      - name: Upload build outputs
        uses: actions/upload-artifact@v4
        with:
          name: brawl-ssr-${'$'}{{ inputs.build_target }}
          path: |
            **/build/outputs/apk/**/*.apk
            **/build/outputs/bundle/**/*.aab
          if-no-files-found: error
          retention-days: 7
        """.trimIndent()
        commitFile(fullName, path, branch, "Add Brawl SSR cloud build workflow", workflow, null)
        true
    }

    suspend fun listRuns(fullName: String, branch: String?, limit: Int = 20): List<GhRun> = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/runs?per_page=$limit$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        List(array.length()) { parseRun(array.getJSONObject(it)) }
    }

    suspend fun latestSuccessfulRun(fullName: String, workflowId: Long, branch: String?): GhRun? = withContext(Dispatchers.IO) {
        val branchPart = if (branch.isNullOrBlank()) "" else "&branch=${enc(branch)}"
        val array = JSONObject(get(api("/repos/$fullName/actions/workflows/$workflowId/runs?status=success&per_page=1$branchPart"))).optJSONArray("workflow_runs") ?: JSONArray()
        if (array.length() == 0) null else parseRun(array.getJSONObject(0))
    }

    private fun parseRun(o: JSONObject) = GhRun(
        id = o.optLong("id"),
        title = o.optString("display_title").ifBlank { o.optString("name") },
        number = o.optInt("run_number"),
        status = o.optString("status"),
        conclusion = if (o.isNull("conclusion")) null else o.optString("conclusion"),
        branch = o.optString("head_branch"),
        event = o.optString("event"),
        createdAt = o.optString("created_at"),
        sha = o.optString("head_sha"),
        actor = o.optJSONObject("actor")?.optString("login").orEmpty()
    )

    suspend fun listJobs(fullName: String, runId: Long): List<GhJob> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/jobs?per_page=50"))).optJSONArray("jobs") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            val steps = o.optJSONArray("steps") ?: JSONArray()
            GhJob(
                o.optLong("id"), o.optString("name"), o.optString("status"),
                if (o.isNull("conclusion")) null else o.optString("conclusion"),
                List(steps.length()) { s ->
                    val so = steps.getJSONObject(s)
                    GhStep(so.optString("name"), so.optString("status"), if (so.isNull("conclusion")) null else so.optString("conclusion"))
                }
            )
        }
    }

    suspend fun jobLogTail(fullName: String, jobId: Long, maxChars: Int = 9000): String = withContext(Dispatchers.IO) {
        get(api("/repos/$fullName/actions/jobs/$jobId/logs")).takeLast(maxChars)
    }

    suspend fun listArtifacts(fullName: String, runId: Long): List<GhArtifact> = withContext(Dispatchers.IO) {
        val array = JSONObject(get(api("/repos/$fullName/actions/runs/$runId/artifacts"))).optJSONArray("artifacts") ?: JSONArray()
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhArtifact(o.optLong("id"), o.optString("name"), o.optLong("size_in_bytes"), o.optBoolean("expired"))
        }
    }

    suspend fun downloadArtifact(fullName: String, artifactId: Long, target: File) = withContext(Dispatchers.IO) {
        // The API answers with a redirect to signed storage; OkHttp drops the auth header on the cross-host hop.
        http.newCall(builder(api("/repos/$fullName/actions/artifacts/$artifactId/zip")).build()).execute().use { response ->
            if (!response.isSuccessful) error(errorMessage(response.code, response.body?.string().orEmpty()))
            val body = response.body ?: error("Empty artifact download.")
            target.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        Unit
    }

    suspend fun cancelRun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/cancel")); Unit
    }

    suspend fun rerun(fullName: String, runId: Long) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/actions/runs/$runId/rerun")); Unit
    }

    // ---- Issues and pull requests --------------------------------------------------------

    private fun parseIssue(o: JSONObject, pull: Boolean): GhIssue {
        val labels = o.optJSONArray("labels") ?: JSONArray()
        return GhIssue(
            number = o.optInt("number"),
            title = o.optString("title"),
            body = if (o.isNull("body")) "" else o.optString("body"),
            state = o.optString("state"),
            author = o.optJSONObject("user")?.optString("login").orEmpty(),
            createdAt = o.optString("created_at"),
            comments = o.optInt("comments"),
            labels = List(labels.length()) { labels.getJSONObject(it).optString("name") },
            isPull = pull,
            merged = o.has("merged_at") && !o.isNull("merged_at"),
            head = o.optJSONObject("head")?.optString("ref").orEmpty(),
            base = o.optJSONObject("base")?.optString("ref").orEmpty()
        )
    }

    suspend fun listIssues(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues?state=$state&per_page=50")))
        (0 until array.length()).map { array.getJSONObject(it) }.filter { !it.has("pull_request") }.map { parseIssue(it, false) }
    }

    suspend fun listPulls(fullName: String, state: String): List<GhIssue> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/pulls?state=$state&per_page=50")))
        List(array.length()) { parseIssue(array.getJSONObject(it), true) }
    }

    suspend fun listComments(fullName: String, number: Int): List<GhComment> = withContext(Dispatchers.IO) {
        val array = JSONArray(get(api("/repos/$fullName/issues/$number/comments?per_page=50")))
        List(array.length()) {
            val o = array.getJSONObject(it)
            GhComment(o.optJSONObject("user")?.optString("login").orEmpty(), o.optString("body"), o.optString("created_at"))
        }
    }

    suspend fun addComment(fullName: String, number: Int, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues/$number/comments"), JSONObject().put("body", body)); Unit
    }

    suspend fun createIssue(fullName: String, title: String, body: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/issues"), JSONObject().put("title", title).put("body", body)); Unit
    }

    /** Opens or closes an issue or pull request. */
    suspend fun setState(fullName: String, number: Int, open: Boolean) = withContext(Dispatchers.IO) {
        call("PATCH", api("/repos/$fullName/issues/$number"), JSONObject().put("state", if (open) "open" else "closed")); Unit
    }

    suspend fun createPull(fullName: String, title: String, body: String, head: String, base: String) = withContext(Dispatchers.IO) {
        call("POST", api("/repos/$fullName/pulls"), JSONObject().put("title", title).put("body", body).put("head", head).put("base", base)); Unit
    }

    suspend fun mergePull(fullName: String, number: Int, method: String) = withContext(Dispatchers.IO) {
        call("PUT", api("/repos/$fullName/pulls/$number/merge"), JSONObject().put("merge_method", method)); Unit
    }
}
