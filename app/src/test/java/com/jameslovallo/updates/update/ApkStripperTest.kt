package com.jameslovallo.updates.update

import com.android.apksig.ApkVerifier
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkStripperTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun bytes(size: Int, seed: Int) = ByteArray(size) { ((it * 31 + seed) % 251).toByte() }

    private val resourcesArsc = bytes(3000, 1)
    private val arm64Lib = bytes(9000, 2)
    private val arm32Lib = bytes(7000, 3)
    private val x86Lib = bytes(6000, 4)

    private fun writeFakeApk(file: File): File {
        val entries = listOf(
            "AndroidManifest.xml" to "<manifest/>".toByteArray(),
            "classes.dex" to bytes(5000, 5),
            "resources.arsc" to resourcesArsc,
            "lib/arm64-v8a/libnative.so" to arm64Lib,
            "lib/armeabi-v7a/libnative.so" to arm32Lib,
            "lib/x86_64/libnative.so" to x86Lib,
            "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n".toByteArray(),
            "META-INF/CERT.SF" to "signature".toByteArray(),
            "META-INF/CERT.RSA" to "signature".toByteArray(),
            "META-INF/com/android/build/gradle/app-metadata.properties" to "appMetadataVersion=1.1\n".toByteArray(),
        )
        // resources.arsc is deflated here (as in older APKs); stripping must store and align it.
        val stored = setOf("lib/arm64-v8a/libnative.so", "lib/armeabi-v7a/libnative.so", "lib/x86_64/libnative.so")
        ZipOutputStream(FileOutputStream(file)).use { out ->
            for ((name, data) in entries) {
                val entry = ZipEntry(name)
                if (name in stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = data.size.toLong()
                    entry.compressedSize = data.size.toLong()
                    entry.crc = CRC32().apply { update(data) }.value
                }
                out.putNextEntry(entry)
                out.write(data)
                out.closeEntry()
            }
        }
        return file
    }

    private fun rawResource(name: String): InputStream {
        val file = listOf(File("src/main/res/raw/$name"), File("app/src/main/res/raw/$name"))
            .firstOrNull { it.exists() }
            ?: error("Missing raw resource $name (cwd=${File(".").absolutePath})")
        return file.inputStream()
    }

    private fun loadSigningKey(): ApkSigningKey =
        ApkSigningKey.load(rawResource("update_signing_key.pk8"), rawResource("update_signing_cert.der"))

    @Test
    fun detectsNativeAbisAndSignatureFiles() {
        val apk = writeFakeApk(File(temp.root, "fake.apk"))
        assertEquals(setOf("arm64-v8a", "armeabi-v7a", "x86_64"), ApkStripper.nativeAbis(apk))

        assertTrue(ApkStripper.isSignatureFile("META-INF/MANIFEST.MF"))
        assertTrue(ApkStripper.isSignatureFile("META-INF/CERT.SF"))
        assertTrue(ApkStripper.isSignatureFile("META-INF/CERT.RSA"))
        assertTrue(ApkStripper.isSignatureFile("META-INF/SIG-FOO"))
        assertFalse(ApkStripper.isSignatureFile("META-INF/com/android/build/gradle/app-metadata.properties"))
        assertFalse(ApkStripper.isSignatureFile("META-INF/services/foo.Bar"))
        assertFalse(ApkStripper.isSignatureFile("resources.arsc"))
    }

    @Test
    fun stripRemovesOtherAbisOldSignaturesAndKeepsAlignment() {
        val input = writeFakeApk(File(temp.root, "input.apk"))
        val output = File(temp.root, "stripped-unsigned.apk")

        ApkStripper.strip(input, output, keepAbi = "arm64-v8a")

        assertEquals(setOf("arm64-v8a"), ApkStripper.nativeAbis(output))
        val offsets = localDataOffsets(output)
        ZipFile(output).use { zip ->
            val names = zip.entries().toList().map { it.name }.filter { !it.endsWith("/") }.toSet()
            assertTrue("lib/arm64-v8a/libnative.so" in names)
            assertFalse("lib/armeabi-v7a/libnative.so" in names)
            assertFalse("lib/x86_64/libnative.so" in names)
            assertFalse("META-INF/MANIFEST.MF" in names)
            assertFalse("META-INF/CERT.SF" in names)
            assertFalse("META-INF/CERT.RSA" in names)
            assertTrue("META-INF/com/android/build/gradle/app-metadata.properties" in names)
            assertTrue("classes.dex" in names)
            assertTrue("AndroidManifest.xml" in names)

            val arsc = zip.getEntry("resources.arsc")
            assertNotNull(arsc)
            assertEquals(ZipEntry.STORED, arsc!!.method)
            assertArrayEquals(resourcesArsc, zip.getInputStream(arsc).use { it.readBytes() })
            assertEquals("resources.arsc must be 4-byte aligned", 0L, offsets.getValue("resources.arsc") % 4)

            val lib = zip.getEntry("lib/arm64-v8a/libnative.so")
            assertNotNull(lib)
            assertEquals(ZipEntry.STORED, lib!!.method)
            assertArrayEquals(arm64Lib, zip.getInputStream(lib).use { it.readBytes() })
            assertEquals("native libs must be page aligned", 0L, offsets.getValue("lib/arm64-v8a/libnative.so") % 4096)

            val dex = zip.getEntry("classes.dex")!!
            assertEquals(ZipEntry.DEFLATED, dex.method)
            assertArrayEquals(bytes(5000, 5), zip.getInputStream(dex).use { it.readBytes() })
        }
        // Every stored entry in the rewritten zip is aligned to at least 4 bytes.
        ZipFile(output).use { zip ->
            for (entry in zip.entries()) {
                if (entry.method == ZipEntry.STORED && !entry.isDirectory) {
                    assertEquals("${entry.name} alignment", 0L, offsets.getValue(entry.name) % 4)
                }
            }
        }
    }

    @Test
    fun stripCanKeepAnotherAbi() {
        val input = writeFakeApk(File(temp.root, "input.apk"))
        val output = File(temp.root, "stripped-arm32.apk")

        ApkStripper.strip(input, output, keepAbi = "armeabi-v7a")

        assertEquals(setOf("armeabi-v7a"), ApkStripper.nativeAbis(output))
    }

    @Test
    fun strippedApkSignsWithBundledKeyAndVerifies() {
        val input = writeFakeApk(File(temp.root, "input.apk"))
        val unsigned = File(temp.root, "unsigned.apk")
        val signed = File(temp.root, "signed.apk")
        val key = loadSigningKey()
        assertNotNull(key.certificates.single().subjectX500Principal)

        ApkStripper.strip(input, unsigned, keepAbi = "arm64-v8a")
        key.sign(unsigned, signed)

        assertTrue(signed.exists() && signed.length() > 0)
        // The fake APK has a text manifest, so tell apksig which platform range to check instead of parsing it.
        val result = ApkVerifier.Builder(signed).setMinCheckedPlatformVersion(26).build().verify()
        assertTrue("verification failed: ${result.errors}", result.isVerified)
        assertTrue(result.isVerifiedUsingV2Scheme)
        assertArrayEquals(key.certificates.single().encoded, result.signerCertificates.single().encoded)
        assertEquals(setOf("arm64-v8a"), ApkStripper.nativeAbis(signed))
    }

    @Test
    fun alignmentExtraPadsDataStartToAlignment() {
        for (alignment in listOf(4, 4096)) {
            for (offset in listOf(0L, 1L, 17L, 30L, 127L, 4095L, 12345L)) {
                val extra = ApkStripper.alignmentExtra(offset, 30 + 11, alignment)
                val dataOffset = offset + 30 + 11 + extra.size
                assertEquals("offset=$offset alignment=$alignment", 0L, dataOffset % alignment)
                assertTrue(extra.size >= 4)
                assertEquals(extra.size - 4, (extra[2].toInt() and 0xFF) or ((extra[3].toInt() and 0xFF) shl 8))
            }
        }
    }

    /** Reads the central directory to find the file offset where each entry's data starts. */
    private fun localDataOffsets(file: File): Map<String, Long> {
        val bytes = file.readBytes()
        var eocd = -1
        for (i in bytes.size - 22 downTo 0) {
            if (bytes.leInt(i) == EOCD_SIGNATURE) {
                eocd = i
                break
            }
        }
        check(eocd >= 0) { "EOCD not found" }
        val count = bytes.leShort(eocd + 10)
        var position = bytes.leInt(eocd + 16)
        val result = HashMap<String, Long>()
        repeat(count) {
            check(bytes.leInt(position) == CENTRAL_SIGNATURE) { "bad central directory entry at $position" }
            val nameLength = bytes.leShort(position + 28)
            val extraLength = bytes.leShort(position + 30)
            val commentLength = bytes.leShort(position + 32)
            val localOffset = bytes.leInt(position + 42)
            val name = String(bytes, position + 46, nameLength, Charsets.UTF_8)
            val localNameLength = bytes.leShort(localOffset + 26)
            val localExtraLength = bytes.leShort(localOffset + 28)
            result[name] = (localOffset + 30 + localNameLength + localExtraLength).toLong()
            position += 46 + nameLength + extraLength + commentLength
        }
        return result
    }

    private fun ByteArray.leShort(offset: Int): Int =
        (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

    private fun ByteArray.leInt(offset: Int): Int =
        (this[offset].toInt() and 0xFF) or
            ((this[offset + 1].toInt() and 0xFF) shl 8) or
            ((this[offset + 2].toInt() and 0xFF) shl 16) or
            ((this[offset + 3].toInt() and 0xFF) shl 24)

    private companion object {
        const val EOCD_SIGNATURE = 0x06054b50
        const val CENTRAL_SIGNATURE = 0x02014b50
    }
}
