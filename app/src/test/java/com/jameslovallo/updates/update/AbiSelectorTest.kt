package com.jameslovallo.updates.update

import com.jameslovallo.updates.data.ReleaseAsset
import com.jameslovallo.updates.data.ReleaseInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AbiSelectorTest {

    private fun asset(name: String, id: Long = name.hashCode().toLong()) =
        ReleaseAsset(id = id, name = name, size = 100, downloadUrl = "https://example.test/$name")

    private fun release(
        id: Long,
        tag: String,
        vararg assets: ReleaseAsset,
        draft: Boolean = false,
        prerelease: Boolean = false,
    ) = ReleaseInfo(id = id, tagName = tag, draft = draft, prerelease = prerelease, assets = assets.toList())

    @Test
    fun detectsCommonAbiNamesInAssets() {
        assertEquals("arm64-v8a", AbiSelector.detectAbi("app-arm64-v8a-release.apk"))
        assertEquals("arm64-v8a", AbiSelector.detectAbi("app_arm64_v8a.apk"))
        assertEquals("arm64-v8a", AbiSelector.detectAbi("App-aarch64.apk"))
        assertEquals("armeabi-v7a", AbiSelector.detectAbi("app-armeabi-v7a-release.apk"))
        assertEquals("armeabi-v7a", AbiSelector.detectAbi("app_armv7.apk"))
        assertEquals("x86_64", AbiSelector.detectAbi("app-x86_64-release.apk"))
        assertEquals("x86", AbiSelector.detectAbi("app-x86-release.apk"))
        assertNull(AbiSelector.detectAbi("app-universal-release.apk"))
        assertNull(AbiSelector.detectAbi("app-release.apk"))
    }

    @Test
    fun picksNewestStableReleaseWithAnApk() {
        val releases = listOf(
            release(4, "v4", draft = true, assets = arrayOf(asset("app.apk", 4))),
            release(3, "v3", prerelease = true, assets = arrayOf(asset("app.apk", 3))),
            release(2, "v2", assets = arrayOf(asset("app.apk", 2))),
            release(1, "v1", assets = arrayOf(asset("app.apk", 1))),
        )
        assertEquals(2L, AbiSelector.pickRelease(releases)?.id)
    }

    @Test
    fun skipsReleasesWithoutApkAssetsAndFallsBackToPrerelease() {
        val releases = listOf(
            release(3, "v3", assets = arrayOf(asset("app.aab", 3))),
            release(2, "v2-beta", prerelease = true, assets = arrayOf(asset("app.apk", 2))),
        )
        assertEquals(2L, AbiSelector.pickRelease(releases)?.id)
        assertNull(AbiSelector.pickRelease(listOf(release(1, "v1", assets = arrayOf(asset("source.zip", 1))))))
        assertNull(AbiSelector.pickRelease(emptyList()))
    }

    @Test
    fun selectsAssetForDevicePrimaryAbi() {
        val assets = listOf(
            asset("app-armeabi-v7a.apk", 1),
            asset("app-arm64-v8a.apk", 2),
            asset("app-x86_64.apk", 3),
            asset("notes.txt", 4),
        )
        val choice = AbiSelector.selectAsset(assets, listOf("arm64-v8a", "armeabi-v7a", "armeabi"), null)
        assertTrue(choice is AssetChoice.Selected)
        assertEquals("app-arm64-v8a.apk", (choice as AssetChoice.Selected).asset.name)
    }

    @Test
    fun prefersInstalledBitnessOverPrimaryDeviceAbi() {
        val assets = listOf(asset("app-arm64-v8a.apk", 2), asset("app-armeabi-v7a.apk", 1))
        val choice = AbiSelector.selectAsset(assets, listOf("arm64-v8a", "armeabi-v7a"), "armeabi-v7a")
        assertEquals("app-armeabi-v7a.apk", (choice as AssetChoice.Selected).asset.name)
    }

    @Test
    fun prefersAbiSpecificApkOverUniversalAndAcceptsUniversalFallback() {
        val deviceAbis = listOf("x86_64", "x86")
        val withSpecific = listOf(asset("app-universal.apk", 1), asset("app-x86_64.apk", 2))
        assertEquals("app-x86_64.apk", (AbiSelector.selectAsset(withSpecific, deviceAbis, null) as AssetChoice.Selected).asset.name)

        val onlyUniversal = listOf(asset("app-armeabi-v7a.apk", 1), asset("app-universal.apk", 2))
        assertEquals("app-universal.apk", (AbiSelector.selectAsset(onlyUniversal, deviceAbis, null) as AssetChoice.Selected).asset.name)

        val untagged = listOf(asset("app-release.apk", 1))
        assertEquals("app-release.apk", (AbiSelector.selectAsset(untagged, deviceAbis, null) as AssetChoice.Selected).asset.name)
    }

    @Test
    fun picksReleaseApkOverDebugApkForInstalledReleaseOrFreshInstall() {
        val assets = listOf(asset("app-debug.apk", 1), asset("app-release.apk", 2))
        assertEquals(
            "app-release.apk",
            (AbiSelector.selectAsset(assets, listOf("arm64-v8a"), null) as AssetChoice.Selected).asset.name,
        )
        assertEquals(
            "app-release.apk",
            (AbiSelector.selectAsset(assets, listOf("arm64-v8a"), null, installedDebuggable = false) as AssetChoice.Selected).asset.name,
        )
    }

    @Test
    fun picksDebugApkWhenTheInstalledAppIsDebuggable() {
        val assets = listOf(asset("app-release.apk", 1), asset("app-debug.apk", 2))
        val choice = AbiSelector.selectAsset(assets, listOf("arm64-v8a"), null, installedDebuggable = true)
        assertEquals("app-debug.apk", (choice as AssetChoice.Selected).asset.name)
    }

    @Test
    fun prefersMatchingVariantAmongAbiSpecificApks() {
        val assets = listOf(
            asset("app-arm64-v8a-debug.apk", 1),
            asset("app-arm64-v8a-release.apk", 2),
        )
        val release = AbiSelector.selectAsset(assets, listOf("arm64-v8a"), "arm64-v8a", installedDebuggable = false)
        assertEquals("app-arm64-v8a-release.apk", (release as AssetChoice.Selected).asset.name)
        val debug = AbiSelector.selectAsset(assets, listOf("arm64-v8a"), "arm64-v8a", installedDebuggable = true)
        assertEquals("app-arm64-v8a-debug.apk", (debug as AssetChoice.Selected).asset.name)
    }

    @Test
    fun reportsIncompatibleDeviceAndMissingApks() {
        // A universal APK is the fallback when no asset names a usable ABI.
        val universal = AbiSelector.selectAsset(
            listOf(asset("app-arm64-v8a.apk", 1), asset("app-universal.apk", 2)),
            deviceAbis = listOf("armeabi-v7a"),
            installedAbi = null,
        )
        assertEquals("app-universal.apk", (universal as AssetChoice.Selected).asset.name)

        val incompatible = AbiSelector.selectAsset(
            listOf(asset("app-arm64-v8a.apk", 1)),
            deviceAbis = listOf("armeabi-v7a"),
            installedAbi = null,
        )
        assertTrue(incompatible is AssetChoice.Incompatible)
        assertEquals(listOf("app-arm64-v8a.apk"), (incompatible as AssetChoice.Incompatible).apkNames)

        assertTrue(AbiSelector.selectAsset(listOf(asset("app.aab", 1)), listOf("arm64-v8a"), null) is AssetChoice.NoApkAssets)
    }
}
