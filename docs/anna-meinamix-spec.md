# 杏奈 MeinaMix 規格書（重安裝防踩雷）

> 目的：機器被收回／重裝時，照這份就能重建整套生圖環境，不用重新訓練、不用重踩雷。
> 最後更新：2026-12-15。素材 repo：https://github.com/Limehome9527/anna-picture（Private）

## 1. 機器與安裝清單

### 本機（Muse VM，無 GPU）
- ComfyUI 0.48.0（CPU 版 PyTorch 2.15.0+cpu）於 `~/workspace/ComfyUI`，venv 在 `.venv`
- 啟動：`start-meinamix.sh`（`--cpu --fp16-unet --fp16-text-enc --cache-none --preview-method none --listen 127.0.0.1 --port 8188`）；`--lowvram` 不能與 `--cpu` 併用
- `/tmp` 只有約 512MB，pip 會 ENOSPC → 設 `TMPDIR=~/workspace/ComfyUI/.tmp`
- 本機速度：384×576、20 steps 約 22–24 分鐘（含載入約 10 分鐘）；只適合少量圖，批次一律去 GPU 機
- HTTP 輪詢 history 要用 60 秒 timeout（10 秒會失敗）

### 公司測試機（GPU，借用，隨時可能收回；全部裝在 `D:\anna`，不動其他東西）
- 規格：i7-14700、RAM 128GB、RTX PRO 4500 Blackwell 32GB VRAM、Windows Server 2025、使用者 MFG（系統管理員）
- 連線：Tailscale（VM 100.83.42.26 ↔ 測試機 windows-qsxlqu0 / 100.118.228.91）+ Windows OpenSSH Server
  - SSH：`ssh -i ~/.ssh/id_ed25519 -o IdentitiesOnly=yes -o ProxyCommand="python3 /tmp/proxy_connect.py %h %p" MFG@100.118.228.91`
  - `/tmp/proxy_connect.py` 是暫存檔，遺失要重建：讀 `HTTPS_PROXY`，連 proxy 主機 3130 埠，送 HTTP CONNECT（Basic auth），轉發 stdin/socket
  - authorized_keys 檔名是 `C:\ProgramData\ssh\administrators_authorized_keys`（結尾有 s，少 s 就登不進去）；ACL 只給 Administrators + SYSTEM
  - 測試機沒有 git：下載 GitHub 專案用 zip（codeload）再解壓，不要用 git clone
  - ComfyUI 不要常駐背景啟動（SSH 斷線會被殺）：用 ps1 腳本「Start-Process 啟動 → 等 system_stats 200 → 跑生成腳本 → Stop-Process」一氣呵成（範例 `D:\anna\run_all.ps1`）
