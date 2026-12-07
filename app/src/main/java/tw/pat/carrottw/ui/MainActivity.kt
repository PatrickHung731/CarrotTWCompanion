package tw.pat.carrottw.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.launch
import tw.pat.carrottw.R
import tw.pat.carrottw.bridge.GoogleMapsParser
import tw.pat.carrottw.geo.GeoUtils
import tw.pat.carrottw.geo.TaiwanCityResolver
import tw.pat.carrottw.model.CommaDestination
import tw.pat.carrottw.model.ParkingSpot
import tw.pat.carrottw.service.AlertRepository
import tw.pat.carrottw.service.TrafficAlertService
import tw.pat.carrottw.tdx.TdxClient
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var repo: AlertRepository
    private lateinit var alertAdapter: AlertAdapter
    private lateinit var parkingAdapter: ParkingAdapter

    private lateinit var tvHeaderStatus: TextView
    private lateinit var btnToggleService: MaterialButton
    private lateinit var tvAlertsSummary: TextView
    private lateinit var tvParkingStatus: TextView
    private lateinit var tvCommaDestStatus: TextView
    private lateinit var etManualShareInput: EditText
    private lateinit var llHistoryContainer: LinearLayout

    private lateinit var tvDrivingLockNotice: TextView
    private lateinit var etCommaIp: EditText
    private lateinit var etTdxClientId: EditText
    private lateinit var etTdxClientSecret: EditText
    private lateinit var etCwaApiKey: EditText
    private lateinit var etAlertRadius: EditText
    private lateinit var swTtsEnabled: SwitchMaterial
    private lateinit var swSameDirectionOnly: SwitchMaterial
    private lateinit var swWeatherEnabled: SwitchMaterial
    private lateinit var swCarAudioRouting: SwitchMaterial
    private lateinit var swCmsEnabled: SwitchMaterial
    private lateinit var btnSaveSettings: MaterialButton
    private lateinit var tvTestResult: TextView

    private var previewTts: TextToSpeech? = null
    private var previewFocusReq: AudioFocusRequest? = null

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        val fine = granted[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarse = granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fine || coarse) {
            startAlertService(TrafficAlertService.ACTION_START)
        } else {
            Toast.makeText(this, "需要定位權限才能查詢前方路況預警", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        repo = AlertRepository.get(this)

        bindViews()
        setupTabs()
        setupActions()
        loadSettingsIntoFields()
        renderHistory()
        observeRuntimeState()
    }

    private fun bindViews() {
        tvHeaderStatus = findViewById(R.id.tvHeaderStatus)
        btnToggleService = findViewById(R.id.btnToggleService)
        tvAlertsSummary = findViewById(R.id.tvAlertsSummary)
        tvParkingStatus = findViewById(R.id.tvParkingStatus)
        tvCommaDestStatus = findViewById(R.id.tvCommaDestStatus)
        etManualShareInput = findViewById(R.id.etManualShareInput)
        llHistoryContainer = findViewById(R.id.llHistoryContainer)

        tvDrivingLockNotice = findViewById(R.id.tvDrivingLockNotice)
        etCommaIp = findViewById(R.id.etCommaIp)
        etTdxClientId = findViewById(R.id.etTdxClientId)
        etTdxClientSecret = findViewById(R.id.etTdxClientSecret)
        etCwaApiKey = findViewById(R.id.etCwaApiKey)
        etAlertRadius = findViewById(R.id.etAlertRadius)
        swTtsEnabled = findViewById(R.id.swTtsEnabled)
        swSameDirectionOnly = findViewById(R.id.swSameDirectionOnly)
        swWeatherEnabled = findViewById(R.id.swWeatherEnabled)
        swCarAudioRouting = findViewById(R.id.swCarAudioRouting)
        swCmsEnabled = findViewById(R.id.swCmsEnabled)
        btnSaveSettings = findViewById(R.id.btnSaveSettings)
        tvTestResult = findViewById(R.id.tvTestResult)

        val rvAlerts = findViewById<RecyclerView>(R.id.rvAlerts)
        rvAlerts.layoutManager = LinearLayoutManager(this)
        alertAdapter = AlertAdapter()
        rvAlerts.adapter = alertAdapter

        val rvParking = findViewById<RecyclerView>(R.id.rvParking)
        rvParking.layoutManager = LinearLayoutManager(this)
        parkingAdapter = ParkingAdapter(
            onSendToComma = { spot -> sendParkingToComma(spot) },
            onOpenGoogleMaps = { spot -> openInGoogleMaps(spot.latitude, spot.longitude, spot.name) }
        )
        rvParking.adapter = parkingAdapter
    }

    private fun setupTabs() {
        val pageAlerts = findViewById<View>(R.id.pageAlerts)
        val pageParking = findViewById<View>(R.id.pageParking)
        val pageCommaNav = findViewById<View>(R.id.pageCommaNav)
        val pageSettings = findViewById<View>(R.id.pageSettings)
        val bottomNav = findViewById<BottomNavigationView>(R.id.bottomNav)

        bottomNav.setOnItemSelectedListener { item ->
            pageAlerts.visibility = if (item.itemId == R.id.nav_alerts) View.VISIBLE else View.GONE
            pageParking.visibility = if (item.itemId == R.id.nav_parking) View.VISIBLE else View.GONE
            pageCommaNav.visibility = if (item.itemId == R.id.nav_comma) View.VISIBLE else View.GONE
            pageSettings.visibility = if (item.itemId == R.id.nav_settings) View.VISIBLE else View.GONE
            if (item.itemId == R.id.nav_comma) {
                refreshCommaStatus()
            }
            true
        }
    }

    private fun setupActions() {
        btnToggleService.setOnClickListener {
            if (repo.state.value.serviceRunning) {
                startAlertService(TrafficAlertService.ACTION_STOP)
            } else {
                ensurePermissionsAndStart()
            }
        }

        findViewById<MaterialButton>(R.id.btnRefreshAlerts).setOnClickListener {
            if (repo.state.value.serviceRunning) {
                startAlertService(TrafficAlertService.ACTION_REFRESH_NOW)
            } else {
                ensurePermissionsAndStart()
            }
        }

        findViewById<MaterialButton>(R.id.btnParkingNearMe).setOnClickListener {
            val loc = repo.state.value.location
            if (loc == null) {
                tvParkingStatus.text = "尚未取得手機定位，請先啟動上方預警服務或開啟 GPS"
                return@setOnClickListener
            }
            queryCityParking(loc.latitude, loc.longitude, "目前位置附近")
        }

        findViewById<MaterialButton>(R.id.btnParkingNearDest).setOnClickListener {
            lifecycleScope.launch {
                tvParkingStatus.text = "正在讀取車機目的地..."
                val status = repo.commaClient.getDestination(repo.prefs.commaIp, repo.prefs.commaPort)
                val dest = status.destination
                if (!status.reachable || dest == null) {
                    tvParkingStatus.text = "無法取得車機目的地：${status.message}"
                } else {
                    queryCityParking(dest.latitude, dest.longitude, "車機目的地「${dest.placeName}」附近")
                }
            }
        }

        findViewById<MaterialButton>(R.id.btnParkingFreeway).setOnClickListener {
            queryFreewayServiceAreas()
        }

        findViewById<MaterialButton>(R.id.btnRefreshComma).setOnClickListener {
            refreshCommaStatus()
        }

        findViewById<MaterialButton>(R.id.btnClearComma).setOnClickListener {
            lifecycleScope.launch {
                tvCommaDestStatus.text = "正在清除車機導航..."
                val res = repo.commaClient.clearDestination(repo.prefs.commaIp, repo.prefs.commaPort)
                tvCommaDestStatus.text = res.message
            }
        }

        findViewById<MaterialButton>(R.id.btnSendManualDest).setOnClickListener {
            val raw = etManualShareInput.text.toString()
            if (raw.isBlank()) {
                Toast.makeText(this, "請貼上 Google Maps 分享文字或座標", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            lifecycleScope.launch {
                tvCommaDestStatus.text = "正在解析目的地座標..."
                val parsed = GoogleMapsParser.resolveShareText(raw, repo.httpClient)
                if (parsed == null) {
                    tvCommaDestStatus.text = "無法從貼上的內容解析出有效座標"
                    return@launch
                }
                val res = repo.commaClient.setDestination(
                    ip = repo.prefs.commaIp,
                    port = repo.prefs.commaPort,
                    latitude = parsed.latitude,
                    longitude = parsed.longitude,
                    placeName = parsed.placeName
                )
                tvCommaDestStatus.text = res.message
                if (res.reachable && res.destination != null) {
                    repo.prefs.addHistory(res.destination)
                    renderHistory()
                }
            }
        }

        btnSaveSettings.setOnClickListener {
            if ((repo.state.value.location?.speedKmh ?: 0f) > 10f) {
                Toast.makeText(this, "行駛中（>10 km/h）已鎖定設定變更，請停車後操作", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            repo.prefs.commaIp = etCommaIp.text.toString()
            repo.prefs.tdxClientId = etTdxClientId.text.toString()
            repo.prefs.tdxClientSecret = etTdxClientSecret.text.toString()
            repo.prefs.cwaApiKey = etCwaApiKey.text.toString()
            repo.prefs.alertRadiusMeters = etAlertRadius.text.toString().toIntOrNull() ?: 9000
            repo.prefs.ttsEnabled = swTtsEnabled.isChecked
            repo.prefs.sameDirectionOnly = swSameDirectionOnly.isChecked
            repo.prefs.weatherEnabled = swWeatherEnabled.isChecked
            repo.prefs.carAudioRoutingEnabled = swCarAudioRouting.isChecked
            repo.prefs.cmsEnabled = swCmsEnabled.isChecked
            Toast.makeText(this, "設定已儲存（僅存本機）", Toast.LENGTH_SHORT).show()
        }

        findViewById<MaterialButton>(R.id.btnTestTdx).setOnClickListener {
            val cid = etTdxClientId.text.toString()
            val csec = etTdxClientSecret.text.toString()
            lifecycleScope.launch {
                tvTestResult.text = "正在測試 TDX OAuth 與即時 API..."
                val r = repo.tdxClient.testConnection(cid, csec)
                tvTestResult.text = r.fold(
                    onSuccess = { it },
                    onFailure = { "TDX 測試失敗：${it.message}" }
                )
            }
        }

        findViewById<MaterialButton>(R.id.btnTestComma).setOnClickListener {
            val ip = etCommaIp.text.toString().ifBlank { repo.prefs.commaIp }
            lifecycleScope.launch {
                tvTestResult.text = "正在測試車機 $ip:7000 ..."
                val status = repo.commaClient.getDestination(ip, repo.prefs.commaPort)
                tvTestResult.text = status.message
            }
        }

        findViewById<MaterialButton>(R.id.btnTestCwa).setOnClickListener {
            val key = etCwaApiKey.text.toString()
            lifecycleScope.launch {
                tvTestResult.text = "正在測試中央氣象署 API..."
                val r = repo.cwaClient.testConnection(key)
                tvTestResult.text = r.fold(
                    onSuccess = { it },
                    onFailure = { "氣象署測試失敗：${it.message}" }
                )
            }
        }

        findViewById<MaterialButton>(R.id.btnTestVoice).setOnClickListener {
            speakNavigationPreview(swCarAudioRouting.isChecked)
        }
    }

    private fun observeRuntimeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repo.state.collect { state ->
                    btnToggleService.text = if (state.serviceRunning) "停止背景路況預警" else "啟動背景路況預警"
                    val locText = state.location?.let {
                        "${state.cityNameZh} • ${it.speedKmh.toInt()} km/h"
                    } ?: "未定位"
                    tvHeaderStatus.text = "$locText｜${state.statusMessage}"
                    val backoff = state.backoffMessage?.let { "\n$it" } ?: ""
                    tvAlertsSummary.text = "${state.statusMessage}$backoff"
                    alertAdapter.submitList(state.alerts)

                    val drivingLocked = (state.location?.speedKmh ?: 0f) > 10f
                    tvDrivingLockNotice.visibility = if (drivingLocked) View.VISIBLE else View.GONE
                    btnSaveSettings.isEnabled = !drivingLocked
                }
            }
        }
    }

    private fun queryCityParking(lat: Double, lon: Double, label: String) {
        val cid = repo.prefs.tdxClientId
        val csec = repo.prefs.tdxClientSecret
        if (cid.isBlank() || csec.isBlank()) {
            tvParkingStatus.text = "請先在「設定」填入 TDX Client Id 與 Secret"
            return
        }
        val city = TaiwanCityResolver.resolve(lat, lon)
        lifecycleScope.launch {
            tvParkingStatus.text = "正在查詢「$label」（${city.nameZh}）停車場..."
            try {
                val spots = repo.tdxClient.fetchCityParking(cid, csec, city.code, lat, lon)
                parkingAdapter.submitList(spots)
                tvParkingStatus.text = "$label（${city.nameZh}）：共找到 ${spots.size} 筆近距離停車場"
            } catch (e: TdxClient.RateLimitException) {
                tvParkingStatus.text = e.message
            } catch (e: Exception) {
                tvParkingStatus.text = "查詢失敗：${e.message}"
            }
        }
    }

    private fun queryFreewayServiceAreas() {
        val cid = repo.prefs.tdxClientId
        val csec = repo.prefs.tdxClientSecret
        if (cid.isBlank() || csec.isBlank()) {
            tvParkingStatus.text = "請先在「設定」填入 TDX Client Id 與 Secret"
            return
        }
        val loc = repo.state.value.location
        val lat = loc?.latitude ?: 25.0375
        val lon = loc?.longitude ?: 121.5637
        lifecycleScope.launch {
            tvParkingStatus.text = "正在查詢國道服務區即時剩餘車位..."
            try {
                val spots = repo.tdxClient.fetchFreewayServiceAreaParking(cid, csec, lat, lon)
                parkingAdapter.submitList(spots)
                tvParkingStatus.text = "國道服務區：共取得 ${spots.size} 處（依距離排序）"
            } catch (e: TdxClient.RateLimitException) {
                tvParkingStatus.text = e.message
            } catch (e: Exception) {
                tvParkingStatus.text = "查詢失敗：${e.message}"
            }
        }
    }

    private fun sendParkingToComma(spot: ParkingSpot) {
        lifecycleScope.launch {
            val res = repo.commaClient.setDestination(
                ip = repo.prefs.commaIp,
                port = repo.prefs.commaPort,
                latitude = spot.latitude,
                longitude = spot.longitude,
                placeName = spot.name
            )
            Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
            if (res.reachable && res.destination != null) {
                repo.prefs.addHistory(res.destination)
                renderHistory()
            }
        }
    }

    private fun openInGoogleMaps(lat: Double, lon: Double, label: String) {
        val uri = Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(label)})")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.google.android.apps.maps")
        }
        if (intent.resolveActivity(packageManager) != null) {
            startActivity(intent)
        } else {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        }
    }

    private fun refreshCommaStatus() {
        lifecycleScope.launch {
            tvCommaDestStatus.text = "正在連線車機 ${repo.prefs.commaIp}:7000..."
            val status = repo.commaClient.getDestination(repo.prefs.commaIp, repo.prefs.commaPort)
            tvCommaDestStatus.text = if (status.destination != null) {
                "${status.message}\n座標：${String.format("%.5f, %.5f", status.destination.latitude, status.destination.longitude)}"
            } else {
                status.message
            }
        }
    }

    private fun renderHistory() {
        llHistoryContainer.removeAllViews()
        val history = repo.prefs.getHistory()
        if (history.isEmpty()) {
            val tv = TextView(this).apply {
                text = "尚無傳送紀錄"
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 13f
            }
            llHistoryContainer.addView(tv)
            return
        }
        history.forEach { item ->
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "${item.placeName} (${String.format("%.4f, %.4f", item.latitude, item.longitude)})"
                setOnClickListener {
                    lifecycleScope.launch {
                        val res = repo.commaClient.setDestination(
                            repo.prefs.commaIp,
                            repo.prefs.commaPort,
                            item.latitude,
                            item.longitude,
                            item.placeName
                        )
                        tvCommaDestStatus.text = res.message
                    }
                }
            }
            llHistoryContainer.addView(btn)
        }
    }

    private fun loadSettingsIntoFields() {
        etCommaIp.setText(repo.prefs.commaIp)
        etTdxClientId.setText(repo.prefs.tdxClientId)
        etTdxClientSecret.setText(repo.prefs.tdxClientSecret)
        etCwaApiKey.setText(repo.prefs.cwaApiKey)
        etAlertRadius.setText(repo.prefs.alertRadiusMeters.toString())
        swTtsEnabled.isChecked = repo.prefs.ttsEnabled
        swSameDirectionOnly.isChecked = repo.prefs.sameDirectionOnly
        swWeatherEnabled.isChecked = repo.prefs.weatherEnabled
        swCarAudioRouting.isChecked = repo.prefs.carAudioRoutingEnabled
        swCmsEnabled.isChecked = repo.prefs.cmsEnabled
    }

    private fun speakNavigationPreview(useNavChannel: Boolean) {
        tvTestResult.text = "正在初始化繁中語音測試（${if (useNavChannel) "導航語音通道" else "一般媒體通道"}）..."
        previewTts?.stop()
        previewTts?.shutdown()
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        previewFocusReq?.let { am?.abandonAudioFocusRequest(it) }
        previewFocusReq = null

        val usage = if (useNavChannel) {
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        } else {
            AudioAttributes.USAGE_MEDIA
        }
        val attrs = AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        previewTts = TextToSpeech(this) { status ->
            runOnUiThread {
                if (status != TextToSpeech.SUCCESS) {
                    tvTestResult.text = "語音引擎初始化失敗（請檢查手機系統 TTS 設定）"
                    return@runOnUiThread
                }
                val tts = previewTts ?: return@runOnUiThread
                val langRes = tts.setLanguage(Locale.TRADITIONAL_CHINESE)
                if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tvTestResult.text = "手機尚未安裝繁體中文語音資料，請到系統「文字轉語音輸出」下載中文語音"
                    return@runOnUiThread
                }
                tts.setAudioAttributes(attrs)
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        previewFocusReq?.let { am?.abandonAudioFocusRequest(it) }
                        previewFocusReq = null
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        previewFocusReq?.let { am?.abandonAudioFocusRequest(it) }
                        previewFocusReq = null
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        previewFocusReq?.let { am?.abandonAudioFocusRequest(it) }
                        previewFocusReq = null
                    }
                })
                if (useNavChannel && am != null) {
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener { }
                        .build()
                    previewFocusReq = req
                    am.requestAudioFocus(req)
                }
                tts.speak(
                    "台灣路況車機搭檔語音測試，前方三公里同方向國道事故，請注意車前狀況",
                    TextToSpeech.QUEUE_FLUSH,
                    null,
                    "voice_preview_${System.currentTimeMillis()}"
                )
                tvTestResult.text = "已送出測試語音（${if (useNavChannel) "導航語音通道 / 支援車美仕混音" else "一般媒體通道"}）"
            }
        }
    }

    override fun onDestroy() {
        previewTts?.stop()
        previewTts?.shutdown()
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        previewFocusReq?.let { am?.abandonAudioFocusRequest(it) }
        previewFocusReq = null
        super.onDestroy()
    }

    private fun ensurePermissionsAndStart() {
        val missing = mutableListOf<String>()
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            missing += Manifest.permission.ACCESS_FINE_LOCATION
            missing += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            missing += Manifest.permission.POST_NOTIFICATIONS
        }
        if (missing.isNotEmpty()) {
            permLauncher.launch(missing.toTypedArray())
        } else {
            startAlertService(TrafficAlertService.ACTION_START)
        }
    }

    private fun startAlertService(action: String) {
        val intent = Intent(this, TrafficAlertService::class.java).setAction(action)
        if (action == TrafficAlertService.ACTION_STOP) {
            startService(intent)
        } else {
            ContextCompat.startForegroundService(this, intent)
        }
    }
}
