package com.guarddroid.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Handles real-world offline and power-off edge cases:
 *  1. ACTION_SHUTDOWN: immediately saves the last-known location and attempts
 *     a fast best-effort alert (and queues a follow-up for next boot if offline).
 *  2. ACTION_AIRPLANE_MODE_CHANGED (turned OFF): drains any alerts that were
 *     queued while the device had no signal / was in Airplane Mode.
 */
class ConnectivityRecoveryReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_SHUTDOWN,
            "android.intent.action.QUICKBOOT_POWEROFF",
            "com.htc.intent.action.QUICKBOOT_POWEROFF" -> handleShutdown(context)

            Intent.ACTION_AIRPLANE_MODE_CHANGED -> {
                val airplaneOn = intent.getBooleanExtra("state", false)
                if (!airplaneOn) {
                    drainPendingAlerts(context, "HP baru keluar dari Mode Pesawat. Lokasi terbaru:")
                }
            }
        }
    }

    private fun handleShutdown(context: Context) {
        val prefs = Prefs(context)
        val lastLoc = Locator.fastLastKnown(context)
        if (lastLoc != null) {
            LocationCache.save(context, lastLoc)
        }
        EventLog.append(context, "SHUTDOWN", "Perangkat dimatikan; lokasi terakhir dicatat")

        if (!prefs.shutdownAlert) return
        val to = prefs.ownerNumber
        if (to.isBlank()) return

        val msg = buildString {
            append("PERINGATAN: HP akan dimatikan.\n")
            if (lastLoc != null) {
                append("https://maps.google.com/?q=${lastLoc.latitude},${lastLoc.longitude}\n")
                append("Akurasi +/-${lastLoc.accuracy.toInt()}m | Baterai ${Reporter.batteryInfo(context)}")
            } else {
                append(LocationCache.formatFallback(context) ?: "Lokasi GPS belum tercatat.")
                append("\nBaterai ${Reporter.batteryInfo(context)}")
            }
        }
        val dispatched = Reporter.sendFastBestEffortSms(context, to, msg)
        if (!dispatched) {
            // Queue so the moment the phone powers back on, GuardDroid sends fresh location.
            PendingSmsQueue.enqueue(
                context,
                replyTo = to,
                command = Command.LOCATE,
                prefix = "HP dinyalakan kembali setelah sebelumnya dimatikan:",
            )
        }
        Log.i(TAG, "Shutdown handler completed (fastSms=$dispatched)")
    }

    companion object {
        private const val TAG = "RecoveryReceiver"

        fun drainPendingAlerts(context: Context, defaultPrefix: String) {
            val pending = PendingSmsQueue.popAll(context)
            if (pending.isEmpty()) return
            Log.i(TAG, "Draining ${pending.size} pending offline alert(s)")
            for (item in pending) {
                val cmd = runCatching { Command.valueOf(item.command) }.getOrDefault(Command.LOCATE)
                val prefix = item.prefix.ifBlank { defaultPrefix }
                LocateService.start(
                    context,
                    replyTo = item.replyTo,
                    command = cmd,
                    prefix = prefix,
                )
            }
        }
    }
}
