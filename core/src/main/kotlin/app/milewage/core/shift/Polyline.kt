package app.milewage.core.shift

import kotlin.math.roundToLong

/**
 * Standard Google Encoded Polyline codec (1e5 degree precision, ~1.1 m resolution) in pure Kotlin.
 * Keeps route storage compact (~1 KB per shift) and directly compatible with Valhalla/OSRM and web viewers.
 */
object Polyline {
    fun encode(points: List<RoutePoint>): String {
        if (points.isEmpty()) return ""
        val sb = StringBuilder(points.size * 6)
        var prevLat = 0L
        var prevLon = 0L
        for (p in points) {
            val lat5 = (p.latE7 / 100.0).roundToLong()
            val lon5 = (p.lonE7 / 100.0).roundToLong()
            appendSigned(sb, lat5 - prevLat)
            appendSigned(sb, lon5 - prevLon)
            prevLat = lat5
            prevLon = lon5
        }
        return sb.toString()
    }

    fun decode(encoded: String): List<RoutePoint> {
        if (encoded.isBlank()) return emptyList()
        val out = ArrayList<RoutePoint>()
        var index = 0
        val len = encoded.length
        var lat = 0L
        var lon = 0L
        while (index < len) {
            val dLat = nextSigned(encoded, index) ?: break
            index = dLat.second
            val dLon = nextSigned(encoded, index) ?: break
            index = dLon.second
            lat += dLat.first
            lon += dLon.first
            out += RoutePoint(latE7 = lat * 100L, lonE7 = lon * 100L, t = 0L)
        }
        return out
    }

    private fun appendSigned(sb: StringBuilder, value: Long) {
        var v = if (value < 0) (value shl 1).inv() else (value shl 1)
        while (v >= 0x20L) {
            val chunk = ((0x20L or (v and 0x1fL)) + 63L).toInt()
            sb.append(chunk.toChar())
            v = v ushr 5
        }
        sb.append((v + 63L).toInt().toChar())
    }

    private fun nextSigned(s: String, start: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var idx = start
        while (idx < s.length) {
            val b = s[idx++].code - 63
            if (b < 0) return null
            result = result or ((b.toLong() and 0x1fL) shl shift)
            shift += 5
            if (b < 0x20) {
                val signed = if ((result and 1L) != 0L) (result ushr 1).inv() else (result ushr 1)
                return signed to idx
            }
        }
        return null
    }
}
