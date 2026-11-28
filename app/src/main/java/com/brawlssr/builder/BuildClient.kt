package com.brawlssr.builder


import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.os.PowerManager
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private fun safeWalkFiles(root: File, maxDepth: Int): Sequence<File> = sequence {
    if (!root.exists() || !root.isDirectory) return@sequence
    val pending = java.util.ArrayDeque<Pair<File, Int>>()
    pending.add(root to 0)
    while (pending.isNotEmpty()) {
        val (current, depth) = pending.removeFirst()
        yield(current)
        if (!current.isDirectory || depth >= maxDepth) continue
        val children = try { current.listFiles() } catch (_: SecurityException) { null } ?: continue
        for (child in children) {
            if (try { Files.isSymbolicLink(child.toPath()) } catch (_: Exception) { false }) continue
            pending.add(child to depth + 1)
        }
    }
}


data class BuildRun(
    val id: String,
    val number: Int,
    val title: String,
    val status: String,
    val conclusion: String?,
    val createdAt: String,
    val updatedAt: String,
    val sourceRepo: String,
    val sourceRef: String,
    val task: String = BuildTask.DEBUG_APK.name
)

enum class BuildTask(val label: String, val gradleTask: String, val extension: String, val releaseLike: Boolean) {
    DEBUG_APK("Debug APK", "assembleDebug", "apk", false),
    RELEASE_APK("Release APK", "assembleRelease", "apk", true),
    RELEASE_AAB("Release AAB", "bundleRelease", "aab", true)
}

data class BuildOptions(
    val task: BuildTask = BuildTask.DEBUG_APK,
    val signing: SigningProfile? = null,
    val sourceRepo: String = "Local project ZIP",
    val sourceRef: String = "device",
    /** Persistent workspace project to build in place (not deleted afterwards). */
    val workspace: File? = null,
    val cleanFirst: Boolean = false
)

data class DownloadedApk(val uri: Uri, val displayName: String, val installable: Boolean = true)

/** Creates a file in Downloads/Brawl SSR through MediaStore and streams [write] into it. */
fun saveToDownloads(context: Context, name: String, mime: String, write: (java.io.OutputStream) -> Unit): Uri {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        // Android 8/9: no scoped MediaStore.Downloads. Save in the app's external
        // Download folder and share it through FileProvider instead.
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Brawl SSR").apply { mkdirs() }
        val file = File(dir, name)
        file.outputStream().use { write(it) }
        return androidx.core.content.FileProvider.getUriForFile(context, "com.brawlssr.builder.files", file)
    }
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, mime)
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Brawl SSR")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: error("Could not create $name in Downloads.")
    try {
        resolver.openOutputStream(uri, "w")?.use { write(it) } ?: error("Could not save $name to Downloads.")
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
    return uri
}

class BuildClient(private val context: Context) {
    private val root = File(context.filesDir, "local-builder")
    private val projects = File(root, "projects")
    private val outputs = File(root, "outputs")
    private val logs = File(root, "logs")
    private val http = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(10, TimeUnit.MINUTES)
        .callTimeout(15, TimeUnit.MINUTES)
        .build()

    init {
        listOf(root, projects, outputs, logs).forEach { it.mkdirs() }
    }

    fun toolchainReady(): Boolean = ToolchainManager(context).isInstalled()

    suspend fun installToolchain(progress: (String) -> Unit) =
        ToolchainManager(context).install(progress)

