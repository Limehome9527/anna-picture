package com.annapet

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 設定頁 + 衣櫥分頁。粉嫩主題 10 色、悠哉字體（assets/fonts/yozai.ttf，缺檔退回系統字）。 */
class MainActivity : Activity() {

    companion object {
        const val EXTRA_OPEN_WARDROBE = "open_wardrobe"
        private const val REQ_IMPORT_DIALOGUE = 101
        private const val REQ_IMPORT_OUTFIT = 102
        private const val REQ_IMPORT_STICKER = 103
        private const val REQ_POST_NOTIFICATIONS = 104
        private const val REQ_EXPORT = 105
        // 10 色粉嫩主題：背景色 to 按鈕淺對比色
        val THEMES = listOf(
            0xFFFFF0F5.toInt() to 0xFFD8F3E3.toInt(), // 櫻花粉×薄荷
            0xFFFFF8E7.toInt() to 0xFFE6DFF5.toInt(), // 布丁奶油×薰衣草
            0xFFEAF6FF.toInt() to 0xFFFFE3D3.toInt(), // 天空藍×蜜桃
            0xFFF3EEFF.toInt() to 0xFFFFE0EC.toInt(),
            0xFFEFFFF5.toInt() to 0xFFFFE8D6.toInt(),
            0xFFFFF3E0.toInt() to 0xFFDDEBFF.toInt(),
            0xFFFFEEF2.toInt() to 0xFFDFF5F0.toInt(),
            0xFFF0F7FF.toInt() to 0xFFFFE9F3.toInt(),
            0xFFFEF9E7.toInt() to 0xFFE2F0D9.toInt(),
            0xFFF5F0FF.toInt() to 0xFFFFF0D6.toInt()
        )
        val THEME_NAMES = listOf("櫻花粉", "布丁奶油", "天空藍", "薰衣草", "薄荷綠",
            "蜜桃橘", "玫瑰粉", "晴空", "檸檬奶油", "葡萄奶昔")
    }

    private lateinit var repo: AssetRepository
    private lateinit var importer: Importer
    private val prefs get() = Prefs.of(this)
    private var font: Typeface? = null

