package com.guarddroid.app

import android.content.Context

/** Wrapper around SharedPreferences for the owner's GuardDroid settings. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("guarddroid_prefs", Context.MODE_PRIVATE)

    init {
        if (!sp.contains("trusted_contacts") && sp.contains("allowed_sender")) {
            val old = sp.getString("allowed_sender", "").orEmpty()
            sp.edit().putString("trusted_contacts", old).remove("allowed_sender").apply()
        }
    }

    var secretCode: String
        get() = sp.getString("secret_code", "") ?: ""
        set(v) = sp.edit().putString("secret_code", v).apply()

    // ---- Who may send commands (dual model: trusted contacts + PIN) --------

    var trustedContacts: String
        get() = sp.getString("trusted_contacts", "") ?: ""
        set(v) = sp.edit().putString("trusted_contacts", v).apply()

    fun trustedList(): List<String> =
        trustedContacts.split(',', '\n', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    val ownerNumber: String
        get() = trustedList().firstOrNull().orEmpty()

    var pinEnabled: Boolean
        get() = sp.getBoolean("pin_enabled", false)
        set(v) = sp.edit().putBoolean("pin_enabled", v).apply()

    var pin: String
        get() = sp.getString("pin", "") ?: ""
        set(v) = sp.edit().putString("pin", v).apply()

    // ---- Privilege backends -------------------------------------------------

    var useShizuku: Boolean
        get() = sp.getBoolean("use_shizuku", true)
        set(v) = sp.edit().putBoolean("use_shizuku", v).apply()

    var attemptRootData: Boolean
        get() = sp.getBoolean("attempt_root_data", true)
        set(v) = sp.edit().putBoolean("attempt_root_data", v).apply()

    // ---- Auto-enable on trigger --------------------------------------------

    var autoEnableData: Boolean
        get() = sp.getBoolean("auto_enable_data", true)
        set(v) = sp.edit().putBoolean("auto_enable_data", v).apply()

    var autoEnableLocation: Boolean
        get() = sp.getBoolean("auto_enable_location", true)
        set(v) = sp.edit().putBoolean("auto_enable_location", v).apply()

    /** Turn Wi-Fi ON via Shizuku/root before locating (boosts indoor accuracy). */
    var autoEnableWifi: Boolean
        get() = sp.getBoolean("auto_enable_wifi", true)
        set(v) = sp.edit().putBoolean("auto_enable_wifi", v).apply()

    /** Delete the trigger SMS via Shizuku/root after handling. */
    var stealthWipeSms: Boolean
        get() = sp.getBoolean("stealth_wipe_sms", true)
        set(v) = sp.edit().putBoolean("stealth_wipe_sms", v).apply()

    // ---- Feature toggles ----------------------------------------------------

    var ringEnabled: Boolean
        get() = sp.getBoolean("ring_enabled", true)
        set(v) = sp.edit().putBoolean("ring_enabled", v).apply()

    var simChangeAlert: Boolean
        get() = sp.getBoolean("sim_change_alert", true)
        set(v) = sp.edit().putBoolean("sim_change_alert", v).apply()

    var simIccid: String
        get() = sp.getString("sim_iccid", "") ?: ""
        set(v) = sp.edit().putString("sim_iccid", v).apply()

    var lowBatteryAlert: Boolean
        get() = sp.getBoolean("low_battery_alert", true)
        set(v) = sp.edit().putBoolean("low_battery_alert", v).apply()

    /** Save last location & send/queue alert right as the phone is powered off. */
    var shutdownAlert: Boolean
        get() = sp.getBoolean("shutdown_alert", true)
        set(v) = sp.edit().putBoolean("shutdown_alert", v).apply()

    /** Auto-send a location report whenever the phone boots up again. */
    var bootLocationAlert: Boolean
        get() = sp.getBoolean("boot_location_alert", false)
        set(v) = sp.edit().putBoolean("boot_location_alert", v).apply()

    var lastBootAlertAt: Long
        get() = sp.getLong("last_boot_alert_at", 0L)
        set(v) = sp.edit().putLong("last_boot_alert_at", v).apply()

    /** Auto-locate after 3 consecutive failed screen-unlock attempts (requires Device Admin). */
    var intruderAlert: Boolean
        get() = sp.getBoolean("intruder_alert", true)
        set(v) = sp.edit().putBoolean("intruder_alert", v).apply()

    var failedUnlockCount: Int
        get() = sp.getInt("failed_unlock_count", 0)
        set(v) = sp.edit().putInt("failed_unlock_count", v).apply()

    var lastIntruderAlertAt: Long
        get() = sp.getLong("last_intruder_alert_at", 0L)
        set(v) = sp.edit().putLong("last_intruder_alert_at", v).apply()

    /** True once the owner has pre-authorized root (`su -c id` returned uid=0). */
    var rootVerified: Boolean
        get() = sp.getBoolean("root_verified", false)
        set(v) = sp.edit().putBoolean("root_verified", v).apply()

    /** Keep WatchdogService running in background so SMS, SIM-swap & Airplane-Mode work with app closed. */
    var backgroundGuardEnabled: Boolean
        get() = sp.getBoolean("background_guard_enabled", true)
        set(v) = sp.edit().putBoolean("background_guard_enabled", v).apply()

    /** Automatically flip Airplane Mode back OFF via Root/Shizuku when someone enables it. */
    var antiAirplaneMode: Boolean
        get() = sp.getBoolean("anti_airplane_mode", false)
        set(v) = sp.edit().putBoolean("anti_airplane_mode", v).apply()

    /** Periodic tracking interval in seconds (default 120s = 2 minutes). */
    var trackIntervalSec: Int
        get() = sp.getInt("track_interval_sec", 120).coerceIn(30, 900)
        set(v) = sp.edit().putInt("track_interval_sec", v.coerceIn(30, 900)).apply()

    /** Number of updates per TRACK session (default 10 updates). */
    var trackCount: Int
        get() = sp.getInt("track_count", 10).coerceIn(2, 30)
        set(v) = sp.edit().putInt("track_count", v.coerceIn(2, 30)).apply()

    var lastAlertAt: Long
        get() = sp.getLong("last_alert_at", 0L)
        set(v) = sp.edit().putLong("last_alert_at", v).apply()

    var lastSimAlertAt: Long
        get() = sp.getLong("last_sim_alert_at", 0L)
        set(v) = sp.edit().putLong("last_sim_alert_at", v).apply()

    /** Timestamp updated whenever USB SetupProvisionReceiver applies settings externally. */
    var lastProvisionAt: Long
        get() = sp.getLong("last_provision_at", 0L)
        set(v) = sp.edit().putLong("last_provision_at", v).apply()
}
