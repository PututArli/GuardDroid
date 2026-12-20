package com.guarddroid.app

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure coordinate parser and geodesic math utilities for parsing GuardDroid SMS
 * replies, Google Maps links, and computing distance/bearing to a lost device.
 */
object GeoParser {

    data class Coord(val lat: Double, val lon: Double)

    private val COORD_REGEX = Regex(
        """(-?\d{1,2}\.\d{3,})\s*,\s*(-?\d{1,3}\.\d{3,})"""
    )

    /**
     * Extracts the first valid (latitude, longitude) pair from any GuardDroid SMS,
     * Google Maps URL (?q=, daddr=, destination=, @lat,lon), or plain text.
     */
    fun extract(text: String): Coord? {
        for (m in COORD_REGEX.findAll(text)) {
            val lat = m.groupValues[1].toDoubleOrNull() ?: continue
            val lon = m.groupValues[2].toDoubleOrNull() ?: continue
            if (lat in -90.0..90.0 && lon in -180.0..180.0) {
                return Coord(lat, lon)
            }
        }
        return null
    }

    /** Haversine distance in meters between two WGS84 coordinates. */
    fun distanceMeters(a: Coord, b: Coord): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }

    /** Formats distance cleanly in Indonesian meters or kilometers. */
    fun formatDistance(meters: Double): String = when {
        meters < 1000.0 -> "${meters.toInt()} meter"
        else -> String.format(java.util.Locale.US, "%.1f km", meters / 1000.0)
    }

    /** Compass direction from [from] toward [to] in Indonesian. */
    fun compassDirection(from: Coord, to: Coord): String {
        val lat1 = Math.toRadians(from.lat)
        val lat2 = Math.toRadians(to.lat)
        val dLon = Math.toRadians(to.lon - from.lon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        val deg = (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        val dirs = arrayOf("Utara", "Timur Laut", "Timur", "Tenggara", "Selatan", "Barat Daya", "Barat", "Barat Laut")
        return dirs[((deg + 22.5) / 45.0).toInt() % 8]
    }

    /** Native Android Google Maps turn-by-turn navigation URI (mode: d=driving, l=two-wheeler, w=walking). */
    fun googleNavigationUri(coord: Coord, mode: String = "d"): String =
        "google.navigation:q=${coord.lat},${coord.lon}&mode=$mode"

    /** Universal Google Maps directions web URL (works on any phone/browser). */
    fun googleDirectionsUrl(coord: Coord): String =
        "https://maps.google.com/maps?daddr=${coord.lat},${coord.lon}"
}
