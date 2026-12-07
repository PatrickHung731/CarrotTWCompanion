package tw.pat.carrottw.ui

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import tw.pat.carrottw.R
import tw.pat.carrottw.bridge.GoogleMapsParser
import tw.pat.carrottw.model.ParsedDestination
import tw.pat.carrottw.service.AlertRepository

class ShareDestinationActivity : AppCompatActivity() {
    private lateinit var repo: AlertRepository
    private lateinit var tvPlaceName: TextView
    private lateinit var tvCoords: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnConfirmSend: MaterialButton
    private var parsedDestination: ParsedDestination? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_share_destination)
        repo = AlertRepository.get(this)

        tvPlaceName = findViewById(R.id.tvSharePlaceName)
        tvCoords = findViewById(R.id.tvShareCoords)
        tvStatus = findViewById(R.id.tvShareStatus)
        btnConfirmSend = findViewById(R.id.btnShareConfirmSend)

        findViewById<MaterialButton>(R.id.btnShareClose).setOnClickListener { finish() }
        btnConfirmSend.setOnClickListener { sendToComma() }

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        val raw = when (incoming?.action) {
            Intent.ACTION_SEND -> incoming.getStringExtra(Intent.EXTRA_TEXT)
                ?: incoming.getStringExtra(Intent.EXTRA_SUBJECT)
            Intent.ACTION_VIEW -> incoming.dataString
            else -> null
        }.orEmpty()

        if (raw.isBlank()) {
            tvPlaceName.text = "未收到地點連結"
            tvStatus.text = "請從 Google Maps 點選「分享」並選擇本 App。"
            btnConfirmSend.isEnabled = false
            return
        }

        tvPlaceName.text = "正在展開並解析 Google Maps 座標..."
        tvCoords.text = ""
        tvStatus.text = ""
        btnConfirmSend.isEnabled = false

        lifecycleScope.launch {
            val parsed = GoogleMapsParser.resolveShareText(raw, repo.httpClient)
            parsedDestination = parsed
            if (parsed == null) {
                tvPlaceName.text = "無法解析精準座標"
                tvStatus.text = "分享內容缺少座標資訊，請確認是地點或座標分享：\n${raw.take(180)}"
                btnConfirmSend.isEnabled = false
            } else {
                tvPlaceName.text = parsed.placeName
                tvCoords.text = String.format("緯度 %.6f, 經度 %.6f", parsed.latitude, parsed.longitude)
                tvStatus.text = "目標車機：${repo.prefs.commaIp}:${repo.prefs.commaPort}\n按下「傳送至車機」即可寫入 Mapbox 導航目的地。"
                btnConfirmSend.isEnabled = true
            }
        }
    }

    private fun sendToComma() {
        val dest = parsedDestination ?: return
        btnConfirmSend.isEnabled = false
        tvStatus.text = "正在傳送至車機 ${repo.prefs.commaIp}:${repo.prefs.commaPort}..."
        lifecycleScope.launch {
            val res = repo.commaClient.setDestination(
                ip = repo.prefs.commaIp,
                port = repo.prefs.commaPort,
                latitude = dest.latitude,
                longitude = dest.longitude,
                placeName = dest.placeName
            )
            tvStatus.text = res.message
            if (res.reachable && res.destination != null) {
                repo.prefs.addHistory(res.destination)
            } else {
                btnConfirmSend.isEnabled = true
            }
        }
    }
}
