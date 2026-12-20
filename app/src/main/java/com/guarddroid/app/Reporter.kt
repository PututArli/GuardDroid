package com.guarddroid.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.telephony.CellIdentityGsm
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellIdentityWcdma
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

/** Builds and sends outbound SMS replies with Dual-SIM resolution and radio-retry back-off. */
object Reporter {

    private const val TAG = "Reporter"

    private val RETRY_BACKOFF_MS = longArrayOf(3_000L, 8_000L, 20_000L, 45_000L)
    private const val SENT_TIMEOUT_MS = 30_000L

    data class SmsResult(
        val sent: Boolean,
        val errorDetail: String = "",
        val errorCode: Int = 0,
    )

    suspend fun sendSms(context: Context, to: String, text: String): Boolean =
        sendSmsDetailed(context, to, text).sent

    /**
     * Fire-and-forget synchronous SMS dispatch used inside ACTION_SHUTDOWN
     * where the OS gives receivers less than 2 seconds before powering off.
     */
    fun sendFastBestEffortSms(context: Context, to: String, text: String): Boolean {
        if (to.isBlank()) return false
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) return false
        val sm = resolveSmsManager(context) ?: return false
        return runCatching {
            val parts = sm.divideMessage(text)
            sm.sendMultipartTextMessage(to, null, parts, null, null)
            true
        }.getOrDefault(false)
    }

    suspend fun sendSmsDetailed(context: Context, to: String, text: String): SmsResult {
        if (to.isBlank()) return SmsResult(false, "Nomor tujuan kosong")
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "No SEND_SMS permission")
            return SmsResult(false, "Izin SEND_SMS belum diberikan")
        }

        val sm = resolveSmsManager(context)
            ?: return SmsResult(false, "Layanan SMS tidak tersedia di perangkat ini")
        val parts = sm.divideMessage(text)

        var lastError = "Gagal mengirim SMS"
        var lastCode = 0
        val maxAttempts = RETRY_BACKOFF_MS.size + 1
        for (attempt in 0 until maxAttempts) {
            val attemptRes = sendOnce(context, sm, to, parts)
            if (attemptRes.sent) {
                Log.i(TAG, "Reply sent (${parts.size} part(s)) on attempt ${attempt + 1}")
                return attemptRes
            }
            lastError = attemptRes.errorDetail
            lastCode = attemptRes.errorCode
            // Fail fast on persistent Airplane Mode / Radio Off so PendingSmsQueue + WorkManager takes over
            if (lastCode == SmsManager.RESULT_ERROR_RADIO_OFF && attempt >= 1) {
                Log.w(TAG, "Radio still off on retry; deferring immediately to PendingSmsQueue")
                break
            }
            if (attempt < RETRY_BACKOFF_MS.size) {
                Log.w(TAG, "SMS send failed ($lastError); retry in ${RETRY_BACKOFF_MS[attempt]}ms")
                delay(RETRY_BACKOFF_MS[attempt])
            }
        }
        Log.w(TAG, "SMS send gave up after retries: $lastError")
        return SmsResult(false, lastError, lastCode)
    }

    /**
     * Resolves an SmsManager bound to a real active SIM on Dual-SIM devices where
     * default SMS SIM may be unset ("Ask every time").
     */
    @SuppressLint("MissingPermission")
    private fun resolveSmsManager(context: Context): SmsManager? {
        val defaultSubId = runCatching {
            SubscriptionManager.getDefaultSmsSubscriptionId()
        }.getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)

        val chosenSubId = if (defaultSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            defaultSubId
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            == PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                context.getSystemService(SubscriptionManager::class.java)
                    ?.activeSubscriptionInfoList
                    ?.firstOrNull()
                    ?.subscriptionId
            }.getOrNull() ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
        } else {
            SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val base = context.getSystemService(SmsManager::class.java) ?: return null
            if (chosenSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                runCatching { base.createForSubscriptionId(chosenSubId) }.getOrDefault(base)
            } else {
                base
            }
        } else {
            if (chosenSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                @Suppress("DEPRECATION")
                runCatching { SmsManager.getSmsManagerForSubscriptionId(chosenSubId) }
                    .getOrElse { @Suppress("DEPRECATION") SmsManager.getDefault() }
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
        }
    }

    private suspend fun sendOnce(
        context: Context,
        sm: SmsManager,
        to: String,
        parts: ArrayList<String>,
    ): SmsResult {
        val action = "${context.packageName}.SMS_SENT.${System.nanoTime()}"
        val total = parts.size.coerceAtLeast(1)

        return withTimeoutOrNull(SENT_TIMEOUT_MS) {
            suspendCancellableCoroutine<SmsResult> { cont ->
                var received = 0
                var failedCode: Int? = null
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, i: Intent) {
                        received++
                        if (resultCode != Activity.RESULT_OK && failedCode == null) {
                            failedCode = resultCode
                        }
                        if (received >= total && cont.isActive) {
                            runCatching { context.unregisterReceiver(this) }
                            val err = failedCode
                            if (err == null) {
                                cont.resume(SmsResult(true))
                            } else {
                                cont.resume(SmsResult(false, decodeSmsError(err), err))
                            }
                        }
                    }
                }
                ContextCompat.registerReceiver(
                    context, receiver, IntentFilter(action),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )

                val sentIntents = ArrayList<PendingIntent>(parts.size)
                for (idx in parts.indices) {
                    sentIntents.add(
                        PendingIntent.getBroadcast(
                            context, idx,
                            Intent(action).setPackage(context.packageName),
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        )
                    )
                }

                cont.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }

                try {
                    sm.sendMultipartTextMessage(to, null, parts, sentIntents, null)
                } catch (e: Exception) {
                    Log.w(TAG, "sendMultipartTextMessage threw: ${e.message}")
                    if (cont.isActive) {
                        runCatching { context.unregisterReceiver(receiver) }
                        cont.resume(SmsResult(false, e.message ?: "Exception saat kirim SMS"))
                    }
                }
            }
        } ?: SmsResult(false, "Timeout menunggu konfirmasi jaringan (30d)")
    }

    private fun decodeSmsError(code: Int): String = when (code) {
        SmsManager.RESULT_ERROR_NO_SERVICE -> "Tidak ada layanan seluler (No Service)"
        SmsManager.RESULT_ERROR_RADIO_OFF -> "Radio seluler mati / mode pesawat"
        SmsManager.RESULT_ERROR_NULL_PDU -> "Format PDU SMS tidak valid"
        SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "Gagal kirim (cek pulsa SMS, sinyal, atau SIM default)"
        else -> "Kode error modem SMS: $code"
    }

    suspend fun locationReport(context: Context, loc: Location?, prefix: String = ""): String {
        val bat = batteryInfo(context)
        val net = networkSummary(context)
        val gpsOn = Locator.isLocationEnabled(context)
        val sim = SimMonitor.inspect(context).readable
        val priv = when {
            PrivilegedShell.isShizukuReady() -> "Shizuku(uid=${PrivilegedShell.getShizukuUid()})"
            Prefs(context).rootVerified -> "Root"
            PrivilegedShell.hasWriteSecureSettings(context) -> "IzinPermanen"
            else -> "Off"
        }

        if (loc == null) {
            val cached = LocationCache.formatFallback(context)
            val cell = readCellTowerInfo(context)
            return buildString {
                if (prefix.isNotEmpty()) append(prefix).append('\n')
                if (cached != null) {
                    append(cached)
                } else {
                    append("[GPS langsung belum tersedia & belum ada cache lokasi]")
                }
                if (cell != null) append("\nMenara: ").append(cell)
                append("\nStatus: Bat $bat | Net: $net | GPS: ${if (gpsOn) "ON" else "OFF"} | SIM: $sim | Kontrol: $priv")
            }
        }

        val link = "https://maps.google.com/?q=${loc.latitude},${loc.longitude}"
        val dirLink = GeoParser.googleDirectionsUrl(GeoParser.Coord(loc.latitude, loc.longitude))
        val addr = reverseGeocode(context, loc)
        LocationCache.save(context, loc, addr)
        val ageMs = (System.currentTimeMillis() - loc.time).coerceAtLeast(0L)
        val isStaleFallback = !gpsOn || ageMs > 120_000L
        val headerTag = if (isStaleFallback) {
            "[Lokasi Terakhir - ${LocationCache.ageLabel(loc.time)}]"
        } else {
            "[Lokasi Langsung]"
        }
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(loc.time))
        val coordStr = String.format(Locale.US, "%.6f, %.6f", loc.latitude, loc.longitude)
        val cell = if (isStaleFallback) readCellTowerInfo(context) else null

        return buildString {
            if (prefix.isNotEmpty()) append(prefix).append('\n')
            append(headerTag).append('\n')
            append("Peta: ").append(link)
            append("\nArah: ").append(dirLink)
            append("\nKoordinat: ").append(coordStr).append(" (+/-${loc.accuracy.toInt()}m | $time)")
            if (addr != null) append("\nAlamat: ").append(addr)
            if (cell != null) append("\nMenara: ").append(cell)
            append("\nStatus: Bat $bat | Net: $net | GPS: ${if (gpsOn) "ON" else "OFF"} | SIM: $sim | Kontrol: $priv")
        }
    }

    /**
     * Reads current registered Cell Tower ID (MCC/MNC/TAC/CID) as a location
     * fallback when GPS is turned off or blocked indoors.
     */
    @SuppressLint("MissingPermission")
    fun readCellTowerInfo(context: Context): String? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return null
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return null
        val infos = runCatching { tm.allCellInfo }.getOrNull() ?: return null
        val reg = infos.firstOrNull { it.isRegistered } ?: infos.firstOrNull() ?: return null
        return when (reg) {
            is CellInfoLte -> {
                val id: CellIdentityLte = reg.cellIdentity
                if (id.ci != Int.MAX_VALUE) "LTE MCC:${id.mccString ?: "?"} MNC:${id.mncString ?: "?"} TAC:${id.tac} CID:${id.ci}" else null
            }
            is CellInfoWcdma -> {
                val id: CellIdentityWcdma = reg.cellIdentity
                if (id.cid != Int.MAX_VALUE) "3G MCC:${id.mccString ?: "?"} MNC:${id.mncString ?: "?"} LAC:${id.lac} CID:${id.cid}" else null
            }
            is CellInfoGsm -> {
                val id: CellIdentityGsm = reg.cellIdentity
                if (id.cid != Int.MAX_VALUE) "2G MCC:${id.mccString ?: "?"} MNC:${id.mncString ?: "?"} LAC:${id.lac} CID:${id.cid}" else null
            }
            else -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && reg is CellInfoNr) {
                    val id = reg.cellIdentity as? CellIdentityNr
                    if (id != null && id.nci != Long.MAX_VALUE) {
                        "5G MCC:${id.mccString ?: "?"} MNC:${id.mncString ?: "?"} TAC:${id.tac} NCI:${id.nci}"
                    } else null
                } else null
            }
        }
    }

    fun statusReport(context: Context, prefs: Prefs): String {
        val priv = when {
            PrivilegedShell.isShizukuReady() && prefs.rootVerified -> "Shizuku + Root (uid=0)"
            PrivilegedShell.isShizukuReady() -> "Shizuku"
            prefs.rootVerified -> "Root (uid=0)"
            PrivilegedShell.isRootBinaryPresent() -> "Root (belum diotorisasi)"
            else -> "Tidak aktif"
        }
        val bgLoc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            Locator.hasPermission(context)
        }
        val pm = context.getSystemService(PowerManager::class.java)
        val batteryExempt = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        val sim = SimMonitor.inspect(context).readable

        return buildString {
            append("Status GuardDroid:\n")
            append("Baterai: ${batteryInfo(context)}\n")
            append("GPS: ${if (Locator.isLocationEnabled(context)) "ON" else "OFF"} | Net: ${networkSummary(context)}\n")
            append("Akses shell: $priv\n")
            append("Device Admin: ${if (AdminReceiver.isActive(context)) "ON" else "OFF"}\n")
            append("Lokasi bg: ${if (bgLoc) "Sepanjang waktu" else "Terbatas"}\n")
            append("Hemat baterai: ${if (batteryExempt) "Dikecualikan" else "Dibatasi"}\n")
            append("Tracking: ${if (LocateService.isTracking) "AKTIF" else "OFF"}\n")
            append("Auto data/gps/wifi: ${prefs.autoEnableData}/${prefs.autoEnableLocation}/${prefs.autoEnableWifi}\n")
            append("SIM: $sim")
        }
    }

    fun helpText(): String =
        "Perintah GuardDroid (sertakan kode rahasia):\n" +
            "- <kode> : nyalakan GPS/Data/Wi-Fi & kirim lokasi\n" +
            "- <kode> WAKE : hidupkan paksa GPS, Data, Wi-Fi & matikan Mode Pesawat\n" +
            "- <kode> TRACK : lacak berkala tiap 2 menit (10x)\n" +
            "- <kode> TRACK STOP : hentikan pelacakan\n" +
            "- <kode> RING : bunyikan alarm 30 detik\n" +
            "- <kode> FLASH : kedipkan senter SOS 20 detik\n" +
            "- <kode> MSG <teks> : tampilkan pesan di layar\n" +
            "- <kode> STOP : matikan alarm, senter & tracking\n" +
            "- <kode> LOCK : kunci layar sekarang\n" +
            "- <kode> DATA ON / DATA OFF\n" +
            "- <kode> WIFI ON / WIFI OFF\n" +
            "- <kode> LOC ON / LOC OFF : atur GPS\n" +
            "- <kode> AIRPLANE OFF : matikan Mode Pesawat\n" +
            "- <kode> STATUS : cek status perangkat"

    fun batteryInfo(context: Context): String {
        val bm = context.getSystemService(BatteryManager::class.java)
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
            ?: run {
                val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                if (level >= 0 && scale > 0) level * 100 / scale else -1
            }
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val pctLabel = if (pct >= 0) "$pct%" else "?"
        return if (charging) "$pctLabel (mengisi)" else pctLabel
    }

    fun networkSummary(context: Context): String {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = runCatching { cm?.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        val wifiMgr = context.applicationContext.getSystemService(WifiManager::class.java)
        val wifiOn = runCatching { wifiMgr?.isWifiEnabled == true }.getOrDefault(false)
        val hasCell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        return when {
            hasWifi && hasCell -> "Wi-Fi+Data"
            hasWifi -> "Wi-Fi"
            hasCell -> "Data Seluler"
            wifiOn -> "Wi-Fi (tanpa internet)"
            else -> "Offline"
        }
    }

    private suspend fun reverseGeocode(context: Context, loc: Location): String? =
        withTimeoutOrNull(2_000L) {
            withContext(Dispatchers.IO) {
                if (!Geocoder.isPresent()) return@withContext null
                try {
                    @Suppress("DEPRECATION")
                    val list = Geocoder(context, Locale.getDefault())
                        .getFromLocation(loc.latitude, loc.longitude, 1)
                    list?.firstOrNull()?.getAddressLine(0)
                } catch (e: Exception) {
                    Log.w(TAG, "Geocode failed: ${e.message}")
                    null
                }
            }
        }
}
