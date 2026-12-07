package tw.pat.carrottw.tdx

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import tw.pat.carrottw.geo.GeoUtils
import tw.pat.carrottw.model.AlertSeverity
import tw.pat.carrottw.model.ParkingSpot
import tw.pat.carrottw.model.RoadAlert
import java.io.File
import java.util.concurrent.TimeUnit

class TdxClient(
    private val context: Context,
    baseClient: OkHttpClient
) {
    private val client = baseClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val tokenMutex = Mutex()
    private val rateMutex = Mutex()

    @Volatile private var cachedToken: String? = null
    @Volatile private var tokenExpiresAtMs: Long = 0L
    @Volatile private var lastClientId: String = ""
    @Volatile private var lastClientSecret: String = ""

    @Volatile private var lastRequestAtMs: Long = 0L
    @Volatile private var backoffUntilMs: Long = 0L
    @Volatile private var consecutive429: Int = 0

    private val cacheDir: File by lazy {
        File(context.cacheDir, "tdx_cache").apply { mkdirs() }
    }

    fun currentBackoffMessage(): String? {
        val remSec = ((backoffUntilMs - System.currentTimeMillis()) / 1000L).toInt()
        return if (remSec > 0) "TDX 請求頻率受限（429），冷卻退避中（剩餘 ${remSec}s）" else null
    }

    suspend fun testConnection(clientId: String, clientSecret: String): Result<String> {
        return try {
            val token = getAccessToken(clientId.trim(), clientSecret.trim(), forceRefresh = true)
            if (token.isNotBlank()) {
                val raw = fetchJson(
                    path = "/v1/Traffic/RoadEvent/LiveEvent/Freeway?%24top=1&%24format=JSON",
                    clientId = clientId.trim(),
                    clientSecret = clientSecret.trim(),
                    cacheKey = null,
                    cacheTtlMs = 0L
                )
                val obj = JSONObject(raw)
                val count = obj.optJSONArray("LiveEvents")?.length() ?: 0
                Result.success("TDX OAuth 與即時國道事件測試成功（已取得樣本 $count 筆）")
            } else {
                Result.failure(IllegalStateException("無法取得 Access Token"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchRoadAlerts(
        clientId: String,
        clientSecret: String,
        userLat: Double,
        userLon: Double,
        userBearingDeg: Float?,
        userSpeedKmh: Float,
        cityCode: String,
        radiusMeters: Double,
        includeCms: Boolean,
        sameDirectionOnly: Boolean = true
    ): List<RoadAlert> {
        val all = mutableListOf<RoadAlert>()
        val freewayRaw = fetchJson(
            path = "/v1/Traffic/RoadEvent/LiveEvent/Freeway?%24format=JSON",
            clientId = clientId,
            clientSecret = clientSecret,
            cacheKey = "live_event_freeway",
            cacheTtlMs = 55_000L
        )
        all += parseLiveEventsJson(freewayRaw, "國道", userLat, userLon)

        val highwayRaw = fetchJson(
            path = "/v1/Traffic/RoadEvent/LiveEvent/Highway?%24format=JSON",
            clientId = clientId,
            clientSecret = clientSecret,
            cacheKey = "live_event_highway",
            cacheTtlMs = 55_000L
        )
        all += parseLiveEventsJson(highwayRaw, "省道", userLat, userLon)

        val cityRaw = fetchJson(
            path = "/v1/Traffic/RoadEvent/LiveEvent/City/$cityCode?%24format=JSON",
            clientId = clientId,
            clientSecret = clientSecret,
            cacheKey = "live_event_city_$cityCode",
            cacheTtlMs = 55_000L
        )
        all += parseLiveEventsJson(cityRaw, "縣市", userLat, userLon)

        if (includeCms) {
            val cmsStaticRaw = fetchJson(
                path = "/v2/Road/Traffic/CMS/Freeway?%24format=JSON",
                clientId = clientId,
                clientSecret = clientSecret,
                cacheKey = "cms_static_freeway",
                cacheTtlMs = 86_400_000L
            )
            val cmsLiveRaw = fetchJson(
                path = "/v2/Road/Traffic/Live/CMS/Freeway?%24format=JSON",
                clientId = clientId,
                clientSecret = clientSecret,
                cacheKey = "cms_live_freeway",
                cacheTtlMs = 55_000L
            )
            all += parseCmsStaticAndLiveJson(cmsStaticRaw, cmsLiveRaw, userLat, userLon)
        }

        return all
            .filter { GeoUtils.isAheadOrNearby(userLat, userLon, userBearingDeg, userSpeedKmh, it.latitude, it.longitude, radiusMeters) }
            .filter { !sameDirectionOnly || GeoUtils.isDirectionCompatible(userBearingDeg, userSpeedKmh, it.direction, it.description, it.id) }
            .distinctBy { it.id }
            .sortedWith(compareByDescending<RoadAlert> { it.severity.rank }.thenBy { it.distanceMeters })
    }

    suspend fun fetchCityParking(
        clientId: String,
        clientSecret: String,
        cityCode: String,
        centerLat: Double,
        centerLon: Double
    ): List<ParkingSpot> {
        val staticRaw = fetchJson(
            path = "/v1/Parking/OffStreet/CarPark/City/$cityCode?%24format=JSON",
            clientId = clientId,
            clientSecret = clientSecret,
            cacheKey = "parking_static_$cityCode",
            cacheTtlMs = 86_400_000L
        )
        val availRaw = fetchJson(
            path = "/v1/Parking/OffStreet/ParkingAvailability/City/$cityCode?%24format=JSON",
            clientId = clientId,
            clientSecret = clientSecret,
            cacheKey = "parking_avail_$cityCode",
            cacheTtlMs = 60_000L
        )
        return parseParkingSpotsJson(staticRaw, availRaw, "縣市路外", centerLat, centerLon)
            .sortedBy { it.distanceMeters }
            .take(50)
    }

    suspend fun fetchFreewayServiceAreaParking(
        clientId: String,
        clientSecret: String,
        centerLat: Double,
        centerLon: Double
    ): List<ParkingSpot> {
        val staticRaw = fetchJson(
            path = "/v1/Parking/OffStreet/CarPark/Road/Freeway/ServiceArea?%24format=JSON",
            clientId = clientId,
            clientSecret = clientSecret,
            cacheKey = "parking_static_service_area",
            cacheTtlMs = 86_400_000L
        )
        val availRaw = fetchJson(
            path = "/v1/Parking/OffStreet/ParkingAvailability/Road/Freeway/ServiceArea?%24format=JSON",
            clientId = clientId,
            clientSecret = clientSecret,
            cacheKey = "parking_avail_service_area",
            cacheTtlMs = 60_000L
        )
        return parseParkingSpotsJson(staticRaw, availRaw, "國道服務區", centerLat, centerLon)
            .sortedBy { it.distanceMeters }
    }

    private suspend fun getAccessToken(
        clientId: String,
        clientSecret: String,
        forceRefresh: Boolean = false
    ): String = tokenMutex.withLock {
        val now = System.currentTimeMillis()
        if (!forceRefresh &&
            cachedToken != null &&
            now < tokenExpiresAtMs &&
            clientId == lastClientId &&
            clientSecret == lastClientSecret
        ) {
            return cachedToken!!
        }
        if (clientId.isBlank() || clientSecret.isBlank()) {
            throw IllegalStateException("請先在設定頁填入 TDX Client Id 與 Client Secret")
        }
        return withContext(Dispatchers.IO) {
            val form = FormBody.Builder()
                .add("grant_type", "client_credentials")
                .add("client_id", clientId)
                .add("client_secret", clientSecret)
                .build()
            val req = Request.Builder()
                .url(TOKEN_URL)
                .post(form)
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("TDX 登入失敗 HTTP ${resp.code}")
                }
                val obj = JSONObject(raw)
                val tok = obj.getString("access_token")
                val expiresInSec = obj.optLong("expires_in", 86400L)
                cachedToken = tok
                tokenExpiresAtMs = System.currentTimeMillis() + ((expiresInSec - 300L).coerceAtLeast(60L)) * 1000L
                lastClientId = clientId
                lastClientSecret = clientSecret
                tok
            }
        }
    }

    private suspend fun fetchJson(
        path: String,
        clientId: String,
        clientSecret: String,
        cacheKey: String?,
        cacheTtlMs: Long
    ): String {
        if (cacheKey != null && cacheTtlMs > 0L) {
            readFreshCache(cacheKey, cacheTtlMs)?.let { return it }
        }

        return rateMutex.withLock {
            if (cacheKey != null && cacheTtlMs > 0L) {
                readFreshCache(cacheKey, cacheTtlMs)?.let { return@withLock it }
            }
            val now = System.currentTimeMillis()
            if (now < backoffUntilMs) {
                val waitSec = ((backoffUntilMs - now) / 1000L).coerceAtLeast(1L)
                throw RateLimitException("TDX 429 退避冷卻中（剩餘 ${waitSec}s）")
            }
            val elapsed = now - lastRequestAtMs
            if (elapsed in 0 until MIN_SPACING_MS) {
                delay(MIN_SPACING_MS - elapsed)
            }
            val token = getAccessToken(clientId.trim(), clientSecret.trim())
            val url = BASE_API_URL + path
            val result = withContext(Dispatchers.IO) {
                val req = Request.Builder()
                    .url(url)
                    .get()
                    .header("Authorization", "Bearer $token")
                    .header("User-Agent", USER_AGENT)
                    .build()
                lastRequestAtMs = System.currentTimeMillis()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.code == 429) {
                        consecutive429 = (consecutive429 + 1).coerceAtMost(3)
                        val delaySec = when (consecutive429) {
                            1 -> 30L
                            2 -> 60L
                            else -> 120L
                        }
                        backoffUntilMs = System.currentTimeMillis() + delaySec * 1000L
                        throw RateLimitException("TDX 頻率過快 (HTTP 429)，已自動退避 ${delaySec}s")
                    }
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("TDX API 錯誤 HTTP ${resp.code} ($path)")
                    }
                    consecutive429 = 0
                    backoffUntilMs = 0L
                    body
                }
            }
            if (cacheKey != null && cacheTtlMs > 0L) {
                writeCache(cacheKey, result)
            }
            result
        }
    }

    private fun readFreshCache(key: String, ttlMs: Long): String? {
        val f = File(cacheDir, "$key.json")
        if (!f.isFile) return null
        val age = System.currentTimeMillis() - f.lastModified()
        return if (age in 0..ttlMs) {
            try {
                f.readText(Charsets.UTF_8)
            } catch (_: Exception) {
                null
            }
        } else null
    }

    private fun writeCache(key: String, data: String) {
        try {
            File(cacheDir, "$key.json").writeText(data, Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    class RateLimitException(message: String) : IllegalStateException(message)

    companion object {
        private const val TOKEN_URL = "https://tdx.transportdata.tw/auth/realms/TDXConnect/protocol/openid-connect/token"
        private const val BASE_API_URL = "https://tdx.transportdata.tw/api/basic"
        private const val USER_AGENT = "CarrotTWCompanion/1.0"
        private const val MIN_SPACING_MS = 3200L

        fun parseLiveEventsJson(
            rawJson: String,
            sourceLabel: String,
            userLat: Double,
            userLon: Double
        ): List<RoadAlert> {
            val out = mutableListOf<RoadAlert>()
            val root = JSONObject(rawJson)
            val arr = root.optJSONArray("LiveEvents") ?: return out
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val pos = GeoUtils.parseWktPosition(item.optString("Positions", "")) ?: continue
                val id = item.optString("EventID", "").ifBlank { "$sourceLabel-$i" }
                val title = item.optString("EventTitle", "道路事件")
                val desc = item.optString("Description", "")
                val eventType = item.optInt("EventType", 0)
                val impact = item.optJSONObject("Impact")
                val impactSeverity = impact?.optInt("Severity", 0) ?: 0
                val loc = item.optJSONObject("Location")
                val feh = loc?.optJSONObject("FreeExpressHighway") ?: loc?.optJSONObject("Road")
                val roadName = feh?.optString("Road", "") ?: ""
                val direction = feh?.optString("Direction", "") ?: ""
                val src = item.optString("Source", sourceLabel)
                val updated = item.optString("LastUpdateTime", item.optString("PublishTime", ""))

                val severity = classifyEventSeverity(title, desc, eventType, impactSeverity)
                val dist = GeoUtils.haversineMeters(userLat, userLon, pos.first, pos.second)
                out += RoadAlert(
                    id = id,
                    sourceLabel = "${sourceLabel}事件",
                    title = title,
                    description = desc.ifBlank { title },
                    roadName = roadName,
                    direction = direction,
                    latitude = pos.first,
                    longitude = pos.second,
                    distanceMeters = dist,
                    severity = severity,
                    updatedAt = updated
                )
            }
            return out
        }

        private data class CmsMeta(
            val lat: Double,
            val lon: Double,
            val roadName: String,
            val direction: String
        )

        fun parseCmsStaticAndLiveJson(
            staticJson: String,
            liveJson: String,
            userLat: Double,
            userLon: Double
        ): List<RoadAlert> {
            val staticRoot = JSONObject(staticJson)
            val cmsArray = staticRoot.optJSONArray("CMSs") ?: return emptyList()
            val posMap = HashMap<String, CmsMeta>(cmsArray.length())
            for (i in 0 until cmsArray.length()) {
                val c = cmsArray.optJSONObject(i) ?: continue
                val id = c.optString("CMSID", "")
                val lat = c.optDouble("PositionLat", Double.NaN)
                val lon = c.optDouble("PositionLon", Double.NaN)
                if (id.isNotBlank() && GeoUtils.isValidCoord(lat, lon)) {
                    val road = c.optString("RoadName", "")
                    val rawDir = c.optString("RoadDirection", "").trim()
                    val inferredDir = rawDir.ifBlank { inferDirectionLabelFromCmsId(id) }
                    posMap[id] = CmsMeta(lat, lon, road, inferredDir)
                }
            }

            val liveRoot = JSONObject(liveJson)
            val liveArray = liveRoot.optJSONArray("CMSLives") ?: return emptyList()
            val out = mutableListOf<RoadAlert>()
            for (i in 0 until liveArray.length()) {
                val item = liveArray.optJSONObject(i) ?: continue
                val id = item.optString("CMSID", "")
                val geo = posMap[id] ?: continue
                if (item.optInt("MessageStatus", 0) != 1) continue
                val msgs = item.optJSONArray("Messages") ?: continue
                val textParts = mutableListOf<String>()
                for (j in 0 until msgs.length()) {
                    val t = msgs.optJSONObject(j)?.optString("Text", "")?.trim().orEmpty()
                    if (t.isNotBlank()) textParts += t
                }
                val combinedText = textParts.joinToString(" ").trim()
                if (combinedText.isBlank()) continue
                // Skip generic non-incident boilerplate unless it mentions incidents/congestion/closures
                val hasHazardKeyword = listOf("事故", "施工", "壅塞", "封閉", "散落", "故障", "回堵", "慢車", "濃霧", "強風", "注意").any {
                    combinedText.contains(it)
                }
                if (!hasHazardKeyword) continue

                val dist = GeoUtils.haversineMeters(userLat, userLon, geo.lat, geo.lon)
                out += RoadAlert(
                    id = "CMS-$id",
                    sourceLabel = "國道CMS看板",
                    title = if (geo.roadName.isNotBlank()) "${geo.roadName} 電子看板" else "國道電子看板",
                    description = combinedText,
                    roadName = geo.roadName,
                    direction = geo.direction,
                    latitude = geo.lat,
                    longitude = geo.lon,
                    distanceMeters = dist,
                    severity = if (combinedText.contains("事故") || combinedText.contains("封閉") || combinedText.contains("散落")) {
                        AlertSeverity.CRITICAL
                    } else {
                        AlertSeverity.INFO
                    },
                    updatedAt = item.optString("DataCollectTime", "")
                )
            }
            return out
        }

        private fun inferDirectionLabelFromCmsId(cmsId: String): String {
            val m = Regex("""-(N|S|E|W)-""", RegexOption.IGNORE_CASE).find(cmsId)
            return when (m?.groupValues?.get(1)?.uppercase()) {
                "N" -> "北向"
                "S" -> "南向"
                "E" -> "東向"
                "W" -> "西向"
                else -> ""
            }
        }

        fun parseParkingSpotsJson(
            staticJson: String,
            availJson: String,
            sourceCategory: String,
            centerLat: Double,
            centerLon: Double
        ): List<ParkingSpot> {
            val availMap = HashMap<String, Pair<Int?, Int?>>()
            val availUpdatedMap = HashMap<String, String>()
            val availRoot = JSONObject(availJson)
            val availArr = availRoot.optJSONArray("ParkingAvailabilities")
            if (availArr != null) {
                for (i in 0 until availArr.length()) {
                    val a = availArr.optJSONObject(i) ?: continue
                    val id = a.optString("CarParkID", "")
                    if (id.isBlank()) continue
                    val total = if (a.has("TotalSpaces") && !a.isNull("TotalSpaces")) a.optInt("TotalSpaces", -1).takeIf { it >= 0 } else null
                    val avail = if (a.has("AvailableSpaces") && !a.isNull("AvailableSpaces")) a.optInt("AvailableSpaces", -1).takeIf { it >= 0 } else null
                    availMap[id] = Pair(total, avail)
                    availUpdatedMap[id] = a.optString("DataCollectTime", "")
                }
            }

            val staticRoot = JSONObject(staticJson)
            val parksArr = staticRoot.optJSONArray("CarParks") ?: return emptyList()
            val out = mutableListOf<ParkingSpot>()
            for (i in 0 until parksArr.length()) {
                val p = parksArr.optJSONObject(i) ?: continue
                val id = p.optString("CarParkID", "")
                val pos = p.optJSONObject("CarParkPosition") ?: continue
                val lat = pos.optDouble("PositionLat", Double.NaN)
                val lon = pos.optDouble("PositionLon", Double.NaN)
                if (!GeoUtils.isValidCoord(lat, lon)) continue

                val nameObj = p.optJSONObject("CarParkName")
                val name = nameObj?.optString("Zh_tw", "")?.ifBlank { nameObj.optString("En", "停車場") } ?: "停車場"
                val address = p.optString("Address", "")
                val fare = p.optString("FareDescription", "").ifBlank { p.optString("Description", "") }
                val hasEv = p.optInt("EVRechargingAvailable", 0) == 1
                val counts = availMap[id]
                val dist = GeoUtils.haversineMeters(centerLat, centerLon, lat, lon)
                out += ParkingSpot(
                    id = id,
                    name = name,
                    address = address,
                    fareDescription = fare,
                    latitude = lat,
                    longitude = lon,
                    distanceMeters = dist,
                    totalSpaces = counts?.first,
                    availableSpaces = counts?.second,
                    hasEvCharger = hasEv,
                    sourceCategory = sourceCategory,
                    updatedAt = availUpdatedMap[id].orEmpty()
                )
            }
            return out
        }

        private fun classifyEventSeverity(title: String, desc: String, eventType: Int, impactSeverity: Int): AlertSeverity {
            val combined = "$title $desc"
            return when {
                impactSeverity >= 2 ||
                    combined.contains("事故") ||
                    combined.contains("散落") ||
                    combined.contains("封閉") ||
                    combined.contains("火警") ||
                    combined.contains("逆向") ||
                    eventType == 1 -> AlertSeverity.CRITICAL
                combined.contains("施工") ||
                    combined.contains("管制") ||
                    combined.contains("壅塞") ||
                    eventType in listOf(2, 3) -> AlertSeverity.WARNING
                else -> AlertSeverity.INFO
            }
        }
    }
}