- `D:\anna` 內容：
  - `python311\`（Python 3.11.9）、`venv\`（PyTorch 2.11 cu128）
  - `sd-scripts\`（kohya，官方 repo）— LoRA 訓練
  - `ComfyUI\` 0.49.0 GPU 版，custom_nodes：
    - ComfyUI-AnimateDiff-Evolved（motion module `mm_sd_v15_v2.ckpt`）
    - ComfyUI-Impact-Pack + Impact-Subpack（FaceDetailer，含臉部偵測模型）
    - ComfyUI_IPAdapter_plus（IP-Adapter Plus Face）
    - ComfyUI-OpenPose-Studio（骨架編輯器，2026-12-15 裝；zip 解壓改名，節點在 image > OpenPose Studio）
  - `meinamix_v12Final.safetensors`、`anna_oyama_meinamix.safetensors`（v1 LoRA）
  - 生成腳本 `gen_*.py`、log `comfy*.log/err`、`output\` 候選圖
- **紅線：測試機不生 NSFW**（訓練與一般生圖可以）；機器會被清空，成品一律搬回本機並推 GitHub

### 模型
- MeinaMix v12 Final（SD1.5，2,132,651,786 bytes，SHA-256 `a5e5a941a3217247dbceceee5b67f8d6b1ef2514260e08a5757436bec7035f93`，與 Civitai 官方一致；內建 VAE 夠用，不需 kl-f8-anime2）
  - 下載：Hugging Face `lunchboxavenue/meinamix-v12-weights`；scp 傳大檔太慢，測試機直接下載再核 hash
  - **MeinaMix 本體不上 GitHub**（2.1GB 超單檔上限）
- ControlNet（SD1.5 fp16，各 722,601,100 bytes，來源 `comfyanonymous/ControlNet-v1-1_fp16_safetensors`）：
  - `control_v11p_sd15_openpose_fp16.safetensors` SHA-256 `4003c1da17b0e4ba444e02140e1c0d83bb24b79e4dcfd613c3a554d38f0f89c7`
  - `control_v11f1p_sd15_depth_fp16.safetensors` SHA-256 `1c4a79aa52fb63f607cb9ff479ea5aa1923b6ceb21267bd14b69bd05d7b617be`
- LoRA v1：`anna_oyama_meinamix.safetensors`（932 steps，臉偏尖，已被 v2 取代，保留備查）
- **LoRA v2（現行）：`anna_oyama_v2.safetensors`**（13,655,280 bytes，SHA-256 `e58be5c81ee8d6f89baadb67860e7fa74d3a94d963aaa01893d1eea8877012e9`）
  - 續練自 v1：68 張資料集（舊集臉對的 16 + 衣櫥 12 套×4 角度 48 + 頭部角度 4）、LR 5e-5、dim16/alpha8、UNet only、repeat 2、480 steps、GPU 約 4 分鐘、avr_loss 0.0605
  - 資料集在 repo `dataset/` 與本機 `~/workspace/anna-lora-v2-dataset/`（含 manifest、build_dataset.py）
  - 訓練設定：`train_config_v2.toml`（本機）／`D:\anna\train_config_gpu.toml`

## 2. LoRA 配方（96 分版，萊姆驗收）

- 權重：LoRA 0.75（桌寵）～0.85（大圖）；sampler dpmpp_2m / karras、CFG 6、steps 25–28
- 圓臉：`(round face:1.4~1.5), (soft round cheeks:1.3~1.4), gentle jawline`；negative `pointy chin, sharp jawline, long face`
- 五官：細長眉、半開垂眼、頭髮斜遮一側眼睛、眼白要看得到 `(visible white sclera:1.6)`、細自然睫毛、小彆扭笑
- 胸部：`(medium-large breasts:1.15)` 剛好，1.3 變氣球；`large breasts` 會爆；乳頭小而粉（NSFW 圖）
- 桌寵比例：約四頭半、成年女性、胸部豐滿明顯、腰細、不要 Q 版三頭身（胸部會縮水）
- 參考 seed：20261263（96 分臉）；驗收圖 `anna_v2_face_v4.png`

## 3. 紙娃娃流程（桌寵換裝，2026-12-15 定案）

1. **比對基準 = 桌寵圖**（`anna-wardrobe/<outfit>/pet_idle.png`，女僕為主），不是虛擬替身大圖，風格才統一
2. 五官分解給美奈抄：截桌寵眼睛局部作 IP-Adapter Plus Face 參考，**權重 0.25**（太高會拉壞衣服構圖），end_at 0.8
3. 美奈負責身形與換衣服；大圖可由系統先生生各角度五官，美奈生圖後描五官再套髮型（五官圖層在頭髮下方較自然）；動作相同時衣服可直接套用
4. 純白背景生成（方便去背）；去背用 flood-fill（保白色衣物不破洞，**不要全域去白**，白色泳裝/衣物內部會透明破洞）
5. 正規化：1024×1024 透明底、置中貼底（底邊留 20px）；橫向姿勢內容寬統一約 920px
6. 基礎九動作：`pet_idle/walk/sit/stretch/sleep/drag/shy/happy/watch`；特典每套 1–4 個、道具要誇張放大才看得清
7. 姿勢防擋胸：害羞雙手摀臉手肘外張、抱物放腰側、坐下側坐伸腿手撐地；drag 依服裝變化（裙擺翻飛、帽子飛起等）、不要太淑女
8. 鞋子依服裝搭配（女僕瑪莉珍、浴衣木屐、禮服高跟、巫女白足袋紅草履、聖誕紅毛邊短靴、泳裝涼鞋、睡衣赤腳、布魯馬運動鞋、水手服白襪黑樂福）
9. 交付前逐格自查：胸部、腳完整、鞋子、眼睛眼白、道具邏輯、幀間大小位置；不合格自己重生，不要丟給萊姆抓

## 4. 姿勢庫來源（躺姿/趴姿優先用，不要手繪骨架）

- **Pose Depot**（開源，Apache 2.0）：https://github.com/a-lgil/pose-depot — ControlNet 姿勢集，每姿勢多角度，附 OpenPose / Canny / Depth / Normal 版；下載在 Releases，瀏覽 https://a-lgil.github.io/pose-depot/gallery/
- **ComfyUI-OpenPose-Studio**：https://github.com/andreszs/ComfyUI-OpenPose-Studio — 骨架編輯器，已裝測試機 `D:\anna\ComfyUI\custom_nodes\ComfyUI-OpenPose-Studio`；COCO-18、JSON 匯入匯出、pose gallery
- **WaveSpeed 姿勢庫**：https://wavespeed.ai/free-tools/ai-pose-gallery — 491 種姿勢、2946 張圖，3D 木偶 + 線稿 × 前/3/4/側三角度，白底 900×1200 WebP 可下載，免費商用（不可整包轉售）
- 用法：挑躺/趴姿勢圖 → 抽骨架（OpenPose Studio 或 DWPose）→ ControlNet OpenPose 鎖姿勢 + IP-Adapter/LoRA 鎖臉，兩軸分開
- **手繪 COCO18 骨架是雷**：線條會被畫進圖裡（條紋污染、裙子變筒狀），2026-12-15 實測多輪失敗；舊 `*_pose*.png` 手繪骨架不要再用

## 5. 尺寸（GPU / 本機不同，規格表要註明）

- GPU 算圖專用：512×768（直）/ 768×512（橫向躺趴）生成，再縮回桌寵 1024×1024；顯卡可生大圖，臉部像素夠才不糊
- 本機 CPU：384×576、20 steps、CFG 6 為實用預設（萊姆接受縮小換時間）
- 桌寵素材：1024×1024 透明 PNG 置中貼底；表情包 512×512

## 6. GitHub 與打包規則

- Repo：`Limehome9527/anna-picture`（**Private**）；token 效期 90 天，值不入檔、不用完不撤銷（萊姆決定，素材持續增加）
- 上傳：衣櫥精簡版（排除 sheets 原始設定圖、check_sheet 檢查圖、動畫測試檔）、表情包 30 組、LoRA v2、v2 資料集、規格文件、正常款大圖
- **NSFW 不上 GitHub**：私人素材只留本機，不進 repo 也不進給朋友的包；正常款泳裝/比基尼/布魯馬可以留 repo（萊姆 2026-12-15 定）；邊界款先問萊姆
- 推送前逐項掃檔名與內容；無單檔超過 95MB，不需 Git LFS
- 配方穩定後設定檔（workflow、參數、LoRA、本規格書）都要上 GitHub，避免重新訓練

## 7. 已知雷區

- **FaceDetailer 會補粗眉、眼睛變黑眼**（2026-12-15 實測）：修眉版拿掉 FaceDetailer 才對；要用先小測，denoise 0.25–0.35 低幅度
- **細眉 tag 權重拉高變豆豆眉**：拿掉靠 LoRA 本身反而細長；八字眉加 negative `worried eyebrows`
- **眼睛黑眼沒眼白**：half-closed 拉太強眼白消失；要 `(visible white sclera)` 加強 + 桌寵眼睛 IP-Adapter 抄眼白比例
- **躺姿美奈純文字生不出來**：身材扭曲變形；靠參考圖 img2img 換裝（denoise 0.65–0.75）或姿勢庫骨架才穩
- **AnimateDiff img2img 晃不動腳**：denoise 0.55/0.75/0.9 都不行，拉高只漂移、眼睛閃；晃腳改 Wan2.2（Animate 動作遷移最穩、I2V 先低解析短片測，prompt 改 lying on stomach, calves raised, feet swinging alternately）或程式小腿旋轉
- **訓練集混尖臉圖 → 臉型跑掉**：v1 病因；寧可 18 張全對不要 31 張混雜；固定特徵不標註會讓 trigger 學成平均臉
- **從舊設定圖當參考重生會繼承舊瑕疵**（胸部縮水回來）：用驗證過的 idle/頭像當基準
- **全身圖臉太小五官糊**：大圖生成再縮、FaceDetailer 修小臉、換裝遮罩避臉與手、Depth+OpenPose 雙鎖、denoise 約 0.65
- **表情包防變形**：角色 LoRA 0.6–0.8 疊表情 LoRA、ADetailer 修臉、單張大頭不要九宮格、ControlNet 鎖五官；桌寵同理
- **系統先生**（系統生圖）：畫風穩、動作自然，但不生色色、泳裝要穿外套、體育服被擋；日常形象靠他，色色/體育服/無外套泳裝靠美奈
- **體育服定調懷舊布魯馬**（非現代運動褲）、短版上衣露一點肚子
- 動畫幀對齊用角色高度、不要 bbox 縮放（會忽大忽小）；分解圖 2×2、角色佔中央一半、大白邊防切到鄰格
- 走路 8 關鍵姿勢（接觸/下沉/經過/推起×左右）幅度小（臀高差約 3.5%）+ 程式補間；趴著晃腳拍二 8 張、16 格一循環

## 8. 常用檔案

- 本機：`~/workspace/anna-meinamix-presets.md`（配方細節）、`~/workspace/anna-wardrobe/`（衣櫥素材）、`~/workspace/anna-stickers/`（表情包）、`~/workspace/anna-lora-v2-dataset/`、`~/workspace/anna-picture-repo/`（GitHub 本機 repo）
- 測試機：`D:\anna\gen_*.py` 生成腳本、`D:\anna\ComfyUI\input\eye_ref_face.png`（眼睛參考）、`D:\anna\output\`

## 9. 膚色不一致修法（萊姆 2026-12-16 00:28 貼入資料，尚未實測）

- 背景：桌寵圖膚色偏白／不一致（比基尼、布魯馬等已先手動修色），萊姆希望之後能批次自動對齊；等 token 恢復再試，測試機希望多留幾天。
- 色彩匹配本身通用（純像素統計，不分寫實／動漫）：候選 `ComfyUI-UniversalToolkit` 的 COLOR_MATCH（image_ref 標準膚色圖對齊 image_target）、`ComfyUI-ColorMatchNodes`（雙參考圖、批次權重平滑）、KJNodes ColorMatch。
- 「自動抓皮膚遮罩」是雷區：`Eric_Color_Correction_ComfyUI` 等依賴真人 Face/Human Parsing（MediaPipe 類），純 2D 賽璐璐容易抓不到臉或誤判大眼睛；2.5D 厚塗通常可直接套，但瞳孔大、頭髮遮臉時眼眶邊緣可能漏抓。杏奈的圖偏立體厚塗 2.5D，流程可先直接試。
- 遮罩抓不乾淨時的替代（萊姆貼入資料的首推）：Impact Pack 的 `GroundingDinoSAMSegment`，提示詞 `anime skin, face, neck, arms` 或 `skin`；或動漫專用分割 `AnimeFace_SemSegPreprocessor`（ControlNet Aux）、`ComfyUI-Forbidden-Vision`。
- 角色一致性參考：`ComfyUI-Expert SKILL.md (Character Gen)` 的選型邏輯（參考圖鎖定、免重訓練修圖）；Inpaint 局部重繪通用，切回原本動漫／2.5D 底模即可。
- 注意：以上為萊姆轉貼的外部資料、尚未驗證；安裝任何外部節點包前先小測並比照 kohya 前例向萊姆確認，不直接整包套用。

## 10. 生圖 preset 配方（2026-12-19 自 anna-meinamix-presets.md 整合）
萊姆下次只要說場景／姿勢／服裝變化，杏奈就套用下面的固定設定，不必重新描述外表。

### 固定角色 prompt（已寫入 workflow 預設）

- Positive: `masterpiece, best quality, 1girl, solo, adult woman, long black hair, bangs, gloomy expression, shy, blush, voluptuous, large breasts, slim waist, light-colored oversize wide-neck t-shirt, off shoulder, anime print on shirt, relaxed pose, anime illustration`
- Negative: `lowres, bad anatomy, bad hands, extra fingers, missing fingers, worst quality, low quality, blurry, text, watermark, signature, 3d, realistic`
  - 新增 `text, watermark, signature`：上一張 T 恤圖案下方出現亂碼文字。
  - 新增 `3d, realistic`：萊姆偏好動畫風、不喜歡 3D。

### 兩種跑法

| 跑法 | 尺寸 | Steps | CFG | 預估時間 | 適用 |
|---|---|---|---|---|---|
| 標準（實測） | 384×576 | 20 | 6 | 約 23–24 分鐘（實測兩次） | 正式圖 |
| 快速預覽（未實測，推估） | 384×576 | 12 | 6 | sampling 約 7–8 分鐘，另加冷啟動載入約 10 分鐘 | 先看構圖／姿勢對不對 |

實測依據：384×576、20 steps、CFG 6 總耗時 23 分 05 秒，其中 sampling 12 分 53 秒（約 39 秒/step），其餘約 10 分鐘為載入模型與記憶體壓力；第二張同設定約 24 分 09 秒。

### 省時間的關鍵

冷啟動載入約佔總時間四成。一次開機連續排 2–3 張（不同姿勢／場景），載入成本只付一次，比把尺寸再縮小更划算；縮小尺寸只省 sampling，省不到載入。

### 檔案

- Workflow（預設已改為標準跑法＋杏奈 prompt）：`~/workspace/ComfyUI/meinamix_v12_workflow.json`
- 啟動：`~/workspace/ComfyUI/start-meinamix.sh`（127.0.0.1:8188，CPU，平時不常駐）

### LoRA 圓臉修正（2026-12-15 萊姆確認有效）
- LoRA：anna_oyama_meinamix.safetensors，權重 0.85，trigger anna_oyama
- 臉仍偏尖，prompt 固定加 `(round face:1.3), (soft round cheeks:1.2), gentle jawline`
- negative 加 `pointy chin, sharp jawline, long face`
- 效果：臉明顯變圓、只剩一點尖端，萊姆確認右邊好很多
- 2026-12-15 萊姆定案圓臉權重 1.5：`(round face:1.5), (soft round cheeks:1.4), (chubby cheeks:1.2), gentle jawline`
- 2026-12-15 掀 T 圖驗收修正（萊姆指出）：圓臉 1.5 只修好臉外框，眉毛五官仍不對——生成圖眉毛太粗太短、眼睛太圓太亮；杏奈本體是細長眉、半閉垂眼、疲倦眼神、頭髮斜遮一側眼睛、嘴角小小上揚。之後固定加 `(thin eyebrows:1.3), (half-closed eyes:1.3), droopy eyes, tired eyes, hair over one eye, asymmetrical bangs, small wry smile`，negative 加 `thick eyebrows, short eyebrows, round eyes, sparkling eyes, prominent ears`。胸部也太大、乳頭太黑：`large breasts` 降為 `(medium-large breasts:1.1)`，加 `small pink nipples, light pink areolae`，negative 加 `huge breasts, gigantic breasts, dark nipples, large areolae, brown nipples`。先以臉部／半身小測試確認五官，再重畫正式圖，不要直接再跑整張。

### LoRA v2 驗收修正（2026-12-15 下午，取代上一節部分配方）
- LoRA v2：`~/workspace/anna-lora-v2-train/output/anna_oyama_v2.safetensors`（68 張資料集、從 v1 低學習率續練 480 steps）；圓臉、斜遮髮比 v1 穩，但萊姆指出眉毛仍有點粗、帶八字。
- FaceDetailer 已裝在測試機 ComfyUI，但實測會把眉毛補粗、眼睛補成黑眼（眼白消失）；萊姆形容調過頭版本為「豆豆眉」。v2 生圖先不要掛 FaceDetailer。
- 細眉 tag 權重拉高也會變豆豆眉；拿掉細眉 tag、靠 v2 LoRA 本身反而較細長。胸部 `(medium-large breasts:1.15)` 剛好，1.3 變氣球。
- 目前最接近虛擬替身的候選：`~/workspace/ComfyUI/output/anna_v2_face_v3_3.png`（seed 20261263；並排比對 `anna_v2_face_v3_sheet.png` 的 #3），杏奈自查眉毛細長水平、半開垂眼有眼白瞳孔、斜遮髮、圓臉、胸部豐滿不氣球；已交付萊姆、尚待他驗收，不要當已通過。
- v2 掀 T 驗收圖仍失敗（衣服沒掀、胸部氣球、手沒抓衣角），正式重畫需 ControlNet 姿勢控制。

### 紙娃娃桌寵服裝（2026-12-15 晚間，水手服已驗收）

- 順序（萊姆定案）：先做完現有衣服，新衣服等美奈調教穩定再來。桌寵版水手服先出，萊姆驗收「可以了。非常棒」，成品 `~/workspace/anna-wardrobe/sailor/pet_idle.png`（1024×1024 透明底、置中貼底；生成時純白底）。接著布魯馬、泳裝、比基尼桌寵版比照辦理；目前這三套先只做 idle，其餘八個基礎動作加特典等 idle 過關再補，不要誤報已生。
- 水手服成功配方：v2 LoRA＋截桌寵圖眼睛局部作 IP-Adapter 參考（權重 0.25）＋ControlNet OpenPose 鎖女僕桌寵骨架＋純白背景＋大圖生成後縮回 1024 透明置中貼底。比例與女僕接近（約 5.4 頭、非字面 4.5 頭）、胸部豐滿明顯不氣球（萊姆笑說偷偷變更大）、紅領巾、深藍百褶裙、黑髮斜遮一側眼睛、垂眼有眼白、鞋子完整；取捨為白色及膝襪＋黑色樂福鞋、頭髮長到臀部，萊姆接受進衣櫥。先前大圖版 `anna_v2_sailor3.png` 長高且鞋子稍被裁，只能當大圖收藏、不能用在桌寵。
- GPU 與本機尺寸分開（萊姆提醒，規格表須註明）：測試機顯卡可生大圖（全身臉部像素才夠），弄好再照比例縮回桌寵尺寸；本機 CPU 算圖尺寸不同（384×576 標準跑法），不要把 GPU 大圖尺寸套到本機，也不要用本機小圖規格限制 GPU。

### 全身素體先行、再穿衣（萊姆 2026-12-15 貼入的流程，尚未實測）

1. 第一階段全身素體動作：ControlNet OpenPose（DWPose 前處理）鎖頭身比與四肢，不要只靠 prompt 抽全身動作；GPU 起手至少 768×1024（SD1.5 本機則 512×768 再 Hires Fix 1.5 倍）；全身小臉可用 FaceDetailer 裁臉放大重繪（denoise 約 0.4–0.5）。
2. 第二階段換裝：遮罩只塗衣服與需穿衣的四肢，臉、頭髮、手掌嚴格留白（手重繪易多手指）；同時掛 ControlNet Depth（權重約 0.5）＋OpenPose（約 0.6）鎖輪廓與姿勢；denoise 約 0.6–0.72（建議 0.65，太低殘留素體色）；最後可低 denoise（0.25–0.35）FaceDetailer 融合領口／下巴邊緣。
3. 注意與實測衝突：FaceDetailer 在 v2 臉部驗收實測會補粗眉、眼睛變黑眼（見上一節），所以全身流程要用也先小測、低 denoise，不要無條件必接；水手服成功版是靠 IP-Adapter 眼睛參考 0.25＋OpenPose，未靠 FaceDetailer。
4. 真紙娃娃備案（萊姆玩笑但可行）：通用素體造型固定，衣服做圖層貼上去，比例永遠不跑；水手服已用骨架鎖定過關，先不走素體貼圖路線。

### 表情包／桌寵防變形（萊姆 2026-12-15 貼入，桌寵同理適用）

- 角色特徵與誇張表情解耦：主角色 LoRA 權重約 0.6–0.8，誇張表情可疊專用表情 LoRA 約 0.4–0.7，不要只靠 prompt 硬逼大哭大笑；避免多組畫風 LoRA 打架（如 Q 版風疊厚塗角色），衝突時降角色權重或換底模。
- ADetailer／FaceDetailer 修小臉（face_yolov8n，內部 prompt 帶 trigger），但同上注意眉毛與眼白實測副作用。
- 單張單張生高解析半身／大頭再拼貼排版，不要一次生九宮格表情設定圖（臉越小越崩）；ControlNet OpenPose／Face_only 鎖五官，或 Tile／Lineart 低 denoise（0.4–0.55）img2img 微調。
- 訓練面：15–30 張含多角度與基礎表情（側面、微張嘴、瞇眼）；caption 保留表情詞不要全融進 trigger；步數過高會僵化，用極端表情作測試集挑版本。
- 現有 30 組 Q 版表情包是系統先生畫的；之後用美奈做新表情才套此流程。

### GitHub 素材庫與設定檔

- 萊姆已申請 GitHub，Private repo `Limehome9527/anna-picture`，衣櫥精簡版、表情包、LoRA v2、資料集已推送（美奈本體 2.1GB 不上傳）；token 效期 90 天（值不記錄於任何檔案），素材會一直增加、後續增量推送。
- 萊姆指示：配方搞穩定之後，設定檔案也要上 GitHub（workflow、參數、LoRA 等），這樣不用重新訓練。本檔即設定檔之一，穩定後連同 workflow 一起推；新服裝 idle／動作完成後也要增量推素材。
- **NSFW 不上 GitHub（萊姆 2026-12-15 明確提醒）**：打包／推送前必須把 NSFW 與私人素材分開，只留本機，不進 repo、也不進給朋友的包。推送前逐項掃檔名與內容，含裸露、掀衣、拉布料、內衣、裸體圍裙、毛巾滑落等系列；泳裝／比基尼等邊界款若不確定，先問萊姆再推，不要自行放行。

### 分層驗收（2026-12-18 萊姆提出並實測）
- 批量生圖不要未看就整批交付，也不要逐張大圖看燒 token：先拼縮小 contact sheet 總覽初篩，只放大可疑格精審，崩的換 seed 重生後再拼總覽確認；只花約兩次看圖成本。
- prompt 寫太含蓄（只寫服裝名）機器會穿好衣服交卷；要脫就每張明確寫真脫／露胸／全裸，姿勢簡化少妖怪。
- `gloomy` tag 在這批實測會整批拉出精靈耳＋紅眼，拿掉才正常；之後批量先小試或直接不用 gloomy，陰沉感靠垂眼、斜遮髮、黑眼圈等具體 tag。
- ControlNet 鎖姿勢可從源頭少妖怪；ADetailer/FaceDetailer 補臉仍非標配（實測補粗眉、黑眼沒眼白），要用先小測。
