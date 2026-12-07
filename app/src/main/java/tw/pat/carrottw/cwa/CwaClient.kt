package tw.pat.carrottw.cwa

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import tw.pat.carrottw.model.AlertSeverity
import tw.pat.carrottw.model.RoadAlert
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class CwaClient(
    private val context: Context,
    baseClient: OkHttpClient
) {
    private val client = baseClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val cacheDir: File by lazy {
        File(context.cacheDir, "cwa_cache").apply { mkdirs() }
    }

    suspend fun testConnection(apiKey: String): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("請先輸入中央氣象署授權碼"))
        }
        return@withContext try {
            val raw = fetchW0033Json(cleanKey, forceRefresh = true)
            val root = JSONObject(raw)
            val successVal = root.opt("success")?.toString()?.lowercase()
            if (successVal != "true") {
                return@withContext Result.failure(IllegalStateException("氣象署 API 回傳 success=$successVal"))
            }
            val locations = root.optJSONObject("records")?.optJSONArray("location")
            val totalCounties = locations?.length() ?: 0
            var activeCounties = 0
            if (locations != null) {
                for (i in 0 until locations.length()) {
                    val hazards = locations.optJSONObject(i)
                        ?.optJSONObject("hazardConditions")
                        ?.optJSONArray("hazards")
                    if (hazards != null && hazards.length() > 0) {
                        activeCounties++
                    }
                }
            }
            Result.success("氣象署連線成功（全台 $totalCounties 縣市，目前 $activeCounties 縣市有警特報）")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchCountyWeatherAlerts(
        apiKey: String,
        cityNameZh: String,
        userLat: Double,
        userLon: Double
    ): List<RoadAlert> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) return@withContext emptyList()
        val raw = fetchW0033Json(cleanKey, forceRefresh = false)
        parseCountyHazardsJson(raw, cityNameZh, userLat, userLon)
    }

    private fun fetchW0033Json(apiKey: String, forceRefresh: Boolean): String {
        val cacheFile = File(cacheDir, "w_c0033_001.json")
        if (!forceRefresh && cacheFile.exists()) {
            val ageMs = System.currentTimeMillis() - cacheFile.lastModified()
            if (ageMs in 0 until CACHE_TTL_MS) {
                return cacheFile.readText(StandardCharsets.UTF_8)
            }
        }
        val encoded = URLEncoder.encode(apiKey, StandardCharsets.UTF_8.name())
        val url = "$BASE_URL?Authorization=$encoded"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("氣象署 HTTP ${resp.code}: ${body.take(180)}")
            }
            cacheFile.writeText(body, StandardCharsets.UTF_8)
            return body
        }
    }

    companion object {
        private const val BASE_URL = "https://opendata.cwa.gov.tw/api/v1/rest/datastore/W-C0033-001"
        private const val USER_AGENT = "CarrotTWCompanion/1.1"
        private const val CACHE_TTL_MS = 600_000L

        fun parseCountyHazardsJson(
            rawJson: String,
            cityNameZh: String,
            userLat: Double,
            userLon: Double
        ): List<RoadAlert> {
            val normTarget = cityNameZh.trim().replace("臺", "台")
            if (normTarget.isEmpty()) return emptyList()

            val root = JSONObject(rawJson)
            val locations = root.optJSONObject("records")?.optJSONArray("location") ?: return emptyList()
            val out = mutableListOf<RoadAlert>()

            for (i in 0 until locations.length()) {
                val locObj = locations.optJSONObject(i) ?: continue
                val locName = locObj.optString("locationName", "").trim()
                if (locName.replace("臺", "台") != normTarget) continue

                val hazards = locObj.optJSONObject("hazardConditions")?.optJSONArray("hazards") ?: continue
                for (j in 0 until hazards.length()) {
                    val hz = hazards.optJSONObject(j) ?: continue
                    val info = hz.optJSONObject("info") ?: continue
                    val phenomena = info.optString("phenomena", "").trim()
                    val significance = info.optString("significance", "").trim()
                    if (phenomena.isEmpty()) continue

                    val validTime = hz.optJSONObject("validTime")
                    val startTime = validTime?.optString("startTime", "")?.trim().orEmpty()
                    val endTime = validTime?.optString("endTime", "")?.trim().orEmpty()
                    val label = "${phenomena}${significance}"

                    val severity = if (
                        listOf("豪雨", "大雷雨", "濃霧", "颱風", "強風").any { phenomena.contains(it) || label.contains(it) }
                    ) {
                        AlertSeverity.CRITICAL
                    } else {
                        AlertSeverity.WARNING
                    }

                    val timeSummary = when {
                        startTime.isNotEmpty() && endTime.isNotEmpty() -> "有效時間：$startTime ～ $endTime"
                        endTime.isNotEmpty() -> "預計持續至：$endTime"
                        else -> "請留意天候變化與能見度"
                    }

                    out += RoadAlert(
                        id = "CWA-${normTarget}-${phenomena}-${startTime}",
                        sourceLabel = "氣象署特報",
                        title = "${cityNameZh} $label",
                        description = "${cityNameZh}發布${label}（${timeSummary}），路面濕滑或視線不佳時請隨時準備接管",
                        roadName = cityNameZh,
                        direction = "",
                        latitude = userLat,
                        longitude = userLon,
                        distanceMeters = 0.0,
                        severity = severity,
                        updatedAt = startTime
                    )
                }
            }
            return out
        }
    }
}
