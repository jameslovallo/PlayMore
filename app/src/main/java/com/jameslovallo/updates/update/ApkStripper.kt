package com.jameslovallo.updates.update

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Rewrites an APK zip without unused native libraries and without the old signature.
 * Works on the zip directly, so it needs no external tool and no extra library.
 */
object ApkStripper {
    private const val PAGE_ALIGNMENT = 4096
    private const val ALIGNMENT_EXTRA_ID = 0xD935
    private const val EXTRA_HEADER = 4

    /** ABI folders that hold native libraries in this APK, e.g. "arm64-v8a". Pure zip inspection, JVM-safe. */
    fun nativeAbis(apk: File): Set<String> = ZipFile(apk).use { zip ->
        val abis = LinkedHashSet<String>()
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            libAbiOf(entries.nextElement().name)?.let { abis += it }
        }
        abis
    }

    fun isSignatureFile(name: String): Boolean {
        if (!name.startsWith("META-INF/")) return false
        val rest = name.removePrefix("META-INF/")
        if (rest.contains('/')) return false
        val upper = rest.uppercase()
        return upper == "MANIFEST.MF" || upper.startsWith("SIG-") ||
            upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC")
    }

    /**
     * Writes [output] from [input] without native libraries for ABIs other than [keepAbi] and without the old
     * signature files. Stored entries stay stored and aligned: resources.arsc to 4 bytes and .so files to a page.
     * Android 11+ requires an uncompressed, 4-byte aligned resources.arsc. The output is unsigned.
     */
    fun strip(input: File, output: File, keepAbi: String) {
        output.parentFile?.mkdirs()
        ZipFile(input).use { zip ->
            val entries = zip.entries().toList().filter { !it.isDirectory }
            val libAbis = entries.mapNotNull { libAbiOf(it.name) }.toSet()
            val removedAbis = libAbis - keepAbi

            val counting = CountingOutputStream(BufferedOutputStream(FileOutputStream(output)))
            ZipOutputStream(counting).use { out ->
                for (entry in entries) {
                    val name = entry.name
                    val abi = libAbiOf(name)
                    if (abi != null && abi in removedAbis) continue
                    if (isSignatureFile(name)) continue

                    val stored = entry.method == ZipEntry.STORED || name == "resources.arsc"
                    val newEntry = ZipEntry(name)
                    newEntry.time = entry.time
                    newEntry.size = entry.size
                    newEntry.crc = entry.crc
                    if (stored) {
                        newEntry.method = ZipEntry.STORED
                        newEntry.compressedSize = entry.size
                        val alignment = if (name.endsWith(".so")) PAGE_ALIGNMENT else 4
                        val nameLength = name.toByteArray(Charsets.UTF_8).size
                        newEntry.extra = alignmentExtra(counting.count, 30 + nameLength, alignment)
                    } else {
                        newEntry.method = ZipEntry.DEFLATED
                    }
                    zip.getInputStream(entry).use { data ->
                        out.putNextEntry(newEntry)
                        data.copyTo(out, 64 * 1024)
                        out.closeEntry()
                    }
                }
            }
        }
    }

    private fun libAbiOf(name: String): String? {
        if (!name.startsWith("lib/")) return null
        val parts = name.split('/')
        return if (parts.size >= 3 && parts[1].isNotEmpty()) parts[1] else null
    }

    /**
     * Extra field: 2-byte id, 2-byte data size, then padding zeros. The local data offset is
     * headerOffset + 30 + nameLength + extraLength, so the padding makes that offset a multiple of [alignment].
     */
    internal fun alignmentExtra(offset: Long, fixedHeaderLength: Int, alignment: Int): ByteArray {
        val base = offset + fixedHeaderLength + EXTRA_HEADER
        val pad = ((alignment - (base % alignment)) % alignment).toInt()
        val extraLength = EXTRA_HEADER + pad
        return ByteArray(extraLength).also { bytes ->
            bytes[0] = (ALIGNMENT_EXTRA_ID and 0xFF).toByte()
            bytes[1] = ((ALIGNMENT_EXTRA_ID ushr 8) and 0xFF).toByte()
            bytes[2] = (pad and 0xFF).toByte()
            bytes[3] = ((pad ushr 8) and 0xFF).toByte()
        }
    }
}

internal class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
    var count: Long = 0L
        private set

    override fun write(b: Int) {
        out.write(b)
        count += 1
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        count += len
    }
}
