# CarrotTWCompanion（台灣交通部預警 ＋ Google Maps 車機傳送橋接）

專為台灣用車環境與 `comma four`（`TonyBinheWu/sunnypilot:carrot-wip`）設計的純手機端輔助應用，**零改動車機原始碼、零發送 CAN 控制命令**，全部以駕駛安全為第一考量。

## 主要功能

1. **交通部 TDX 全道路即時路況預警**
   - 整合國道（Freeway）、省道／快速公路（Highway）與目前 GPS 所在縣市即時道路事件（事故、施工、散落物、封閉與壅塞），並支援選用國道 CMS 資訊可變標誌即時看板文字。
   - 依行駛車速與航向（Haversine 距離＋前方 ±65° 視錐或 400m 內鄰近過濾）篩選前方路況，透過繁中語音（`zh-TW` TTS）與高優先權通知播報（每筆事件 10 分鐘冷卻，避免洗版）。
   - 背景前景服務（`FOREGROUND_SERVICE_LOCATION`）支援全螢幕開著 Google Maps 導航時持續語音預警。
   - 全域序列化請求節流（間隔 ≥ 3 秒）＋ HTTP 429 指數退避（30s → 60s → 120s）。

2. **交通部 TDX 即時停車場剩餘車位**
   - 支援各縣市路外停車場、國道服務區停車場與觀光景點停車場，靜態資料本機快取 24 小時、剩餘車位冷卻 60 秒。
   - 可選擇「依目前位置」或「依車機目前導航目的地」搜尋附近停車場，一鍵送至車機 Mapbox 導航或開啟手機 Google Maps。

3. **Google Maps 分享 → 一鍵送達車機 Mapbox 導航**
   - 在 Google Maps 搜尋任何台灣店家或地址 → 點「分享」→ 選擇 **CarrotTWCompanion**，自動展開 `maps.app.goo.gl` / `goo.gl/maps` 短網址，優先擷取精準釘選座標（`!3d/!4d`），一鍵傳送至車機 `http://<IP>:7000/api/navigation/destination` 並回讀確認。
   - 車速 > 10 km/h 自動鎖定設定修改，確保行車安全。

---

## 雲端編譯與安裝（GitHub Actions）

1. 在 GitHub（`PatrickHung731`）建立一個空倉庫 `CarrotTWCompanion`（建議設為 Private 即可）。
2. 將本專案 `push` 至 `main` 分支：
   ```powershell
   cd d:\CarrotTWCompanion
   git remote add origin git@github.com:PatrickHung731/CarrotTWCompanion.git
   git push -u origin main
   ```
3. 進入 GitHub 倉庫的 **Actions → Build Android APK**，等待約 2 分鐘完成後，在頁面下方 **Artifacts** 下載 `CarrotTWCompanion-APK`（內含 `CarrotTWCompanion-debug.apk` 與 `SHA256SUMS.txt`）。
4. 將 APK 傳入手機安裝，進入 App 的 **「設定」** 頁貼入你的 TDX `Client ID`、`Client Secret` 與車機 IP（預設 `192.168.0.11`、埠 `7000`），點選「測試 TDX 連線」與「測試車機連線」即可上路使用。

> **安全提醒**：絕對不要把任何 API Key 或 Secret 放進 Git 倉庫；TDX 金鑰僅儲存在你手機的私有 `SharedPreferences` 中。
