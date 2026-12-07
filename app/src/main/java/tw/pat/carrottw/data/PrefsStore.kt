package tw.pat.carrottw.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import tw.pat.carrottw.model.CommaDestination

class PrefsStore(context: Context) {
    private val prefs = context.getSharedPreferences("carrot_tw_prefs", Context.MODE_PRIVATE)

    var commaIp: String
        get() = prefs.getString("comma_ip", "192.168.0.11") ?: "192.168.0.11"
        set(value) { prefs.edit().putString("comma_ip", value.trim().ifEmpty { "192.168.0.11" }).apply() }

    var commaPort: Int
        get() = prefs.getInt("comma_port", 7000)
        set(value) { prefs.edit().putInt("comma_port", value).apply() }

    var tdxClientId: String
        get() = prefs.getString("tdx_client_id", "") ?: ""
        set(value) { prefs.edit().putString("tdx_client_id", value.trim()).apply() }

    var tdxClientSecret: String
        get() = prefs.getString("tdx_client_secret", "") ?: ""
        set(value) { prefs.edit().putString("tdx_client_secret", value.trim()).apply() }

    var cwaApiKey: String
        get() = prefs.getString("cwa_api_key", "") ?: ""
        set(value) { prefs.edit().putString("cwa_api_key", value.trim()).apply() }

    var alertRadiusMeters: Int
        get() = prefs.getInt("alert_radius_m", 9000).coerceIn(500, 30_000)
        set(value) { prefs.edit().putInt("alert_radius_m", value.coerceIn(500, 30_000)).apply() }

    var ttsEnabled: Boolean
        get() = prefs.getBoolean("tts_enabled", true)
        set(value) { prefs.edit().putBoolean("tts_enabled", value).apply() }

    var cmsEnabled: Boolean
        get() = prefs.getBoolean("cms_enabled", true)
        set(value) { prefs.edit().putBoolean("cms_enabled", value).apply() }

    var sameDirectionOnly: Boolean
        get() = prefs.getBoolean("same_direction_only", true)
        set(value) { prefs.edit().putBoolean("same_direction_only", value).apply() }

    var weatherEnabled: Boolean
        get() = prefs.getBoolean("weather_enabled", true)
        set(value) { prefs.edit().putBoolean("weather_enabled", value).apply() }

    var carAudioRoutingEnabled: Boolean
        get() = prefs.getBoolean("car_audio_routing", true)
        set(value) { prefs.edit().putBoolean("car_audio_routing", value).apply() }

    fun getHistory(): List<CommaDestination> {
        val raw = prefs.getString("dest_history_json", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                CommaDestination(
                    latitude = obj.getDouble("latitude"),
                    longitude = obj.getDouble("longitude"),
                    placeName = obj.optString("place_name", "目的地")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addHistory(dest: CommaDestination) {
        val current = getHistory().filterNot {
            it.placeName == dest.placeName &&
                kotlin.math.abs(it.latitude - dest.latitude) < 0.0005 &&
                kotlin.math.abs(it.longitude - dest.longitude) < 0.0005
        }
        val updated = (listOf(dest) + current).take(10)
        val arr = JSONArray()
        updated.forEach { d ->
            arr.put(JSONObject().apply {
                put("latitude", d.latitude)
                put("longitude", d.longitude)
                put("place_name", d.placeName)
            })
        }
        prefs.edit().putString("dest_history_json", arr.toString()).apply()
    }
}
