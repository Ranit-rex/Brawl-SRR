package com.brawlssr.builder

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class SigningProfile(
    val id: String,
    val name: String,
    val fileName: String,
    val alias: String,
    /** "pkcs12" or "jks"; passed to Gradle's signingConfig. */
    val storeType: String
)

/**
 * Keeps release keystores in app-private storage with their passwords encrypted
 * by the Android Keystore. Keystores are created/verified with the JDK's own
 * keytool that ships in the on-device toolchain.
 */
class SigningManager(private val context: Context) {
    private val dir = File(context.filesDir, "signing").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("signing_profiles", Context.MODE_PRIVATE)
    private val secure = SecureStore(context)

    fun list(): List<SigningProfile> = try {
        val array = JSONArray(prefs.getString("profiles", "[]"))
        List(array.length()) {
            val o = array.getJSONObject(it)
            SigningProfile(o.getString("id"), o.getString("name"), o.getString("file"), o.getString("alias"), o.optString("type", "pkcs12"))
        }.filter { File(dir, it.fileName).isFile }
    } catch (_: Exception) {
        emptyList()
    }

    fun keystoreFile(profile: SigningProfile): File = File(dir, profile.fileName)

    /** Returns (storePassword, keyPassword) or null if the secrets are no longer readable. */
    fun passwords(profile: SigningProfile): Pair<String, String>? {
        val store = secure.get("sign_${profile.id}_store") ?: return null
        val key = secure.get("sign_${profile.id}_key") ?: store
        return store to key
    }

    fun delete(profile: SigningProfile) {
        keystoreFile(profile).delete()
        secure.remove("sign_${profile.id}_store")
        secure.remove("sign_${profile.id}_key")
        save(list().filterNot { it.id == profile.id })
    }

    suspend fun importKeystore(
        uri: Uri,
        displayName: String,
        name: String,
        alias: String,
        storePassword: String,
        keyPassword: String
    ): SigningProfile = withContext(Dispatchers.IO) {
        validateFields(name, alias, storePassword)
        val toolchain = ToolchainManager(context)
        if (!toolchain.isInstalled()) error("Install the build tools first (Build tab); they include keytool used to verify the key.")
        val extension = displayName.substringAfterLast('.', "jks").lowercase()
        val type = if (extension == "p12" || extension == "pfx") "pkcs12" else "jks"
        val id = UUID.randomUUID().toString()
        val target = File(dir, "$id.${if (type == "pkcs12") "p12" else "jks"}")
        try {
            context.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
                ?: error("Could not read the selected keystore file.")
            verify(toolchain, target, alias, storePassword)
        } catch (e: Exception) {
            target.delete()
            throw e
        }
        remember(SigningProfile(id, name.trim(), target.name, alias.trim(), type), storePassword, keyPassword.ifBlank { storePassword })
    }

    suspend fun create(
        name: String,
        alias: String,
        password: String,
        commonName: String,
        validityYears: Int
    ): SigningProfile = withContext(Dispatchers.IO) {
        validateFields(name, alias, password)
        val toolchain = ToolchainManager(context)
        if (!toolchain.isInstalled()) error("Install the build tools first (Build tab); they include keytool.")
        val id = UUID.randomUUID().toString()
        val target = File(dir, "$id.p12")
        val cn = commonName.filter { it.isLetterOrDigit() || it == ' ' || it == '.' || it == '-' }.trim().ifBlank { "Brawl SSR" }
        val years = validityYears.coerceIn(1, 100)
        val (code, output) = toolchain.runJava(
            listOf(
                "-m", "java.base/sun.security.tools.keytool.Main",
                "-genkeypair",
                "-alias", alias.trim(),
                "-keyalg", "RSA", "-keysize", "2048",
                "-validity", (years * 365).toString(),
                "-keystore", target.absolutePath,
                "-storetype", "PKCS12",
                "-storepass:env", PASS_ENV,
                "-keypass:env", PASS_ENV,
                "-dname", "CN=$cn, O=Brawl SSR"
            ),
            mapOf(PASS_ENV to password),
            timeoutMinutes = 10
        )
        if (code != 0 || !target.isFile) {
            target.delete()
            error("Could not create the keystore (keytool exit $code): ${output.takeLast(400).trim()}")
        }
        remember(SigningProfile(id, name.trim(), target.name, alias.trim(), "pkcs12"), password, password)
    }

