package com.guarddroid.app

import android.content.Context
import android.location.Location
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persists the most recent valid GPS/network fix locally so GuardDroid can always
 * report a last-known location even when live GPS is unavailable indoors or
 * right before shutdown.
 */
object LocationCache {

    private const val PREF_NAME = "guarddroid_loc_cache"
    private const val KEY_LAT = "lat"
    private const val KEY_LON = "lon"
    private const val KEY_ACC = "acc"
    private const val KEY_TIME = "time"
    private const val KEY_ADDR = "addr"

    data class CachedFix(
        val lat: Double,
        val lon: Double,
        val accuracyM: Int,
        val timeMs: Long,
        val address: String,
    )

    fun save(context: Context, loc: Location, address: String? = null) {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val edit = sp.edit()
            .putString(KEY_LAT, loc.latitude.toString())
            .putString(KEY_LON, loc.longitude.toString())
            .putInt(KEY_ACC, loc.accuracy.toInt())
            .putLong(KEY_TIME, if (loc.time > 0L) loc.time else System.currentTimeMillis())
        if (!address.isNullOrBlank()) {
            edit.putString(KEY_ADDR, address)
        }
        edit.apply()
    }

    fun get(context: Context): CachedFix? {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val lat = sp.getString(KEY_LAT, null)?.toDoubleOrNull() ?: return null
        val lon = sp.getString(KEY_LON, null)?.toDoubleOrNull() ?: return null
        val acc = sp.getInt(KEY_ACC, -1)
        val time = sp.getLong(KEY_TIME, 0L)
        val addr = sp.getString(KEY_ADDR, "").orEmpty()
        return CachedFix(lat, lon, acc, time, addr)
    }

    fun formatFallback(context: Context): String? {
        val fix = get(context) ?: return null
        val whenStr = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date(fix.timeMs))
        val link = "https://maps.google.com/?q=${fix.lat},${fix.lon}"
        return buildString {
            append("Lokasi terakhir tercatat ($whenStr):\n")
            append(link)
            if (fix.accuracyM >= 0) append("\nAkurasi +/-${fix.accuracyM}m")
            if (fix.address.isNotBlank()) append("\n${fix.address}")
        }
    }
}
