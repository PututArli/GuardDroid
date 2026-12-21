package com.guarddroid.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit

/**
 * Runs privileged shell commands with the best backend available, in order:
 *   1. Shizuku direct process (`Shizuku.newProcess` -> <50ms, zero UserService startup,
 *      immune to MIUI/ColorOS/OneUI UserService binding failures)
 *   2. Shizuku warm UserService fallback (`.daemon(true)`)
 *   3. Root (`su` via stdin + `-c` fallback for Magisk, KernelSU, APatch)
 *   4. Permanent `WRITE_SECURE_SETTINGS` fallback for Location / Battery Saver
 */
object PrivilegedShell {

    private const val TAG = "PrivilegedShell"
    private const val BG_TIMEOUT_SEC = 7L
    private const val SHIZUKU_BIND_TIMEOUT_MS = 5_000L
    private const val INTERACTIVE_ROOT_TIMEOUT_SEC = 20L
    private const val FULL_PATH = "/system/bin:/system/xbin:/vendor/bin:/product/bin:/sbin"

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

    private val CORE_EXEC_CANDIDATES = arrayOf(
        "su",
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/debug_ramdisk/su",
    )

    private val shizukuNewProcessMethod: Method? by lazy {
        runCatching {
            Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            ).apply { isAccessible = true }
        }.onFailure {
            Log.w(TAG, "Shizuku.newProcess reflection unavailable: ${it.message}")
        }.getOrNull()
    }

    sealed class Result {
        data class Ok(val out: String, val via: String) : Result()
        object Unavailable : Result()
    }

    data class RootDiagnostic(
        val granted: Boolean,
        val suBinary: String,
        val detail: String,
    )

    @Volatile
    var lastDiagnostic: String = "Belum ada eksekusi"
        private set

    @Suppress("UNUSED_PARAMETER")
    suspend fun run(context: Context, prefs: Prefs, cmd: String): Result {
        val errors = mutableListOf<String>()

        if (prefs.useShizuku) {
            if (isShizukuReady()) {
                val shizukuUid = getShizukuUid()
                // 1. Primary: direct Shizuku.newProcess (<50ms, works on all OEMs)
                val direct = runViaShizukuNewProcess(cmd, BG_TIMEOUT_SEC)
                if (direct.granted) {
                    lastDiagnostic = "OK via shizuku-proc (uid=$shizukuUid): ${direct.detail.take(120)}"
                    return Result.Ok(direct.detail, if (shizukuUid == 0) "shizuku-root" else "shizuku")
                }
                errors += "shizuku-proc: ${direct.detail}"

                // 2. Fallback: warm Shizuku UserService
                val svcRes = runViaShizukuUserService(cmd)
                if (svcRes.granted) {
                    lastDiagnostic = "OK via shizuku-svc (uid=$shizukuUid): ${svcRes.detail.take(120)}"
                    return Result.Ok(svcRes.detail, if (shizukuUid == 0) "shizuku-root" else "shizuku")
                }
                errors += "shizuku-svc: ${svcRes.detail}"
            } else {
                errors += if (isShizukuBinderAlive()) "Shizuku belum diberi izin" else "Shizuku tidak berjalan"
            }
        }

        if (prefs.attemptRootData) {
            val rootRes = execRootDetailed(cmd, BG_TIMEOUT_SEC)
            if (rootRes.granted) {
                prefs.rootVerified = true
                lastDiagnostic = "OK via root (${rootRes.suBinary}): ${rootRes.detail.take(120)}"
                return Result.Ok(rootRes.detail, "root")
            }
            errors += "root(${rootRes.suBinary}): ${rootRes.detail}"
        }

        lastDiagnostic = errors.joinToString(" | ").ifBlank { "Tidak ada backend aktif" }
        Log.w(TAG, "PrivilegedShell unavailable: $lastDiagnostic")
        return Result.Unavailable
    }

    // ---- Reliable & fast Android 7-16 shell commands -------------------------
    // Uses `;` (not `||`) between `cmd` and `settings`/`svc` because Android's `cmd`
    // tool can exit 0 on OEM ROMs even when it prints a warning or ignores a flag.

    private const val CMD_AIRPLANE_OFF =
        "cmd connectivity airplane-mode disable 2>/dev/null; " +
            "settings put global airplane_mode_on 0 2>/dev/null; " +
            "( [ \"\$(id -u)\" = \"0\" ] && am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false 2>/dev/null || true )"

    private const val CMD_POWER_WAKE =
        "cmd power set-mode 0 2>/dev/null; " +
            "settings put global low_power 0 2>/dev/null"

    private const val CMD_LOCATION_ON =
        "cmd location set-location-enabled true --user 0 2>/dev/null; " +
            "cmd location set-location-enabled true 2>/dev/null; " +
            "settings put secure location_mode 3 2>/dev/null"

    private const val CMD_LOCATION_OFF =
        "cmd location set-location-enabled false --user 0 2>/dev/null; " +
            "cmd location set-location-enabled false 2>/dev/null; " +
            "settings put secure location_mode 0 2>/dev/null"

    private const val CMD_DATA_ON =
        "cmd phone data enable 2>/dev/null; " +
            "svc data enable 2>/dev/null; " +
            "settings put global mobile_data 1 2>/dev/null"

    private const val CMD_DATA_OFF =
        "cmd phone data disable 2>/dev/null; " +
            "svc data disable 2>/dev/null; " +
            "settings put global mobile_data 0 2>/dev/null"

    private const val CMD_WIFI_ON =
        "cmd wifi set-wifi-enabled enabled 2>/dev/null; " +
            "svc wifi enable 2>/dev/null; " +
            "settings put global wifi_on 1 2>/dev/null"

    private const val CMD_WIFI_OFF =
        "cmd wifi set-wifi-enabled disabled 2>/dev/null; " +
            "svc wifi disable 2>/dev/null; " +
            "settings put global wifi_on 0 2>/dev/null"

    fun hasWriteSecureSettings(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun isAirplaneModeOn(context: Context): Boolean = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
    }.getOrDefault(false)

    /**
     * Permanent fallback that survives Wi-Fi OFF, Shizuku stopping, AND reboot
     * once `WRITE_SECURE_SETTINGS` has been granted once via Shizuku, ADB, or Root.
     */
    @Suppress("DEPRECATION")
    fun tryDirectSecureSettingsLocationOn(context: Context): Boolean {
        if (!hasWriteSecureSettings(context)) return false
        return runCatching {
            val cr = context.contentResolver
            runCatching { Settings.Global.putInt(cr, "low_power", 0) }
            runCatching { Settings.Global.putInt(cr, "wifi_scan_always_enabled", 1) }
            runCatching { Settings.Global.putInt(cr, "ble_scan_always_enabled", 1) }
            runCatching {
                Settings.Secure.putInt(
                    cr,
                    Settings.Secure.LOCATION_MODE,
                    Settings.Secure.LOCATION_MODE_HIGH_ACCURACY,
                )
            }
            val enabled = Locator.isLocationEnabled(context)
            if (enabled) {
                lastDiagnostic = "OK via secure_settings (GPS=ON)"
            }
            enabled
        }.getOrDefault(false)
    }

    suspend fun enableMobileData(context: Context, prefs: Prefs) =
        run(context, prefs, "$CMD_DATA_ON; true")

    suspend fun disableMobileData(context: Context, prefs: Prefs) =
        run(context, prefs, "$CMD_DATA_OFF; true")

    suspend fun enableWifi(context: Context, prefs: Prefs) =
        run(context, prefs, "$CMD_WIFI_ON; true")

    suspend fun disableWifi(context: Context, prefs: Prefs) =
        run(context, prefs, "$CMD_WIFI_OFF; true")

    suspend fun prepareRadiosBatch(context: Context, prefs: Prefs): Result {
        val steps = buildList {
            if (prefs.autoEnableData || prefs.autoEnableLocation || prefs.autoEnableWifi) {
                add(CMD_AIRPLANE_OFF)
                add(CMD_POWER_WAKE)
            }
            if (prefs.autoEnableLocation) add(CMD_LOCATION_ON)
            if (prefs.autoEnableData) add(CMD_DATA_ON)
            if (prefs.autoEnableWifi) add(CMD_WIFI_ON)
            add("true")
        }
        if (steps.size <= 1) return Result.Unavailable
        val shellRes = run(context, prefs, steps.joinToString("; "))
        if (shellRes is Result.Ok) {
            // Double-check with direct secure settings if GPS still didn't flip ON
            if (prefs.autoEnableLocation && !Locator.isLocationEnabled(context)) {
                tryDirectSecureSettingsLocationOn(context)
            }
            return shellRes
        }
        if (prefs.autoEnableLocation && tryDirectSecureSettingsLocationOn(context)) {
            return Result.Ok("location_mode=3", "secure_settings")
        }
        return Result.Unavailable
    }

    suspend fun wakeAllRadiosAndGrant(context: Context, prefs: Prefs): Result {
        val pkg = context.packageName
        val steps = listOf(
            CMD_AIRPLANE_OFF,
            CMD_POWER_WAKE,
            CMD_LOCATION_ON,
            CMD_DATA_ON,
            CMD_WIFI_ON,
            "pm grant $pkg ${Manifest.permission.WRITE_SECURE_SETTINGS} 2>/dev/null",
            "pm grant $pkg ${Manifest.permission.ACCESS_FINE_LOCATION} 2>/dev/null",
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "pm grant $pkg ${Manifest.permission.ACCESS_BACKGROUND_LOCATION} 2>/dev/null"
            } else {
                "true"
            },
            "true",
        )
        val shellRes = run(context, prefs, steps.joinToString("; "))
        if (shellRes is Result.Ok) {
            if (!Locator.isLocationEnabled(context)) {
                tryDirectSecureSettingsLocationOn(context)
            }
            return shellRes
        }
        if (tryDirectSecureSettingsLocationOn(context)) {
            return Result.Ok("location_mode=3", "secure_settings")
        }
        return Result.Unavailable
    }

    suspend fun disableAirplaneMode(context: Context, prefs: Prefs) =
        run(context, prefs, "$CMD_AIRPLANE_OFF; true")

    suspend fun enableHighAccuracyLocation(context: Context, prefs: Prefs): Result {
        val shellRes = run(context, prefs, "$CMD_POWER_WAKE; $CMD_LOCATION_ON; true")
        if (shellRes is Result.Ok) {
            if (!Locator.isLocationEnabled(context)) {
                tryDirectSecureSettingsLocationOn(context)
            }
            return shellRes
        }
        if (tryDirectSecureSettingsLocationOn(context)) {
            return Result.Ok("location_mode=3", "secure_settings")
        }
        return Result.Unavailable
    }

    suspend fun disableLocation(context: Context, prefs: Prefs) =
        run(context, prefs, "$CMD_LOCATION_OFF; true")

    suspend fun testRootAccessDetailed(prefs: Prefs): RootDiagnostic {
        val diag = execRootDetailed("id", INTERACTIVE_ROOT_TIMEOUT_SEC)
        val isUid0 = diag.granted && diag.detail.contains("uid=0")
        prefs.rootVerified = isUid0
        return if (isUid0) {
            lastDiagnostic = "Root OK (${diag.suBinary}): ${diag.detail}"
            RootDiagnostic(true, diag.suBinary, diag.detail)
        } else {
            val reason = if (diag.detail.isBlank()) "Izin ditolak atau biner su tidak ditemukan" else diag.detail
            lastDiagnostic = "Root gagal (${diag.suBinary}): $reason"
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
            Manifest.permission.WRITE_SECURE_SETTINGS,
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

    fun isShizukuBinderAlive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun isShizukuReady(): Boolean = try {
        Shizuku.pingBinder() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun getShizukuUid(): Int = runCatching {
        if (Shizuku.pingBinder()) Shizuku.getUid() else -1
    }.getOrDefault(-1)

    fun isRootBinaryPresent(): Boolean =
        ROOT_CANDIDATES.drop(1).any { runCatching { File(it).exists() }.getOrDefault(false) }

    // ---- Shizuku Engine 1: Direct Shizuku.newProcess (<50ms, zero UserService) ----

    private suspend fun runViaShizukuNewProcess(cmd: String, timeoutSec: Long): RootDiagnostic =
        withContext(Dispatchers.IO) {
            val method = shizukuNewProcessMethod
                ?: return@withContext RootDiagnostic(false, "shizuku-proc", "Metode newProcess tidak tersedia")
            var proc: ShizukuRemoteProcess? = null
            try {
                val wrapped = "export PATH=$FULL_PATH:\$PATH; $cmd"
                proc = method.invoke(null, arrayOf("sh", "-c", wrapped), null, null) as? ShizukuRemoteProcess
                    ?: return@withContext RootDiagnostic(false, "shizuku-proc", "newProcess mengembalikan null")

                val p = proc
                val outBuf = StringBuilder()
                val errBuf = StringBuilder()
                val outReader = Thread {
                    runCatching { p.inputStream.bufferedReader().use { outBuf.append(it.readText().trim()) } }
                }
                val errReader = Thread {
                    runCatching { p.errorStream.bufferedReader().use { errBuf.append(it.readText().trim()) } }
                }
                outReader.start()
                errReader.start()

                val finished = p.waitForTimeout(timeoutSec, TimeUnit.SECONDS)
                if (!finished) {
                    runCatching { p.destroy() }
                    return@withContext RootDiagnostic(false, "shizuku-proc", "Timeout ${timeoutSec}d")
                }
                outReader.join(1_000L)
                errReader.join(1_000L)

                val code = p.exitValue()
                val combined = listOf(outBuf.toString(), errBuf.toString())
                    .filter { it.isNotBlank() }
                    .joinToString("\n")
                if (code == 0) {
                    RootDiagnostic(true, "shizuku-proc", combined)
                } else {
                    RootDiagnostic(false, "shizuku-proc", combined.ifBlank { "Exit code $code" })
                }
            } catch (e: Throwable) {
                val cause = e.cause ?: e
                Log.w(TAG, "Shizuku.newProcess failed: ${cause.message}")
                RootDiagnostic(false, "shizuku-proc", cause.message ?: cause.javaClass.simpleName)
            } finally {
                runCatching { proc?.destroy() }
            }
        }

    // ---- Shizuku Engine 2: Warm UserService fallback ------------------------

    private val userServiceArgs: Shizuku.UserServiceArgs
        get() = Shizuku.UserServiceArgs(
            ComponentName(
                BuildConfig.APPLICATION_ID,
                ShizukuShellService::class.java.name
            )
        ).daemon(true)
            .processNameSuffix("shell")
            .debuggable(BuildConfig.DEBUG)
            .version(5)

    private suspend fun runViaShizukuUserService(cmd: String): RootDiagnostic {
        if (!isShizukuReady()) return RootDiagnostic(false, "shizuku-svc", "Shizuku belum siap")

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
            val svc = withTimeoutOrNull(SHIZUKU_BIND_TIMEOUT_MS) { bound.await() }
                ?: return RootDiagnostic(false, "shizuku-svc", "Bind UserService timeout (${SHIZUKU_BIND_TIMEOUT_MS}ms)")
            val raw = withContext(Dispatchers.IO) {
                withTimeoutOrNull(BG_TIMEOUT_SEC * 1000L) { svc.exec(cmd) }
            } ?: return RootDiagnostic(false, "shizuku-svc", "Exec timeout (${BG_TIMEOUT_SEC}d)")
            val parsed = parseExitPayload(raw)
            if (parsed != null) {
                RootDiagnostic(true, "shizuku-svc", parsed)
            } else {
                RootDiagnostic(false, "shizuku-svc", raw.take(160))
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Shizuku UserService failed: ${e.message}")
            RootDiagnostic(false, "shizuku-svc", e.message ?: "UserService error")
        } finally {
            runCatching {
                withContext(Dispatchers.Main) {
                    Shizuku.unbindUserService(args, conn, false)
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

    // ---- Root (Magisk / KernelSU / APatch via stdin + `-c` fallback) --------

    private suspend fun execRootDetailed(cmd: String, timeoutSec: Long): RootDiagnostic =
        withContext(Dispatchers.IO) {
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
                if (!lastErr.contains("No such file", ignoreCase = true) &&
                    !lastErr.contains("error=2", ignoreCase = true)
                ) {
                    return@withContext res
                }
            }
            RootDiagnostic(false, lastBin, lastErr)
        }

    private suspend fun runSingleSuBinary(
        suBin: String,
        cmd: String,
        timeoutSec: Long,
    ): RootDiagnostic {
        val stdinRes = execProcess(
            cmdArgs = listOf(suBin),
            stdinScript = "export PATH=$FULL_PATH:\$PATH\n$cmd\nexit $?\n",
            suBin = suBin,
            timeoutSec = timeoutSec,
        )
        if (stdinRes.granted) return stdinRes

        val err = stdinRes.detail
        val isEnoent = err.contains("No such file", ignoreCase = true) || err.contains("error=2", ignoreCase = true)
        val isDenied = err.contains("denied", ignoreCase = true) || err.contains("ditolak", ignoreCase = true)
        val isTimeout = err.contains("Timeout", ignoreCase = true)
        if (!isEnoent && !isDenied && !isTimeout) {
            val wrapped = "export PATH=$FULL_PATH:\$PATH; $cmd"
            val dashCRes = execProcess(
                cmdArgs = listOf(suBin, "-c", wrapped),
                stdinScript = null,
                suBin = suBin,
                timeoutSec = timeoutSec,
            )
            if (dashCRes.granted) return dashCRes
        }
        return stdinRes
    }

    private suspend fun execProcess(
        cmdArgs: List<String>,
        stdinScript: String?,
        suBin: String,
        timeoutSec: Long,
    ): RootDiagnostic = coroutineScope {
        var proc: Process? = null
        try {
            val p = ProcessBuilder(cmdArgs).redirectErrorStream(true).start()
            proc = p

            val readerDeferred = async(Dispatchers.IO) {
                runCatching { p.inputStream.bufferedReader().readText().trim() }.getOrDefault("")
            }

            if (stdinScript != null) {
                runCatching {
                    p.outputStream.bufferedWriter().use { w ->
                        w.write(stdinScript)
                        w.flush()
                    }
                }
            } else {
                runCatching { p.outputStream.close() }
            }

            val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                p.destroyForcibly()
                return@coroutineScope RootDiagnostic(
                    false,
                    suBin,
                    "Timeout ${timeoutSec}d (cek izin di Magisk / KernelSU / APatch)",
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
