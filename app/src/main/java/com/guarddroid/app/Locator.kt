package com.guarddroid.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.app.ActivityCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Single entry point for acquiring a location fix. */
object Locator {

    /** Instant-accept accuracy threshold (indoor Wi-Fi/GPS fixes hit this in <1s). */
    private const val TARGET_ACCURACY_M = 35f

    /** After this elapsed time, accept any fix <= 100m immediately instead of stalling. */
    private const val RELAX_AFTER_MS = 3_000L
    private const val RELAXED_ACCURACY_M = 100f

    /** Hard cap for active streaming acquisition (fast response even indoors). */
    private const val MAX_WAIT_MS = 7_000L

    private const val ONESHOT_TIMEOUT_MS = 3_000L
    private const val LAST_KNOWN_TIMEOUT_MS = 1_500L

    fun hasPermission(context: Context): Boolean =
        ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
        ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** True only when background location is granted (required for Android 14+ location FGS). */
    fun hasBackgroundLocation(context: Context): Boolean {
        if (!hasPermission(context)) return false
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isLocationEnabled(context: Context): Boolean {
        val lm = context.getSystemService(LocationManager::class.java) ?: return false
        return runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(false)
    }

    /**
     * Acquire the most accurate live fix we reasonably can before replying.
     *
     * Runs BOTH FusedLocationProviderClient and Android's native LocationManager
     * (GPS + Network) in parallel so a fresh fix is acquired quickly even right
     * after Root/Shizuku turns Location from OFF to ON. When [requireFreshAfterMs]
     * is set, stale cached fixes older than that timestamp are ignored during active
     * acquisition and only used as a last-resort fallback.
     */
    @SuppressLint("MissingPermission")
    suspend fun current(context: Context, requireFreshAfterMs: Long = 0L): Location? {
        if (!hasPermission(context)) return null
        // If system Location is still OFF, don't burn 7s waiting on dead GPS; pull Fused + Platform last-known fast!
        if (!isLocationEnabled(context)) {
            return lastKnownAny(context)
        }
        val client = runCatching {
            LocationServices.getFusedLocationProviderClient(context)
        }.getOrNull()
        val lm = context.getSystemService(LocationManager::class.java)

        val waitWindowMs = if (requireFreshAfterMs > 0L) 8_500L else MAX_WAIT_MS
        val startedAt = System.currentTimeMillis()
        var bestFix: Location? = null

        val exact = withTimeoutOrNull(waitWindowMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                var fusedCb: LocationCallback? = null
                var lmRegistered = false
                lateinit var lmListener: LocationListener

                fun cleanup() {
                    fusedCb?.let {
                        fusedCb = null
                        runCatching { client?.removeLocationUpdates(it) }
                    }
                    if (lmRegistered) {
                        lmRegistered = false
                        runCatching { lm?.removeUpdates(lmListener) }
                    }
                }

                fun consider(loc: Location) {
                    if (requireFreshAfterMs > 0L && loc.time > 0L && loc.time < requireFreshAfterMs) {
                        return
                    }
                    if (bestFix == null || loc.accuracy < bestFix!!.accuracy) {
                        bestFix = loc
                    }
                    val b = bestFix
                    val elapsed = System.currentTimeMillis() - startedAt
                    val threshold = if (elapsed >= RELAX_AFTER_MS) RELAXED_ACCURACY_M else TARGET_ACCURACY_M
                    if (b != null && b.accuracy <= threshold && cont.isActive) {
                        cleanup()
                        cont.resume(b)
                    }
                }

                if (client != null) {
                    val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
                        .setMinUpdateIntervalMillis(500L)
                        .setMaxUpdateDelayMillis(0L)
                        .build()

                    val cb = object : LocationCallback() {
                        override fun onLocationResult(result: LocationResult) {
                            for (loc in result.locations) {
                                consider(loc)
                            }
                        }
                    }
                    fusedCb = cb
                    runCatching {
                        client.requestLocationUpdates(request, cb, Looper.getMainLooper())
                    }
                }

                // Parallel native LocationManager listener (GPS + Network) so freshly
                // enabled GPS via Root produces a live fix even if Play Services lags.
                lmListener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        consider(location)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }
                if (lm != null) {
                    val providers = listOf(
                        LocationManager.GPS_PROVIDER,
                        LocationManager.NETWORK_PROVIDER,
                    )
                    for (p in providers) {
                        runCatching {
                            if (lm.isProviderEnabled(p)) {
                                lm.requestLocationUpdates(p, 1_000L, 0f, lmListener, Looper.getMainLooper())
                                lmRegistered = true
                            }
                        }
                    }
                }

                if (fusedCb == null && !lmRegistered && cont.isActive) {
                    cleanup()
                    cont.resume(null)
                    return@suspendCancellableCoroutine
                }

                cont.invokeOnCancellation { cleanup() }
            }
        }
        if (exact != null) return exact
        if (bestFix != null) return bestFix

        if (client != null) {
            val oneShot = withTimeoutOrNull(ONESHOT_TIMEOUT_MS) {
                suspendCancellableCoroutine<Location?> { cont ->
                    val cts = CancellationTokenSource()
                    client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
                        .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                        .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                    cont.invokeOnCancellation { cts.cancel() }
                }
            }
            if (oneShot != null) return oneShot

            val fusedLast = withTimeoutOrNull(LAST_KNOWN_TIMEOUT_MS) {
                suspendCancellableCoroutine<Location?> { cont ->
                    client.lastLocation
                        .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                        .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                }
            }
            if (fusedLast != null) return fusedLast
        }

        // Final fallback: direct Android LocationManager last-known across all providers.
        return platformLastKnown(context)
    }

    /**
     * Queries BOTH Google Fused `lastLocation` and Android `LocationManager` across
     * all providers (including passive) and returns the newest available fix.
     */
    @SuppressLint("MissingPermission")
    suspend fun lastKnownAny(context: Context): Location? {
        if (!hasPermission(context)) return null
        val fusedLast = runCatching {
            val client = LocationServices.getFusedLocationProviderClient(context)
            withTimeoutOrNull(LAST_KNOWN_TIMEOUT_MS) {
                suspendCancellableCoroutine<Location?> { cont ->
                    client.lastLocation
                        .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                        .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                }
            }
        }.getOrNull()
        val platform = platformLastKnown(context)
        return when {
            fusedLast == null -> platform
            platform == null -> fusedLast
            fusedLast.time >= platform.time -> fusedLast
            else -> platform
        }
    }

    /** Fast, non-suspending last-known location lookup (safe for ACTION_SHUTDOWN). */
    fun fastLastKnown(context: Context): Location? {
        if (!hasPermission(context)) return null
        return platformLastKnown(context)
    }

    @SuppressLint("MissingPermission")
    private fun platformLastKnown(context: Context): Location? {
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val providers = runCatching { lm.allProviders }.getOrNull().orEmpty()
        var best: Location? = null
        for (p in providers) {
            val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
            if (best == null || loc.time > best.time ||
                (loc.time == best.time && loc.accuracy < best.accuracy)
            ) {
                best = loc
            }
        }
        return best
    }
}
