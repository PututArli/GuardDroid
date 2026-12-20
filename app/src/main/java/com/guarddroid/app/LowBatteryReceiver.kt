package com.guarddroid.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * On ACTION_BATTERY_LOW, sends one location report to the first trusted number
 * so the phone can be located before shutting down. Debounced to once per 30 min.
 */
class LowBatteryReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BATTERY_LOW) return
        val prefs = Prefs(context)
        if (!prefs.lowBatteryAlert) return

        val to = prefs.ownerNumber
        if (to.isEmpty()) return

        val now = System.currentTimeMillis()
        if (now - prefs.lastAlertAt < DEBOUNCE_MS) return
        prefs.lastAlertAt = now

        Log.i(TAG, "Battery low -> auto-locate")
        EventLog.append(context, "LOW_BAT", "Auto-locate triggered (${Reporter.batteryInfo(context)})")
        LocateService.start(
            context,
            replyTo = to,
            command = Command.LOCATE,
            prefix = "Battery low (${Reporter.batteryInfo(context)}). Last location:",
        )
    }

    companion object {
        private const val TAG = "LowBatteryReceiver"
        private const val DEBOUNCE_MS = 30 * 60 * 1000L
    }
}
