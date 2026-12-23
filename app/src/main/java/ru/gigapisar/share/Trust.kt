package ru.gigapisar.share

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import ru.gigapisar.BuildConfig
import java.security.MessageDigest

/**
 * Who may share speech recognition with Pisar: apps signed with the same key, and apps whose
 * signing certificate (SHA-256) is listed at build time in GIGA_PISAR_TRUSTED_CERTS. The list
 * is for the case when one of the apps comes from Google Play, which signs with its own key.
 */
object Trust {
    private val listed: Set<String> by lazy {
        BuildConfig.TRUSTED_CERTS
            .split(',')
            .map { it.replace(":", "").trim().lowercase() }
            .filter { it.length == 64 }
            .toSet()
    }

    fun packageTrusted(
        context: Context,
        packageName: String,
    ): Boolean {
        val pm = context.packageManager
        if (packageName == context.packageName) return true
        if (pm.checkSignatures(context.packageName, packageName) == PackageManager.SIGNATURE_MATCH) return true
        if (listed.isEmpty()) return false
        return certificates(pm, packageName).any { it in listed }
    }

    /** Every package behind the uid must be trusted: a shared uid must not let a stranger in. */
    fun uidTrusted(
        context: Context,
        uid: Int,
    ): Boolean {
        if (uid == Process.myUid()) return true
        val packages = context.packageManager.getPackagesForUid(uid) ?: return false
        return packages.isNotEmpty() && packages.all { packageTrusted(context, it) }
    }

    private fun certificates(
        pm: PackageManager,
        packageName: String,
    ): List<String> =
        try {
            val raw =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                    when {
                        info == null -> emptyArray()
                        // Several signers: all of them sign the app at once. One signer: its current certificate.
                        info.hasMultipleSigners() -> info.apkContentsSigners
                        else -> info.signingCertificateHistory?.takeLast(1)?.toTypedArray() ?: emptyArray()
                    }
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures ?: emptyArray()
                }
            raw.map { signature ->
                MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
            }
        } catch (_: Exception) {
            emptyList()
        }
}