    suspend fun downloadRepositoryZip(repository: String, branch: String, token: String = "", progress: (String) -> Unit = {}): File =
        withContext(Dispatchers.IO) {
            val clean = repository.trim().removePrefix("https://github.com/").removePrefix("http://github.com/").trimEnd('/')
            val parts = clean.split("/")
            if (parts.size != 2 || parts.any { it.isBlank() }) error("Enter a GitHub URL like https://github.com/owner/repository")
            val owner = parts[0]
            val repoName = parts[1].removeSuffix(".git")
            val ref = branch.trim().ifBlank { "main" }
            val url = "https://api.github.com/repos/$owner/$repoName/zipball/${java.net.URLEncoder.encode(ref, "UTF-8")}"
            progress("Connecting to GitHub repository $owner/$repoName…")
            val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer ${token.trim()}") }.build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val reason = when (response.code) {
                        401, 403 -> "GitHub access denied. Check the token or repository permissions."
                        404 -> "Repository or branch not found. For private repositories, add a GitHub token."
                        else -> "GitHub download failed: HTTP ${response.code}"
                    }
                    error(reason)
                }
                val body = response.body ?: error("GitHub returned an empty source archive.")
                val zip = File(root, "github-source-${System.currentTimeMillis()}.zip")
                body.byteStream().use { input -> FileOutputStream(zip).use { output -> input.copyTo(output) } }
                if (zip.length() < 100) { zip.delete(); error("Downloaded repository archive is empty.") }
                progress("Repository source downloaded to this phone.")
                zip
            }
        }

    suspend fun start(uri: Uri, filename: String, number: Int, options: BuildOptions = BuildOptions(), onLog: (String) -> Unit): BuildRun =
        startWithInput({ context.contentResolver.openInputStream(uri) }, filename, number, options, onLog)

    suspend fun start(file: File, filename: String, number: Int, options: BuildOptions = BuildOptions(), onLog: (String) -> Unit): BuildRun =
        startWithInput({ file.inputStream() }, filename, number, options, onLog)

    suspend fun start(openInput: () -> InputStream?, filename: String, number: Int, options: BuildOptions = BuildOptions(), onLog: (String) -> Unit): BuildRun =
        startWithInput(openInput, filename, number, options, onLog)

    private fun recommendedHeapMb(): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return ((info.totalMem / (1024L * 1024L)) / 4).toInt().coerceIn(512, 2048)
    }

    /**
     * Projects often ship a local.properties that points sdk.dir at the author's
     * machine, which makes AGP ignore ANDROID_HOME. Always pin it to this phone's SDK.
     */
    private fun pinSdkLocation(gradleRoot: File, sdk: File) {
        val file = File(gradleRoot, "local.properties")
        val kept = file.takeIf { it.isFile }?.readLines().orEmpty().filterNot {
            val key = it.substringBefore("=").trim()
            key == "sdk.dir" || key == "ndk.dir"
        }
        file.writeText((kept + "sdk.dir=${sdk.absolutePath.replace("\\", "\\\\")}").joinToString("\n", postfix = "\n"))
    }

    private suspend fun startWithInput(openInput: () -> InputStream?, filename: String, number: Int, options: BuildOptions, onLog: (String) -> Unit): BuildRun =
        withContext(Dispatchers.IO) {
            check(BuildGate.running.compareAndSet(false, true)) { "Another build is already running. Wait for it to finish." }
            val id = UUID.randomUUID().toString()
            val wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BrawlSSR:LocalBuild")
            wakeLock.acquire(30 * 60 * 1000L)
            val now = timestamp()
            val logFile = File(logs, "$id.log")
            fun log(line: String) {
                logFile.appendText(line + "\n")
                onLog(line)
            }
            var conclusion = "failure"
            var workingProject: File? = null
            try {
                val toolchain = ToolchainManager(context)
                if (!toolchain.isInstalled()) error("Local build tools are not installed. Tap Install Build Tools first.")
                val projectDir = options.workspace ?: File(projects, id)
                if (options.workspace == null) workingProject = projectDir
                projectDir.mkdirs()
                log("BRAWL SSR — ON-DEVICE BUILD (${options.task.label})")
                if (options.workspace == null) {
                    log("Extracting project ZIP on this phone…")
                    extractProjectZip(openInput, projectDir)
                } else {
                    log("Building workspace project in place: ${projectDir.name}")
                }
                val settingsFile = safeWalkFiles(projectDir, 6).firstOrNull {
                    it.isFile && (it.name == "settings.gradle" || it.name == "settings.gradle.kts")
                } ?: error("No Gradle project found. ZIP must contain settings.gradle or settings.gradle.kts.")
                val gradleRoot = settingsFile.parentFile ?: projectDir
                val wrapper = File(gradleRoot, "gradlew")
                if (wrapper.isFile) wrapper.setExecutable(true, false)
                val sdk = toolchain.sdkDir()
                pinSdkLocation(gradleRoot, sdk)
                val jdk = toolchain.javaHome()
                val java = File(jdk, "bin/java")
                // Gradle's daemon launcher uses execve(JAVA_HOME/bin/java). Android
                // mounts filesDir noexec, so provide an executable shim from the
                // APK-extracted nativeLibraryDir and forward it through linker64.
                val nativeJavaShim = File(context.applicationInfo.nativeLibraryDir, "libgradlejava.so")
                if (!nativeJavaShim.isFile) {
                    error("Android Java launcher shim is missing from nativeLibraryDir. Reinstall the latest Builder APK.")
                }
                val gradleJavaHome = File(root, "gradle-daemon-jdk")
                // Gradle's daemon needs a complete JDK home, not only bin/java.
                // If JAVA_HOME contains just the shim, the JVM cannot locate
                // lib/modules and Kotlin DSL compilation reports missing java.lang.Object.
                gradleJavaHome.mkdirs()
                gradleJavaHome.listFiles()?.forEach { it.deleteRecursively() }
                val realJdkEntries = jdk.listFiles()
                    ?: error("Could not read the installed JDK directory.")
                for (entry in realJdkEntries) {
                    val target = File(gradleJavaHome, entry.name)
                    if (entry.name == "bin" && entry.isDirectory) {
                        target.mkdirs()
                        entry.listFiles()?.forEach { tool ->
                            val linkedTool = File(target, tool.name)
                            val source = if (tool.name == "java") nativeJavaShim else tool
                            Files.createSymbolicLink(linkedTool.toPath(), source.toPath())
                        }
                    } else {
                        Files.createSymbolicLink(target.toPath(), entry.toPath())
                    }
                }
                val gradleJava = File(gradleJavaHome, "bin/java")
                if (!gradleJava.exists()) error("Could not link the Android executable Java shim.")
                if (!File(gradleJavaHome, "lib/modules").isFile) {
                    error("Installed JDK is missing lib/modules. Delete the local toolchain and reinstall Build Tools.")
                }
                val aapt2 = File(sdk, "build-tools/34.0.4/aapt2")
                if (!aapt2.exists()) error("Android ARM64 aapt2 tool is missing. Reinstall Build Tools.")
                // Release signing: credentials reach Gradle only through environment
                // variables of the build process, never through files in the project.
                val signingEnv = mutableMapOf<String, String>()
                if (options.task.releaseLike) {
                    val profile = options.signing
                    if (profile == null) {
                        log("WARNING: no signing profile selected. The release output will be UNSIGNED and cannot be installed. Create one in Tools → Signing.")
                    } else {
                        val manager = SigningManager(context)
                        val keystore = manager.keystoreFile(profile)
                        if (!keystore.isFile) error("Signing keystore for '${profile.name}' is missing. Re-import it in Tools → Signing.")
                        val (storePassword, keyPassword) = manager.passwords(profile)
                            ?: error("Saved passwords for '${profile.name}' cannot be read. Re-import the keystore in Tools → Signing.")
                        signingEnv["BRAWLSSR_SIGN_STORE"] = keystore.absolutePath
                        signingEnv["BRAWLSSR_SIGN_STORE_TYPE"] = profile.storeType
                        signingEnv["BRAWLSSR_SIGN_STOREPASS"] = storePassword
                        signingEnv["BRAWLSSR_SIGN_ALIAS"] = profile.alias
                        signingEnv["BRAWLSSR_SIGN_KEYPASS"] = keyPassword
                        log("Signing with profile '${profile.name}' (alias ${profile.alias}).")
                    }
                }
                val initScript = File(root, "androidide-local-build.init.gradle")
                initScript.writeText("""
                    gradle.beforeProject { project ->
                        ['com.android.application', 'com.android.library', 'com.android.dynamic-feature', 'com.android.test'].each { pluginId ->
                            project.plugins.withId(pluginId) {
                                def androidExtension = project.extensions.findByName('android')
                                if (androidExtension != null) {
                                    androidExtension.buildToolsVersion = '34.0.4'
                                }
                            }
                        }
                        project.plugins.withId('com.android.application') {
                            def storePath = System.getenv('BRAWLSSR_SIGN_STORE')
                            def androidExtension = project.extensions.findByName('android')
                            if (storePath && androidExtension != null) {
                                def signingConfig = androidExtension.signingConfigs.maybeCreate('brawlssrRelease')
                                signingConfig.storeFile = new File(storePath)
                                signingConfig.storeType = System.getenv('BRAWLSSR_SIGN_STORE_TYPE')
                                signingConfig.storePassword = System.getenv('BRAWLSSR_SIGN_STOREPASS')
                                signingConfig.keyAlias = System.getenv('BRAWLSSR_SIGN_ALIAS')
                                signingConfig.keyPassword = System.getenv('BRAWLSSR_SIGN_KEYPASS')
                                androidExtension.buildTypes.configureEach { buildType ->
                                    if (buildType.name == 'release') {
                                        buildType.signingConfig = signingConfig
                                    }
                                }
                            }
                        }
                    }
                """.trimIndent())
                log("Project ready. Starting Gradle on this Android device…")
                log("Java: ${jdk.absolutePath}")
                log("Android SDK: ${sdk.absolutePath}")
                val envPath = listOf(
                    File(jdk, "bin").absolutePath,
                    File(sdk, "platform-tools").absolutePath,
                    File(sdk, "build-tools/34.0.4").absolutePath,
                    System.getenv("PATH").orEmpty()
                ).joinToString(File.pathSeparator)
                val jliLibrary = safeWalkFiles(jdk, 8).firstOrNull {
                    it.isFile && it.name == "libjli.so"
                } ?: error("JDK runtime library libjli.so is missing. Delete the installed toolchain and reinstall Build Tools.")
                val jdkLibraryPaths = (safeWalkFiles(jdk, 8)
                    .filter { it.isDirectory && (it.name == "lib" || it.name == "server" || it.name == "aarch64") }
                    .map { it.absolutePath }.toList() + jliLibrary.parentFile.absolutePath).distinct()
                val wrapperJar = File(gradleRoot, "gradle/wrapper/gradle-wrapper.jar")
                // Gradle only reuses the launcher JVM when org.gradle.jvmargs exactly
                // matches its current input arguments. Include every JAVA_TOOL_OPTIONS
                // flag (not just Gradle's defaults), otherwise it forks a daemon and
                // Android blocks exec() of app-private jdk/bin/java.
                val javaModules = listOf(
                    "java.base", "java.compiler", "java.datatransfer", "java.desktop",
                    "java.instrument", "java.logging", "java.management", "java.management.rmi",
                    "java.naming", "java.net.http", "java.prefs", "java.rmi", "java.scripting",
                    "java.security.jgss", "java.security.sasl", "java.sql", "java.transaction.xa",
                    "java.xml", "jdk.compiler", "jdk.crypto.cryptoki", "jdk.crypto.ec",
                    "jdk.unsupported", "jdk.zipfs"
                ).joinToString(",")
                val gradleJvmArgs = "--limit-modules=$javaModules -Djava.library.path=${jdkLibraryPaths.joinToString(File.pathSeparator)} -Djdk.lang.Process.launchMechanism=FORK -XX:-UseCompressedOops -Xint -Xmx${recommendedHeapMb()}m -XX:MaxMetaspaceSize=384m -XX:+HeapDumpOnOutOfMemoryError -Dfile.encoding=UTF-8"
                val gradleUserHome = File(root, "gradle-cache")
                gradleUserHome.mkdirs()
                val userGradleProperties = File(gradleUserHome, "gradle.properties")
                fun enforceInProcessGradleSettings(propertiesFile: File) {
                    val existing = propertiesFile.takeIf { it.isFile }?.readLines().orEmpty()
                    val retained = existing.filterNot {
                        val key = it.substringBefore("=").trim()
                        key == "org.gradle.jvmargs" || key == "org.gradle.daemon" ||
                            key == "org.gradle.java.home"
                    }
                    propertiesFile.parentFile?.mkdirs()
                    propertiesFile.writeText(
                        (retained + listOf(
                            "org.gradle.jvmargs=$gradleJvmArgs",
                            "org.gradle.daemon=false",
                            "org.gradle.java.home=${gradleJavaHome.absolutePath}"
                        )).joinToString("\n", postfix = "\n")
                    )
                    val verified = propertiesFile.readLines()
                    check(verified.any { it.trim() == "org.gradle.jvmargs=$gradleJvmArgs" } &&
                        verified.any { it.trim() == "org.gradle.daemon=false" } &&
                        verified.any { it.trim() == "org.gradle.java.home=${gradleJavaHome.absolutePath}" }) {
                        "Could not enforce no-daemon JVM settings in ${propertiesFile.absolutePath}"
                    }
                }
                // Project-level gradle.properties overrides GRADLE_USER_HOME properties.
                // Many Android projects set a larger heap here, forcing Gradle to fork
                // a single-use daemon. That daemon cannot exec app-private bin/java on Android.
                enforceInProcessGradleSettings(userGradleProperties)
                val projectGradleProperties = File(gradleRoot, "gradle.properties")
                enforceInProcessGradleSettings(projectGradleProperties)
                val gradleArgs = listOf(
                    "--no-daemon",
                    "--stacktrace",
                    "--init-script", initScript.absolutePath,
                    "-Dorg.gradle.daemon=false"
                ) + (if (options.cleanFirst) listOf("clean") else emptyList()) + listOf(
                    options.task.gradleTask,
                    "-Pandroid.aapt2FromMavenOverride=${aapt2.absolutePath}"
                )
                // App-private filesDir can be mounted noexec on Android.
                // Use Android linker to launch the ARM64 JDK from app storage.
                java.setExecutable(true, false)
                val linker = File("/system/bin/linker64")
                if (!linker.canExecute()) error("Android 64-bit system linker is unavailable.")
                val command = if (wrapper.isFile && wrapperJar.isFile) {
                    log("Using project Gradle Wrapper via Android system linker.")
                    log("Gradle daemon Java exec shim: ${gradleJava.absolutePath}")
                    listOf(linker.absolutePath, java.absolutePath, java.absolutePath, "-cp", wrapperJar.absolutePath,
                        "org.gradle.wrapper.GradleWrapperMain") + gradleArgs
                } else {
                    log("Gradle Wrapper not included. Preparing a compatible Gradle distribution on this phone…")
                    val gradleHome = ensureGradleDistribution(gradleRoot, onLog)
                    val classpath = File(gradleHome, "lib/*").absolutePath +
                        File.pathSeparator + File(gradleHome, "lib/plugins/*").absolutePath
                    log("Using local Gradle distribution via Android system linker: ${gradleHome.name}")
                    log("Gradle daemon Java exec shim: ${gradleJava.absolutePath}")
                    listOf(linker.absolutePath, java.absolutePath, java.absolutePath, "-cp", classpath,
                        "org.gradle.launcher.GradleMain") + gradleArgs
                }
                val process = ProcessBuilder(command)
                    .directory(gradleRoot)
                    .redirectErrorStream(true)
                    .apply {
                        environment()["JAVA_HOME"] = gradleJavaHome.absolutePath
                        environment()["BRAWLSSR_REAL_JAVA"] = java.absolutePath
                        environment()["ANDROID_HOME"] = sdk.absolutePath
                        environment()["ANDROID_SDK_ROOT"] = sdk.absolutePath
                        environment()["GRADLE_USER_HOME"] = gradleUserHome.absolutePath
                        environment()["HOME"] = context.filesDir.absolutePath
                        environment()["PATH"] = envPath
                                // This Android ARM64 JDK build omits libextnet.so while retaining the
                        // jdk.net module. Exclude that optional module so Java networking
                        // does not initialize LinuxSocketOptions and fail before Gradle downloads.
                        environment()["JAVA_TOOL_OPTIONS"] = gradleJvmArgs
                        environment().putAll(signingEnv)
                        environment()["LD_LIBRARY_PATH"] = (jdkLibraryPaths +
                            System.getenv("LD_LIBRARY_PATH").orEmpty().split(File.pathSeparator))
                            .filter { it.isNotBlank() }.distinct().joinToString(File.pathSeparator)
                    }
                    .start()
                process.inputStream.bufferedReader().useLines { lines -> lines.forEach { line -> log(line) } }
                val exit = process.waitFor()
                if (exit != 0) error("Gradle exited with code $exit. See full build logs.")
                val artifact = findArtifact(gradleRoot, options.task)
                    ?: error("Gradle completed but no .${options.task.extension} was found in build/outputs.")
                val saved = File(outputs, "$id-${artifact.name}")
                artifact.copyTo(saved, overwrite = true)
                if (artifact.name.contains("unsigned", ignoreCase = true)) {
                    log("NOTE: the output is unsigned. Select a signing profile (Tools → Signing) to get an installable release APK.")
                }
                log("BUILD SUCCESS — ${options.task.label} saved in Brawl SSR local storage (${saved.name}).")
                conclusion = "success"
            } catch (e: Exception) {
                log("BUILD FAILED: ${e.message ?: e.javaClass.simpleName}")
                log(e.stackTraceToString())
                val hints = BuildDiagnostics.analyze(runCatching { logFile.readText() }.getOrDefault(""))
                if (hints.isNotEmpty()) {
                    log("")
                    log("── DIAGNOSIS ──")
                    hints.forEach { log("• $it") }
                }
                conclusion = "failure"
            } finally {
                runCatching { workingProject?.deleteRecursively() }
                if (wakeLock.isHeld) wakeLock.release()
                BuildGate.running.set(false)
            }
            runCatching { BuildNotifier.notifyFinished(context, number, conclusion == "success", filename) }
            BuildRun(id, number, filename, "completed", conclusion, now, timestamp(), options.sourceRepo, options.sourceRef, options.task.name)
        }

    private fun extractProjectZip(openInput: () -> InputStream?, projectDir: File) {
        openInput()?.use { input ->
            java.util.zip.ZipInputStream(BufferedInputStream(input)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val out = File(projectDir, entry.name)
                    val base = projectDir.canonicalPath + File.separator
                    if (!out.canonicalPath.startsWith(base)) error("Unsafe ZIP path rejected.")
                    if (entry.isDirectory) out.mkdirs() else {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { zip.copyTo(it) }
                        if (entry.name.endsWith("gradlew")) out.setExecutable(true, false)
                    }
                    zip.closeEntry()
                }
            }
        } ?: error("Could not read selected ZIP file.")
    }

    // ---- Persistent workspace projects (file browser / editor / version bump) ----

    private val workspaceRoot get() = File(root, "workspace").apply { mkdirs() }

    fun listProjects(): List<File> =
        workspaceRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() }.orEmpty()

    fun deleteProject(project: File) {
        if (project.parentFile?.canonicalPath == workspaceRoot.canonicalPath) project.deleteRecursively()
    }

    /** Imports a ZIP as an editable workspace project. A single top-level folder (GitHub zipballs) is flattened. */
    suspend fun importToWorkspace(openInput: () -> InputStream?, name: String): File = withContext(Dispatchers.IO) {
        val safeName = name.removeSuffix(".zip").filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }.ifBlank { "project" }
        var target = File(workspaceRoot, safeName)
        var n = 2
        while (target.exists()) { target = File(workspaceRoot, "$safeName-$n"); n++ }
        val staging = File(workspaceRoot, ".import-${System.currentTimeMillis()}")
        try {
            staging.mkdirs()
            extractProjectZip(openInput, staging)
            val top = staging.listFiles().orEmpty()
            val source = if (top.size == 1 && top[0].isDirectory) top[0] else staging
            if (!source.renameTo(target)) {
                source.copyRecursively(target, overwrite = true)
            }
        } finally {
            staging.deleteRecursively()
        }
        File(target, "gradlew").takeIf { it.isFile }?.setExecutable(true, false)
        target
    }

    /** Increments versionCode (and a trailing number in versionName) in the app module's Gradle file. Returns a summary. */
    suspend fun bumpVersion(project: File): String = withContext(Dispatchers.IO) {
        val file = safeWalkFiles(project, 4).firstOrNull {
            it.isFile && (it.name == "build.gradle" || it.name == "build.gradle.kts") && it.readText().contains("versionCode")
        } ?: error("No build file with versionCode found.")
        var text = file.readText()
        val codeRegex = Regex("""versionCode(\s*=\s*|\s+)(\d+)""")
        val match = codeRegex.find(text) ?: error("versionCode is not a plain number in ${file.name}.")
        val oldCode = match.groupValues[2].toLong()
        text = text.replaceRange(match.range, "versionCode${match.groupValues[1]}${oldCode + 1}")
        val nameRegex = Regex("""versionName(\s*=\s*|\s+)(["'])([^"']*?)(\d+)(["'])""")
        nameRegex.find(text)?.let { m ->
            val bumped = m.groupValues[4].toLong() + 1
            text = text.replaceRange(m.range, "versionName${m.groupValues[1]}${m.groupValues[2]}${m.groupValues[3]}$bumped${m.groupValues[5]}")
        }
        file.writeText(text)
        "versionCode $oldCode → ${oldCode + 1} in ${file.name}"
    }

    /** Reads a text file for the editor; refuses binaries and very large files. */
    fun readTextFile(file: File): String {
        if (file.length() > 512 * 1024) error("File is larger than 512 KB; not opened in the editor.")
        val bytes = file.readBytes()
        if (bytes.any { it == 0.toByte() }) error("This looks like a binary file.")
        return bytes.toString(Charsets.UTF_8)
    }

    /** Reads the saved APK/AAB for a finished build, if it still exists. */
    fun artifactFile(id: String): File? =
        outputs.listFiles()?.firstOrNull { it.name.startsWith("$id-") && (it.extension.equals("apk", true) || it.extension.equals("aab", true)) }

    suspend fun analyze(id: String): ApkInfo = withContext(Dispatchers.IO) {
        val file = artifactFile(id) ?: error("No build output was found for this build.")
        if (file.extension.equals("aab", true)) {
            ApkInfo(file.name, file.length(), null, null, 0, 0, 0, emptyList(), null, false, true, null)
        } else ApkAnalyzer.analyze(context, file)
    }

    suspend fun logs(id: String): String = withContext(Dispatchers.IO) {
        File(logs, "$id.log").takeIf { it.exists() }?.readText() ?: "No build log found."
    }

    suspend fun downloadApk(id: String): DownloadedApk = withContext(Dispatchers.IO) {
        val file = artifactFile(id) ?: error("No build output was found for this build.")
        val isAab = file.extension.equals("aab", true)
        val mime = if (isAab) "application/octet-stream" else "application/vnd.android.package-archive"
        val uri = saveToDownloads(context, file.name, mime) { out -> file.inputStream().use { it.copyTo(out) } }
        DownloadedApk(uri, file.name, installable = !isAab)
    }

    private fun ensureGradleDistribution(projectDir: File, progress: (String) -> Unit): File {
        val wrapperProperties = File(projectDir, "gradle/wrapper/gradle-wrapper.properties")
        val propertiesText = wrapperProperties.takeIf { it.isFile }?.readText().orEmpty()
        val wrapperVersion = Regex("""gradle-([0-9]+(?:\.[0-9]+){1,2})-(?:bin|all)\.zip""")
            .find(propertiesText)?.groupValues?.get(1)
        val projectText = safeWalkFiles(projectDir, 5)
            .filter { it.isFile && (it.name.endsWith(".gradle") || it.name.endsWith(".gradle.kts") || it.name == "libs.versions.toml") }
            .take(80).joinToString("\n") { runCatching { it.readText().take(200_000) }.getOrDefault("") }
        val agp = Regex("""(?:com\.android\.tools\.build:gradle:|com\.android\.(?:application|library)["']?\s*(?:version\s*)?["'])([0-9]+\.[0-9]+)""")
            .find(projectText)?.groupValues?.get(1)
            ?: Regex("""(?m)^\s*agp\s*=\s*["']([0-9]+\.[0-9]+)""").find(projectText)?.groupValues?.get(1)
        val inferred = when (agp) {
            "8.8" -> "8.10.2"
            "8.9", "8.10" -> "8.11.1"
            "8.11", "8.12", "8.13" -> "8.13"
            "9.0" -> "9.1.0"
            "8.7" -> "8.9"
            "8.6", "8.5" -> "8.7"
            "8.4" -> "8.6"
            "8.3" -> "8.4"
            "8.2" -> "8.2"
            "8.0", "8.1" -> "8.0.2"
            else -> "8.9"
        }
        val version = wrapperVersion ?: inferred
        val archive = File(root, "gradle-distributions/gradle-$version-bin.zip")
        val gradleHome = File(archive.parentFile, "gradle-$version")
        val launcher = safeWalkFiles(gradleHome, 5).firstOrNull { it.isFile && it.name.startsWith("gradle-launcher-") && it.name.endsWith(".jar") }
        if (launcher != null) return launcher.parentFile.parentFile
        archive.parentFile?.mkdirs()
        if (!archive.isFile || archive.length() < 10_000_000L) {
            val url = "https://services.gradle.org/distributions/gradle-$version-bin.zip"
            progress("Downloading Gradle $version distribution (first build only)…")
            http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) error("Gradle $version download failed: HTTP ${response.code}")
                val body = response.body ?: error("Gradle distribution download was empty.")
                val totalBytes = body.contentLength()
                val temp = File(archive.parentFile, archive.name + ".part")
                body.byteStream().use { input ->
                    FileOutputStream(temp).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        var reported = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            total += count
                            if (total - reported >= 2 * 1024 * 1024) {
                                val mb = total / (1024.0 * 1024.0)
                                val line = if (totalBytes > 0) "Downloading Gradle $version — ${(total * 100 / totalBytes).toInt()}% (${"%.1f".format(Locale.US, mb)} MB)"
                                    else "Downloading Gradle $version — ${"%.1f".format(Locale.US, mb)} MB"
                                progress(line)
                                reported = total
                            }
                        }
                    }
                }
                if (archive.exists()) archive.delete()
                if (!temp.renameTo(archive)) error("Could not save Gradle distribution archive.")
            }
        } else {
            progress("Using cached Gradle archive: ${archive.name}")
        }
        gradleHome.deleteRecursively()
        gradleHome.mkdirs()
        java.util.zip.ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val output = File(archive.parentFile, entry.name)
                val base = archive.parentFile.canonicalPath + File.separator
                if (!output.canonicalPath.startsWith(base)) {
                    zip.closeEntry()
                    continue
                }
                if (entry.isDirectory) output.mkdirs() else {
                    output.parentFile?.mkdirs()
                    FileOutputStream(output).use { zip.copyTo(it) }
                }
                zip.closeEntry()
            }
        }
        val extractedLauncher = safeWalkFiles(gradleHome, 5).firstOrNull {
            it.isFile && it.name.startsWith("gradle-launcher-") && it.name.endsWith(".jar")
        } ?: error("Gradle $version archive extracted, but gradle-launcher.jar was not found.")
        progress("Gradle $version ready.")
        return extractedLauncher.parentFile.parentFile
    }

    private fun findArtifact(root: File, task: BuildTask): File? {
        val marker = if (task == BuildTask.RELEASE_AAB) "/build/outputs/bundle/" else "/build/outputs/apk/"
        val variant = if (task.releaseLike) "release" else "debug"
        return safeWalkFiles(root, 10)
            .filter { it.isFile && it.extension.equals(task.extension, true) && it.path.contains(marker) && !it.path.contains("androidTest", true) }
            .sortedWith(compareBy<File>({ !it.path.contains(variant, true) }, { it.name.contains("unsigned", true) }))
            .firstOrNull()
    }

    private fun timestamp() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())
}

