package com.guarddroid.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Secure ADB/Shell-only provisioning receiver (gated by `android.permission.DUMP`
 * in AndroidManifest.xml so third-party apps can never invoke it).
 *
 * Allows `scripts/setup_guarddroid_usb.bat` to configure GuardDroid cleanly across
 * Android 7 through Android 16 on both debug and release builds without requiring
 * `run-as` or manual typing on the phone.
 */
class SetupProvisionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PROVISION) return
        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)

        val code = intent.getStringExtra(EXTRA_CODE)?.trim().orEmpty()
        if (code.length >= CommandRouter.MIN_CODE_LEN && !code.any { it.isWhitespace() }) {
            prefs.secretCode = code
        }

        val contacts = intent.getStringExtra(EXTRA_CONTACTS)?.trim().orEmpty()
        if (contacts.isNotEmpty()) {
            prefs.trustedContacts = contacts.replace(';', '\n')
        }

        if (intent.hasExtra(EXTRA_PIN)) {
            val pin = intent.getStringExtra(EXTRA_PIN)?.trim().orEmpty()
            if (pin.length >= 4 && !pin.any { it.isWhitespace() }) {
                prefs.pinEnabled = true
                prefs.pin = pin
            } else if (pin.isEmpty()) {
                prefs.pinEnabled = false
            }
        }

        if (intent.hasExtra(EXTRA_ANTI_AIRPLANE)) {
            prefs.antiAirplaneMode = intent.getBooleanExtra(EXTRA_ANTI_AIRPLANE, true)
        }
        if (intent.hasExtra(EXTRA_BG_GUARD)) {
            prefs.backgroundGuardEnabled = intent.getBooleanExtra(EXTRA_BG_GUARD, true)
        }
        if (intent.hasExtra(EXTRA_STEALTH_WIPE)) {
            prefs.stealthWipeSms = intent.getBooleanExtra(EXTRA_STEALTH_WIPE, true)
        }

        prefs.useShizuku = true
        prefs.attemptRootData = true
        prefs.autoEnableLocation = true
        prefs.autoEnableData = true
        prefs.autoEnableWifi = true
        prefs.lastProvisionAt = System.currentTimeMillis()

        SimMonitor.ensureBaseline(appCtx, prefs)
        Locator.fastLastKnown(appCtx)?.let { LocationCache.save(appCtx, it) }
        WatchdogService.sync(appCtx)

        EventLog.append(appCtx, "PROVISION", "Konfigurasi otomatis diterapkan via USB Setup")
        val summary = "PROVISION_OK|code=${prefs.secretCode}|contacts=${prefs.trustedList().size}|pin=${prefs.pinEnabled}|anti_airplane=${prefs.antiAirplaneMode}"
        Log.i(TAG, summary)
        runCatching {
            resultCode = Activity.RESULT_OK
            resultData = summary
        }
    }

    companion object {
        private const val TAG = "SetupProvision"
        const val ACTION_PROVISION = "com.guarddroid.app.ACTION_PROVISION"
        const val EXTRA_CODE = "code"
        const val EXTRA_CONTACTS = "contacts"
        const val EXTRA_PIN = "pin"
        const val EXTRA_ANTI_AIRPLANE = "anti_airplane"
        const val EXTRA_BG_GUARD = "bg_guard"
        const val EXTRA_STEALTH_WIPE = "stealth_wipe"
    }
}
