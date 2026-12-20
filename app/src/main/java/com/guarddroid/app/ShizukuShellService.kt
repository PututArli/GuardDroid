package com.guarddroid.app

import android.os.Process
import android.system.Os

/**
 * Executed by Shizuku INSIDE a process running as the shell user (UID 2000).
 * Everything here runs with ADB-shell privileges without root.
 *
 * Returns output prefixed with "EXIT=<code>\n" so the caller can distinguish
 * actual command success (exit 0) from permission or syntax failures.
 */
class ShizukuShellService : IShellService.Stub {

    @Suppress("unused")
    constructor()

    override fun exec(command: String): String {
        return try {
            val p = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val out = p.inputStream.bufferedReader().readText().trim()
            val code = p.waitFor()
            "EXIT=$code\n$out"
        } catch (e: Exception) {
            "EXIT=-1\nERR: ${e.message}"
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
