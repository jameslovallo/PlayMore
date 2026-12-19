package com.jameslovallo.updates.update

import com.jameslovallo.updates.data.HttpEngine
import com.jameslovallo.updates.data.ReleaseAsset
import com.jameslovallo.updates.data.TrackedApp
import com.jameslovallo.updates.data.UpdateStage
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface UpdateOutcome {
    /** Installed silently and the new version is on the device now. */
    data class Installed(val meta: InstallMeta) : UpdateOutcome

    /** Committed to the system installer; the result arrives later through InstallResultReceiver. */
    data class AwaitingUser(val meta: InstallMeta) : UpdateOutcome

    /** The APK in the release is not newer than the installed app. The entry can be marked as current. */
    data class AlreadyCurrent(val meta: InstallMeta) : UpdateOutcome

    data class Failed(val message: String) : UpdateOutcome
}

interface AppUpdater {
    /** True when Shizuku is running and this app has permission, so installs need no user action. */
    fun canInstallSilently(): Boolean

    /**
     * Downloads [asset], picks the device ABI, strips unused native architectures when the signature policy
     * allows it, and installs the result. Temporary installer files are deleted before this returns.
     */
    suspend fun update(
        app: TrackedApp,
        assetKey: String,
        asset: ReleaseAsset,
        onStage: (UpdateStage) -> Unit,
        allowPermissionRequest: Boolean,
    ): UpdateOutcome

    /** Deletes any leftover temporary installer files. */
    fun cleanup()
}

/** Object form of the temp-file cleanup, also used at app start and by tests. */
object TempFiles {
    fun wipe(dir: File) {
        runCatching {
            if (dir.exists()) dir.listFiles()?.forEach { it.deleteRecursively() }
        }
    }
}

class UpdateEngine(
    private val http: HttpEngine,
    private val workDir: File,
    private val packages: PackageInspector,
    private val installer: ApkInstaller,
    private val signingKey: ApkSigningKey,
    private val iconStore: IconStore,
) : AppUpdater {

    override fun canInstallSilently(): Boolean = installer.canInstallSilently()

    override fun cleanup() = TempFiles.wipe(workDir)

    override suspend fun update(
        app: TrackedApp,
        assetKey: String,
        asset: ReleaseAsset,
        onStage: (UpdateStage) -> Unit,
        allowPermissionRequest: Boolean,
    ): UpdateOutcome = withContext(Dispatchers.IO) {
        try {
            onStage(UpdateStage.DOWNLOADING)
            TempFiles.wipe(workDir)
            workDir.mkdirs()

            val downloaded = File(workDir, "download.apk")
            http.download(asset.downloadUrl, downloaded)
            if (!downloaded.exists() || downloaded.length() == 0L) {
                return@withContext UpdateOutcome.Failed("The download was empty")
            }

            val archive = packages.archiveInfo(downloaded)
                ?: return@withContext UpdateOutcome.Failed("The downloaded file is not a valid APK")
            val label = archive.label?.takeIf { it.isNotBlank() }
            val iconFile = iconStore.saveIcon(app.repo, downloaded)
            val meta = InstallMeta(
                assetKey = assetKey,
                packageName = archive.packageName,
                versionName = archive.versionName,
                versionCode = archive.versionCode,
                label = label,
                iconFile = iconFile,
            )

            val installed = archive.packageName?.let { packages.installedInfo(it) }
            if (installed != null && installed.versionCode >= archive.versionCode) {
                return@withContext UpdateOutcome.AlreadyCurrent(
                    meta.copy(
                        packageName = installed.packageName,
                        versionName = installed.versionName ?: meta.versionName,
                        versionCode = installed.versionCode,
                    ),
                )
            }

            val apkToInstall = prepareApk(downloaded, installed)
            onStage(UpdateStage.INSTALLING)
            when (val result = installer.install(apkToInstall, app, meta, allowPermissionRequest)) {
                is InstallResult.Success -> UpdateOutcome.Installed(meta)
                is InstallResult.PendingUser -> UpdateOutcome.AwaitingUser(meta)
                is InstallResult.Failed -> UpdateOutcome.Failed(result.message)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            UpdateOutcome.Failed(e.message?.takeIf { it.isNotBlank() } ?: "Update failed")
        } finally {
            // Installer files are never kept: the download, the unsigned zip and the signed APK all go away here.
            TempFiles.wipe(workDir)
        }
    }

    /**
     * Decides whether the APK can be stripped and re-signed, and returns the file to install.
     * A combination APK gets stripped only when the installed app uses our signing key (or nothing is installed
     * yet). Once an app is installed with our key, every later update is re-signed with the same key so the
     * signature stays valid. Apps installed with another signature are never modified.
     */
    internal fun prepareApk(downloaded: File, installed: InstalledInfo?): File {
        val installedSignedByUs = installed != null && packages.isSignedByUpdateKey(installed.packageName)
        val libAbis = ApkStripper.nativeAbis(downloaded)
        val keepAbi = AbiSelector.chooseAbi(libAbis, packages.deviceAbis(), installed?.primaryAbi)
        val canStrip = libAbis.size > 1 && keepAbi != null
        val reSign = installedSignedByUs || (installed == null && canStrip)
        if (!reSign) return downloaded

        val apkForSigning = if (canStrip) {
            val unsigned = File(workDir, "unsigned.apk")
            try {
                ApkStripper.strip(downloaded, unsigned, keepAbi!!)
            } catch (e: Exception) {
                unsigned.delete()
                throw IllegalStateException("Could not strip unused architectures: ${e.message}", e)
            }
            unsigned
        } else {
            downloaded
        }
        val signed = File(workDir, "signed.apk")
        return try {
            signingKey.sign(apkForSigning, signed)
            signed
        } finally {
            if (apkForSigning != downloaded) apkForSigning.delete()
        }
    }
}
