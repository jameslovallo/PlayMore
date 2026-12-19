package com.jameslovallo.updates.update

import com.jameslovallo.updates.data.ReleaseAsset
import com.jameslovallo.updates.data.ReleaseInfo

sealed interface AssetChoice {
    data class Selected(val asset: ReleaseAsset) : AssetChoice
    data object NoApkAssets : AssetChoice
    data class Incompatible(val apkNames: List<String>, val deviceAbis: List<String>) : AssetChoice
}

/** Pure logic for picking a release/APK for the device. */
object AbiSelector {

    /** Returns the Android ABI named in an asset file name, or null if the name has no ABI hint. */
    fun detectAbi(fileName: String): String? {
        val lower = fileName.lowercase()
        val normalized = lower.replace('_', '-')
        val tokens = normalized.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        return when {
            lower.contains("arm64-v8a") || lower.contains("arm64_v8a") || lower.contains("arm64v8a") ||
                "arm64" in tokens || "aarch64" in tokens || "v8a" in tokens -> "arm64-v8a"

            lower.contains("armeabi-v7a") || lower.contains("armeabi_v7a") || lower.contains("armeabiv7a") ||
                "armeabi" in tokens || "armv7" in tokens || "armv7a" in tokens || "v7a" in tokens ||
                "arm32" in tokens -> "armeabi-v7a"

            lower.contains("x86_64") || lower.contains("x86-64") || "x64" in tokens -> "x86_64"

            "x86" in tokens || "i386" in tokens || "i686" in tokens -> "x86"

            "riscv64" in tokens -> "riscv64"

            "mips" in tokens || "mips64" in tokens -> "mips"

            else -> null
        }
    }

    /**
     * Picks the newest release that has at least one .apk asset. Stable releases win over pre-releases.
     */
    fun pickRelease(releases: List<ReleaseInfo>): ReleaseInfo? {
        val usable = releases.filter { release ->
            !release.draft && release.assets.any { it.name.endsWith(".apk", ignoreCase = true) }
        }
        return usable.firstOrNull { !it.prerelease } ?: usable.firstOrNull()
    }

    /**
     * Picks the APK asset for this device. An asset whose name names an ABI that the device or the installed
     * app uses wins. If no asset names a usable ABI, a single untagged (universal) APK is used.
     * A rebuild can contain both a debug and a release APK for the same ABI, so the variant that matches
     * the installed app is chosen. For a fresh install, the release (non-debug) APK wins.
     */
    fun selectAsset(
        assets: List<ReleaseAsset>,
        deviceAbis: List<String>,
        installedAbi: String?,
        installedDebuggable: Boolean? = null,
    ): AssetChoice {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.downloadUrl.isNotBlank() }
        if (apks.isEmpty()) return AssetChoice.NoApkAssets

        val preferredOrder = buildList {
            if (!installedAbi.isNullOrBlank()) add(installedAbi)
            addAll(deviceAbis)
        }.distinct()

        for (abi in preferredOrder) {
            val matchingAbi = apks.filter { detectAbi(it.name) == abi }
            if (matchingAbi.isNotEmpty()) {
                return AssetChoice.Selected(preferVariant(matchingAbi, installedDebuggable).first())
            }
        }

        val untagged = preferVariant(apks.filter { detectAbi(it.name) == null }, installedDebuggable)
        untagged.firstOrNull {
            it.name.contains("universal", ignoreCase = true) || it.name.contains("noarch", ignoreCase = true)
        }?.let { return AssetChoice.Selected(it) }
        if (untagged.isNotEmpty()) return AssetChoice.Selected(untagged.first())

        return AssetChoice.Incompatible(apks.map { it.name }, preferredOrder)
    }

    private fun preferVariant(apks: List<ReleaseAsset>, installedDebuggable: Boolean?): List<ReleaseAsset> {
        val debug = apks.filter { hasToken(it.name, "debug") || hasToken(it.name, "debuggable") }
        return if (installedDebuggable == true) {
            debug.ifEmpty { apks }
        } else {
            apks.filterNot { hasToken(it.name, "debug") || hasToken(it.name, "debuggable") }
                .ifEmpty { apks }
        }
    }

    private fun hasToken(fileName: String, token: String): Boolean =
        fileName.lowercase().split(Regex("[^a-z0-9]+")).any { it == token }
}
