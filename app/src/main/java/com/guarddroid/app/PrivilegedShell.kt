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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs privileged shell commands with the best backend available, in order:
 *   1. Shizuku (shell UID 2000 or root UID 0 if started via root)
 *   2. Root (`su -c <cmd>` on Magisk / KernelSU / APatch, bounded by timeout)
 *   3. Unavailable (graceful degradation)
 */
object PrivilegedShell {

    private const val TAG = "PrivilegedShell"
    private const val EXEC_TIMEOUT_SEC = 10L
    private val ROOT_PATHS = arrayOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/debug_ramdisk/su",
        "/vendor/bin/su",
        "/odm/bin/su",
        "/data/local/xbin/su",
        "/data/local/bin/su",
    )

    sealed class Result {
        data class Ok(val out: String, val via: String) : Result()
        object Unavailable : Result()
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun run(context: Context, prefs: Prefs, cmd: String): Result {
        if (prefs.useShizuku) {
            runCatching { runViaShizuku(cmd) }
                .getOrNull()
                ?.let { return Result.Ok(it, "shizuku") }
        }
        if (prefs.attemptRootData) {
            runViaRoot(cmd)?.let { return Result.Ok(it, "root") }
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
     * Turns Airplane Mode OFF via root/Shizuku when available, restoring radio
     * connectivity so GPS and SMS can operate.
     */
    suspend fun disableAirplaneMode(context: Context, prefs: Prefs) =
        run(
            context,
            prefs,
            "(cmd connectivity airplane-mode disable 2>/dev/null) " +
                "|| (settings put global airplane_mode_on 0 && am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false)",
        )

    /**
     * Enables location reliably across Android 7 through Android 16.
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
     * Pre-authorizes root (`su -c id`) interactively from Settings so Magisk /
     * KernelSU / APatch grants permanent permission before an emergency happens.
     */
    suspend fun testRootAccess(prefs: Prefs): Boolean {
        val out = runViaRoot("id")
        val ok = out != null && out.contains("uid=0")
        prefs.rootVerified = ok
        return ok
    }

    /**
     * Uses Shizuku or root privileges to unlock Android 13+ Restricted Settings
     * and grant GuardDroid's required runtime permissions + battery exemption.
     */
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
        ROOT_PATHS.any { runCatching { File(it).exists() }.getOrDefault(false) }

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
                withTimeoutOrNull(EXEC_TIMEOUT_SEC * 1000L) { svc.exec(cmd) }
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

    // ---- root (Magisk / KernelSU / APatch with strict timeout) --------------

    private suspend fun runViaRoot(cmd: String): String? = withContext(Dispatchers.IO) {
        var proc: Process? = null
        try {
            val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            proc = p
            val finished = p.waitFor(EXEC_TIMEOUT_SEC, TimeUnit.SECONDS)
            if (!finished) {
                p.destroyForcibly()
                Log.w(TAG, "root exec timed out after ${EXEC_TIMEOUT_SEC}s")
                return@withContext null
            }
            val out = p.inputStream.bufferedReader().readText().trim()
            val code = p.exitValue()
            if (code == 0) out else {
                Log.w(TAG, "root exec exited $code: $out")
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "root exec failed (not rooted?): ${e.message}")
            null
        } finally {
            runCatching { proc?.destroy() }
        }
    }
}
