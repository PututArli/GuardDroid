package com.guarddroid.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.provider.Telephony
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lightweight persistent foreground service (`START_STICKY`) that keeps GuardDroid
 * alive and responsive even when the user closes/swipes away the UI or locks the screen.
 *
 * Dynamically registers broadcasts that Android 8-16 blocks from static manifest
 * receivers:
 *  - `ACTION_AIRPLANE_MODE_CHANGED` (Anti-Airplane Mode via Root/Shizuku + offline queue drain)
 *  - `SIM_STATE_CHANGED` (instant live SIM-swap detection without waiting for reboot)
 *  - `SMS_RECEIVED_ACTION` (redundant instant SMS listener alongside manifest SmsReceiver)
 */
class WatchdogService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var dynamicReceiverRegistered = false
    private var passiveLocationRegistered = false
    private var airplaneObserverRegistered = false
    @Volatile private var lastAntiAirplaneAt = 0L

    private val airplaneContentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            val airplaneOn = PrivilegedShell.isAirplaneModeOn(this@WatchdogService)
            handleAirplaneModeToggle(airplaneOn)
        }
    }

    private val passiveLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            LocationCache.save(this@WatchdogService, location)
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val dynamicReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Telephony.Sms.Intents.SMS_RECEIVED_ACTION -> {
                    SmsCommandDispatcher.handleSmsIntent(context, intent, goAsync())
                }

                Intent.ACTION_AIRPLANE_MODE_CHANGED -> {
                    val airplaneOn = intent.getBooleanExtra(
                        "state",
                        PrivilegedShell.isAirplaneModeOn(context),
                    )
                    handleAirplaneModeToggle(airplaneOn)
                }

                "android.intent.action.SIM_STATE_CHANGED" -> {
                    handleLiveSimCheck()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        promoteForeground()
        registerDynamicReceivers()
        registerAirplaneObserver()
        registerPassiveLocationCache()
        scope.launch {
            Locator.lastKnownAny(this@WatchdogService)?.let {
                LocationCache.save(this@WatchdogService, it)
            }
        }
        Log.i(TAG, "WatchdogService active")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isRunning = true
        promoteForeground()
        // Drain any pending offline SMS that might have accumulated before service started
        scope.launch {
            if (PendingSmsQueue.count(this@WatchdogService) > 0) {
                delay(2_000L)
                ConnectivityRecoveryReceiver.drainPendingAlerts(
                    this@WatchdogService,
                    "Laporan tertunda GuardDroid:",
                )
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        if (dynamicReceiverRegistered) {
            runCatching { unregisterReceiver(dynamicReceiver) }
            dynamicReceiverRegistered = false
        }
        if (airplaneObserverRegistered) {
            runCatching { contentResolver.unregisterContentObserver(airplaneContentObserver) }
            airplaneObserverRegistered = false
        }
        if (passiveLocationRegistered) {
            runCatching {
                getSystemService(LocationManager::class.java)?.removeUpdates(passiveLocationListener)
            }
            passiveLocationRegistered = false
        }
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Zero-battery passive location listener: quietly caches fixes obtained by ANY
     * other app on the phone so LocationCache always has a recent fallback coordinate
     * even if a thief turns GPS OFF before an SMS arrives.
     */
    @SuppressLint("MissingPermission")
    private fun registerPassiveLocationCache() {
        if (passiveLocationRegistered || !Locator.hasPermission(this)) return
        val lm = getSystemService(LocationManager::class.java) ?: return
        runCatching {
            if (lm.allProviders.contains(LocationManager.PASSIVE_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.PASSIVE_PROVIDER,
                    60_000L,
                    25f,
                    passiveLocationListener,
                    Looper.getMainLooper(),
                )
                passiveLocationRegistered = true
            }
        }
    }

    private fun promoteForeground() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun registerDynamicReceivers() {
        if (dynamicReceiverRegistered) return
        val filter = IntentFilter().apply {
            priority = IntentFilter.SYSTEM_HIGH_PRIORITY - 1
            addAction(Telephony.Sms.Intents.SMS_RECEIVED_ACTION)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction("android.intent.action.SIM_STATE_CHANGED")
        }
        ContextCompat.registerReceiver(
            this,
            dynamicReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
        dynamicReceiverRegistered = true
    }

    private fun registerAirplaneObserver() {
        if (airplaneObserverRegistered) return
        runCatching {
            val uri = Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON)
            contentResolver.registerContentObserver(uri, false, airplaneContentObserver)
            airplaneObserverRegistered = true
        }
    }

    private fun handleAirplaneModeToggle(airplaneOn: Boolean) {
        val prefs = Prefs(this)
        if (airplaneOn) {
            if (!prefs.antiAirplaneMode) return
            val now = System.currentTimeMillis()
            if (now - lastAntiAirplaneAt < 2_500L) return
            lastAntiAirplaneAt = now

            // Execute IMMEDIATELY (0ms delay!) to beat Wi-Fi/Wireless-Debugging teardown
            scope.launch {
                var res = PrivilegedShell.disableAirplaneMode(this@WatchdogService, prefs)
                delay(500L)
                // Verify real OS state; if still ON, retry once immediately
                if (PrivilegedShell.isAirplaneModeOn(this@WatchdogService)) {
                    res = PrivilegedShell.disableAirplaneMode(this@WatchdogService, prefs)
                    delay(500L)
                }

                val stillOn = PrivilegedShell.isAirplaneModeOn(this@WatchdogService)
                if (!stillOn) {
                    val via = (res as? PrivilegedShell.Result.Ok)?.via ?: "sistem"
                    Log.w(TAG, "Anti-Airplane Mode reversed airplane mode via $via")
                    EventLog.append(
                        this@WatchdogService,
                        "AIRPLANE",
                        "Mode Pesawat otomatis dimatikan kembali ($via)",
                    )
                    // Wait for cellular radio to re-register before sending alert SMS
                    delay(5_000L)
                    if (prefs.autoEnableLocation || prefs.autoEnableData || prefs.autoEnableWifi) {
                        PrivilegedShell.prepareRadiosBatch(this@WatchdogService, prefs)
                    }
                    val to = prefs.ownerNumber
                    if (to.isNotBlank()) {
                        LocateService.start(
                            this@WatchdogService,
                            replyTo = to,
                            command = Command.LOCATE,
                            prefix = "PERINGATAN: Mode Pesawat sempat diaktifkan dan otomatis dimatikan kembali.",
                        )
                    }
                } else {
                    Log.w(TAG, "Anti-Airplane Mode failed; still ON. Diag=${PrivilegedShell.lastDiagnostic}")
                    EventLog.append(
                        this@WatchdogService,
                        "AIRPLANE",
                        "Mode Pesawat gagal dimatikan (${PrivilegedShell.lastDiagnostic.take(90)})",
                    )
                }
            }
        } else {
            // Airplane Mode turned OFF: wait briefly for modem to register, then flush pending queue!
            scope.launch {
                delay(5_000L)
                ConnectivityRecoveryReceiver.drainPendingAlerts(
                    this@WatchdogService,
                    "HP baru keluar dari Mode Pesawat. Lokasi terbaru:",
                )
            }
        }
    }

    private fun handleLiveSimCheck() {
        val prefs = Prefs(this)
        if (!prefs.simChangeAlert) return
        val summary = SimMonitor.inspect(this)
        val current = summary.fingerprint
        if (current.isBlank()) return
        val stored = prefs.simIccid
        if (stored.isBlank()) {
            prefs.simIccid = current
            return
        }
        if (stored == current) return

        val now = System.currentTimeMillis()
        if (now - prefs.lastSimAlertAt < 5 * 60 * 1000L) {
            prefs.simIccid = current
            return
        }
        prefs.simIccid = current
        prefs.lastSimAlertAt = now
        EventLog.append(this, "SIM_SWAP", "Kartu SIM berganti ke ${summary.readable}")
        val to = prefs.ownerNumber
        if (to.isNotBlank()) {
            LocateService.start(
                this,
                replyTo = to,
                command = Command.LOCATE,
                prefix = "PERINGATAN: Kartu SIM diganti.\nSIM baru: ${summary.readable}",
            )
        }
    }

    private fun buildNotification(): Notification {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Mode siaga GuardDroid",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                setShowBadge(false)
                description = "Menjaga GuardDroid tetap merespons perintah SMS saat aplikasi ditutup."
            }
            mgr.createNotificationChannel(ch)
        }
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("GuardDroid aktif")
            .setContentText("Siaga menerima perintah pelacakan SMS")
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(openApp)
            .build()
    }

    companion object {
        private const val TAG = "WatchdogService"
        private const val CHANNEL_ID = "guarddroid_watchdog"
        private const val NOTIF_ID = 41

        @Volatile
        var isRunning: Boolean = false
            private set

        fun sync(context: Context) {
            val appCtx = context.applicationContext
            val prefs = Prefs(appCtx)
            val shouldRun = prefs.backgroundGuardEnabled &&
                prefs.secretCode.trim().length >= CommandRouter.MIN_CODE_LEN

            val intent = Intent(appCtx, WatchdogService::class.java)
            if (shouldRun) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        appCtx.startForegroundService(intent)
                    } else {
                        appCtx.startService(intent)
                    }
                }.onFailure {
                    Log.w(TAG, "Unable to start WatchdogService right now: ${it.message}")
                }
            } else {
                runCatching { appCtx.stopService(intent) }
            }
        }
    }
}
