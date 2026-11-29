package com.brawlssr.builder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Only one Gradle build may run at a time (manual or automatic); the phone cannot afford two. */
object BuildGate {
    val running = AtomicBoolean(false)
}

/**
 * An automatic build rule.
 * - [onlyOnChange] = true: "push-triggered" — build when the branch head moves (checked by polling).
 * - [onlyOnChange] = false: "scheduled" — build every [intervalMinutes] regardless.
 */
data class AutoBuildRule(
    val id: String,
    val repo: String,
    val branch: String,
    val task: BuildTask,
    val profileId: String?,
    val intervalMinutes: Int,
    val onlyOnChange: Boolean,
    val enabled: Boolean = true,
    val lastSha: String = "",
    val lastRunAt: Long = 0L,
    val lastStatus: String = ""
)

class AutoBuildStore(context: Context) {
    private val prefs = context.getSharedPreferences("auto_build_rules", Context.MODE_PRIVATE)

    @Synchronized
    fun list(): List<AutoBuildRule> = try {
        val array = JSONArray(prefs.getString("rules", "[]"))
        List(array.length()) {
            val o = array.getJSONObject(it)
            AutoBuildRule(
                id = o.getString("id"),
                repo = o.getString("repo"),
                branch = o.optString("branch", "main"),
                task = runCatching { BuildTask.valueOf(o.optString("task")) }.getOrDefault(BuildTask.DEBUG_APK),
                profileId = o.optString("profile").ifBlank { null },
                intervalMinutes = o.optInt("interval", 60),
                onlyOnChange = o.optBoolean("onlyOnChange", true),
                enabled = o.optBoolean("enabled", true),
                lastSha = o.optString("lastSha"),
                lastRunAt = o.optLong("lastRunAt"),
                lastStatus = o.optString("lastStatus")
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    @Synchronized
    fun add(rule: AutoBuildRule) = save(list() + rule)

    @Synchronized
    fun update(rule: AutoBuildRule) = save(list().map { if (it.id == rule.id) rule else it })

    @Synchronized
    fun remove(id: String) = save(list().filterNot { it.id == id })

    private fun save(rules: List<AutoBuildRule>) {
        val array = JSONArray()
        rules.forEach {
            array.put(
                JSONObject().put("id", it.id).put("repo", it.repo).put("branch", it.branch).put("task", it.task.name)
                    .put("profile", it.profileId ?: "").put("interval", it.intervalMinutes).put("onlyOnChange", it.onlyOnChange)
                    .put("enabled", it.enabled).put("lastSha", it.lastSha).put("lastRunAt", it.lastRunAt).put("lastStatus", it.lastStatus)
            )
        }
        prefs.edit().putString("rules", array.toString()).apply()
    }

    companion object {
        fun newRule(repo: String, branch: String, task: BuildTask, profileId: String?, intervalMinutes: Int, onlyOnChange: Boolean) =
            AutoBuildRule(UUID.randomUUID().toString(), repo.trim(), branch.trim().ifBlank { "main" }, task, profileId, intervalMinutes, onlyOnChange)
    }
}

object AutoBuildScheduler {
    private const val PERIODIC = "brawlssr-auto-builds"

    /** Starts the 15-minute poller while at least one rule is enabled; stops it otherwise. */
    fun sync(context: Context) {
        val manager = WorkManager.getInstance(context)
        if (AutoBuildStore(context).list().none { it.enabled }) {
            manager.cancelUniqueWork(PERIODIC)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .setRequiresBatteryNotLow(true)
            .build()
        manager.enqueueUniquePeriodicWork(
            PERIODIC,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<AutoBuildWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
                .build()
        )
    }

    fun runNow(context: Context, ruleId: String) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            "brawlssr-auto-now",
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<AutoBuildWorker>()
                .setInputData(Data.Builder().putString("ruleId", ruleId).build())
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
        )
    }
}

class AutoBuildWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("Checking automatic builds…")

    private fun foregroundInfo(text: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel("brawlssr_auto", "Automatic builds", NotificationManager.IMPORTANCE_LOW))
        val notification = NotificationCompat.Builder(applicationContext, "brawlssr_auto")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Brawl SSR")
            .setContentText(text)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(4201, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(4201, notification)
    }

    override suspend fun doWork(): Result {
        val context = applicationContext
        val store = AutoBuildStore(context)
        val forced = inputData.getString("ruleId")
        val rules = store.list().filter { it.enabled && (forced == null || it.id == forced) }
        if (rules.isEmpty()) return Result.success()
        val client = BuildClient(context)
        if (!client.toolchainReady()) return Result.success()
        val token = SecureStore(context).get("github_token").orEmpty()
        val github = GitHubClient(token)
        val signing = SigningManager(context)

        for (rule in rules) {
            val now = System.currentTimeMillis()
            // Skip rules that are not due yet (a minute of slack for WorkManager jitter).
            if (forced == null && !rule.onlyOnChange && now - rule.lastRunAt < rule.intervalMinutes * 60_000L - 60_000L) continue
            if (forced == null && rule.onlyOnChange && now - rule.lastRunAt < rule.intervalMinutes * 60_000L - 60_000L && rule.lastRunAt != 0L) continue
            try {
                val sha = github.latestSha(rule.repo, rule.branch)
                if (forced == null && rule.onlyOnChange && sha == rule.lastSha) {
                    continue
                }
                if (BuildGate.running.get()) {
                    store.update(rule.copy(lastStatus = "Skipped: another build was running"))
                    continue
                }
                try { setForeground(foregroundInfo("Building ${rule.repo}@${sha.take(7)}")) } catch (_: Exception) { /* not allowed from background on some devices */ }
                val zip = client.downloadRepositoryZip("https://github.com/${rule.repo}", sha, token)
                try {
                    val profile = signing.list().firstOrNull { it.id == rule.profileId }
                    val options = BuildOptions(rule.task, profile, rule.repo, sha.take(7))
                    val prefs = context.getSharedPreferences("local_build_history", Context.MODE_PRIVATE)
                    val history = loadHistory(prefs.getString("runs", "[]").orEmpty())
                    val run = client.start(zip, "${rule.repo.substringAfter('/')}-${sha.take(7)}.zip", history.size + 1, options) { }
                    val merged = (listOf(run) + loadHistory(prefs.getString("runs", "[]").orEmpty()))
                        .distinctBy { it.id }.sortedByDescending { it.createdAt }.take(200)
                    prefs.edit().putString("runs", encodeHistory(merged)).apply()
                    store.update(
                        rule.copy(
                            lastSha = sha,
                            lastRunAt = System.currentTimeMillis(),
                            lastStatus = if (run.conclusion == "success") "Built ${sha.take(7)} successfully" else "Build of ${sha.take(7)} failed"
                        )
                    )
                } finally {
                    zip.delete()
                }
            } catch (e: Exception) {
                store.update(rule.copy(lastStatus = "Error: ${e.message ?: e.javaClass.simpleName}".take(160)))
            }
        }
        return Result.success()
    }
}
