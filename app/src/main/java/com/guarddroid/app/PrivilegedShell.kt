package com.guarddroid.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs privileged shell commands with the best backend available, in order:
 *   1. Shizuku (shell UID 2000 or root UID 0 if started via root)
 *   2. Root (`su` via stdin, compatible with Magisk, KernelSU, APatch, SuperSU)
 *   3. Unavailable (graceful degradation)
 */
object PrivilegedShell {

    private const val TAG = "PrivilegedShell"
    private const val BG_TIMEOUT_SEC = 10L
    private const val INTERACTIVE_ROOT_TIMEOUT_SEC = 20L

    private val ROOT_CANDIDATES = arrayOf(
        "su",
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/debug_ramdisk/su",
        "/vendor/bin/su",
        "/odm/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/data/local/xbin/su",
        "/data/local/bin/su",
    )

    sealed class Result {
        data class Ok(val out: String, val via: String) : Result()
        object Unavailable : Result()
    }

    data class RootDiagnostic(
        val granted: Boolean,
        val suBinary: String,
        val detail: String,
    )

    @Suppress("UNUSED_PARAMETER")
    suspend fun run(context: Context, prefs: Prefs, cmd: String): Result {
        if (prefs.useShizuku) {
            runCatching { runViaShizuku(cmd) }
                .getOrNull()
                ?.let { return Result.Ok(it, "shizuku") }
        }
        if (prefs.attemptRootData) {
            val rootRes = execRootDetailed(cmd, BG_TIMEOUT_SEC)
            if (rootRes.granted) {
                prefs.rootVerified = true
                return Result.Ok(rootRes.detail, "root")
            }
        }
        return Result.Unavailable
    }

    // ---- High-level helpers -------------------------------------------------

    suspend fun enableMobileData(context: Context, prefs: Prefs) =
        run(context, prefs, "svc data enable || cmd phone data enable")

    suspend fun disableMobileData(context: Context, prefs: Prefs) =
        run(context, prefs, "svc data disable || cmd phone data disable")

    suspend fun enableWifi(context: Context, prefs: Prefs) =
        run(context, prefs, "svc wifi enable || cmd wifi set-wifi-enabled enabled")

    suspend fun disableWifi(context: Context, prefs: Prefs) =
        run(context, prefs, "svc wifi disable || cmd wifi set-wifi-enabled disabled")

    /**
     * Enables all requested radios (disables Airplane Mode, turns ON GPS, Mobile Data,
     * and Wi-Fi) in ONE single Shizuku/root shell invocation so Magisk/KernelSU/APatch
     * only spawns a single `su` session instead of four sequential calls.
     */
    suspend fun prepareRadiosBatch(context: Context, prefs: Prefs): Result {
        val steps = buildList {
            if (prefs.autoEnableData || prefs.autoEnableLocation) {
                add("cmd connectivity airplane-mode disable 2>/dev/null || true")
                add("settings put global airplane_mode_on 0 2>/dev/null || true")
                add("am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false 2>/dev/null || true")
            }
            if (prefs.autoEnableLocation) {
                add("cmd location set-location-enabled true 2>/dev/null || true")
                add("settings put secure location_mode 3 2>/dev/null || true")
            }
            if (prefs.autoEnableData) {
                add("svc data enable 2>/dev/null || cmd phone data enable 2>/dev/null || true")
            }
            if (prefs.autoEnableWifi) {
                add("svc wifi enable 2>/dev/null || cmd wifi set-wifi-enabled enabled 2>/dev/null || true")
            }
        }
        if (steps.isEmpty()) return Result.Unavailable
        return run(context, prefs, steps.joinToString("; "))
    }

    /**
     * Turns Airplane Mode OFF via root/Shizuku across Android 7 through Android 16.
     */
    suspend fun disableAirplaneMode(context: Context, prefs: Prefs) =
        run(
            context,
            prefs,
            "cmd connectivity airplane-mode disable 2>/dev/null; " +
                "settings put global airplane_mode_on 0; " +
                "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false 2>/dev/null || true",
        )

