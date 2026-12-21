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
 * Uses `FOREGROUND_SERVICE_TYPE_LOCATION` ONLY when background location is actually
 * granted (preventing Android 14-16 SecurityException crashes), falling back safely
 * to `FOREGROUND_SERVICE_TYPE_SHORT_SERVICE`. Also exposes [executeDirect] for
 * goAsync() and WorkManager fallback execution if an OEM blocks FGS startup.
 */
class LocateService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private val activeTasks = AtomicInteger(0)
    @Volatile private var latestStartId = -1
    private var trackJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(stateLock) {
            activeTasks.incrementAndGet()
            latestStartId = startId
        }
        promoteForeground()

        val prefs = Prefs(this)
        val sender = intent?.getStringExtra(EXTRA_REPLY_TO).orEmpty()
        val command = runCatching {
            Command.valueOf(intent?.getStringExtra(EXTRA_COMMAND) ?: Command.LOCATE.name)
        }.getOrDefault(Command.LOCATE)
        val prefix = intent?.getStringExtra(EXTRA_PREFIX).orEmpty()
        val triggerBody = intent?.getStringExtra(EXTRA_BODY).orEmpty()

        scope.launch {
            val wakeLock = acquireWakeLock()
            try {
                handle(command, sender, prefix, triggerBody, prefs)
            } catch (_: CancellationException) {
                // Normal cancellation (e.g., STOP or newer command received).
            } catch (e: Exception) {
                Log.e(TAG, "handle failed", e)
                EventLog.append(this@LocateService, "ERROR", "$command gagal: ${e.message}")
            } finally {
                if (prefs.stealthWipeSms) {
                    stealthWipe(this@LocateService, sender, triggerBody, prefs)
                }
                releaseWakeLock(wakeLock)
                val remaining = synchronized(stateLock) { activeTasks.decrementAndGet() }
                if (remaining <= 0) {
                    maybeStop()
                }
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
            val preferredType = if (Locator.hasBackgroundLocation(this)) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            }
            val started = runCatching {
                ServiceCompat.startForeground(this, NOTIF_ID, notif, preferredType)
                true
            }.getOrDefault(false)

            if (!started) {
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIF_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE,
                    )
                }.onFailure { e ->
                    Log.e(TAG, "Both FGS types rejected: ${e.message}")
                }
            }
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun maybeStop() {
        val idToStop = synchronized(stateLock) {
            if (activeTasks.get() <= 0 && trackJob?.isActive != true) {
                isTracking = false
                latestStartId
            } else {
                -1
            }
        }
        if (idToStop >= 0) {
            stopSelfResult(idToStop)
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

    private suspend fun handle(
        command: Command,
        sender: String,
        prefix: String,
        triggerBody: String,
        prefs: Prefs,
    ) {
        when (command) {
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
                val flashJob = scope.launch {
                    val ok = FlashlightController.blinkSos(this@LocateService, 20)
                    if (!ok) {
                        EventLog.append(this@LocateService, "FLASH", "Senter kamera sedang dipakai aplikasi lain / tidak tersedia")
                    }
                }
                Reporter.sendSms(this, sender, "Senter SOS berkedip 20 detik. Kirim STOP untuk mematikan.")
                EventLog.append(this, "FLASH", "Senter SOS diaktifkan (20d)")
                flashJob.join()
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

            Command.TRACK -> startTrackingLoop(sender, prefs)

            else -> executeDirect(this, command, sender, prefix, triggerBody, prefs)
        }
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
                        val startMs = System.currentTimeMillis()
                        val gpsWasOff = !Locator.isLocationEnabled(this@LocateService)
                        val wakeRes = prepareRadios(this@LocateService, prefs)
                        val wokeFromOff = gpsWasOff && wakeRes is PrivilegedShell.Result.Ok
                        if (wokeFromOff) {
                            waitForLocationOnline(this@LocateService)
                        }
                        val loc = Locator.current(
                            this@LocateService,
                            requireFreshAfterMs = if (wokeFromOff) startMs - 5_000L else 0L,
                        )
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
                EventLog.append(this@LocateService, "TRACK", "Selesai $count laporan")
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

    private fun buildNotification(): Notification {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL, "Proses perintah GuardDroid", NotificationManager.IMPORTANCE_LOW)
            )
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Memproses permintaan pelacakan")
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

        /**
         * Starts [LocateService]. Returns true if Android accepted the service start,
         * or false if background FGS startup was rejected (caller should run [executeDirect]).
         */
        fun start(
            context: Context,
            replyTo: String,
            command: Command,
            prefix: String = "",
            triggerBody: String = "",
        ): Boolean {
            val i = Intent(context, LocateService::class.java).apply {
                putExtra(EXTRA_REPLY_TO, replyTo)
                putExtra(EXTRA_COMMAND, command.name)
                putExtra(EXTRA_PREFIX, prefix)
                putExtra(EXTRA_BODY, triggerBody)
            }
            return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(i)
                } else {
                    context.startService(i)
                }
                true
            }.onFailure { e ->
                Log.w(TAG, "startForegroundService rejected: ${e.message}")
            }.getOrDefault(false)
        }

        /**
         * Executes a command directly without needing a Foreground Service (used by
         * goAsync() fallback when OEM blocks background FGS, and by PendingSmsWorker).
         * Returns true if the outbound SMS reply succeeded.
         */
        suspend fun executeDirect(
            context: Context,
            command: Command,
            sender: String,
            prefix: String,
            triggerBody: String,
            prefs: Prefs,
        ): Boolean {
            val ok = when (command) {
                Command.HELP -> {
                    val sent = Reporter.sendSms(context, sender, Reporter.helpText())
                    EventLog.append(context, "HELP", "Daftar perintah dikirim")
                    sent
                }

                Command.STATUS -> {
                    val sent = Reporter.sendSms(context, sender, Reporter.statusReport(context, prefs))
                    EventLog.append(context, "STATUS", "Laporan status perangkat dikirim")
                    sent
                }

                Command.DATA_ON -> {
                    val r = PrivilegedShell.enableMobileData(context, prefs)
                    val sent = Reporter.sendSms(context, sender, resultLine("Data seluler ON", r))
                    EventLog.append(context, "DATA_ON", resultSummary(r))
                    sent
                }

                Command.DATA_OFF -> {
                    val r = PrivilegedShell.disableMobileData(context, prefs)
                    val sent = Reporter.sendSms(context, sender, resultLine("Data seluler OFF", r))
                    EventLog.append(context, "DATA_OFF", resultSummary(r))
                    sent
                }

                Command.WIFI_ON -> {
                    val r = PrivilegedShell.enableWifi(context, prefs)
                    val sent = Reporter.sendSms(context, sender, resultLine("Wi-Fi ON", r))
                    EventLog.append(context, "WIFI_ON", resultSummary(r))
                    sent
                }

                Command.WIFI_OFF -> {
                    val r = PrivilegedShell.disableWifi(context, prefs)
                    val sent = Reporter.sendSms(context, sender, resultLine("Wi-Fi OFF", r))
                    EventLog.append(context, "WIFI_OFF", resultSummary(r))
                    sent
                }

                Command.LOC_ON -> {
                    val r = PrivilegedShell.enableHighAccuracyLocation(context, prefs)
                    if (r is PrivilegedShell.Result.Ok) waitForLocationOnline(context)
                    val gpsNow = if (Locator.isLocationEnabled(context)) "ON" else "OFF"
                    val sent = Reporter.sendSms(context, sender, "${resultLine("GPS ON", r)} Status GPS: $gpsNow.")
                    EventLog.append(context, "LOC_ON", "${resultSummary(r)} (GPS=$gpsNow)")
                    sent
                }

                Command.LOC_OFF -> {
                    val r = PrivilegedShell.disableLocation(context, prefs)
                    val sent = Reporter.sendSms(context, sender, resultLine("GPS OFF", r))
                    EventLog.append(context, "LOC_OFF", resultSummary(r))
                    sent
                }

                Command.AIRPLANE_OFF -> {
                    val r = PrivilegedShell.disableAirplaneMode(context, prefs)
                    if (r is PrivilegedShell.Result.Ok) delay(4_000L)
                    val sent = Reporter.sendSms(context, sender, resultLine("Mode Pesawat OFF", r))
                    EventLog.append(context, "AIRPLANE_OFF", resultSummary(r))
                    sent
                }

                Command.WAKE -> {
                    val startMs = System.currentTimeMillis()
                    val r = PrivilegedShell.wakeAllRadiosAndGrant(context, prefs)
                    val wakeHeader = if (r is PrivilegedShell.Result.Ok) {
                        waitForLocationOnline(context)
                        "Kontrol penuh (${r.via}): GPS, Data, Wi-Fi ON & Mode Pesawat OFF."
                    } else {
                        "Kontrol penuh GAGAL: Root/Shizuku belum aktif. Mencoba baca lokasi saat ini:"
                    }
                    val loc = Locator.current(
                        context,
                        requireFreshAfterMs = if (r is PrivilegedShell.Result.Ok) startMs - 5_000L else 0L,
                    )
                    val report = Reporter.locationReport(context, loc, wakeHeader)
                    val smsRes = Reporter.sendSmsDetailed(context, sender, report)
                    if (!smsRes.sent) {
                        PendingSmsQueue.enqueue(context, replyTo = sender, command = Command.WAKE, prefix = wakeHeader)
                    }
                    EventLog.append(context, "WAKE", if (r is PrivilegedShell.Result.Ok) "Semua radio dihidupkan (${r.via})" else "Root/Shizuku tidak aktif")
                    smsRes.sent
                }

                Command.LOCK -> {
                    val locked = AdminReceiver.lockNow(context)
                    val msg = if (locked) {
                        "Layar HP berhasil dikunci."
                    } else {
                        "Gagal mengunci: aktifkan Device Admin di GuardDroid terlebih dahulu."
                    }
                    val sent = Reporter.sendSms(context, sender, msg)
                    EventLog.append(context, "LOCK", msg)
                    sent
                }

                Command.MSG -> {
                    val customMsg = CommandRouter.extractMessage(triggerBody, prefs.secretCode, prefs.pin)
                    val owner = prefs.ownerNumber.ifBlank { sender }
                    LostMessageActivity.show(context, customMsg, owner)
                    val sent = Reporter.sendSms(context, sender, "Pesan darurat ditampilkan di layar HP.")
                    EventLog.append(context, "MSG", "Pesan layar darurat ditampilkan")
                    sent
                }

                Command.RING -> {
                    if (prefs.ringEnabled) {
                        val sent = Reporter.sendSms(context, sender, "Alarm berbunyi 30 detik. Kirim STOP untuk mematikan.")
                        EventLog.append(context, "RING", "Alarm dibunyikan (30d)")
                        AlarmPlayer.ring(context, 30)
                        sent
                    } else {
                        Reporter.sendSms(context, sender, "Fitur alarm (RING) sedang dimatikan di pengaturan GuardDroid.")
                    }
                }

                Command.FLASH -> {
                    val sent = Reporter.sendSms(context, sender, "Senter SOS berkedip 20 detik. Kirim STOP untuk mematikan.")
                    EventLog.append(context, "FLASH", "Senter SOS diaktifkan (20d)")
                    FlashlightController.blinkSos(context, 20)
                    sent
                }

                Command.STOP, Command.TRACK_STOP -> {
                    AlarmPlayer.stop()
                    FlashlightController.stop()
                    Reporter.sendSms(context, sender, "Alarm dan senter dihentikan.")
                }

                Command.LOCATE, Command.TRACK, Command.NONE -> {
                    val startMs = System.currentTimeMillis()
                    val gpsWasOff = !Locator.isLocationEnabled(context)
                    val netOffline = Reporter.networkSummary(context) == "Offline"
                    // Fast path: skip shell invocation when GPS and network are ALREADY online!
                    val wakeRes = if (gpsWasOff || netOffline) {
                        prepareRadios(context, prefs)
                    } else {
                        PrivilegedShell.Result.Unavailable
                    }
                    val wokeFromOff = gpsWasOff && wakeRes is PrivilegedShell.Result.Ok
                    if (wokeFromOff) {
                        waitForLocationOnline(context)
                    }
                    val loc = Locator.current(
                        context,
                        requireFreshAfterMs = if (wokeFromOff) startMs - 5_000L else 0L,
                    )
                    val effectivePrefix = buildString {
                        if (prefix.isNotBlank()) append(prefix)
                        if (wokeFromOff) {
                            if (isNotEmpty()) append('\n')
                            val via = (wakeRes as PrivilegedShell.Result.Ok).via
                            append("GPS, Data & Wi-Fi dihidupkan otomatis via $via.")
                        } else if (gpsWasOff && !Locator.isLocationEnabled(context)) {
                            if (isNotEmpty()) append('\n')
                            append("Catatan: GPS mati & Root/Shizuku belum aktif.")
                        }
                    }
                    val report = Reporter.locationReport(context, loc, effectivePrefix)
                    val smsRes = Reporter.sendSmsDetailed(context, sender, report)
                    if (!smsRes.sent) {
                        PendingSmsQueue.enqueue(
                            context,
                            replyTo = sender,
                            command = Command.LOCATE,
                            prefix = prefix.ifBlank { "Laporan tertunda (sinyal baru kembali):" },
                        )
                        EventLog.append(context, "QUEUED", "Menunggu sinyal (${smsRes.errorDetail}); dikirim otomatis saat online")
                    } else {
                        val acc = loc?.let { "+/-${it.accuracy.toInt()}m" } ?: "fallback cache/cell"
                        EventLog.append(
                            context,
                            if (prefix.isNotBlank()) "ALERT" else "LOCATE",
                            "Lokasi terkirim ($acc)",
                        )
                    }
                    smsRes.sent
                }
            }

            if (prefs.stealthWipeSms && triggerBody.isNotBlank()) {
                stealthWipe(context, sender, triggerBody, prefs)
            }
            return ok
        }

        private suspend fun prepareRadios(context: Context, prefs: Prefs): PrivilegedShell.Result =
            PrivilegedShell.prepareRadiosBatch(context, prefs)

        private suspend fun waitForLocationOnline(context: Context) {
            repeat(10) {
                if (Locator.isLocationEnabled(context)) return
                delay(150L)
            }
        }

        private suspend fun stealthWipe(context: Context, sender: String, body: String, prefs: Prefs) {
            if (body.isBlank()) return
            delay(1500)
            val r = PrivilegedShell.deleteSms(context, prefs, sender, body)
            Log.i(TAG, "Stealth wipe of trigger SMS: ${if (r is PrivilegedShell.Result.Ok) "done" else "unavailable"}")
        }

        private fun resultLine(action: String, r: PrivilegedShell.Result): String = when (r) {
            is PrivilegedShell.Result.Ok -> "$action berhasil (via ${r.via})."
            PrivilegedShell.Result.Unavailable ->
                "$action GAGAL: Shizuku/root belum aktif. Otorisasi root atau jalankan Shizuku di GuardDroid."
        }

        private fun resultSummary(r: PrivilegedShell.Result): String = when (r) {
            is PrivilegedShell.Result.Ok -> "Berhasil via ${r.via}"
            PrivilegedShell.Result.Unavailable -> "Tidak tersedia (butuh Shizuku/root)"
        }
    }
}
