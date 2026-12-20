package com.guarddroid.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

/**
 * Computes a stable SIM fingerprint for SIM-swap detection.
 * Keeps subscriptionId internal to the fingerprint while exposing a clean
 * human-readable carrier name for the user interface.
 */
object SimMonitor {

    data class SimSummary(
        val fingerprint: String,
        val readable: String,
    )

    @SuppressLint("MissingPermission", "HardwareIds")
    fun inspect(context: Context): SimSummary {
        val hasPerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED

        if (hasPerm) {
            val sm = context.getSystemService(SubscriptionManager::class.java)
            val subs = runCatching { sm?.activeSubscriptionInfoList }.getOrNull()
            if (!subs.isNullOrEmpty()) {
                val sorted = subs.sortedBy { it.simSlotIndex }
                val fpParts = ArrayList<String>(sorted.size)
                val labelParts = ArrayList<String>(sorted.size)

                for (info in sorted) {
                    val mccMnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        "${info.mccString.orEmpty()}${info.mncString.orEmpty()}"
                    } else {
                        @Suppress("DEPRECATION")
                        "${info.mcc}${info.mnc}"
                    }
                    val carrier = info.carrierName?.toString()?.trim().orEmpty()
                        .ifBlank { info.displayName?.toString()?.trim().orEmpty() }
                    val slot = info.simSlotIndex + 1
                    val subId = info.subscriptionId
                    val iccidTail = runCatching {
                        val raw = info.iccId?.trim().orEmpty()
                        if (raw.length >= 6) raw.takeLast(6) else ""
                    }.getOrDefault("")

                    val fp = buildString {
                        append("sub").append(subId)
                        append(":slot").append(slot)
                        if (mccMnc.isNotBlank()) append(':').append(mccMnc)
                        if (carrier.isNotBlank()) append(':').append(carrier)
                        if (iccidTail.isNotBlank()) append(':').append(iccidTail)
                    }
                    fpParts.add(fp)

                    val carrierLabel = carrier.ifBlank { "Operator SIM $slot" }
                    if (sorted.size > 1) {
                        labelParts.add("SIM $slot: $carrierLabel")
                    } else {
                        labelParts.add(carrierLabel)
                    }
                }

                if (fpParts.isNotEmpty()) {
                    return SimSummary(
                        fingerprint = fpParts.joinToString("|"),
                        readable = labelParts.joinToString(" • "),
                    )
                }
            }
        }

        val tm = context.getSystemService(TelephonyManager::class.java)
        val op = runCatching { tm?.simOperator }.getOrNull().orEmpty()
        val name = runCatching { tm?.simOperatorName }.getOrNull().orEmpty()
        val fp = listOf(op, name).filter { it.isNotBlank() }.joinToString(":")
        val readable = when {
            name.isNotBlank() -> name
            op.isNotBlank() -> "SIM ($op)"
            else -> "Kartu SIM tidak terdeteksi"
        }
        return SimSummary(fingerprint = fp, readable = readable)
    }

    fun currentFingerprint(context: Context): String = inspect(context).fingerprint

    fun ensureBaseline(context: Context, prefs: Prefs): Boolean {
        val fp = currentFingerprint(context)
        if (fp.isBlank()) return false
        val existing = prefs.simIccid
        val shouldUpgradeLegacy = existing.isNotBlank() && !existing.startsWith("sub") && fp.startsWith("sub")
        if (existing.isBlank() || shouldUpgradeLegacy) {
            prefs.simIccid = fp
            return true
        }
        return false
    }

    fun resetBaseline(context: Context, prefs: Prefs): String {
        val summary = inspect(context)
        if (summary.fingerprint.isNotBlank()) {
            prefs.simIccid = summary.fingerprint
        }
        return summary.readable
    }
}
