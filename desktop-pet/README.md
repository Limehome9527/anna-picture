# 杏奈手機桌寵 — 架構方交付說明

Android 懸浮桌寵：角色常駐其他 App 上層，會待機/走動/被拖曳，點她跳對話框說話。
動畫與台詞全部本地執行，不連網、不呼叫 AI。規格書：`anna-desktop-pet-spec.md`（素材方提供）。

本交付為**假素材半成品**：程式功能完整，圖片是程式產生的 placeholder（圖上標 PLACEHOLDER），
台詞是假台詞。素材方把真素材覆蓋進對應資料夾後重新打包即為完成版，**不需改程式**。

## 建置

- Android Studio：開啟本資料夾即可（建議 Hedgehog 2023.1.1 以後，內建 JDK 17）。
- 或命令列：`./gradlew assembleDebug`（需 JDK 17、Android SDK platform 34 / build-tools 34）。
- compileSdk / targetSdk 34，minSdk 26（Android 8.0+）。
- 零第三方相依：只用 Android framework + Kotlin stdlib，APK 小、建置快。
- applicationId：`com.annapet`（要改的話改 `app/build.gradle.kts` 一處即可，
  注意改了之後外部素材目錄路徑跟著變）。

產出：`app/build/outputs/apk/debug/app-debug.apk`（debug 簽名，可直接安裝測試；
正式發佈請自行產生 keystore 簽 release）。

## 架構

```
app/src/main/java/com/annapet/
  MainActivity.kt            設定頁：權限引導/控制/衣櫥/匯入/通知連動設定（UI 程式建立）
  PetService.kt              前景服務 + 懸浮窗 + 行為狀態機（待機/走動/拖曳物理/點擊/情境）
  AssetRepository.kt         素材載入：zip 包 > 散檔 > assets，LRU 快取，缺圖 fallback default 組
  Importer.kt                SAF 匯入 + import/ 掃描，zip 安全驗證（防 zip slip、50MB 上限）
  AnnaNotificationListener.kt 本體通知連動（只讀指定 package，其餘不讀不存）
  Prefs.kt                   全部使用者設定
tools/make_placeholders.py   假素材產生器（真素材到位後可刪）
```

設計重點：
- 懸浮窗是**小視窗**（只包角色，跳對話框才擴大），角色以外區域天然穿透、不擋操作。
- 行為低幀率切圖，移動/落下時才跑 frame loop，省電。
- 程式不寫死角色：身分在 `assets/character.json`，換角色/物種只換素材包。

## 假素材在哪、真素材放哪

| 素材 | 內建位置（覆蓋同名檔） | 規格 |
|---|---|---|
| 動作圖 ×9 | `app/src/main/assets/outfits/default/pet_{idle,walk,sit,stretch,sleep,drag,shy,happy,watch}.png` | 透明 PNG 512×768，角色置中、腳底貼齊圖片底部 |
| 表情包 ×30 | `app/src/main/assets/stickers/sticker_<name>.png` | 透明 PNG 512×512，名稱清單見規格書 |
| 台詞庫 | `app/src/main/assets/dialogue/default.json` | 情境格式見規格書 |
| 角色身分 | `app/src/main/assets/character.json` | name/species/personality |
| App icon | 已用定案圖 `app_icon.png`（`res/drawable/ic_launcher_foreground.png` + 各密度 mipmap） | 不要放大/偏移人物；底色 #FFE4EC 已對齊 |
| 通知小圖示 | `res/drawable/ic_stat_pet.xml`（單色剪影） | 可換成杏奈剪影，維持單色向量 |

新增服裝組：`assets/outfits/<組名>/` 放同名動作圖 + 可選 `outfit.json`
（display_name / auto_time / special_actions 特典動作，格式見規格書）。
某套缺某動作圖會自動 fallback 用 default 組同名圖。

## 外部素材（不重新打包也能換）

App 外部目錄 `Android/data/com.annapet/files/`（設定頁有顯示完整路徑）：

```
outfits/packs/<組名>.zip     服裝 zip 包（直接讀 zip，不解壓）
outfits/loose/<組名>/        服裝散檔
stickers/packs/*.zip         表情包 zip
stickers/loose/              表情包散檔
dialogue/packs/*.zip         台詞 zip（內含多個 json）
dialogue/loose/*.json        台詞散檔
import/                      放 zip/json 後在設定頁按「掃描匯入」，處理完移到 import/done/
```

同名素材優先序：**zip 包 > 散檔 > 內建 assets**（mod 式疊加，小包可覆蓋大包）。
設定頁也提供 SAF 匯入入口：匯入對話（.json）、服裝包（.zip）、表情包（.zip）。
zip 內只允許 .png/.json，單檔上限 50MB，含 `../` 的條目直接拒絕。
服裝 zip 內部結構：根目錄直接放動作圖與 outfit.json；多包一層資料夾程式會自動攤平。

## 本體通知連動（素材方整合時要做的事）

1. 設定頁「本體通知連動」填入 **Muse App 的 package name**，開啟開關。
2. 使用者在系統設定開啟「通知存取權限」給本 App（設定頁有引導按鈕）。
3. 之後該來源的新通知會由桌寵跳對話框（標題+內文，配 `excited` 表情，可改），
   點對話框觸發通知原本的 PendingIntent 跳回本體；15 秒自動消失（可調）。
4. 隱私：非指定 package 的通知連內容都不讀；指定來源也不落地儲存。
   桌寵未啟動時不會被通知拉起。

## 已實作功能對照規格書

懸浮窗權限引導、前景服務+通知列隱藏/結束、電池最佳化引導、拖曳+落下+邊緣吸附、
自主行為（站/坐/伸懶腰/睡/趴著看+特典動作加權抽選）、沿底部走動左右翻轉、
點擊/連點 5 次反應、對話框（圓角泡泡+48dp 表情+自動消失+可點掉）、
時間情境（早/午/晚/深夜，1 小時冷卻）、低電量 <20% 提醒、
設定（大小/透明度/走動/對話頻率）、衣櫥換裝+長按開衣櫥+依時間自動換裝（手動優先至下個整點）、
匯入三入口+import 掃描+台詞重新載入+台詞包選擇（全部混用/指定包）、
zip 直接讀取+LRU 快取、通知連動、character.json 通用化。

## 已知限制 / 待素材方確認

- **附的 APK 是用 `tools/build_apk.sh` 手動建置的**（架構方環境網路受限，
  Gradle 無法下載 AGP plugin；原始碼本身是標準 Gradle 專案）。
  素材方在 Android Studio 開啟後請先跑一次 `./gradlew assembleDebug` 確認 Gradle 建置也通。
- **未在實機驗證**：架構方環境無 Android 裝置，APK 僅完成編譯與靜態檢查
  （aapt2 badging、apksigner v2/v3 驗證、dex 類別與 assets 清單核對）。
  請素材方/使用者實機測試：懸浮窗位置（不同廠牌導航列高度）、前景服務保活、
  通知連動跳轉、拖曳手感。回報問題時附 Android 版本與機型。
- 匯出功能（規格標「可選」）未實作；需要再補。
- 對話框在角色上方置中；角色貼近螢幕頂端時對話框會被夾在畫面內（角色位置不動）。
- 「趴著看」為簡單版：待機抽到 watch 動作圖即切換姿勢，不偵測前景 App（依規格）。
- 自動換裝的手動優先以「下一個整點」為界（規格寫「下一個時段切換點」的近似實作）。
- debug APK 為 debug 簽名；正式版請換 release 簽名，且注意換簽名後需先解除安裝舊版。