    private fun verify(toolchain: ToolchainManager, file: File, alias: String, storePassword: String) {
        val (code, output) = toolchain.runJava(
            listOf(
                "-m", "java.base/sun.security.tools.keytool.Main",
                "-list", "-keystore", file.absolutePath,
                "-storepass:env", PASS_ENV,
                "-alias", alias.trim()
            ),
            mapOf(PASS_ENV to storePassword)
        )
        if (code != 0) {
            val reason = when {
                output.contains("password was incorrect", true) || output.contains("tampered", true) -> "Wrong keystore password."
                output.contains("does not exist", true) -> "Alias '${alias.trim()}' was not found in this keystore."
                else -> output.takeLast(300).trim()
            }
            error("Keystore check failed: $reason")
        }
    }

    /** Re-checks a saved key and returns certificate metadata without exposing passwords. */
    suspend fun verifyProfile(profile: SigningProfile): String = withContext(Dispatchers.IO) {
        val secrets = passwords(profile) ?: error("Saved password is unavailable. Re-import this keystore.")
        val file = keystoreFile(profile)
        if (!file.isFile) error("Keystore file is missing.")
        val toolchain = ToolchainManager(context)
        if (!toolchain.isInstalled()) error("Install the build tools first; keytool is required.")
        val (code, output) = toolchain.runJava(
            listOf(
                "-m", "java.base/sun.security.tools.keytool.Main",
                "-list", "-v", "-keystore", file.absolutePath,
                "-storepass:env", PASS_ENV, "-alias", profile.alias
            ),
            mapOf(PASS_ENV to secrets.first),
            timeoutMinutes = 2
        )
        if (code != 0) error("Keystore verification failed: ${output.takeLast(350).trim()}")
        val useful = output.lineSequence().map { it.trim() }
            .filter { it.startsWith("Owner:", true) || it.startsWith("Issuer:", true) ||
                it.startsWith("Valid from:", true) || it.startsWith("SHA256:", true) ||
                it.startsWith("SHA-256:", true) || it.startsWith("Entry type:", true) ||
                it.startsWith("Certificate fingerprints:", true) }
            .take(8).toList()
        "Keystore verified successfully.\nProfile: ${profile.name}\nAlias: ${profile.alias}\n" +
            (useful.joinToString("\n").ifBlank { "Alias exists and keytool validation passed." })
    }

    suspend fun exportKeystore(profile: SigningProfile): DownloadedApk = withContext(Dispatchers.IO) {
        val file = keystoreFile(profile)
        if (!file.isFile) error("Keystore file is missing.")
        val safeName = profile.name.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifBlank { "keystore" }
        val outName = "$safeName-keystore.${file.extension}"
        val uri = saveToDownloads(context, outName, "application/octet-stream") { out -> file.inputStream().use { it.copyTo(out) } }
        DownloadedApk(uri, outName)
    }

    private fun remember(profile: SigningProfile, storePassword: String, keyPassword: String): SigningProfile {
        secure.put("sign_${profile.id}_store", storePassword)
        secure.put("sign_${profile.id}_key", keyPassword)
        save(list() + profile)
        return profile
    }

    private fun save(profiles: List<SigningProfile>) {
        val array = JSONArray()
        profiles.forEach {
            array.put(JSONObject().put("id", it.id).put("name", it.name).put("file", it.fileName).put("alias", it.alias).put("type", it.storeType))
        }
        prefs.edit().putString("profiles", array.toString()).apply()
    }

    private fun validateFields(name: String, alias: String, password: String) {
        if (name.isBlank()) error("Enter a name for this signing profile.")
        if (!Regex("[A-Za-z0-9_.-]+").matches(alias.trim())) error("Alias may contain only letters, digits, '.', '_' and '-'.")
        if (password.length < 6) error("Password must be at least 6 characters.")
    }

    private companion object {
        const val PASS_ENV = "BRAWLSSR_STOREPASS"
    }
}