class ToolchainManager(private val context: Context) {
    private val base = File(context.filesDir, "local-builder/toolchain")
    private val sdk = File(base, "android-sdk")
    private val jdk = File(base, "jdk")
    private val client = OkHttpClient.Builder().connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.MINUTES).callTimeout(20, TimeUnit.MINUTES).build()

    fun sdkDir() = sdk
    private fun findJdkHome(): File? = findNamed(jdk, "java")
        ?.parentFile?.parentFile
        ?.takeIf { home ->
            File(home, "bin/java").isFile &&
                File(home, "lib/modules").isFile
        }
    fun javaHome(): File = findJdkHome()
        ?: error("Android JDK 17 is incomplete: bin/java or lib/modules is missing. Reinstall Build Tools.")
    fun jdkLibraryPaths(): List<String> {
        val home = javaHome()
        val jli = safeWalkFiles(home, 8).firstOrNull { it.isFile && it.name == "libjli.so" }
            ?: error("JDK runtime library libjli.so is missing. Reinstall Build Tools.")
        return (safeWalkFiles(home, 8)
            .filter { it.isDirectory && (it.name == "lib" || it.name == "server" || it.name == "aarch64") }
            .map { it.absolutePath }.toList() + jli.parentFile.absolutePath).distinct()
    }

    /** Runs the on-device JDK (e.g. keytool) through the Android linker. Returns exit code and combined output. */
    fun runJava(args: List<String>, extraEnv: Map<String, String> = emptyMap(), timeoutMinutes: Long = 5): Pair<Int, String> {
        val home = javaHome()
        val java = File(home, "bin/java")
        java.setExecutable(true, false)
        val linker = File("/system/bin/linker64")
        if (!linker.canExecute()) error("Android 64-bit system linker is unavailable.")
        val libs = jdkLibraryPaths()
        val command = listOf(
            linker.absolutePath, java.absolutePath, java.absolutePath,
            "-Djava.library.path=${libs.joinToString(File.pathSeparator)}",
            "-XX:-UseCompressedOops", "-Xint", "-Xmx256m", "-Dfile.encoding=UTF-8"
        ) + args
        val process = ProcessBuilder(command).redirectErrorStream(true).apply {
            environment()["JAVA_HOME"] = home.absolutePath
            environment()["LD_LIBRARY_PATH"] = (libs + System.getenv("LD_LIBRARY_PATH").orEmpty().split(File.pathSeparator))
                .filter { it.isNotBlank() }.distinct().joinToString(File.pathSeparator)
            environment().putAll(extraEnv)
        }.start()
        val watchdog = Thread {
            try {
                if (!process.waitFor(timeoutMinutes, TimeUnit.MINUTES)) process.destroyForcibly()
            } catch (_: InterruptedException) { }
        }.apply { isDaemon = true; start() }
        val output = process.inputStream.bufferedReader().readText()
        val code = process.waitFor()
        watchdog.interrupt()
        return code to output
    }

    fun isInstalled(): Boolean =
        File(sdk, "build-tools/34.0.4/aapt2").isFile &&
        File(sdk, "platforms/android-35/android.jar").isFile &&
        findJdkHome() != null

    suspend fun install(progress: (String) -> Unit) = withContext(Dispatchers.IO) {
        if (Build.SUPPORTED_ABIS.none { it == "arm64-v8a" }) {
            error("This local build toolchain currently requires a 64-bit ARM Android device (arm64-v8a).")
        }
        val freeBytes = StatFs(context.filesDir.absolutePath).availableBytes
        if (freeBytes < 1_500_000_000L) {
            error("Please free at least 1.5 GB of phone storage before installing the local build tools.")
        }
        base.mkdirs()
        val marker = File(base, ".ready")
        if (isInstalled()) { marker.writeText("ready"); progress("Local toolchain already installed."); return@withContext }
        progress("Preparing local Android build tools (about 300 MB download)…")
        // A previous installer version accepted a JDK containing bin/java even
        // when the core module image (lib/modules) was absent. Such a toolchain
        // cannot compile Kotlin/Gradle scripts. Remove it and perform a clean install.
        if (findJdkHome() == null) {
            if (jdk.exists()) {
                progress("Removing incomplete JDK installation before reinstalling…")
                jdk.deleteRecursively()
            }
            val jdkArchive = File(base, "jdk17.tar.gz")
            if (jdkArchive.exists()) jdkArchive.delete()
            download(
                "https://github.com/MobileStudio-AndroidIDE/MobileStudio_AndroidIDE/releases/download/MobileStudio-JDK17-Android-ARM64/jdk17-android-arm64-complete.tar.gz",
                jdkArchive,
                "OpenJDK 17 for Android ARM64",
                progress,
                "8190a45776f4adbf15c266bd1a8af6a881339b8cc2a9e782f4e72c79390aa4df"
            )
            try {
                extract(jdkArchive, jdk, "gzip")
            } catch (e: Exception) {
                // A truncated/corrupt cached archive would otherwise be reused forever.
                jdkArchive.delete()
                jdk.deleteRecursively()
                throw e
            } finally {
                jdkArchive.delete()
            }
            if (findJdkHome() == null) {
                error("JDK installation is incomplete: the archive must contain bin/java and lib/modules. Reinstall failed.")
            }
            progress("Verified OpenJDK 17: bin/java and lib/modules are present.")
        } else {
            progress("Already installed: verified OpenJDK 17 for Android ARM64")
        }

        if (!sdk.exists()) {
            val sdkArchive = File(base, "android-sdk.tar.xz")
            download("https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/sdk/android-sdk.tar.xz",
                sdkArchive, "Android SDK base", progress)
            extract(sdkArchive, base, "xz")
            sdkArchive.delete()
            if (!sdk.exists()) {
                sdk.mkdirs()
                base.listFiles()?.filter { it != sdk && it != jdk && it.name != ".ready" }?.forEach { item ->
                    item.renameTo(File(sdk, item.name))
                }
            }
        } else {
            progress("Already installed: Android SDK base")
        }

        if (!File(sdk, "build-tools/34.0.4/aapt2").exists()) {
            val buildToolsArchive = File(base, "build-tools-34.0.4-aarch64.tar.xz")
            download("https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/v34.0.4/build-tools-34.0.4-aarch64.tar.xz",
                buildToolsArchive, "Android ARM64 build-tools", progress)
            extract(buildToolsArchive, sdk, "xz")
            buildToolsArchive.delete()
        } else {
            progress("Already installed: Android ARM64 build-tools 34.0.4")
        }

        if (!File(sdk, "platform-tools/adb").exists()) {
            val platformToolsArchive = File(base, "platform-tools-34.0.4-aarch64.tar.xz")
            download("https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/v34.0.4/platform-tools-34.0.4-aarch64.tar.xz",
                platformToolsArchive, "Android platform-tools", progress)
            extract(platformToolsArchive, sdk, "xz")
            platformToolsArchive.delete()
        } else {
            progress("Already installed: Android platform-tools")
        }

        // Install Android API 35 directly from Google's official platform archive.
        // This avoids launching sdkmanager through Android's dynamic linker, which
        // incorrectly forwards JVM classpath flags to SdkManagerCli on some devices.
        if (!File(sdk, "platforms/android-35/android.jar").exists()) {
            val platformArchive = File(base, "platform-35_r02.zip")
            download(
                "https://dl.google.com/android/repository/platform-35_r02.zip",
                platformArchive,
                "Android SDK Platform 35",
                progress
            )
            extractZip(platformArchive, sdk)
            platformArchive.delete()
        } else {
            progress("Already installed: Android SDK Platform 35")
        }
        normalizeSdkPackageLayout(progress)
        val missing = buildList {
            if (!File(sdk, "platforms/android-35/android.jar").isFile) add("Android API 35 (platforms/android-35/android.jar)")
            if (!File(sdk, "build-tools/34.0.4/aapt2").isFile) add("ARM64 Build Tools 34.0.4 (build-tools/34.0.4/aapt2)")
            if (findJdkHome() == null) add("JDK 17 (bin/java and lib/modules)")
        }
        if (missing.isNotEmpty()) error("Toolchain setup incomplete. Missing: ${missing.joinToString()}. Extracted files: " +
            "android.jar=${findNamed(sdk, "android.jar")?.absolutePath ?: "not found"}; " +
            "aapt2=${findNamed(sdk, "aapt2")?.absolutePath ?: "not found"}")
        marker.writeText("ready")
        progress("LOCAL BUILD ENGINE READY — builds now compile on this phone.")
    }

    private fun download(url: String, file: File, label: String, progress: (String) -> Unit, expectedSha256: String? = null) {
        if (file.exists() && file.length() > 1_000_000) {
            progress("Already downloaded: ${file.name} (${file.length() / (1024 * 1024)} MB)")
            return
        }
        progress("Preparing download: ${file.name} — $label")
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Download failed for $label: HTTP ${response.code}")
            val body = response.body ?: error("Empty download for $label.")
            val expectedBytes = body.contentLength()
            val temp = File(file.parentFile, file.name + ".part")
            body.byteStream().use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        total += n
                        if (total - lastReport >= 512 * 1024 || (expectedBytes > 0 && total == expectedBytes)) {
                            val downloadedMb = total / (1024.0 * 1024.0)
                            val line = if (expectedBytes > 0) {
                                val percent = (total * 100 / expectedBytes).toInt().coerceIn(0, 100)
                                val totalMb = expectedBytes / (1024.0 * 1024.0)
                                "Downloading ${file.name} — $percent% (${"%.1f".format(Locale.US, downloadedMb)}/${"%.1f".format(Locale.US, totalMb)} MB)"
                            } else {
                                "Downloading ${file.name} — ${"%.1f".format(Locale.US, downloadedMb)} MB"
                            }
                            progress(line)
                            lastReport = total
                        }
                    }
                }
            }
            if (file.exists()) file.delete()
            if (expectedSha256 != null) {
                progress("Verifying SHA-256: ${file.name}")
                val digest = MessageDigest.getInstance("SHA-256")
                temp.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actual.equals(expectedSha256, ignoreCase = true)) {
                    temp.delete()
                    error("Security check failed for $label (SHA-256 mismatch).")
                }
            }
            if (!temp.renameTo(file)) error("Could not store $label.")
            progress("Downloaded: ${file.name} (${file.length() / (1024 * 1024)} MB)")
        }
    }

    private fun extract(archive: File, destination: File, type: String) {
        destination.mkdirs()
        val raw = BufferedInputStream(FileInputStream(archive))
        val compressed = when (type) {
            "gzip" -> GzipCompressorInputStream(raw)
            "xz" -> XZCompressorInputStream(raw)
            else -> raw
        }
        TarArchiveInputStream(compressed).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val target = File(destination, entry.name)
                val basePath = destination.canonicalPath + File.separator
                if (!target.canonicalPath.startsWith(basePath)) continue
                if (entry.isDirectory) {
                    target.mkdirs()
                } else if (entry.isSymbolicLink) {
                    target.parentFile?.mkdirs()
                    try {
                        Files.createSymbolicLink(target.toPath(), Paths.get(entry.linkName))
                    } catch (_: Exception) { }
                } else if (entry.isLink) {
                    target.parentFile?.mkdirs()
                    try { Files.createLink(target.toPath(), File(destination, entry.linkName).toPath()) } catch (_: Exception) { }
                } else {
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { out ->
                        var remaining = entry.size.toLong()
                        val buffer = ByteArray(64 * 1024)
                        while (remaining > 0) {
                            val read = tar.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                            if (read < 0) error("Unexpected end of toolchain archive.")
                            out.write(buffer, 0, read)
                            remaining -= read
                        }
                    }
                    target.setExecutable((entry.mode.toInt() and 0b001001001) != 0, false)
                    target.setReadable(true, false)
                }
            }
        }
    }

    private fun extractZip(archive: File, destination: File) {
        destination.mkdirs()
        java.util.zip.ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val target = File(destination, entry.name)
                val basePath = destination.canonicalPath + File.separator
                if (!target.canonicalPath.startsWith(basePath)) {
                    zip.closeEntry()
                    continue
                }
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { output -> zip.copyTo(output) }
                    target.setReadable(true, false)
                }
                zip.closeEntry()
            }
        }
    }

    private fun normalizeSdkPackageLayout(progress: (String) -> Unit) {
        val expectedPlatform = File(sdk, "platforms/android-35")
        val androidJar = findNamed(sdk, "android.jar")
        if (!File(expectedPlatform, "android.jar").isFile && androidJar != null) {
            var source = androidJar.parentFile
            while (source?.parentFile != null && source.name != "android-35") source = source.parentFile
            source = source ?: androidJar.parentFile
            expectedPlatform.parentFile?.mkdirs()
            if (source != null && source != expectedPlatform) {
                if (expectedPlatform.exists()) expectedPlatform.deleteRecursively()
                if (!source.renameTo(expectedPlatform)) {
                    source.copyRecursively(expectedPlatform, overwrite = true)
                }
                progress("Normalized Android API 35 package into platforms/android-35/")
            }
        }

        val expectedBuildTools = File(sdk, "build-tools/34.0.4")
        val expectedAapt2 = File(expectedBuildTools, "aapt2")
        val aapt2 = findNamed(sdk, "aapt2")
        if (!expectedAapt2.isFile && aapt2 != null) {
            var source = aapt2.parentFile
            while (source?.parentFile != null && source.name != "34.0.4") source = source.parentFile
            source = source ?: aapt2.parentFile
            expectedBuildTools.parentFile?.mkdirs()
            if (source != null && source != expectedBuildTools) {
                if (expectedBuildTools.exists()) expectedBuildTools.deleteRecursively()
                if (!source.renameTo(expectedBuildTools)) {
                    source.copyRecursively(expectedBuildTools, overwrite = true)
                }
                progress("Normalized ARM64 Build Tools into build-tools/34.0.4/")
            }
        }
    }

    // Avoid FileTreeWalk: on Android it can throw
    // "<path>: cannot list files in directory" when any nested directory
    // is unreadable. Search only below the supplied app-private root and
    // skip inaccessible folders instead of aborting toolchain setup.
    private fun findNamed(root: File, name: String): File? =
        safeWalkFiles(root, 8).firstOrNull { it.isFile && it.name == name }

}