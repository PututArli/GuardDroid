package com.guarddroid.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local activity history for GuardDroid events.
 * Presents human-readable Indonesian descriptions without developer log tags.
 */
object EventLog {

    private const val PREF_NAME = "guarddroid_event_log"
    private const val KEY_ENTRIES = "entries_json"
    private const val MAX_ENTRIES = 20

    data class Entry(
        val timestamp: Long,
        val tag: String,
        val detail: String,
    ) {
        fun formattedTime(): String =
            SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(Date(timestamp))

        fun humanTitle(): String = when (tag) {
            "SMS_IN" -> "Perintah SMS diterima"
            "LOCATE" -> "Lokasi dikirim lewat SMS"
            "ALERT" -> "Peringatan otomatis dikirim"
            "TRACK" -> "Pelacakan berkala"
            "TRACK_STOP" -> "Pelacakan berkala dihentikan"
            "RING" -> "Alarm jarak jauh"
            "FLASH" -> "Senter SOS jarak jauh"
            "MSG" -> "Pesan layar darurat"
            "INTRUDER" -> "Percobaan salah sandi layar"
            "STOP" -> "Alarm / pelacakan dihentikan"
            "LOCK" -> "Kunci layar jarak jauh"
            "STATUS" -> "Laporan status dikirim"
            "HELP" -> "Panduan perintah dikirim"
            "SIM_SWAP" -> "Kartu SIM diganti"
            "LOW_BAT" -> "Baterai lemah"
            "SHUTDOWN" -> "Perangkat dimatikan"
            "BOOT" -> "Perangkat dinyalakan kembali"
            "AIRPLANE" -> "Perlindungan Mode Pesawat"
            "QUEUED" -> "Menunggu sinyal seluler"
            "DENIED" -> "Percobaan perintah ditolak"
            "CONFIG" -> "Pengaturan diperbarui"
            "PROVISION" -> "Setup otomatis USB"
            "ADMIN" -> "Proteksi anti-hapus"
            "SHIZUKU" -> "Pemulihan lanjutan"
            "SIM_INIT", "SIM_SYNC" -> "Kartu SIM terdaftar"
            "TEST_GPS" -> "Pemeriksaan lokasi"
            "TEST_SMS" -> "Pengiriman SMS uji"
            "TEST_RING" -> "Uji alarm"
            "WAKE" -> "Kontrol penuh Root/Shizuku"
            "DATA_ON", "DATA_OFF", "WIFI_ON", "WIFI_OFF", "LOC_ON", "LOC_OFF", "AIRPLANE_OFF" -> "Kontrol jaringan/GPS"
            else -> "Aktivitas"
        }
    }

    @Synchronized
    fun append(context: Context, tag: String, detail: String) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(sp.getString(KEY_ENTRIES, "[]")) }
            .getOrElse { JSONArray() }

        val item = JSONObject()
            .put("ts", System.currentTimeMillis())
            .put("tag", tag)
            .put("detail", detail.take(180))

        val next = JSONArray()
        next.put(item)
        for (i in 0 until minOf(arr.length(), MAX_ENTRIES - 1)) {
            next.put(arr.get(i))
        }
        sp.edit().putString(KEY_ENTRIES, next.toString()).apply()
    }

    @Synchronized
    fun entries(context: Context): List<Entry> {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(sp.getString(KEY_ENTRIES, "[]")) }
            .getOrElse { return emptyList() }
        val out = ArrayList<Entry>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            out.add(
                Entry(
                    timestamp = obj.optLong("ts", 0L),
                    tag = obj.optString("tag", "INFO"),
                    detail = obj.optString("detail", ""),
                )
            )
        }
        return out
    }

    @Synchronized
    fun clear(context: Context) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_ENTRIES)
            .apply()
    }
}
