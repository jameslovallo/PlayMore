package com.jameslovallo.updates.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.core.graphics.createBitmap
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class InstalledInfo(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val primaryAbi: String?,
)

data class ApkArchiveInfo(
    val packageName: String?,
    val versionName: String?,
    val versionCode: Long,
    val label: String?,
)

/** Android package queries the updater needs. Kept behind an interface so the repository can be unit tested. */
interface PackageInspector {
    fun installedInfo(packageName: String): InstalledInfo?
    fun archiveInfo(apkFile: File): ApkArchiveInfo?
    fun isSignedByUpdateKey(packageName: String): Boolean
    fun deviceAbis(): List<String>
}

interface IconStore {
    /** Saves the launcher icon found in [apkFile] as a PNG and returns its absolute path. */
    fun saveIcon(repo: String, apkFile: File): String?
}

class AndroidPackageInspector(
    context: Context,
    private val signingKey: ApkSigningKey,
) : PackageInspector {
    private val pm = context.applicationContext.packageManager

    override fun deviceAbis(): List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()

    override fun installedInfo(packageName: String): InstalledInfo? {
        val info: PackageInfo = try {
            packageInfo(packageName)
        } catch (e: PackageManager.NameNotFoundException) {
            return null
        }
        return InstalledInfo(
            packageName = info.packageName,
            versionName = info.versionName,
            versionCode = versionCodeOf(info),
            primaryAbi = abiFromNativeLibraryDir(info.applicationInfo?.nativeLibraryDir),
        )
    }

    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()

    private fun abiFromNativeLibraryDir(dir: String?): String? = when (dir?.substringAfterLast('/')?.lowercase()) {
        "arm64" -> "arm64-v8a"
        "arm" -> "armeabi-v7a"
        "x86_64" -> "x86_64"
        "x86" -> "x86"
        "riscv64" -> "riscv64"
        else -> null
    }

    override fun archiveInfo(apkFile: File): ApkArchiveInfo? {
        val path = apkFile.absolutePath
        val info = archivePackageInfo(path) ?: return null
        val appInfo = info.applicationInfo ?: return ApkArchiveInfo(info.packageName, info.versionName, versionCodeOf(info), null)
        appInfo.sourceDir = path
        appInfo.publicSourceDir = path
        val label = runCatching { pm.getApplicationLabel(appInfo).toString() }.getOrNull()?.takeIf { it.isNotBlank() }
        return ApkArchiveInfo(info.packageName, info.versionName, versionCodeOf(info), label)
    }

    override fun isSignedByUpdateKey(packageName: String): Boolean {
        val signatures = runCatching { installedSignatures(packageName) }.getOrNull() ?: return false
        val expected = signingKey.certificateSha256
        return signatures.any { signature ->
            val digest = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
            MessageDigest.isEqual(expected, digest)
        }
    }

    private fun packageInfo(packageName: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, 0)
        }

    private fun archivePackageInfo(path: String): PackageInfo? =
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(path, 0)
        }

    @Suppress("DEPRECATION")
    private fun installedSignatures(packageName: String): Array<Signature>? =
        if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signing = info.signingInfo ?: return null
            if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        } else {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures
        }
}

class AndroidIconStore(context: Context) : IconStore {
    private val pm = context.applicationContext.packageManager
    private val dir = File(context.applicationContext.filesDir, "icons")

    override fun saveIcon(repo: String, apkFile: File): String? = runCatching {
        val path = apkFile.absolutePath
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(path, 0)
        }
        val appInfo = info?.applicationInfo ?: return null
        appInfo.sourceDir = path
        appInfo.publicSourceDir = path
        val drawable = appInfo.loadIcon(pm) ?: return null

        val size = 192
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)

        dir.mkdirs()
        val file = File(dir, repo.lowercase().replace(Regex("[^a-z0-9]+"), "_") + ".png")
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        file.absolutePath
    }.getOrNull()
}
