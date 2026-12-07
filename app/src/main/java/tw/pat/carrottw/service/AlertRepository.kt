package tw.pat.carrottw.service

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import tw.pat.carrottw.bridge.CommaClient
import tw.pat.carrottw.cwa.CwaClient
import tw.pat.carrottw.data.PrefsStore
import tw.pat.carrottw.geo.TaiwanCityResolver
import tw.pat.carrottw.model.AlertRuntimeState
import tw.pat.carrottw.model.LocationSnapshot
import tw.pat.carrottw.model.RoadAlert
import tw.pat.carrottw.tdx.TdxClient
import java.util.concurrent.ConcurrentHashMap

class AlertRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    val httpClient = OkHttpClient()
    val prefs = PrefsStore(appContext)
    val tdxClient = TdxClient(appContext, httpClient)
    val cwaClient = CwaClient(appContext, httpClient)
    val commaClient = CommaClient(httpClient)

    private val _state = MutableStateFlow(AlertRuntimeState())
    val state: StateFlow<AlertRuntimeState> = _state.asStateFlow()

    private val spokenTimestamps = ConcurrentHashMap<String, Long>()

    fun setServiceRunning(running: Boolean, message: String? = null) {
        _state.update {
            it.copy(
                serviceRunning = running,
                statusMessage = message ?: if (running) "預警服務運行中，等待定位..." else "預警服務已停止"
            )
        }
    }

    fun updateLocation(loc: LocationSnapshot) {
        val city = TaiwanCityResolver.resolve(loc.latitude, loc.longitude)
        _state.update {
            it.copy(
                location = loc,
                cityCode = city.code,
                cityNameZh = city.nameZh
            )
        }
    }

    fun updateAlerts(alerts: List<RoadAlert>, statusMsg: String, backoffMsg: String?) {
        _state.update {
            it.copy(
                alerts = alerts,
                statusMessage = statusMsg,
                backoffMessage = backoffMsg,
                lastUpdatedEpochMs = System.currentTimeMillis()
            )
        }
    }

    fun updateStatusOnly(statusMsg: String, backoffMsg: String? = null) {
        _state.update {
            it.copy(
                statusMessage = statusMsg,
                backoffMessage = backoffMsg ?: it.backoffMessage
            )
        }
    }

    fun shouldSpeakAlert(
        eventId: String,
        nowMs: Long = System.currentTimeMillis(),
        cooldownMs: Long = 600_000L
    ): Boolean {
        val last = spokenTimestamps[eventId]
        if (last != null && nowMs - last < cooldownMs) {
            return false
        }
        spokenTimestamps[eventId] = nowMs
        if (spokenTimestamps.size > 200) {
            val cutoff = nowMs - 1_200_000L
            spokenTimestamps.entries.removeIf { it.value < cutoff }
        }
        return true
    }

    companion object {
        @Volatile
        private var instance: AlertRepository? = null

        fun get(context: Context): AlertRepository {
            return instance ?: synchronized(this) {
                instance ?: AlertRepository(context).also { instance = it }
            }
        }
    }
}
