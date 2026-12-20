package com.guarddroid.app

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserHandle
import android.util.Log

/**
 * Device-admin receiver:
 *  1. Blocks uninstall until deactivated from Settings.
 *  2. Enables remote screen locking (`<code> LOCK`).
 *  3. Detects 3 consecutive failed screen-unlock attempts and automatically
 *     sends a silent location + Google Maps directions SMS to the emergency contact.
 */
class AdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        Log.i(TAG, "Device admin enabled: uninstall protection active")
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Log.w(TAG, "Device admin disabled: uninstall protection removed")
    }

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "Menonaktifkan ini akan melepas proteksi anti-hapus dan kunci jarak jauh GuardDroid."

    override fun onPasswordSucceeded(context: Context, intent: Intent, user: UserHandle) {
        Prefs(context).failedUnlockCount = 0
    }

    override fun onPasswordFailed(context: Context, intent: Intent, user: UserHandle) {
        val prefs = Prefs(context)
        if (!prefs.intruderAlert) return
        val count = prefs.failedUnlockCount + 1
        prefs.failedUnlockCount = count
        if (count < INTRUDER_THRESHOLD) return

        val now = System.currentTimeMillis()
        if (now - prefs.lastIntruderAlertAt < DEBOUNCE_MS) return
        prefs.lastIntruderAlertAt = now
        prefs.failedUnlockCount = 0

        val to = prefs.ownerNumber
        EventLog.append(context, "INTRUDER", "${INTRUDER_THRESHOLD}x salah kunci layar; mengirim lokasi otomatis")
        if (to.isNotBlank()) {
            LocateService.start(
                context,
                replyTo = to,
                command = Command.LOCATE,
                prefix = "PERINGATAN: ${INTRUDER_THRESHOLD}x percobaan salah buka kunci layar!",
            )
        }
    }

    companion object {
        private const val TAG = "AdminReceiver"
        private const val INTRUDER_THRESHOLD = 3
        private const val DEBOUNCE_MS = 10 * 60 * 1000L

        fun component(context: Context): ComponentName =
            ComponentName(context, AdminReceiver::class.java)

        fun dpm(context: Context): DevicePolicyManager =
            context.getSystemService(DevicePolicyManager::class.java)

        fun isActive(context: Context): Boolean =
            dpm(context).isAdminActive(component(context))

        fun lockNow(context: Context): Boolean = runCatching {
            if (!isActive(context)) return false
            dpm(context).lockNow()
            true
        }.getOrElse {
            Log.w(TAG, "lockNow failed: ${it.message}")
            false
        }
    }
}
