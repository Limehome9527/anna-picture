# 杏奈 MeinaMix v12 生圖 preset

萊姆下次只要說場景／姿勢／服裝變化，杏奈就套用下面的固定設定，不必重新描述外表。

## 固定角色 prompt（已寫入 workflow 預設）

- Positive: `masterpiece, best quality, 1girl, solo, adult woman, long black hair, bangs, gloomy expression, shy, blush, voluptuous, large breasts, slim waist, light-colored oversize wide-neck t-shirt, off shoulder, anime print on shirt, relaxed pose, anime illustration`
- Negative: `lowres, bad anatomy, bad hands, extra fingers, missing fingers, worst quality, low quality, blurry, text, watermark, signature, 3d, realistic`
  - 新增 `text, watermark, signature`：上一張 T 恤圖案下方出現亂碼文字。
  - 新增 `3d, realistic`：萊姆偏好動畫風、不喜歡 3D。

## 兩種跑法

| 跑法 | 尺寸 | Steps | CFG | 預估時間 | 適用 |
|---|---|---|---|---|---|
| 標準（實測） | 384×576 | 20 | 6 | 約 23–24 分鐘（實測兩次） | 正式圖 |
| 快速預覽（未實測，推估） | 384×576 | 12 | 6 | sampling 約 7–8 分鐘，另加冷啟動載入約 10 分鐘 | 先看構圖／姿勢對不對 |

實測依據：384×576、20 steps、CFG 6 總耗時 23 分 05 秒，其中 sampling 12 分 53 秒（約 39 秒/step），其餘約 10 分鐘為載入模型與記憶體壓力；第二張同設定約 24 分 09 秒。

## 省時間的關鍵

冷啟動載入約佔總時間四成。一次開機連續排 2–3 張（不同姿勢／場景），載入成本只付一次，比把尺寸再縮小更划算；縮小尺寸只省 sampling，省不到載入。

## 檔案

- Workflow（預設已改為標準跑法＋杏奈 prompt）：`~/workspace/ComfyUI/meinamix_v12_workflow.json`
- 啟動：`~/workspace/ComfyUI/start-meinamix.sh`（127.0.0.1:8188，CPU，平時不常駐）

## LoRA 圓臉修正（2026-12-15 萊姆確認有效）
- LoRA：anna_oyama_meinamix.safetensors，權重 0.85，trigger anna_oyama
- 臉仍偏尖，prompt 固定加 `(round face:1.3), (soft round cheeks:1.2), gentle jawline`
- negative 加 `pointy chin, sharp jawline, long face`
- 效果：臉明顯變圓、只剩一點尖端，萊姆確認右邊好很多
- 2026-12-15 萊姆定案圓臉權重 1.5：`(round face:1.5), (soft round cheeks:1.4), (chubby cheeks:1.2), gentle jawline`
- 2026-12-15 掀 T 圖驗收修正（萊姆指出）：圓臉 1.5 只修好臉外框，眉毛五官仍不對——生成圖眉毛太粗太短、眼睛太圓太亮；杏奈本體是細長眉、半閉垂眼、疲倦眼神、頭髮斜遮一側眼睛、嘴角小小上揚。之後固定加 `(thin eyebrows:1.3), (half-closed eyes:1.3), droopy eyes, tired eyes, hair over one eye, asymmetrical bangs, small wry smile`，negative 加 `thick eyebrows, short eyebrows, round eyes, sparkling eyes, prominent ears`。胸部也太大、乳頭太黑：`large breasts` 降為 `(medium-large breasts:1.1)`，加 `small pink nipples, light pink areolae`，negative 加 `huge breasts, gigantic breasts, dark nipples, large areolae, brown nipples`。先以臉部／半身小測試確認五官，再重畫正式圖，不要直接再跑整張。

## LoRA v2 驗收修正（2026-12-15 下午，取代上一節部分配方）
- LoRA v2：`~/workspace/anna-lora-v2-train/output/anna_oyama_v2.safetensors`（68 張資料集、從 v1 低學習率續練 480 steps）；圓臉、斜遮髮比 v1 穩，但萊姆指出眉毛仍有點粗、帶八字。
- FaceDetailer 已裝在測試機 ComfyUI，但實測會把眉毛補粗、眼睛補成黑眼（眼白消失）；萊姆形容調過頭版本為「豆豆眉」。v2 生圖先不要掛 FaceDetailer。
- 細眉 tag 權重拉高也會變豆豆眉；拿掉細眉 tag、靠 v2 LoRA 本身反而較細長。胸部 `(medium-large breasts:1.15)` 剛好，1.3 變氣球。
- 目前最接近虛擬替身的候選：`~/workspace/ComfyUI/output/anna_v2_face_v3_3.png`（seed 20261263；並排比對 `anna_v2_face_v3_sheet.png` 的 #3），杏奈自查眉毛細長水平、半開垂眼有眼白瞳孔、斜遮髮、圓臉、胸部豐滿不氣球；已交付萊姆、尚待他驗收，不要當已通過。
- v2 掀 T 驗收圖仍失敗（衣服沒掀、胸部氣球、手沒抓衣角），正式重畫需 ControlNet 姿勢控制。
