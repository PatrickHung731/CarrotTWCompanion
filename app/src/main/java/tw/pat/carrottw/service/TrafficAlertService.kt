package tw.pat.carrottw.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tw.pat.carrottw.R
import tw.pat.carrottw.geo.GeoUtils
import tw.pat.carrottw.geo.TaiwanCityResolver
import tw.pat.carrottw.model.AlertSeverity
import tw.pat.carrottw.model.LocationSnapshot
import tw.pat.carrottw.model.RoadAlert
import tw.pat.carrottw.tdx.TdxClient
import tw.pat.carrottw.ui.MainActivity
import java.util.Locale

class TrafficAlertService : Service(), TextToSpeech.OnInitListener {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var repo: AlertRepository
    private var locationManager: LocationManager? = null
    private var pollingJob: Job? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var audioManager: AudioManager? = null
    private var activeFocusRequest: AudioFocusRequest? = null

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            repo.updateLocation(
                LocationSnapshot(
                    latitude = location.latitude,
                    longitude = location.longitude,
                    bearingDeg = if (location.hasBearing()) location.bearing else null,
                    speedKmh = if (location.hasSpeed()) location.speed * 3.6f else 0f,
                    accuracyMeters = location.accuracy,
                    timestampMs = location.time
                )
            )
        }

        @Deprecated("Deprecated in Android API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    override fun onCreate() {
        super.onCreate()
        repo = AlertRepository.get(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        createNotificationChannels()
        tts = TextToSpeech(this, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale.TRADITIONAL_CHINESE)
            ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            tts?.setAudioAttributes(buildSpeechAudioAttributes())
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { abandonSpeechAudioFocus() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { abandonSpeechAudioFocus() }
                override fun onError(utteranceId: String?, errorCode: Int) { abandonSpeechAudioFocus() }
            })
        }
    }

    private fun buildSpeechAudioAttributes(): AudioAttributes {
        val usage = if (repo.prefs.carAudioRoutingEnabled) {
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        } else {
            AudioAttributes.USAGE_MEDIA
        }
        return AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    private fun requestSpeechAudioFocus(attrs: AudioAttributes) {
        val am = audioManager ?: return
        if (!repo.prefs.carAudioRoutingEnabled) return
        activeFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { }
            .build()
        activeFocusRequest = req
        am.requestAudioFocus(req)
    }

    private fun abandonSpeechAudioFocus() {
        val am = audioManager ?: return
        activeFocusRequest?.let {
            am.abandonAudioFocusRequest(it)
            activeFocusRequest = null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfClean()
            return START_NOT_STICKY
        }

        val hasLocationPerm =
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasLocationPerm) {
            repo.setServiceRunning(false, "缺少定位權限，無法啟動背景預警")
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildForegroundNotification("定位與交通部路況監聽中...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID_FG, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIF_ID_FG, notif)
        }

        repo.setServiceRunning(true, "已啟動背景預警，取得定位中...")
        startLocationUpdates()
        startPollingLoop(forceImmediate = intent?.action == ACTION_REFRESH_NOW)
        return START_STICKY
    }

    private fun startLocationUpdates() {
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        locationManager = lm
        try {
            val providers = listOfNotNull(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) {
                    LocationManager.FUSED_PROVIDER
                } else null,
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER else null,
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) LocationManager.NETWORK_PROVIDER else null
            ).distinct()

            providers.forEach { provider ->
                lm.requestLocationUpdates(provider, 3000L, 10f, locationListener)
                val last = lm.getLastKnownLocation(provider)
                if (last != null && repo.state.value.location == null) {
                    locationListener.onLocationChanged(last)
                }
            }
        } catch (_: SecurityException) {
            repo.setServiceRunning(false, "定位權限遭撤銷")
            stopSelf()
        }
    }

    private fun startPollingLoop(forceImmediate: Boolean) {
        if (pollingJob?.isActive == true && !forceImmediate) return
        pollingJob?.cancel()
        pollingJob = serviceScope.launch {
            while (isActive) {
                pollOnce()
                delay(90_000L)
            }
        }
    }

    private suspend fun pollOnce() {
        val cid = repo.prefs.tdxClientId
        val csec = repo.prefs.tdxClientSecret
        val cwaKey = repo.prefs.cwaApiKey
        val tdxConfigured = cid.isNotBlank() && csec.isNotBlank()
        val cwaConfigured = cwaKey.isNotBlank() && repo.prefs.weatherEnabled

        if (!tdxConfigured && !cwaConfigured) {
            repo.updateStatusOnly("請先在「設定」填入 TDX 金鑰或氣象署授權碼")
            return
        }
        val loc = repo.state.value.location
        if (loc == null) {
            repo.updateStatusOnly("等待 GPS 定位訊號...")
            return
        }
        val city = TaiwanCityResolver.resolve(loc.latitude, loc.longitude)
        val radiusM = repo.prefs.alertRadiusMeters.toDouble()
        val includeCms = repo.prefs.cmsEnabled
        val sameDir = repo.prefs.sameDirectionOnly

        val combinedAlerts = mutableListOf<RoadAlert>()
        val notes = mutableListOf<String>()
        var backoffMsg: String? = null

        repo.updateStatusOnly("正在查詢 ${city.nameZh}、國道／省道與氣象特報...", repo.tdxClient.currentBackoffMessage())

        if (tdxConfigured) {
            try {
                combinedAlerts += repo.tdxClient.fetchRoadAlerts(
                    clientId = cid,
                    clientSecret = csec,
                    userLat = loc.latitude,
                    userLon = loc.longitude,
                    userBearingDeg = loc.bearingDeg,
                    userSpeedKmh = loc.speedKmh,
                    cityCode = city.code,
                    radiusMeters = radiusM,
                    includeCms = includeCms,
                    sameDirectionOnly = sameDir
                )
            } catch (e: TdxClient.RateLimitException) {
                backoffMsg = e.message
                notes += "TDX限流"
            } catch (e: Exception) {
                notes += "TDX失敗(${e.message ?: e.javaClass.simpleName})"
            }
        }

        if (cwaConfigured) {
            try {
                combinedAlerts += repo.cwaClient.fetchCountyWeatherAlerts(
                    apiKey = cwaKey,
                    cityNameZh = city.nameZh,
                    userLat = loc.latitude,
                    userLon = loc.longitude
                )
            } catch (e: Exception) {
                notes += "氣象失敗(${e.message ?: e.javaClass.simpleName})"
            }
        }

        val sorted = combinedAlerts
            .distinctBy { it.id }
            .sortedWith(compareByDescending<RoadAlert> { it.severity.rank }.thenBy { it.distanceMeters })
        val dirTag = if (sameDir) "同向" else "雙向"
        val noteSuffix = if (notes.isNotEmpty()) "｜${notes.joinToString("、")}" else ""
        val statusText = "${city.nameZh}｜${dirTag}半徑 ${radiusM.toInt() / 1000} km 共 ${sorted.size} 筆$noteSuffix"
        repo.updateAlerts(sorted, statusText, backoffMsg)
        updateForegroundNotification(statusText)
        announceTopAlerts(sorted)
    }

    private fun announceTopAlerts(alerts: List<RoadAlert>) {
        val candidates = alerts.filter { it.severity != AlertSeverity.INFO || it.distanceMeters <= 2000.0 }
        val toNotify = candidates.filter {
            val cooldown = if (it.id.startsWith("CWA-")) 1_800_000L else 600_000L
            repo.shouldSpeakAlert(it.id, cooldownMs = cooldown)
        }.take(2)
        if (toNotify.isEmpty()) return

        val spokenText = toNotify.joinToString("。") { alert ->
            if (alert.id.startsWith("CWA-")) {
                "氣象提醒，${alert.title}，視線或路面可能受影響，請隨時準備接管"
            } else {
                val dist = GeoUtils.formatDistance(alert.distanceMeters)
                "前方 $dist ${alert.title}，${alert.description.take(45)}"
            }
        }

        if (repo.prefs.ttsEnabled && ttsReady) {
            val attrs = buildSpeechAudioAttributes()
            tts?.setAudioAttributes(attrs)
            requestSpeechAudioFocus(attrs)
            tts?.speak(spokenText, TextToSpeech.QUEUE_ADD, null, "alert_${System.currentTimeMillis()}")
        }
        postHazardNotification(toNotify.first())
    }

    private fun postHazardNotification(alert: RoadAlert) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val intent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val header = if (alert.id.startsWith("CWA-")) {
            "${alert.sourceLabel}｜${alert.title}"
        } else {
            "${alert.sourceLabel}｜${GeoUtils.formatDistance(alert.distanceMeters)} ${alert.title}"
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_HAZARD)
            .setSmallIcon(R.drawable.ic_alert)
            .setContentTitle(header)
            .setContentText(alert.description)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.description))
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(intent)
            .build()
        nm.notify(NOTIF_ID_HAZARD, notif)
    }

    private fun updateForegroundNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID_FG, buildForegroundNotification(text))
    }

    private fun buildForegroundNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, TrafficAlertService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_FG)
            .setSmallIcon(R.drawable.ic_alert)
            .setContentTitle("台灣路況預警運行中")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "停止預警", stopIntent)
            .build()
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val fg = NotificationChannel(CHANNEL_FG, "背景路況監聽", NotificationManager.IMPORTANCE_LOW)
        val hz = NotificationChannel(CHANNEL_HAZARD, "前方路況預警", NotificationManager.IMPORTANCE_HIGH)
        nm.createNotificationChannel(fg)
        nm.createNotificationChannel(hz)
    }

    private fun stopSelfClean() {
        pollingJob?.cancel()
        try {
            locationManager?.removeUpdates(locationListener)
        } catch (_: Exception) {
        }
        repo.setServiceRunning(false, "預警服務已停止")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        pollingJob?.cancel()
        try {
            locationManager?.removeUpdates(locationListener)
        } catch (_: Exception) {
        }
        tts?.stop()
        tts?.shutdown()
        abandonSpeechAudioFocus()
        repo.setServiceRunning(false, "預警服務已停止")
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "tw.pat.carrottw.ACTION_START"
        const val ACTION_STOP = "tw.pat.carrottw.ACTION_STOP"
        const val ACTION_REFRESH_NOW = "tw.pat.carrottw.ACTION_REFRESH_NOW"

        private const val CHANNEL_FG = "traffic_fg"
        private const val CHANNEL_HAZARD = "traffic_hazard"
        private const val NOTIF_ID_FG = 1001
        private const val NOTIF_ID_HAZARD = 1002
    }
}
