package com.jameslovallo.updates.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun savesAndLoadsAllFields() {
        val file = File(temp.root, "nested/apps.json")
        val store = AppStore(file)
        val apps = listOf(
            TrackedApp(
                repo = "owner/app",
                name = "Example",
                packageName = "com.example.app",
                versionName = "2.0.1",
                versionCode = 201L,
                iconFile = "/data/icons/app.png",
                installedKey = "10:20",
                latestKey = "11:21",
                latestTag = "v2.1.0",
                updateAvailable = true,
                pendingKey = "11:21",
                pendingVersionCode = 210L,
                pendingVersionName = "2.1.0",
                pendingPackageName = "com.example.app",
                pendingIconFile = "/data/icons/new.png",
                pendingName = "Example New",
            ),
            TrackedApp(repo = "owner/bare", name = "bare"),
        )

        store.save(apps)
        val loaded = AppStore(file).load()

        assertEquals(apps, loaded)
    }

    @Test
    fun decodeSkipsBrokenEntriesAndMissingOptionalFields() {
        val json = """
            [
              {"name": "no repo"},
              {"repo": "owner/minimal"},
              null
            ]
        """.trimIndent()

        val decoded = AppJson.decode(json)

        assertEquals(1, decoded.size)
        assertEquals("owner/minimal", decoded[0].repo)
        assertEquals("minimal", decoded[0].name)
        assertEquals(false, decoded[0].updateAvailable)
        assertEquals(null, decoded[0].versionName)
    }

    @Test
    fun backupJsonIncludesTokenAndStillReadsLegacyArray() {
        val apps = listOf(
            TrackedApp(
                repo = "owner/app",
                name = "App",
                packageName = "com.example.app",
                versionName = "1.0",
                installedKey = "1:2",
            ),
        )

        val decoded = BackupJson.decode(BackupJson.encode(apps, "ghp_secret"))
        assertEquals("ghp_secret", decoded.githubToken)
        assertEquals(apps, decoded.apps)

        val noToken = BackupJson.decode(BackupJson.encode(apps, null))
        assertEquals(null, noToken.githubToken)
        assertEquals(apps, noToken.apps)

        val legacy = BackupJson.decode("""[{"repo":"owner/old","name":"Old"}]""")
        assertEquals(null, legacy.githubToken)
        assertEquals("owner/old", legacy.apps.single().repo)
    }

    @Test
    fun loadReturnsEmptyListForMissingOrCorruptFile() {
        val missing = AppStore(File(temp.root, "missing.json"))
        assertTrue(missing.load().isEmpty())

        val corruptFile = File(temp.root, "corrupt.json").apply { writeText("{not json") }
        assertTrue(AppStore(corruptFile).load().isEmpty())
    }
}
