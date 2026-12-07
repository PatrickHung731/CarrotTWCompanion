package tw.pat.carrottw.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import tw.pat.carrottw.model.CommaDestination
import tw.pat.carrottw.model.CommaStatus
import java.util.concurrent.TimeUnit

class CommaClient(baseClient: OkHttpClient) {
    private val client = baseClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun baseUrl(ip: String, port: Int): String {
        val cleanIp = ip.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        return "http://$cleanIp:$port"
    }

    suspend fun getDestination(ip: String, port: Int = 7000): CommaStatus = withContext(Dispatchers.IO) {
        val url = "${baseUrl(ip, port)}/api/navigation/destination"
        val req = Request.Builder().url(url).get().build()
        try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext CommaStatus(false, null, false, false, "車機回應 HTTP ${resp.code}")
                }
                val obj = JSONObject(raw)
                val destObj = obj.optJSONObject("destination")
                val dest = if (destObj != null) {
                    CommaDestination(
                        latitude = destObj.getDouble("latitude"),
                        longitude = destObj.getDouble("longitude"),
                        placeName = destObj.optString("place_name", "目的地")
                    )
                } else null
                val mapReady = obj.optBoolean("map_ready", false)
                val keyConfigured = obj.optBoolean("key_configured", false)
                val msg = when {
                    !keyConfigured -> "已連線，但車機尚未設定 MapboxPublicKey"
                    dest != null -> "已連線（導航目的地：${dest.placeName}）"
                    else -> "已連線（目前無導航行程）"
                }
                CommaStatus(true, dest, mapReady, keyConfigured, msg)
            }
        } catch (e: Exception) {
            CommaStatus(false, null, false, false, "無法連線車機 (${e.javaClass.simpleName}: ${e.message ?: "逾時"})")
        }
    }

    suspend fun setDestination(
        ip: String,
        port: Int = 7000,
        latitude: Double,
        longitude: Double,
        placeName: String
    ): CommaStatus = withContext(Dispatchers.IO) {
        val url = "${baseUrl(ip, port)}/api/navigation/destination"
        val payload = JSONObject().apply {
            put("latitude", latitude)
            put("longitude", longitude)
            put("place_name", placeName.take(256))
        }
        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext CommaStatus(false, null, false, false, "傳送失敗 HTTP ${resp.code}: $body")
                }
            }
            // Read back from comma device to verify persistence in NavDestinationTemporary
            val verified = getDestination(ip, port)
            if (verified.reachable && verified.destination != null) {
                verified.copy(message = "已送達車機並回讀確認：${verified.destination.placeName}")
            } else {
                verified
            }
        } catch (e: Exception) {
            CommaStatus(false, null, false, false, "傳送失敗 (${e.message ?: "網路錯誤"})")
        }
    }

    suspend fun clearDestination(ip: String, port: Int = 7000): CommaStatus = withContext(Dispatchers.IO) {
        val url = "${baseUrl(ip, port)}/api/navigation/destination"
        val req = Request.Builder().url(url).delete().build()
        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext CommaStatus(false, null, false, false, "清除失敗 HTTP ${resp.code}")
                }
            }
            getDestination(ip, port)
        } catch (e: Exception) {
            CommaStatus(false, null, false, false, "清除失敗 (${e.message ?: "網路錯誤"})")
        }
    }
}
