# 表情包規格

Q 版表情包（透明背景 PNG，建議 512×512 正方形，顯示於對話框內縮小版；非正方形也可，程式等比縮放）：
- 檔名格式 `sticker_<id>.png`（也接受無前綴的 `<id>.png`），**檔名即 id**。`<id>` 用小寫英文、數字與連字號（例 `heart-eyes`），不要空格。台詞庫 `sticker` 欄位、特典 `sticker` 欄位、通知表情設定存的都是這個 id。
- **選單掃描式，不寫死清單**（v1.0.7 起）：設定頁「通知表情包」選單由程式掃描產生，來源三處聯集、同 id 只出現一次：
  1. 內建 `assets/stickers/sticker_<id>.png`
  2. 外部散檔 `stickers/loose/sticker_<id>.png`
  3. 外部 zip 包 `stickers/packs/*.zip` 內的 `sticker_<id>.png`（根目錄或多包一層資料夾皆可）
  載入優先序同其他素材：zip 包 > 散檔 > 內建，同 id 以優先序高者為準。**新增/更換表情只需放圖，不需改程式、不需改版**；匯入新表情包後重開設定頁選單即出現。
- **中文顯示名（可選）**：任一來源放 `stickers.json` 對照表，格式 `{"<id>": "顯示名"}`，例 `{"excited": "興奮黏人"}`。優先序：zip 包 > 散檔（`stickers/loose/stickers.json`）> 內建（`assets/stickers/stickers.json`，已內附現有 30 組中文名）。沒有對照的 id 選單直接顯示 id 本身，不會消失或報錯。對照表壞掉（非合法 JSON）程式跳過、顯示 id，不可崩潰。
- 選單排序：`stickers.json` 對照表內的 id 依表內順序在前，其餘新 id 依字母序在後。
- 現有 30 組 id（僅為目前素材清單，非程式寫死）：shy, gloomy, excited, proud, hug, sage, heart-eyes, happy-laugh, surprised, teary, angry, confused, wink-tongue, sleepy, eating, cheering, thumbs-up, embarrassed, begging, heart-hands, good-morning, good-night, blowing-kiss, jealous, shocked, thinking, celebrating, sick, hot, cold
- 之後有人改版自己弄表情：照上面放 `sticker_<id>.png`（512×512 透明 PNG）進內建或外部目錄，想顯示中文名就在同層 `stickers.json` 加一行，台詞要用到就在台詞 `sticker` 欄位填 id。完全不用碰 Kotlin。


- 去背（v1.0.8）：表情圖若為白底，程式載入時從邊緣 flood-fill 清除近白背景，內部白色保留；素材仍建議直接給透明 PNG。
