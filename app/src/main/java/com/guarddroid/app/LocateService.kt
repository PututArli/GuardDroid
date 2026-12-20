package com.guarddroid.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground service kicked off on SMS commands, SIM swaps, or low-battery events.
 *
 * Handles concurrent commands safely without prematurely stopping active RING or
 * TRACK jobs, uses Android 14+ safe foreground service types, and holds a bounded
 * partial WakeLock so Doze mode does not interrupt GPS acquisition or SMS retries.
 */
class LocateService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val activeTasks = AtomicInteger(0)
    private var latestStartId = -1
    private var trackJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        promoteForeground()

        val prefs = Prefs(this)
        val sender = intent?.getStringExtra(EXTRA_REPLY_TO).orEmpty()
        val command = runCatching {
            Command.valueOf(intent?.getStringExtra(EXTRA_COMMAND) ?: Command.LOCATE.name)
        }.getOrDefault(Command.LOCATE)
        val prefix = intent?.getStringExtra(EXTRA_PREFIX).orEmpty()
        val triggerBody = intent?.getStringExtra(EXTRA_BODY).orEmpty()

        activeTasks.incrementAndGet()
        scope.launch {
            val wakeLock = acquireWakeLock()
            try {
                handle(command, sender, prefix, triggerBody, prefs)
            } catch (_: CancellationException) {
                // Normal cancellation (e.g., STOP received).
            } catch (e: Exception) {
                Log.e(TAG, "handle failed", e)
                EventLog.append(this@LocateService, "ERROR", "$command failed: ${e.message}")
            } finally {
                if (prefs.stealthWipeSms) {
                    stealthWipe(sender, triggerBody, prefs)
                }
                releaseWakeLock(wakeLock)
                activeTasks.decrementAndGet()
                maybeStop()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isTracking = false
        trackJob?.cancel()
        AlarmPlayer.stop()
        FlashlightController.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun promoteForeground() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val type = if (Locator.hasPermission(this)) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notif, type)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun maybeStop() {
        if (activeTasks.get() <= 0 && trackJob?.isActive != true) {
            isTracking = false
            if (latestStartId >= 0) {
                stopSelf(latestStartId)
            } else {
                stopSelf()
            }
        }
    }

    private fun acquireWakeLock(): PowerManager.WakeLock? = runCatching {
        val pm = getSystemService(PowerManager::class.java)
        pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:LocateWakeLock")?.apply {
            setReferenceCounted(false)
            acquire(3 * 60 * 1000L)
        }
    }.getOrNull()

    private fun releaseWakeLock(wl: PowerManager.WakeLock?) {
        runCatching { if (wl?.isHeld == true) wl.release() }
    }

    private suspend fun stealthWipe(sender: String, body: String, prefs: Prefs) {
        if (body.isBlank()) return
        delay(1500)
        val r = PrivilegedShell.deleteSms(this, prefs, sender, body)
        Log.i(TAG, "Stealth wipe of trigger SMS: ${if (r is PrivilegedShell.Result.Ok) "done" else "unavailable"}")
    }

    private suspend fun handle(
        command: Command,
        sender: String,
        prefix: String,
        triggerBody: String,
        prefs: Prefs,
    ) {
        when (command) {
            Command.HELP -> {
                Reporter.sendSms(this, sender, Reporter.helpText())
                EventLog.append(this, "HELP", "Sent command list")
            }

            Command.STATUS -> {
                Reporter.sendSms(this, sender, Reporter.statusReport(this, prefs))
                EventLog.append(this, "STATUS", "Sent device status report")
            }

            Command.DATA_ON -> {
                val r = PrivilegedShell.enableMobileData(this, prefs)
                Reporter.sendSms(this, sender, resultLine("Mobile data ON", r))
                EventLog.append(this, "DATA_ON", resultSummary(r))
            }

            Command.DATA_OFF -> {
                val r = PrivilegedShell.disableMobileData(this, prefs)
                Reporter.sendSms(this, sender, resultLine("Mobile data OFF", r))
                EventLog.append(this, "DATA_OFF", resultSummary(r))
            }

            Command.WIFI_ON -> {
                val r = PrivilegedShell.enableWifi(this, prefs)
                Reporter.sendSms(this, sender, resultLine("Wi-Fi ON", r))
                EventLog.append(this, "WIFI_ON", resultSummary(r))
            }

            Command.WIFI_OFF -> {
                val r = PrivilegedShell.disableWifi(this, prefs)
                Reporter.sendSms(this, sender, resultLine("Wi-Fi OFF", r))
                EventLog.append(this, "WIFI_OFF", resultSummary(r))
            }

            Command.LOC_ON -> {
                val r = PrivilegedShell.enableHighAccuracyLocation(this, prefs)
                Reporter.sendSms(this, sender, resultLine("Location ON", r))
                EventLog.append(this, "LOC_ON", resultSummary(r))
            }

            Command.RING -> {
                if (prefs.ringEnabled) {
                    val ringJob = scope.launch { AlarmPlayer.ring(this@LocateService, 30) }
                    Reporter.sendSms(this, sender, "Alarm berbunyi 30 detik. Kirim STOP untuk mematikan.")
                    EventLog.append(this, "RING", "Alarm dibunyikan (30d)")
                    ringJob.join()
                } else {
                    Reporter.sendSms(this, sender, "Fitur alarm (RING) sedang dimatikan di pengaturan GuardDroid.")
                    EventLog.append(this, "RING", "Diabaikan (nonaktif di pengaturan)")
                }
            }

            Command.FLASH -> {
                val flashJob = scope.launch { FlashlightController.blinkSos(this@LocateService, 20) }
                Reporter.sendSms(this, sender, "Senter SOS berkedip 20 detik. Kirim STOP untuk mematikan.")
                EventLog.append(this, "FLASH", "Senter SOS diaktifkan (20d)")
                flashJob.join()
            }

            Command.MSG -> {
                val customMsg = CommandRouter.extractMessage(triggerBody, prefs.secretCode, prefs.pin)
                val owner = prefs.ownerNumber.ifBlank { sender }
                LostMessageActivity.show(this, customMsg, owner)
                Reporter.sendSms(this, sender, "Pesan darurat ditampilkan di layar HP.")
                EventLog.append(this, "MSG", "Pesan layar darurat ditampilkan")
            }

            Command.STOP -> {
                val stoppedAlarm = AlarmPlayer.stop()
                val stoppedTrack = stopTrackingLoop()
                val stoppedFlash = FlashlightController.stop()
                val stoppedParts = buildList {
                    if (stoppedAlarm) add("alarm")
                    if (stoppedTrack) add("pelacakan berkala")
                    if (stoppedFlash) add("senter SOS")
                }
                val msg = if (stoppedParts.isNotEmpty()) {
                    "Dihentikan: ${stoppedParts.joinToString(", ")}."
                } else {
                    "Tidak ada alarm, senter, atau pelacakan yang sedang aktif."
                }
                Reporter.sendSms(this, sender, msg)
                EventLog.append(this, "STOP", msg)
            }

            Command.TRACK_STOP -> {
                val stopped = stopTrackingLoop()
                val msg = if (stopped) "Pelacakan berkala dihentikan." else "Pelacakan berkala sedang tidak aktif."
                Reporter.sendSms(this, sender, msg)
                EventLog.append(this, "TRACK_STOP", msg)
            }

            Command.TRACK -> {
                startTrackingLoop(sender, prefs)
            }

            Command.LOCK -> {
                val locked = AdminReceiver.lockNow(this)
                val msg = if (locked) {
                    "Layar HP berhasil dikunci."
                } else {
                    "Gagal mengunci: aktifkan Device Admin di GuardDroid terlebih dahulu."
                }
                Reporter.sendSms(this, sender, msg)
                EventLog.append(this, "LOCK", msg)
            }

            Command.LOCATE, Command.NONE -> {
                prepareRadios(prefs)
                val loc = Locator.current(this)
                val report = Reporter.locationReport(this, loc, prefix)
                val smsRes = Reporter.sendSmsDetailed(this, sender, report)
                if (!smsRes.sent) {
                    PendingSmsQueue.enqueue(
                        this,
                        replyTo = sender,
                        command = Command.LOCATE,
                        prefix = prefix.ifBlank { "Laporan tertunda (sinyal baru kembali):" },
                    )
                    EventLog.append(this, "QUEUED", "Menunggu sinyal (${smsRes.errorDetail}); akan dikirim otomatis saat online")
                } else {
                    val acc = loc?.let { "+/-${it.accuracy.toInt()}m" } ?: "fallback cache/cell"
                    EventLog.append(
                        this,
                        if (prefix.isNotBlank()) "ALERT" else "LOCATE",
                        "Lokasi terkirim ($acc)",
                    )
                }
            }
        }
    }

    private suspend fun prepareRadios(prefs: Prefs) {
        if (prefs.autoEnableData || prefs.autoEnableLocation) {
            PrivilegedShell.disableAirplaneMode(this, prefs)
        }
        if (prefs.autoEnableLocation) PrivilegedShell.enableHighAccuracyLocation(this, prefs)
        if (prefs.autoEnableData) PrivilegedShell.enableMobileData(this, prefs)
        if (prefs.autoEnableWifi) PrivilegedShell.enableWifi(this, prefs)
    }

    private suspend fun startTrackingLoop(sender: String, prefs: Prefs) {
        trackJob?.cancel()
        val count = prefs.trackCount
        val intervalSec = prefs.trackIntervalSec
        isTracking = true

        Reporter.sendSms(
            this,
            sender,
            "Pelacakan berkala dimulai: $count laporan setiap ${intervalSec} detik. Kirim TRACK STOP untuk berhenti.",
        )
        EventLog.append(this, "TRACK", "Dimulai ($count laporan, tiap ${intervalSec}d)")

        trackJob = scope.launch {
            try {
                for (step in 1..count) {
                    val wl = acquireWakeLock()
                    try {
                        prepareRadios(prefs)
                        val loc = Locator.current(this@LocateService)
                        val header = "Track [$step/$count]"
                        Reporter.sendSms(
                            this@LocateService,
                            sender,
                            Reporter.locationReport(this@LocateService, loc, header),
                        )
                    } finally {
                        releaseWakeLock(wl)
                    }
                    if (step < count) {
                        delay(intervalSec * 1000L)
                    }
                }
                EventLog.append(this@LocateService, "TRACK", "Completed $count updates")
            } catch (_: CancellationException) {
                // Stopped by owner.
            } finally {
                isTracking = false
                maybeStop()
            }
        }
    }

    private fun stopTrackingLoop(): Boolean {
        val wasRunning = trackJob?.isActive == true
        trackJob?.cancel()
        trackJob = null
        isTracking = false
        return wasRunning
    }

    private fun resultLine(action: String, r: PrivilegedShell.Result): String = when (r) {
        is PrivilegedShell.Result.Ok -> "$action berhasil (via ${r.via})."
        PrivilegedShell.Result.Unavailable ->
            "$action GAGAL: Shizuku/root belum aktif. Jalankan Shizuku agar kontrol jarak jauh bisa bekerja."
    }

    private fun resultSummary(r: PrivilegedShell.Result): String = when (r) {
        is PrivilegedShell.Result.Ok -> "OK via ${r.via}"
        PrivilegedShell.Result.Unavailable -> "Unavailable (no Shizuku/root)"
    }

    private fun buildNotification(): Notification {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL, "GuardDroid background service", NotificationManager.IMPORTANCE_LOW)
            )
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Processing protection request")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val EXTRA_REPLY_TO = "reply_to"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_PREFIX = "prefix"
        const val EXTRA_BODY = "body"
        private const val TAG = "LocateService"
        private const val CHANNEL = "locator"
        private const val NOTIF_ID = 42

        @Volatile
        var isTracking: Boolean = false
            private set

        fun start(
            context: Context,
            replyTo: String,
            command: Command,
            prefix: String = "",
            triggerBody: String = "",
        ) {
            val i = Intent(context, LocateService::class.java).apply {
                putExtra(EXTRA_REPLY_TO, replyTo)
                putExtra(EXTRA_COMMAND, command.name)
                putExtra(EXTRA_PREFIX, prefix)
                putExtra(EXTRA_BODY, triggerBody)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(i)
                } else {
                    context.startService(i)
                }
            }.onFailure { e ->
                Log.e(TAG, "Failed to start LocateService: ${e.message}")
                EventLog.append(context, "ERROR", "Service gagal mulai: ${e.message}")
            }
        }
    }
}
