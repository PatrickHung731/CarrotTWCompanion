package tw.pat.carrottw.geo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object GeoUtils {
    private const val EARTH_RADIUS_M = 6_371_000.0
    private val POINT_REGEX = Regex("""POINT\s*\(\s*([-+]?\d+(?:\.\d+)?)\s+([-+]?\d+(?:\.\d+)?)\s*\)""", RegexOption.IGNORE_CASE)
    private val LINESTRING_REGEX = Regex("""LINESTRING\s*\(\s*([-+]?\d+(?:\.\d+)?)\s+([-+]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    fun isValidCoord(lat: Double, lon: Double): Boolean {
        return lat.isFinite() && lon.isFinite() && abs(lat) <= 85.05112878 && abs(lon) <= 180.0
    }

    /**
     * Parses WKT geometry (`POINT(lon lat)` or `LINESTRING(lon1 lat1, ...)`).
     * Returns `Pair(latitude, longitude)` or null if invalid.
     */
    fun parseWktPosition(wkt: String?): Pair<Double, Double>? {
        if (wkt.isNullOrBlank()) return null
        val match = POINT_REGEX.find(wkt) ?: LINESTRING_REGEX.find(wkt) ?: return null
        val lon = match.groupValues[1].toDoubleOrNull() ?: return null
        val lat = match.groupValues[2].toDoubleOrNull() ?: return null
        return if (isValidCoord(lat, lon)) Pair(lat, lon) else null
    }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2.0).pow(2) + cos(rLat1) * cos(rLat2) * sin(dLon / 2.0).pow(2)
        val c = 2.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
        return EARTH_RADIUS_M * c
    }

    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLambda = Math.toRadians(lon2 - lon1)
        val y = sin(dLambda) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
        val deg = (atan2(y, x) * 180.0 / PI + 360.0) % 360.0
        return deg
    }

    fun angularDiffDegrees(b1: Double, b2: Double): Double {
        val diff = abs(b1 - b2) % 360.0
        return if (diff > 180.0) 360.0 - diff else diff
    }

    /**
     * Keeps all events within `maxDistMeters` when stationary/slow (<= 15 km/h or no bearing),
     * or within a ±65° forward cone (or 400m immediate proximity) when moving > 15 km/h.
     */
    fun isAheadOrNearby(
        userLat: Double,
        userLon: Double,
        userBearingDeg: Float?,
        userSpeedKmh: Float,
        targetLat: Double,
        targetLon: Double,
        maxDistMeters: Double
    ): Boolean {
        val dist = haversineMeters(userLat, userLon, targetLat, targetLon)
        if (dist > maxDistMeters) return false
        if (dist <= 400.0) return true
        if (userSpeedKmh <= 15f || userBearingDeg == null || !userBearingDeg.isFinite()) {
            return true
        }
        val targetBearing = bearingDegrees(userLat, userLon, targetLat, targetLon)
        return angularDiffDegrees(userBearingDeg.toDouble(), targetBearing) <= 65.0
    }

    /**
     * Filters out opposite-direction freeway/highway alerts when moving > 15 km/h with valid bearing.
     * Bidirectional or unknown directions fail open (return true) for safety.
     */
    fun isDirectionCompatible(
        userBearingDeg: Float?,
        userSpeedKmh: Float,
        eventDirection: String,
        eventText: String = "",
        eventId: String = ""
    ): Boolean {
        if (userSpeedKmh <= 15f || userBearingDeg == null || !userBearingDeg.isFinite()) {
            return true
        }
        if (eventDirection.contains("雙向") || eventText.contains("雙向")) {
            return true
        }
        val expectedBearing = inferCardinalDirection(eventDirection, eventText, eventId) ?: return true
        return angularDiffDegrees(userBearingDeg.toDouble(), expectedBearing) < 120.0
    }

    fun inferCardinalDirection(
        direction: String,
        text: String = "",
        eventId: String = ""
    ): Double? {
        val dir = direction.trim()
        if (dir.isNotEmpty()) {
            val isN = dir.contains("北") || dir.equals("N", ignoreCase = true)
            val isS = dir.contains("南") || dir.equals("S", ignoreCase = true)
            val isE = dir.contains("東") || dir.equals("E", ignoreCase = true)
            val isW = dir.contains("西") || dir.equals("W", ignoreCase = true)
            val count = listOf(isN, isS, isE, isW).count { it }
            if (count == 1) {
                return when {
                    isN -> 0.0
                    isE -> 90.0
                    isS -> 180.0
                    isW -> 270.0
                    else -> null
                }
            }
        }

        if (text.isNotBlank()) {
            val hasN = listOf("北向", "北上", "北行").any { text.contains(it) }
            val hasS = listOf("南向", "南下", "南行").any { text.contains(it) }
            val hasE = listOf("東向", "東行").any { text.contains(it) }
            val hasW = listOf("西向", "西行").any { text.contains(it) }
            val count = listOf(hasN, hasS, hasE, hasW).count { it }
            if (count == 1) {
                return when {
                    hasN -> 0.0
                    hasE -> 90.0
                    hasS -> 180.0
                    hasW -> 270.0
                    else -> null
                }
            }
        }

        val idMatch = Regex("""-(N|S|E|W)-""", RegexOption.IGNORE_CASE).find(eventId)
        return when (idMatch?.groupValues?.get(1)?.uppercase()) {
            "N" -> 0.0
            "E" -> 90.0
            "S" -> 180.0
            "W" -> 270.0
            else -> null
        }
    }

    fun formatDistance(meters: Double): String {
        return if (meters < 1000.0) {
            "${meters.toInt()} m"
        } else {
            String.format("%.1f km", meters / 1000.0)
        }
    }
}

data class TaiwanCityDef(
    val code: String,
    val nameZh: String,
    val lat: Double,
    val lon: Double,
    val minLat: Double? = null,
    val maxLat: Double? = null,
    val minLon: Double? = null,
    val maxLon: Double? = null
) {
    fun contains(pLat: Double, pLon: Double): Boolean {
        return minLat != null && maxLat != null && minLon != null && maxLon != null &&
            pLat in minLat..maxLat && pLon in minLon..maxLon
    }
}

object TaiwanCityResolver {
    private val urbanEnclaves = listOf(
        TaiwanCityDef("Taipei", "臺北市", 25.0375, 121.5637, 24.960, 25.210, 121.457, 121.666),
        TaiwanCityDef("Keelung", "基隆市", 25.1276, 121.7392, 25.085, 25.185, 121.666, 121.805),
        TaiwanCityDef("Hsinchu", "新竹市", 24.8138, 120.9675, 24.750, 24.855, 120.900, 121.020),
        TaiwanCityDef("Chiayi", "嘉義市", 23.4801, 120.4491, 23.445, 23.515, 120.405, 120.495)
    )

    val allCities = listOf(
        TaiwanCityDef("Taipei", "臺北市", 25.0375, 121.5637),
        TaiwanCityDef("NewTaipei", "新北市", 25.0123, 121.4657),
        TaiwanCityDef("Keelung", "基隆市", 25.1276, 121.7392),
        TaiwanCityDef("Taoyuan", "桃園市", 24.9936, 121.3010),
        TaiwanCityDef("Hsinchu", "新竹市", 24.8138, 120.9675),
        TaiwanCityDef("HsinchuCounty", "新竹縣", 24.8387, 121.0177),
        TaiwanCityDef("MiaoliCounty", "苗栗縣", 24.5602, 120.8214),
        TaiwanCityDef("Taichung", "臺中市", 24.1477, 120.6736),
        TaiwanCityDef("ChanghuaCounty", "彰化縣", 24.0755, 120.5446),
        TaiwanCityDef("NantouCounty", "南投縣", 23.9157, 120.6639),
        TaiwanCityDef("YunlinCounty", "雲林縣", 23.7092, 120.4313),
        TaiwanCityDef("Chiayi", "嘉義市", 23.4801, 120.4491),
        TaiwanCityDef("ChiayiCounty", "嘉義縣", 23.4518, 120.2555),
        TaiwanCityDef("Tainan", "臺南市", 22.9999, 120.2269),
        TaiwanCityDef("Kaohsiung", "高雄市", 22.6273, 120.3014),
        TaiwanCityDef("PingtungCounty", "屏東縣", 22.6762, 120.4929),
        TaiwanCityDef("YilanCounty", "宜蘭縣", 24.7570, 121.7530),
        TaiwanCityDef("HualienCounty", "花蓮縣", 23.9872, 121.6016),
        TaiwanCityDef("TaitungCounty", "臺東縣", 22.7583, 121.1444),
        TaiwanCityDef("PenghuCounty", "澎湖縣", 23.5712, 119.5793),
        TaiwanCityDef("KinmenCounty", "金門縣", 24.4493, 118.3767),
        TaiwanCityDef("LienchiangCounty", "連江縣", 26.1506, 119.9290)
    )

    fun resolve(lat: Double, lon: Double): TaiwanCityDef {
        urbanEnclaves.firstOrNull { it.contains(lat, lon) }?.let { return it }
        return allCities.minBy { GeoUtils.haversineMeters(lat, lon, it.lat, it.lon) }
    }
}
