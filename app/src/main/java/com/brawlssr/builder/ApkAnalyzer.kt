package com.brawlssr.builder

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

data class ApkInfo(
    val fileName: String,
    val sizeBytes: Long,
    val packageName: String?,
    val versionName: String?,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val permissions: List<String>,
    val signerSha256: String?,
    val debugSigned: Boolean,
    val signed: Boolean,
    /** Non-null when installing would fail or replace an app signed with another key. */
    val conflict: String?
) {
    fun toReport(): String = buildString {
        appendLine("File: $fileName")
        appendLine("Size: ${"%.2f".format(java.util.Locale.US, sizeBytes / (1024.0 * 1024.0))} MB")
        if (packageName == null) {
            append("Package details could not be read from this file.")
            return@buildString
        }
        appendLine("Package: $packageName")
        appendLine("Version: ${versionName ?: "?"} ($versionCode)")
        appendLine("Min SDK: $minSdk   Target SDK: $targetSdk")
        appendLine(
            "Signature: " + when {
                !signed -> "NOT SIGNED (cannot be installed)"
                debugSigned -> "Debug key (fine for testing, not for Play Store)"
                else -> "Release key"
            }
        )
        if (signerSha256 != null) appendLine("Signer SHA-256: ${signerSha256.chunked(2).joinToString(":").take(47)}…")
        appendLine("Permissions (${permissions.size}): " + permissions.map { it.substringAfterLast('.') }.joinToString().ifBlank { "none" })
        if (conflict != null) append("\n⚠ $conflict")
    }.trim()
}

object ApkAnalyzer {
    @Suppress("DEPRECATION")
    fun analyze(context: Context, file: File): ApkInfo {
        val pm = context.packageManager
        val signingFlag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info: PackageInfo? = try {
            pm.getPackageArchiveInfo(file.absolutePath, signingFlag or PackageManager.GET_PERMISSIONS)
        } catch (_: Exception) {
            null
        }
        if (info == null) {
            return ApkInfo(file.name, file.length(), null, null, 0, 0, 0, emptyList(), null, false, false, null)
        }
        val signatures = signaturesOf(info)
        val signer = signatures.firstOrNull()?.let { sha256(it.toByteArray()) }
        val debug = signatures.firstOrNull()?.let { isDebugCert(it) } ?: false
        val appInfo = info.applicationInfo
        return ApkInfo(
            fileName = file.name,
            sizeBytes = file.length(),
            packageName = info.packageName,
            versionName = info.versionName,
            versionCode = PackageInfoCompat.getLongVersionCode(info),
            minSdk = appInfo?.minSdkVersion ?: 0,
            targetSdk = appInfo?.targetSdkVersion ?: 0,
            permissions = info.requestedPermissions?.toList().orEmpty(),
            signerSha256 = signer,
            debugSigned = debug,
            signed = signatures.isNotEmpty(),
            conflict = detectConflict(context, info, signatures)
        )
    }

    @Suppress("DEPRECATION")
    private fun signaturesOf(info: PackageInfo): List<Signature> =
        if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners?.toList().orEmpty()
        else info.signatures?.toList().orEmpty()

    @Suppress("DEPRECATION")
    private fun detectConflict(context: Context, apk: PackageInfo, apkSignatures: List<Signature>): String? {
        if (apkSignatures.isEmpty()) return "This APK is unsigned, so Android will refuse to install it. Build with a signing profile (Tools → Signing)."
        val pm = context.packageManager
        val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = try {
            pm.getPackageInfo(apk.packageName, flag)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        } catch (_: Exception) {
            return null
        }
        val installedHashes = signaturesOf(installed).map { sha256(it.toByteArray()) }.toSet()
        val newHashes = apkSignatures.map { sha256(it.toByteArray()) }.toSet()
        if (installedHashes.isNotEmpty() && installedHashes.intersect(newHashes).isEmpty()) {
            return "Package signature conflict: ${apk.packageName} is already installed with a different signing key. Uninstall it first, or build with the original key."
        }
        if (PackageInfoCompat.getLongVersionCode(installed) > PackageInfoCompat.getLongVersionCode(apk)) {
            return "Version downgrade: the installed ${apk.packageName} has a higher version code than this APK."
        }
        return null
    }

    private fun isDebugCert(signature: Signature): Boolean = try {
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(signature.toByteArray())) as X509Certificate
        cert.subjectX500Principal.name.contains("Android Debug", ignoreCase = true)
    } catch (_: Exception) {
        false
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