    /**
     * Enables high-accuracy location across Android 7 through Android 16.
     */
    suspend fun enableHighAccuracyLocation(context: Context, prefs: Prefs) =
        run(
            context,
            prefs,
            "(cmd location set-location-enabled true 2>/dev/null && settings put secure location_mode 3 2>/dev/null) " +
                "|| cmd location set-location-enabled true 2>/dev/null " +
                "|| settings put secure location_mode 3",
        )

    /**
     * Interactive root check + authorization helper with detailed error diagnostics
     * for Magisk, KernelSU, and APatch.
     */
    suspend fun testRootAccessDetailed(prefs: Prefs): RootDiagnostic {
        val diag = execRootDetailed("id", INTERACTIVE_ROOT_TIMEOUT_SEC)
        val isUid0 = diag.granted && diag.detail.contains("uid=0")
        prefs.rootVerified = isUid0
        return if (isUid0) {
            RootDiagnostic(true, diag.suBinary, diag.detail)
        } else {
            val reason = if (diag.detail.isBlank()) "Izin ditolak atau biner su tidak ditemukan" else diag.detail
            RootDiagnostic(false, diag.suBinary, reason)
        }
    }

    suspend fun grantSelfPermissions(context: Context, prefs: Prefs): Result {
        val pkg = context.packageName
        val perms = mutableListOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            perms += Manifest.permission.ACCESS_BACKGROUND_LOCATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms += Manifest.permission.POST_NOTIFICATIONS
        }

