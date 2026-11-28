package com.brawlssr.builder

/**
 * Looks at a failed Gradle log and returns plain-language fixes for the most
 * common on-device failures (dependencies, SDK, memory, JDK, signing).
 */
object BuildDiagnostics {
    private data class Rule(val pattern: Regex, val hint: String)

    private val rules = listOf(
        Rule(
            Regex("""UnknownHostException|Could not GET|Could not HEAD|Connect timed out|SocketTimeoutException|Read timed out""", RegexOption.IGNORE_CASE),
            "Network problem while downloading dependencies. Check the phone's internet connection and build again; downloaded files are cached."
        ),
        Rule(
            Regex("""Could not resolve [\w.\-:]+|Could not find [\w.\-]+:[\w.\-]+:[\w.\-]+|Could not find com\.android\.tools\.build""", RegexOption.IGNORE_CASE),
            "A dependency could not be resolved. Confirm its version exists and that the project lists google() and mavenCentral() (or the right custom repository)."
        ),
        Rule(
            Regex("""Failed to find (Platform SDK|target with hash string)|Failed to install the following Android SDK packages|platforms;android-\d+""", RegexOption.IGNORE_CASE),
            "The project needs an Android platform that is not installed. Only API 35 is installed on this phone: set compileSdk/targetSdk to 35 in the app build file."
        ),
        Rule(
            Regex("""Failed to find Build Tools revision|buildToolsVersion""", RegexOption.IGNORE_CASE),
            "The project asks for a specific build-tools version. Remove buildToolsVersion from the build file; the builder forces ARM64 build-tools 34.0.4."
        ),
        Rule(
            Regex("""OutOfMemoryError|Java heap space|GC overhead limit|Metaspace""", RegexOption.IGNORE_CASE),
            "Gradle ran out of memory. Close other apps, free storage, and retry. Very large projects may need a phone with more RAM."
        ),
        Rule(
            Regex("""exited with code 137|\bKilled\b|signal 9""", RegexOption.IGNORE_CASE),
            "Android killed the build process (low memory). Close background apps, keep the screen on, and try again."
        ),
        Rule(
            Regex("""Unsupported class file major version|requires Java \d+|Android Gradle plugin requires Java|Unsupported Java""", RegexOption.IGNORE_CASE),
            "Java version mismatch. The phone provides JDK 17; use an Android Gradle Plugin version (8.x) that supports JDK 17 or lower the project's Java target."
        ),
        Rule(
            Regex("""AAPT2|aapt2.*(error|failed|daemon)""", RegexOption.IGNORE_CASE),
            "AAPT2 failed. Reinstall the build tools from the Build tab, then retry. Resource errors listed above the stack trace point at the broken file."
        ),
        Rule(
            Regex("""Keystore was tampered with|password was incorrect|keystore password|Failed to read key .* from store|Cannot recover key""", RegexOption.IGNORE_CASE),
            "Signing failed: the keystore, alias or password is wrong. Open Tools → Signing and re-import or recreate the key."
        ),
        Rule(
            Regex("""Plugin \[id: '[^']+'.*was not found|Plugin .* was not found in any of the following sources""", RegexOption.IGNORE_CASE),
            "A Gradle plugin was not found. Check pluginManagement repositories in settings.gradle and the plugin version."
        ),
        Rule(
            Regex("""Could not (?:find|read) .*gradle-wrapper|gradlew: (?:not found|Permission denied)""", RegexOption.IGNORE_CASE),
            "Gradle wrapper files are missing or not runnable. Include gradle/wrapper/ in the project, or remove the partial wrapper so the builder downloads Gradle itself."
        ),
        Rule(
            Regex("""Execution failed for task ':[\w:\-]*lint""", RegexOption.IGNORE_CASE),
            "A lint task failed. Add lint { abortOnError = false } to the Android block, or fix the lint errors listed above."
        ),
        Rule(
            Regex("""No space left on device|ENOSPC""", RegexOption.IGNORE_CASE),
            "The phone ran out of storage. Free at least 3 GB and build again."
        ),
        Rule(
            Regex("""INSTALL_FAILED_UPDATE_INCOMPATIBLE|signatures do not match""", RegexOption.IGNORE_CASE),
            "Package signature conflict: the installed app was signed with a different key. Uninstall it first or sign with the original key."
        )
    )

    fun analyze(log: String): List<String> =
        rules.filter { it.pattern.containsMatchIn(log) }.map { it.hint }.distinct()
}
