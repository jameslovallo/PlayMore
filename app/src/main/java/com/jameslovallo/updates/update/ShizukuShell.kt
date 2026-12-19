package com.jameslovallo.updates.update

import android.content.pm.PackageManager
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess

data class ShellResult(val success: Boolean, val message: String)

/**
 * Runs `pm install` as the shell user through Shizuku so installs can happen silently in the background.
 * Uses Shizuku's process bridge through reflection because the public helper is no longer exposed in 13.x;
 * every caller falls back to the normal system installer if Shizuku is missing or refuses.
 */
class ShizukuShell {

    fun isRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean {
        if (!isRunning()) return false
        return runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    /** Shows the Shizuku permission dialog. Must be called while the app is in the foreground. */
    suspend fun requestPermission(): Boolean {
        if (hasPermission()) return true
        if (!isRunning() || runCatching { Shizuku.isPreV11() }.getOrDefault(true)) return false
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                val listener = object : Shizuku.OnRequestPermissionResultListener {
                    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                        if (requestCode == REQUEST_CODE && continuation.isActive) {
                            runCatching { Shizuku.removeRequestPermissionResultListener(this) }
                            continuation.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                        }
                    }
                }
                Shizuku.addRequestPermissionResultListener(listener)
                continuation.invokeOnCancellation {
                    runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
                }
                runCatching { Shizuku.requestPermission(REQUEST_CODE) }.onFailure {
                    runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
                    if (continuation.isActive) continuation.resume(false)
                }
            }
        }
    }

    /**
     * Installs [apk] with `pm install -r -S <size>`, piping the APK bytes through stdin. Nothing is written
     * to shared storage, and the APK file is never needed by the shell user afterwards.
     */
    suspend fun install(apk: File): ShellResult = withContext(Dispatchers.IO) {
        var process: ShizukuRemoteProcess? = null
        try {
            val size = apk.length()
            val remote = newRemoteProcess(arrayOf("sh", "-c", "pm install -r -S $size"), null, null)
            process = remote
            val output = StringBuilder()
            val drain = Thread {
                runCatching {
                    remote.inputStream.bufferedReader().forEachLine { line ->
                        synchronized(output) { output.appendLine(line) }
                    }
                }
                runCatching {
                    remote.errorStream.bufferedReader().forEachLine { line ->
                        synchronized(output) { output.appendLine(line) }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }

            runCatching {
                apk.inputStream().use { input ->
                    remote.outputStream.use { out -> input.copyTo(out, 64 * 1024) }
                }
            }

            val finished = runCatching { remote.waitForTimeout(INSTALL_TIMEOUT_SECONDS, TimeUnit.SECONDS) }.getOrDefault(false)
            if (!finished) runCatching { remote.destroy() }
            drain.join(2_000)

            val exit = runCatching { if (finished) remote.exitValue() else -1 }.getOrDefault(-1)
            val text = synchronized(output) { output.toString().trim() }
            val success = finished && exit == 0 && text.contains("Success", ignoreCase = true)
            val message = when {
                success -> text
                !finished -> "Shizuku install timed out"
                text.isNotBlank() -> text
                else -> "pm install exited with code $exit"
            }
            ShellResult(success, message)
        } catch (t: Throwable) {
            ShellResult(false, t.message?.takeIf { it.isNotBlank() } ?: "Shizuku could not run the install")
        } finally {
            runCatching { process?.destroy() }
        }
    }

    private fun newRemoteProcess(cmd: Array<String>, env: Array<String>?, dir: String?): ShizukuRemoteProcess {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        )
        method.isAccessible = true
        return method.invoke(null, cmd, env, dir) as ShizukuRemoteProcess
    }

    private companion object {
        const val REQUEST_CODE = 4237
        const val INSTALL_TIMEOUT_SECONDS = 180L
    }
}