        val steps = buildList {
            add("appops set $pkg ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null || true")
            for (p in perms) {
                add("pm grant $pkg $p 2>/dev/null || true")
            }
            add("dumpsys deviceidle whitelist +$pkg 2>/dev/null || true")
        }
        return run(context, prefs, steps.joinToString("; "))
    }

    suspend fun deleteSms(context: Context, prefs: Prefs, sender: String, body: String): Result {
        if (body.isBlank()) return Result.Unavailable
        val last7 = sender.filter(Char::isDigit).takeLast(7)
        val bodySql = body.replace("'", "''")
        val where = if (last7.length >= 7) {
            "address LIKE '%$last7%' AND body='$bodySql'"
        } else {
            "body='$bodySql'"
        }
        val cmd = "content delete --uri content://sms --where \"${shellDquote(where)}\""
        return run(context, prefs, cmd)
    }

    private fun shellDquote(s: String): String = s
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("$", "\\$")
        .replace("`", "\\`")

    fun isShizukuReady(): Boolean = try {
        Shizuku.pingBinder() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun isRootBinaryPresent(): Boolean =
        ROOT_CANDIDATES.drop(1).any { runCatching { File(it).exists() }.getOrDefault(false) }

    // ---- Shizuku ------------------------------------------------------------

    private val userServiceArgs: Shizuku.UserServiceArgs
        get() = Shizuku.UserServiceArgs(
            ComponentName(
                BuildConfig.APPLICATION_ID,
                ShizukuShellService::class.java.name
            )
        ).daemon(false)
            .processNameSuffix("shell")
            .debuggable(BuildConfig.DEBUG)
            .version(3)

    private suspend fun runViaShizuku(cmd: String): String? {
        if (!isShizukuReady()) return null

        val args = userServiceArgs
        val bound = CompletableDeferred<IShellService?>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                bound.complete(
                    if (binder != null && binder.pingBinder()) {
                        IShellService.Stub.asInterface(binder)
                    } else null
                )
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (!bound.isCompleted) bound.complete(null)
            }
        }

        return try {
            withContext(Dispatchers.Main) { Shizuku.bindUserService(args, conn) }
            val svc = withTimeoutOrNull(10_000) { bound.await() } ?: return null
            val raw = withContext(Dispatchers.IO) {
                withTimeoutOrNull(BG_TIMEOUT_SEC * 1000L) { svc.exec(cmd) }
            } ?: return null
            parseExitPayload(raw)
        } catch (e: Throwable) {
            Log.w(TAG, "Shizuku exec failed: ${e.message}")
            null
        } finally {
            runCatching {
                withContext(Dispatchers.Main) {
                    Shizuku.unbindUserService(args, conn, true)
                }
            }
        }
    }

    private fun parseExitPayload(raw: String): String? {
        if (!raw.startsWith("EXIT=")) return raw
        val newline = raw.indexOf('\n')
        val codeStr = if (newline >= 0) raw.substring(5, newline) else raw.substring(5)
        val out = if (newline >= 0) raw.substring(newline + 1) else ""
        val code = codeStr.trim().toIntOrNull() ?: -1
        return if (code == 0) out else {
            Log.w(TAG, "Shell command exited $code: $out")
            null
        }
    }

    // ---- Root (Magisk / KernelSU / APatch via stdin, deadlock-free) ---------

    private val CORE_EXEC_CANDIDATES = arrayOf(
        "su",
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/debug_ramdisk/su",
    )

    private suspend fun execRootDetailed(cmd: String, timeoutSec: Long): RootDiagnostic =
        withContext(Dispatchers.IO) {
            // Try core paths directly without File.exists() so KernelSU sucompat /
            // SELinux stat-hiding cannot mask an executable su binary.
            val candidates = buildList {
                addAll(CORE_EXEC_CANDIDATES)
                for (path in ROOT_CANDIDATES) {
                    if (path !in CORE_EXEC_CANDIDATES &&
                        runCatching { File(path).exists() }.getOrDefault(false)
                    ) {
                        add(path)
                    }
                }
            }.distinct()

            var lastErr = "Biner su tidak ditemukan"
            var lastBin = "su"

            for (bin in candidates) {
                lastBin = bin
                val res = runSingleSuBinary(bin, cmd, timeoutSec)
                if (res.granted) return@withContext res
                lastErr = res.detail
                // If su executed and explicitly denied permission (not ENOENT), stop retrying other paths
                if (!lastErr.contains("No such file", ignoreCase = true) &&
                    !lastErr.contains("error=2", ignoreCase = true)
                ) {
                    return@withContext res
                }
            }
            RootDiagnostic(false, lastBin, lastErr)
        }

    /**
     * Pipes the command via stdin into `su` (the universal libsu pattern that avoids
     * quoting bugs across Magisk, KernelSU, APatch, and Toybox/BusyBox) and reads
     * stdout/stderr concurrently to prevent pipe deadlocks.
     */
    private suspend fun runSingleSuBinary(
        suBin: String,
        cmd: String,
        timeoutSec: Long,
    ): RootDiagnostic = coroutineScope {
        var proc: Process? = null
        try {
            val p = ProcessBuilder(suBin).redirectErrorStream(true).start()
            proc = p

            // Read output asynchronously BEFORE waiting so the pipe buffer can never deadlock.
            val readerDeferred = async(Dispatchers.IO) {
                runCatching { p.inputStream.bufferedReader().readText().trim() }.getOrDefault("")
            }

            // Write full PATH + command to root shell stdin and close stdin cleanly.
            runCatching {
                p.outputStream.bufferedWriter().use { w ->
                    w.write("export PATH=/system/bin:/system/xbin:/vendor/bin:/product/bin:/sbin:\$PATH")
                    w.newLine()
                    w.write(cmd)
                    w.newLine()
                    w.write("exit $?")
                    w.newLine()
                    w.flush()
                }
            }

            val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                p.destroyForcibly()
                return@coroutineScope RootDiagnostic(
                    false,
                    suBin,
                    "Timeout ${timeoutSec}d (cek pop-up izin Magisk / daftar Superuser di KernelSU/APatch)",
                )
            }

            val out = withTimeoutOrNull(2_000L) { readerDeferred.await() }.orEmpty()
            val code = p.exitValue()
            if (code == 0) {
                RootDiagnostic(true, suBin, out)
            } else {
                val detail = out.ifBlank { "Exit code $code (izin root ditolak)" }
                Log.w(TAG, "$suBin exited $code: $detail")
                RootDiagnostic(false, suBin, detail)
            }
        } catch (e: Exception) {
            Log.w(TAG, "$suBin failed: ${e.message}")
            RootDiagnostic(false, suBin, e.message ?: "Gagal menjalankan $suBin")
        } finally {
            runCatching { proc?.destroy() }
        }
    }
}