    private lateinit var statusText: TextView
    private lateinit var titleText: TextView
    private lateinit var settingsPage: LinearLayout
    private lateinit var wardrobePage: LinearLayout
    private lateinit var wardrobeGrid: GridLayout
    private lateinit var importedContainer: LinearLayout
    private lateinit var dialogueSpinner: Spinner
    private lateinit var notifySourceButton: Button
    private var dialoguePackNames: List<String> = emptyList()
    private var initializing = true
    private var scrollView: ScrollView? = null
    private var restoreScrollY = 0
    private var pendingExport: (() -> ByteArray?)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = AssetRepository(this); repo.ensureDirs()
        importer = Importer(this, repo)
        font = try { Typeface.createFromAsset(assets, "fonts/yozai.ttf") } catch (_: Exception) { null }
        // 通知來源預設 Muse 本體（v1.1.2）：排除桌寵自己，名稱完全等於 Muse 優先，
        // 其次名稱以 Muse 開頭、package 含 muse；來源若是自己或已卸載，重新偵測
        val savedSource = Prefs.notifySourcePackage(prefs)
        val sourceValid = savedSource.isNotEmpty() && savedSource != packageName &&
            try { packageManager.getApplicationInfo(savedSource, 0); true }
            catch (_: Exception) { false }
        if (!sourceValid) {
            val candidates = packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .filter { it.activityInfo.packageName != packageName }
                .map { it.activityInfo.packageName to
                    it.loadLabel(packageManager).toString().trim() }
                .distinctBy { it.first }
            val muse = candidates.firstOrNull { it.second.equals("Muse", true) }
                ?: candidates.firstOrNull { it.second.startsWith("Muse", true) }
                ?: candidates.firstOrNull { it.first.contains("muse", true) }
            if (muse != null) Prefs.setNotifySourcePackage(prefs, muse.first)
            else if (savedSource == packageName) Prefs.setNotifySourcePackage(prefs, "")
        }
        restoreScrollY = savedInstanceState?.getInt("scroll_y", 0) ?: 0
        buildUi(); window.decorView.post { initializing = false }
        if (intent?.getBooleanExtra(EXTRA_OPEN_WARDROBE, false) == true) showPage(wardrobe = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_WARDROBE, false)) showPage(wardrobe = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("scroll_y", scrollView?.scrollY ?: 0)
    }

    override fun onResume() {
        super.onResume(); refreshStatus(); refreshWardrobe(); refreshDialoguePacks(); refreshImported()
        if (::notifySourceButton.isInitialized) notifySourceButton.text = notifySourceLabel()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun theme() = THEMES[Prefs.themeIndex(prefs)]

    private fun rounded(color: Int, radius: Int = 16): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }

    private fun applyFont(v: View) {
        font?.let { f ->
            when (v) {
                is TextView -> v.typeface = f
                is ViewGroup -> for (i in 0 until v.childCount) applyFont(v.getChildAt(i))
            }
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
            setBackgroundColor(theme().first)
        }
        // 標題：🌸 + 名字（不放頭像圖）
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        titleText = TextView(this).apply {
            text = "🌸 ${Prefs.petName(prefs)}桌寵"; textSize = 26f
            setTextColor(0xFF4A2B3A.toInt())
        }
        titleRow.addView(titleText)
        root.addView(titleRow)
        statusText = TextView(this).apply { textSize = 15f; setPadding(0, dp(6), 0, dp(4)) }
        root.addView(statusText)

        // 分頁籤：設定 / 衣櫥
        root.addView(buttonRow("設定" to { showPage(false) }, "衣櫥" to { showPage(true) }))

        settingsPage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wardrobePage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
        }
        root.addView(settingsPage); root.addView(wardrobePage)
        buildSettings(settingsPage); buildWardrobe(wardrobePage)
        applyFont(root)
        scrollView = ScrollView(this).apply {
            setBackgroundColor(theme().first); addView(root)
            if (restoreScrollY > 0) post { scrollTo(0, restoreScrollY) }
        }
        setContentView(scrollView)
    }

    private fun showPage(wardrobe: Boolean) {
        settingsPage.visibility = if (wardrobe) View.GONE else View.VISIBLE
        wardrobePage.visibility = if (wardrobe) View.VISIBLE else View.GONE
        if (wardrobe) refreshWardrobe()
    }

    /** 大項卡片：圓角白卡 + 虛線分隔 */
    private fun section(parent: LinearLayout, title: String): LinearLayout {
        val dash = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)).apply {
                topMargin = dp(14); bottomMargin = dp(10)
            }
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), 0xFFE8A7C3.toInt(), dp(6).toFloat(), dp(4).toFloat())
            }
        }
        parent.addView(dash)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xCCFFFFFF.toInt())
            setPadding(dp(14), dp(10), dp(14), dp(14))
        }
        card.addView(TextView(this).apply {
            text = title; textSize = 20f; setTextColor(0xFFB04A78.toInt())
            setPadding(0, 0, 0, dp(8))
        })
        parent.addView(card)
        return card
    }

    private fun buildSettings(page: LinearLayout) {
        section(page, "桌寵控制").apply {
            addView(buttonRow(
                "啟動／顯示" to { startPet() },
                "隱藏" to { sendPetAction(PetService.ACTION_HIDE) },
                "結束" to { sendPetAction(PetService.ACTION_STOP) }))
            val nameEdit = EditText(this@MainActivity).apply {
                hint = "桌寵名字"; setText(Prefs.petName(prefs)); setSingleLine(true); textSize = 16f
            }
            addView(nameEdit)
            addView(button("儲存名字") {
                Prefs.setPetName(prefs, nameEdit.text.toString())
                titleText.text = "🌸 ${Prefs.petName(prefs)}桌寵"
                sendPetAction(PetService.ACTION_REFRESH); toast("改名好了")
            })
        }
        section(page, "權限").apply {
            addView(button("懸浮窗權限（必要）") {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")))
            })
            addView(button("通知權限（前景服務通知列）") {
                if (Build.VERSION.SDK_INT >= 33) requestPermissions(
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIFICATIONS)
                else toast("此 Android 版本不需要另外申請")
            })
            addView(button("忽略電池最佳化（可選，防被系統殺掉）") {
                try { startActivity(Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            })
            addView(button("通知存取權限（本體連動用，可不開）") {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            })
        }
        section(page, "外觀與行為").apply {
            addView(labeledSpinner("主題色（10 色）", THEME_NAMES, Prefs.themeIndex(prefs)) { idx ->
                if (idx != Prefs.themeIndex(prefs)) { Prefs.setThemeIndex(prefs, idx); recreate() }
            })
            val sizeLabel = TextView(this@MainActivity).apply {
                text = "角色大小：${Prefs.sizeDp(prefs)}dp"; textSize = 16f }
            addView(sizeLabel)
            addView(SeekBar(this@MainActivity).apply {
                // v1.2.1 連續滑桿：80~320dp，舊最大 200dp 在中間，往上放大看表情
                max = Prefs.SIZE_MAX_DP - Prefs.SIZE_MIN_DP
                progress = Prefs.sizeDp(prefs) - Prefs.SIZE_MIN_DP
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar?, v: Int, fromUser: Boolean) {
                        if (fromUser) {
                            val dpv = v + Prefs.SIZE_MIN_DP
                            Prefs.setSizeDp(prefs, dpv)
                            sizeLabel.text = "角色大小：${dpv}dp"
                            sendPetAction(PetService.ACTION_REFRESH)
                        }
                    }
                    override fun onStartTrackingTouch(b: SeekBar?) {}
                    override fun onStopTrackingTouch(b: SeekBar?) {}
                })
            })
            addView(TextView(this@MainActivity).apply { text = "透明度"; textSize = 16f })
            addView(SeekBar(this@MainActivity).apply {
                max = 70; progress = Prefs.alphaPercent(prefs) - 30
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar?, v: Int, fromUser: Boolean) {
                        if (fromUser) { Prefs.setAlphaPercent(prefs, v + 30)
                            sendPetAction(PetService.ACTION_REFRESH) }
                    }
                    override fun onStartTrackingTouch(b: SeekBar?) {}
                    override fun onStopTrackingTouch(b: SeekBar?) {}
                })
            })
            addView(switchRow("懸停模式（拖到哪停哪；關閉=重力落下）",
                Prefs.hoverMode(prefs)) { Prefs.setHoverMode(prefs, it) })
            addView(switchRow("自主走動（水平走動，懸停時也會走）", Prefs.wanderEnabled(prefs)) {
                Prefs.setWanderEnabled(prefs, it) })
            addView(labeledSpinner("對話頻率", listOf("安靜", "普通", "吵鬧"),
                Prefs.talkFrequency(prefs)) { Prefs.setTalkFrequency(prefs, it) })
            addView(switchRow("依時間自動換裝（睡衣 22:00–07:00）",
                Prefs.autoOutfitEnabled(prefs)) { Prefs.setAutoOutfitEnabled(prefs, it) })
        }
        section(page, "台詞包").apply {
            dialogueSpinner = Spinner(this@MainActivity); addView(dialogueSpinner)
            addView(button("重新載入台詞") {
                sendPetAction(PetService.ACTION_RELOAD); toast("已重新載入") })
        }
        section(page, "匯入／匯出素材").apply {
            addView(button("匯入對話（.json 台詞包）") { pickFile(REQ_IMPORT_DIALOGUE) })
            addView(button("匯入服裝包（.zip）") { pickFile(REQ_IMPORT_OUTFIT) })
            addView(button("匯入表情包（.zip）") { pickFile(REQ_IMPORT_STICKER) })
            addView(button("掃描 import/ 資料夾批次匯入") {
                val results = importer.scanImportFolder()
                AlertDialog.Builder(this@MainActivity).setTitle("掃描匯入結果")
                    .setMessage(results.joinToString("\n")).setPositiveButton("好", null).show()
                afterImport()
            })
            addView(TextView(this@MainActivity).apply {
                text = "已匯入素材（可匯出／刪除；內建不可刪）："; textSize = 14f
                setPadding(0, dp(8), 0, dp(4))
            })
            importedContainer = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL }
            addView(importedContainer)
            addView(TextView(this@MainActivity).apply {
                text = "外部素材目錄：\n${repo.externalRoot.absolutePath}"
                textSize = 13f; setTextIsSelectable(true); setPadding(0, dp(6), 0, 0)
            })
        }
        section(page, "本體通知連動").apply {
            addView(TextView(this@MainActivity).apply {
                text = "開啟後，所選來源 App 的新通知會由桌寵跳對話框顯示，點對話框跳回本體。" +
                    "其他 App 的通知不讀、不存。需另外開啟「通知存取權限」。"
                textSize = 14f
            })
            addView(switchRow("啟用通知連動", Prefs.notifyLinkEnabled(prefs)) {
                Prefs.setNotifyLinkEnabled(prefs, it) })
            notifySourceButton = button(notifySourceLabel()) { showAppPicker() }
            addView(notifySourceButton)
            // 表情選單掃描式：assets/散檔/zip 有什麼圖就列什麼，不寫死（見規格書表情包節）
            val stickerNames = repo.listStickers().map { it.id to it.displayName }
            if (stickerNames.isEmpty()) {
                addView(TextView(this@MainActivity).apply {
                    text = "通知表情包：（尚無表情圖）"; textSize = 16f
                })
            } else {
                val stickerIdx = stickerNames.indexOfFirst { it.first == Prefs.notifySticker(prefs) }
                    .coerceAtLeast(0)
                addView(labeledSpinner("通知表情包", stickerNames.map { it.second }, stickerIdx) { idx ->
                    Prefs.setNotifySticker(prefs, stickerNames[idx].first)
                })
            }
            addView(TextView(this@MainActivity).apply {
                text = "對話框顯示秒數"; textSize = 16f; setPadding(0, dp(8), 0, dp(2))
            })
            val secondsEdit = EditText(this@MainActivity).apply {
                hint = "顯示秒數（預設 15）"; textSize = 16f
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(Prefs.notifyShowSeconds(prefs).toString()); setSingleLine(true)
            }
            addView(secondsEdit)
            addView(button("儲存通知連動設定") {
                Prefs.setNotifyShowSeconds(prefs, secondsEdit.text.toString().toIntOrNull() ?: 15)
                toast("已儲存"); refreshStatus()
            })
            addView(button("測試通知對話框") {
                val handler = PetService.notificationHandler
                if (handler != null) {
                    handler("通知測試", "萊姆，桌寵有跳對話框嗎？",
                        Prefs.notifySourcePackage(prefs), null)
                    toast("已送出測試")
                } else toast("桌寵未啟動，先啟動桌寵")
            })
        }
    }

    private fun buildWardrobe(page: LinearLayout) {
        val card = section(page, "衣櫥（點選換裝，長按匯出／刪除匯入包）")
        wardrobeGrid = GridLayout(this).apply { columnCount = 3 }
        card.addView(wardrobeGrid)
    }

    // ---------- 通知來源 App 選擇器 ----------
    private fun notifySourceLabel(): String {
        val pkg = Prefs.notifySourcePackage(prefs)
        if (pkg.isEmpty()) return "選擇通知來源 App（預設 Muse）"
        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { pkg }
        return "通知來源：$label（$pkg）"
    }

    private fun showAppPicker() {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        // v1.1.2：排除桌寵自己（選自己永遠收不到）；Muse 本體排最前並標示
        val apps = packageManager.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString().trim() }
            .distinctBy { it.first }
            .filter { it.first != packageName }
            .sortedWith(compareBy(
                { if (it.second.equals("Muse", true)) 0
                  else if (it.second.startsWith("Muse", true)) 1 else 2 },
                { it.second.lowercase() }))
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val search = EditText(this).apply { hint = "搜尋 App 名稱"; setSingleLine(true); textSize = 16f; font?.let { typeface = it } }
        val list = ListView(this)
        container.addView(search); container.addView(list,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(420)))
        var shown = apps
        fun adapterFor(items: List<Pair<String, String>>) =
            object : ArrayAdapter<Pair<String, String>>(this,
                android.R.layout.simple_list_item_1, items) {
                override fun getView(pos: Int, convert: View?, parent: ViewGroup): View {
                    val row = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8), dp(6), dp(8), dp(6))
                    }
                    row.addView(ImageView(this@MainActivity).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                        try { setImageDrawable(packageManager.getApplicationIcon(items[pos].first)) }
                        catch (_: Exception) {}
                    })
                    // 名稱＋package 一起顯示，核對是否選到 Muse 本體（v1.1.2）
                    val texts = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
                    texts.addView(TextView(this@MainActivity).apply {
                        text = if (items[pos].second.equals("Muse", true))
                            "${items[pos].second}（Muse 本體）" else items[pos].second
                        textSize = 16f; font?.let { typeface = it }
                    })
                    texts.addView(TextView(this@MainActivity).apply {
                        text = items[pos].first; textSize = 12f; font?.let { typeface = it }
                    })
                    row.addView(texts)
                    return row
                }
            }
        list.adapter = adapterFor(shown)
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                shown = if (q.isEmpty()) apps else apps.filter {
                    it.second.lowercase().contains(q) || it.first.lowercase().contains(q) }
                list.adapter = adapterFor(shown)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        val dialog = AlertDialog.Builder(this).setTitle("選擇通知來源 App")
            .setView(container).setNegativeButton("取消", null).show()
        list.setOnItemClickListener { _, _, pos, _ ->
            Prefs.setNotifySourcePackage(prefs, shown[pos].first)
            notifySourceButton.text = notifySourceLabel()
            toast("通知來源已設為 ${shown[pos].second}")
            dialog.dismiss(); refreshStatus()
        }
    }

    // ---------- 共用 UI ----------
    private fun button(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text; isAllCaps = false; textSize = 16f
        setTextColor(0xFF4A2B3A.toInt()); background = rounded(theme().second, 14)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) }
        setOnClickListener { onClick() }
    }

    private fun buttonRow(vararg items: Pair<String, () -> Unit>): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for ((text, action) in items) addView(Button(this@MainActivity).apply {
                this.text = text; isAllCaps = false; textSize = 16f
                setTextColor(0xFF4A2B3A.toInt()); background = rounded(theme().second, 14)
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
                setOnClickListener { action() }
            })
        }

    private fun switchRow(label: String, initial: Boolean, onChange: (Boolean) -> Unit): Switch =
        Switch(this).apply {
            text = label; isChecked = initial; textSize = 16f; setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, v -> if (!initializing) onChange(v) }
        }

    /** Spinner 專用 adapter：收合與下拉項目都套悠哉字體 + 16sp（系統 layout 預設字體改不到）。 */
    private fun spinnerAdapter(options: List<String>): ArrayAdapter<String> =
        object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, options) {
            init { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            override fun getView(pos: Int, convert: View?, parent: ViewGroup): View =
                style(super.getView(pos, convert, parent))
            override fun getDropDownView(pos: Int, convert: View?, parent: ViewGroup): View =
                style(super.getDropDownView(pos, convert, parent))
            private fun style(v: View): View {
                (v as? TextView)?.apply { textSize = 16f; font?.let { typeface = it } }
                return v
            }
        }

    private fun labeledSpinner(label: String, options: List<String>, selected: Int,
                               onSelect: (Int) -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply { text = label; textSize = 16f })
            addView(Spinner(this@MainActivity).apply {
                adapter = spinnerAdapter(options)
                setSelection(selected)
                var firstCallback = true
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                        if (firstCallback) { firstCallback = false; return }
                        if (!initializing) onSelect(pos)
                    }
                    override fun onNothingSelected(p: AdapterView<*>?) {}
                }
            })
        }

    // ---------- 刷新 ----------
    private fun refreshStatus() {
        if (!::statusText.isInitialized) return
        val overlay = Settings.canDrawOverlays(this)
        val notif = if (Build.VERSION.SDK_INT >= 33)
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED else true
        val pm = getSystemService(PowerManager::class.java)
        val battery = pm.isIgnoringBatteryOptimizations(packageName)
        fun mark(ok: Boolean) = if (ok) "✓" else "✗"
        fun fmtTime(at: Long): String = if (at <= 0L) "無" else
            java.text.SimpleDateFormat("MM/dd HH:mm:ss", java.util.Locale.TAIWAN)
                .format(java.util.Date(at))
        val lastResult = Prefs.notifyLastResult(prefs).ifEmpty { "尚無來源通知" }
        statusText.text = "懸浮窗 ${mark(overlay)}　通知 ${mark(notif)}　" +
            "電池最佳化忽略 ${mark(battery)}　通知存取 ${mark(isNotificationListenerEnabled())}\n" +
            "桌寵狀態：${if (PetService.isRunning) "執行中" else "未啟動"}　" +
            "目前服裝：${repo.outfitInfo(Prefs.outfit(prefs)).displayName}\n" +
            "通知監聽連上：${fmtTime(Prefs.notifyListenerConnectedAt(prefs))}\n" +
            "設定來源：${Prefs.notifySourcePackage(prefs).ifEmpty { "未設定" }}\n" +
            "最近收到通知：${Prefs.notifyLastPackage(prefs).ifEmpty { "無" }}　" +
            "${fmtTime(Prefs.notifyLastEventAt(prefs))}（$lastResult）"
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver,
            "enabled_notification_listeners") ?: return false
        return enabled.split(":").any { it.startsWith("$packageName/") }
    }

    private fun refreshWardrobe() {
        if (!::wardrobeGrid.isInitialized) return
        wardrobeGrid.removeAllViews()
        val current = Prefs.outfit(prefs)
        val cellW = (resources.displayMetrics.widthPixels - dp(16 * 2 + 14 * 2 + 12)) / 3
        for (outfit in repo.listOutfits()) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(4), dp(6), dp(4), dp(6))
                background = rounded(
                    if (outfit.name == current) theme().second else 0x66FFFFFF, 14)
                layoutParams = GridLayout.LayoutParams().apply {
                    width = cellW; setMargins(dp(2), dp(2), dp(2), dp(2))
                }
            }
            cell.addView(ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(cellW - dp(12), cellW - dp(12))
                scaleType = ImageView.ScaleType.FIT_CENTER
                repo.loadPetBitmap(outfit.name, "pet_idle.png")?.let { setImageBitmap(it) }
            })
            cell.addView(TextView(this).apply {
                text = outfit.displayName + if (outfit.name == current) " ✓" else ""
                textSize = 14f; gravity = Gravity.CENTER
            })
            cell.setOnClickListener {
                Prefs.setOutfit(prefs, outfit.name, manual = true)
                sendPetAction(PetService.ACTION_RELOAD)
                refreshWardrobe(); refreshStatus(); toast("換上「${outfit.displayName}」了")
            }
            cell.setOnLongClickListener {
                val deletable = !outfit.builtin || repo.hasImportedOutfit(outfit.name)
                val options = arrayOf("匯出這套服裝 (.zip)", "刪除這套")
                AlertDialog.Builder(this).setTitle(outfit.displayName)
                    .setItems(options) { _, which ->
                        if (which == 0) exportOutfit(outfit.name)
                        else if (!deletable) {
                            AlertDialog.Builder(this)
                                .setMessage("「${outfit.displayName}」是內建服裝，不能刪除。")
                                .setPositiveButton("知道了", null).show()
                        } else confirmDelete("刪除「${outfit.displayName}」的匯入包？") {
                            repo.deleteImportedOutfit(outfit.name)
                            if (Prefs.outfit(prefs) == outfit.name &&
                                repo.listOutfits().none { it.name == outfit.name })
                                Prefs.setOutfit(prefs, "default", manual = true)
                            afterImport()
                        }
                    }.setNegativeButton("取消", null).show()
                true
            }
            wardrobeGrid.addView(cell)
        }
        applyFont(wardrobeGrid)
    }

    private fun refreshImported() {
        if (!::importedContainer.isInitialized) return
        importedContainer.removeAllViews()
        val packs = repo.listImportedPacks()
        if (packs.isEmpty()) {
            importedContainer.addView(TextView(this).apply {
                text = "（尚無匯入素材）"; textSize = 14f })
            return
        }
        for ((label, file) in packs) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(this).apply {
                text = label; textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(Button(this).apply {
                text = "匯出"; isAllCaps = false; textSize = 15f
                background = rounded(theme().second, 12)
                setOnClickListener { exportFile(file) }
            })
            row.addView(Button(this).apply {
                text = "刪除"; isAllCaps = false; textSize = 15f
                background = rounded(0xFFFFD6DE.toInt(), 12)
                setOnClickListener {
                    confirmDelete("刪除 $label？") {
                        repo.deleteImportedFile(file)
                        // 穿著中的服裝被刪就回預設
                        if (repo.listOutfits().none { it.name == Prefs.outfit(prefs) })
                            Prefs.setOutfit(prefs, "default", manual = true)
                        afterImport()
                    }
                }
            })
            importedContainer.addView(row)
        }
        applyFont(importedContainer)
    }

    private fun confirmDelete(msg: String, action: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg)
            .setPositiveButton("刪除") { _, _ -> action() }
            .setNegativeButton("取消", null).show()
    }

    private fun refreshDialoguePacks() {
        if (!::dialogueSpinner.isInitialized) return
        dialoguePackNames = listOf("follow_outfit", "all") + repo.listDialoguePacks()
        dialogueSpinner.adapter = spinnerAdapter(
            dialoguePackNames.map { when (it) { "follow_outfit" -> "跟隨服裝（專屬台詞）"; "all" -> "全部混用"; else -> it } })
        val sel = dialoguePackNames.indexOf(Prefs.dialoguePack(prefs))
        dialogueSpinner.setSelection(if (sel >= 0) sel else 0)
        dialogueSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (initializing || dialoguePackNames[pos] == Prefs.dialoguePack(prefs)) return
                Prefs.setDialoguePack(prefs, dialoguePackNames[pos])
                sendPetAction(PetService.ACTION_RELOAD)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    // ---------- 匯出 ----------
    private fun exportFile(file: File) {
        pendingExport = { try { file.readBytes() } catch (_: Exception) { null } }
        createDocument(file.name, if (file.extension == "json")
            "application/json" else "application/zip")
    }

    private fun exportOutfit(name: String) {
        pendingExport = { repo.buildOutfitZip(name) }
        createDocument("$name.zip", "application/zip")
    }

    private fun createDocument(fileName: String, mime: String) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = mime
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
        try {
            @Suppress("DEPRECATION") startActivityForResult(intent, REQ_EXPORT)
        } catch (_: Exception) { toast("找不到檔案選擇器") }
    }

    // ---------- 動作 ----------
    private fun startPet() {
        if (!Settings.canDrawOverlays(this)) {
            toast("請先開啟懸浮窗權限")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")))
            return
        }
        Prefs.setHidden(prefs, false)
        val intent = Intent(this, PetService::class.java).setAction(PetService.ACTION_SHOW)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        toast("桌寵啟動了")
        statusText.postDelayed({ refreshStatus() }, 600)
    }

    private fun sendPetAction(action: String) {
        if (!PetService.isRunning && action != PetService.ACTION_SHOW) return
        try { startService(Intent(this, PetService::class.java).setAction(action)) }
        catch (_: Exception) {}
        if (::statusText.isInitialized) statusText.postDelayed({ refreshStatus() }, 600)
    }

    private fun pickFile(requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/json", "application/zip", "application/octet-stream"))
        }
        try {
            @Suppress("DEPRECATION") startActivityForResult(intent, requestCode)
        } catch (_: Exception) { toast("找不到檔案選擇器") }
    }

    @Deprecated("framework Activity 無 AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == REQ_EXPORT) {
            val bytes = pendingExport?.invoke(); pendingExport = null
            if (bytes == null) { toast("匯出失敗"); return }
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                toast("匯出好了")
            } catch (_: Exception) { toast("匯出失敗") }
            return
        }
        val kind = when (requestCode) {
            REQ_IMPORT_DIALOGUE -> Importer.Kind.DIALOGUE_JSON
            REQ_IMPORT_OUTFIT -> Importer.Kind.OUTFIT_ZIP
            REQ_IMPORT_STICKER -> Importer.Kind.STICKER_ZIP
            else -> return
        }
        val error = importer.importFromUri(uri, kind)
        if (error == null) { toast("匯入成功"); afterImport() }
        else AlertDialog.Builder(this).setTitle("匯入失敗").setMessage(error)
            .setPositiveButton("好", null).show()
    }

    private fun afterImport() {
        sendPetAction(PetService.ACTION_RELOAD)
        refreshWardrobe(); refreshDialoguePacks(); refreshImported(); refreshStatus()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
