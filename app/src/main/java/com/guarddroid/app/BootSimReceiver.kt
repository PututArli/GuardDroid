package com.guarddroid.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Fires on boot and SIM state changes:
 *  1. Detects SIM swaps and alerts the primary emergency contact with location.
 *  2. Drains any SMS alerts queued while the phone was offline / powered off.
 *  3. Optionally sends an automatic "phone powered back on" location report.
 */
class BootSimReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Prefs(context)
        val isBoot = intent.action == Intent.ACTION_BOOT_COMPLETED

        // 1. Restart persistent background guard and replay queued offline alerts on boot.
        if (isBoot) {
            WatchdogService.sync(context)
            ConnectivityRecoveryReceiver.drainPendingAlerts(
                context,
                "HP baru dinyalakan kembali. Laporan tertunda:",
            )
        }

        // 2. SIM-swap detection.
        var simSwapFired = false
        if (prefs.simChangeAlert) {
            val summary = SimMonitor.inspect(context)
            val current = summary.fingerprint
            if (current.isNotBlank()) {
                val stored = prefs.simIccid
                if (stored.isBlank()) {
                    prefs.simIccid = current
                    EventLog.append(context, "SIM_INIT", "Kartu SIM utama direkam: ${summary.readable}")
                } else if (stored != current) {
                    val now = System.currentTimeMillis()
                    if (now - prefs.lastSimAlertAt >= DEBOUNCE_MS) {
                        Log.w(TAG, "SIM fingerprint changed")
                        prefs.simIccid = current
                        prefs.lastSimAlertAt = now
                        simSwapFired = true
                        EventLog.append(context, "SIM_SWAP", "Kartu SIM berganti ke ${summary.readable}")

                        val to = prefs.ownerNumber
                        if (to.isNotEmpty()) {
                            LocateService.start(
                                context,
                                replyTo = to,
                                command = Command.LOCATE,
                                prefix = "PERINGATAN: Kartu SIM diganti.\nSIM baru: ${summary.readable}",
                            )
                        }
                    } else {
                        prefs.simIccid = current
                    }
                }
            }
        }

        // 3. Optional automatic boot-up location report (if SIM-swap alert did not already fire).
        if (isBoot && !simSwapFired && prefs.bootLocationAlert) {
            val to = prefs.ownerNumber
            val now = System.currentTimeMillis()
            if (to.isNotEmpty() && now - prefs.lastBootAlertAt >= DEBOUNCE_MS) {
                prefs.lastBootAlertAt = now
                EventLog.append(context, "BOOT", "HP dinyalakan kembali; mengirim lokasi otomatis")
                LocateService.start(
                    context,
                    replyTo = to,
                    command = Command.LOCATE,
                    prefix = "Info GuardDroid: HP baru saja dinyalakan kembali.",
                )
            }
        }
    }

    companion object {
        private const val TAG = "BootSimReceiver"
        private const val DEBOUNCE_MS = 5 * 60 * 1000L
    }
}
