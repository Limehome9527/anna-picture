# 特典多格動畫補幀計畫（2026-12-15 杏奈判斷）

原則（萊姆定案）：衣櫥做完再補；不侷限兩格，動作完整需要 3–4 格就做，
兩格夠就兩格省資源，格數由杏奈判斷。程式端需支援 `frames: [...]`
交替切換（間隔約 0.4–0.6 秒，總時長沿用 durationSec），已記入整合清單。

做法沿用省 token 的 2×2 設定圖：一套一張，把該套要補的幀塞進同一張生，
再本機裁切、透明化、1024×1024 底部置中對齊，寫回各套 `outfit.json` 的 frames。
共 12 套、12 張生成（分三輪、每輪 4 張），補 36 幀。
每幀照舊逐格自查：胸部不縮水、腳完整、服裝正確、眼睛半開垂眼（開心/睡覺除外）。

已完成範例：泳裝 water_gun 瞄準→噴水（2 格，frames 已寫入）。

## 各套補幀（現有特典圖為第 1 格）

- 女僕 maid（補 3）：tray_bow 遞茶鞠躬加深、sweep 掃起灰塵、heart_hands 愛心變大眨眼
- 浴衣 yukata（補 4）：fan 搧風頭髮飄、goldfish 撈起→紙破掉（共 3 格）、candy_apple 咬一口
- 禮服 gown（補 4）：wine_toast 碰杯、curtsy 提裙行禮加深、twirl 裙擺展開（共 3 格）
- 粗工 worker（補 4）：hammer 舉錘→敲下揚塵（共 3 格）、carry_lumber 搖晃站不穩、wipe_sweat 喝水
- 睡衣 pajamas（補 3）：hug_pillow 抱枕點頭睡著、yawn_rub 哈欠打大、hug_bear 抱緊小熊
- 運動外套 sport（補 3）：jog 步伐交替、drink 喝完哈氣、wipe_sweat 擦汗換手
- 巫女 miko（補 3）：sweep 掃起落葉、bell 搖鈴晃動、fortune 展開籤看大吉
- 聖誕 christmas（補 3）：gift 把禮物遞出、ornament 吊飾亮起、snowball 丟雪球
- 泳裝 swimsuit（補 2）：swim_ring 抱泳圈上下晃、ice_pop 咬冰棒（water_gun 已完成）
- 針織 knit（補 2）：book 翻頁、hot_tea 吹氣喝一口（scarf 靜態就好，不硬塞）
- 制服外套 uniform（補 2）：backpack_wave 揮手交替、umbrella 傘往前傾分一半（folder 靜態就好）
- 圍裙 apron（補 3）：cake_tray 切一塊遞出、stir_bowl 攪拌交替、taste 試吃後開心反應

## 順序建議

先補動作感最強的四套（粗工敲錘、禮服轉圈、浴衣撈金魚、聖誕丟雪球）
驗收輪播效果，沒問題再跑完其餘八套；或十二套打包進桌寵整合先行，
特典幀之後以素材包更新補上（架構本來就支援外部替換，不用改版）。
