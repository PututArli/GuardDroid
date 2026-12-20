package com.guarddroid.app

import android.os.Process
import android.system.Os
import java.util.concurrent.TimeUnit

/**
 * Executed by Shizuku INSIDE a process running as the shell user (UID 2000)
 * or root (UID 0 if Shizuku was started via root).
 *
 * Uses a bounded wait timeout and explicit Android PATH so a slow OEM subcommand
 * can never freeze the Shizuku binder thread.
 */
class ShizukuShellService : IShellService.Stub {

    @Suppress("unused")
    constructor()

    override fun exec(command: String): String {
        var proc: java.lang.Process? = null
        return try {
            val wrapped = "export PATH=/system/bin:/system/xbin:/vendor/bin:/product/bin:/sbin:\$PATH; $command"
            val p = ProcessBuilder("sh", "-c", wrapped)
                .redirectErrorStream(true)
                .start()
            proc = p
            val outBuf = StringBuilder()
            val reader = Thread {
                runCatching {
                    p.inputStream.bufferedReader().use { r ->
                        outBuf.append(r.readText().trim())
                    }
                }
            }
            reader.start()
            val finished = p.waitFor(12L, TimeUnit.SECONDS)
            if (!finished) {
                p.destroyForcibly()
                return "EXIT=124\nERR: Shizuku command timeout (12s)"
            }
            reader.join(1_500L)
            val code = p.exitValue()
            "EXIT=$code\n$outBuf"
        } catch (e: Exception) {
            "EXIT=-1\nERR: ${e.message}"
        } finally {
            runCatching { proc?.destroy() }
        }
    }

    override fun destroy() {
        try {
            Os.getuid()
        } catch (_: Throwable) {
        }
        Process.killProcess(Process.myPid())
    }
}
