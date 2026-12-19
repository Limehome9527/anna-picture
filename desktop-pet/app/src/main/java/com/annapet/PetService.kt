package com.annapet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 桌寵本體：前景服務 + 懸浮窗 + 行為狀態機。
 *
 * 視窗策略：小視窗（只包住角色，跳對話框時才擴大），不用全螢幕透明窗，
 * 這樣角色以外的區域天然穿透、不擋操作。對話框在角色上方，擴窗時保持
 * 角色螢幕位置不動（以角色左緣與底緣為錨點）。
 *
 * 行為：待機隨機動作（含服裝特典動作）/ 沿底部走動 / 拖曳+落下物理 /
 * 點擊與連點反應 / 時間情境台詞 / 低電量提醒 / 自動換裝。
 * 動畫低幀率切圖，移動時才跑 frame loop，省電。
 */
class PetService : Service() {

    companion object {
        const val ACTION_SHOW = "com.annapet.SHOW"
        const val ACTION_HIDE = "com.annapet.HIDE"
        const val ACTION_STOP = "com.annapet.STOP"
        const val ACTION_RELOAD = "com.annapet.RELOAD"
        const val ACTION_REFRESH = "com.annapet.REFRESH"
        const val ACTION_NOTIFICATION = "com.annapet.NOTIFICATION"
        const val EXTRA_NOTIF_TITLE = "notif_title"
        const val EXTRA_NOTIF_TEXT = "notif_text"
        const val EXTRA_NOTIF_PACKAGE = "notif_package"
        const val EXTRA_NOTIF_PENDING_INTENT = "notif_pending_intent"

        @Volatile
        var isRunning: Boolean = false
            private set

        // 同 process 直達：通知監聽器直接呼叫，避免背景 startService 被系統擋下（v1.0.6 修通知收不到）
        @Volatile
        var notificationHandler: ((String, String, String, PendingIntent?) -> Unit)? = null

        private const val CHANNEL_ID = "pet_foreground"
        private const val NOTIFICATION_ID = 1001
    }

    private lateinit var repo: AssetRepository
    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val prefs get() = Prefs.of(this)

    // Views（v1.2.0 雙視窗：本體窗只包角色、對話框獨立窗，座標同步；
    // 開關框不再擴縮本體窗，解閃爍/拉人/定錨拖不動）
    private lateinit var root: FrameLayout          // 本體窗 root
    private lateinit var bubbleRoot: FrameLayout    // 對話框窗 root
    private lateinit var petView: MeshPetView
    private lateinit var bubble: LinearLayout
    private lateinit var bubbleBox: LinearLayout
    private lateinit var bubbleDrawable: HandDrawnBubbleDrawable
    private lateinit var bubbleText: TextView
    private lateinit var bubbleSticker: ImageView
    private lateinit var params: WindowManager.LayoutParams       // 本體窗
    private lateinit var bubbleParams: WindowManager.LayoutParams // 對話框窗
    private var viewAttached = false
    private var bubbleAttached = false
    private var sequenceToken = 0
    private var playingSequence = false

    // 狀態
    private var dialogue: Map<String, List<DialogueLine>> = emptyMap()
    private var currentImage: String = "pet_idle.png"
    private var currentBitmap: android.graphics.Bitmap? = null
    private var facingLeft = false
    private var dragging = false
    private var falling = false
    private var walking = false
    private var walkTargetX = 0
    private var walkBottom = 0
    private var insetsBitmap: android.graphics.Bitmap? = null
    private var insetsCache = intArrayOf(0,0,0,0) // visible bbox insets L,T,R,B (px in pet view)
    private var fallVelocity = 0f
    private var nextActionAt = 0L
    private var nextWalkAt = 0L
    private var nextIdleTalkAt = 0L
    private var nextMinuteCheckAt = 0L
    private var actionUntil = 0L
    private var tapCount = 0
    private var tapWindowStart = 0L

    // 對話框目前的通知跳轉資訊（點對話框用）
    private var bubblePendingIntent: PendingIntent? = null
    private var bubblePackage: String? = null
    // v1.1.0 角色錨點（螢幕座標）：對話框開關/寬度變化只動視窗與框，人座標固定不被拉走
    private var anchorLeft = 0
    private var anchorBottom = 0
    private var anchorInit = false
    private var petOffsetX = 0 // v1.2.0 本體窗=角色大小，恆為 0（保留欄位相容舊算法）
    // 通知對話框優先：顯示期間閒置/隨機台詞不得蓋掉通知原文
    private var notificationBubbleUntil = 0L
    // v1.2.2 動作切換前先淡出關對話框（恢復站位時框不蓋人物）；
    // pendingAction 為淡出完成後才套用的動作，token 防新對話被誤關
    private var pendingAction: (() -> Unit)? = null
    private var bubbleFadeToken = 0
    // v1.2.2 本體視窗縮至人物不透明 bbox：視窗左上相對完整畫布錨點的偏移，
    // 透明層不再蓋住桌面/下層 App（放大時尤其明顯）
    private var winOffX = 0
    private var winOffY = 0
    // v1.2.0 settle-hide 已由雙視窗取代（開關框不動本體窗幾何）

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
    private fun petWidthPx(): Int = dp(Prefs.petWidthDp(prefs))
    private fun petHeightPx(): Int = petWidthPx() // 素材為方形透明畫布
    private fun screenW(): Int = resources.displayMetrics.widthPixels
    private fun screenH(): Int = resources.displayMetrics.heightPixels

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        notificationHandler = { title, text, pkg, pending ->
            handler.post { showNotificationBubble(title, text, pkg, pending) }
        }
        repo = AssetRepository(this)
        repo.ensureDirs()
        // v1.2.1：穿著中的服裝不存在（如黃色改匯入包後未匯入）就回預設，不卡住
        if (repo.listOutfits().none { it.name == Prefs.outfit(prefs) })
            Prefs.setOutfit(prefs, "default", manual = false)
        wm = getSystemService(WindowManager::class.java)
        reloadDialogue()
        buildViews()
        startForegroundWithNotification()
        if (!Prefs.hidden(prefs)) attachView()
        setActionImage("pet_idle.png")
        // 背景預載點擊/拖曳常用圖，避免首次點擊主執行緒解碼造成閃爍卡頓（v1.0.9）
        Thread {
            val outfit = Prefs.outfit(prefs)
            listOf("pet_happy.png", "pet_shy.png", "pet_drag.png", "pet_walk.png")
                .forEach { repo.loadPetBitmap(outfit, it) }
        }.start()
        scheduleInitialTimers()
        nextBlinkAt = System.currentTimeMillis() + Random.nextLong(1500, 4000)
        handler.post(tickRunnable)
        handler.post(animRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> {
                Prefs.setHidden(prefs, false)
                attachView()
                updateNotification()
            }
            ACTION_HIDE -> {
                Prefs.setHidden(prefs, true)
                detachView()
                updateNotification()
            }
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_RELOAD -> {
                repo.clearCache()
                reloadDialogue()
                applySettings()
                applyActionImage(currentImage, force = true)
            }
            ACTION_REFRESH -> applySettings()
            ACTION_NOTIFICATION -> showNotificationBubble(intent)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        notificationHandler = null
        handler.removeCallbacksAndMessages(null)
        detachView()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (viewAttached) {
            clampPosition()
            updateLayout()
        }
    }

    // ---------- 前景通知 ----------

    private fun startForegroundWithNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "桌寵常駐", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        fun serviceAction(action: String, code: Int): PendingIntent =
            PendingIntent.getService(
                this, code,
                Intent(this, PetService::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        val hidden = Prefs.hidden(prefs)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pet)
            .setContentTitle("${Prefs.petName(prefs)}桌寵")
            .setContentText(if (hidden) "已隱藏，點「顯示」叫她回來" else "正在陪你")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    if (hidden) "顯示" else "隱藏",
                    serviceAction(if (hidden) ACTION_SHOW else ACTION_HIDE, 1)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(null, "結束", serviceAction(ACTION_STOP, 2)).build()
            )
            .build()
    }

    // ---------- 懸浮窗 ----------

    private fun buildViews() {
        root = FrameLayout(this)
        bubbleRoot = FrameLayout(this)

        bubble = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.VISIBLE
            // 向量手繪對話框（尾巴與框同一筆路徑連著下緣畫出，無舊三角形）
            bubbleDrawable = HandDrawnBubbleDrawable(dp(2).toFloat(), dp(7).toFloat())
            background = bubbleDrawable
            // v1.2.0 留白縮至 tight2 預覽比例：表情不貼框、不壓縮，文字系統字
            setPadding(dp(12), dp(8), dp(13), dp(8) + dp(7))
            setOnClickListener { onBubbleClicked() }
        }
        bubbleSticker = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                marginEnd = dp(6)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        bubbleText = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFF4A2B3A.toInt())
            maxWidth = dp(220)
        }
        bubble.addView(bubbleSticker)
        bubble.addView(bubbleText)

        petView = MeshPetView(this)
        setupTouch()

        bubbleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.VISIBLE
            addView(bubble, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        bubbleRoot.addView(
            bubbleBox,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            )
        )
        bubbleRoot.visibility = View.GONE
        root.addView(
            petView,
            FrameLayout.LayoutParams(petWidthPx(), petHeightPx(), Gravity.BOTTOM or Gravity.START)
        )

        val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        params = WindowManager.LayoutParams(
            petWidthPx(), petHeightPx(), type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val savedX = Prefs.petX(prefs)
            val savedY = Prefs.petY(prefs)
            x = if (savedX >= 0) savedX else screenW() - petWidthPx() - dp(16)
            y = if (savedY >= 0) savedY else screenH() - petHeightPx()
            windowAnimations = 0
        }
        bubbleParams = WindowManager.LayoutParams(
            1, 1, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            windowAnimations = 0
        }
        root.alpha = Prefs.alphaPercent(prefs) / 100f
        bubbleRoot.alpha = Prefs.alphaPercent(prefs) / 100f
        anchorLeft = params.x
        anchorBottom = params.y + petHeightPx()
        anchorInit = true
    }

    private fun attachView() {
        if (viewAttached) return
        if (!Settings.canDrawOverlays(this)) return
        try {
            wm.addView(root, params)
            viewAttached = true
            wm.addView(bubbleRoot, bubbleParams)
            bubbleAttached = true
            clampPosition()
            updateLayout()
        } catch (_: Exception) {
            viewAttached = false
            bubbleAttached = false
        }
    }

    private fun detachView() {
        if (bubbleAttached) {
            try { wm.removeView(bubbleRoot) } catch (_: Exception) { }
            bubbleAttached = false
        }
        if (!viewAttached) return
        try { wm.removeView(root) } catch (_: Exception) { }
        viewAttached = false
    }

    /** v1.2.0 雙視窗同步：本體窗只包角色（幾何不因對話框改變），
     *  對話框窗獨立定位在頭頂上方；拖動/走動時兩窗同幀更新座標。 */
    private fun updateLayout(settleAfterResize: Boolean = false) {
        if (!viewAttached) return
        val petW = petWidthPx()
        val petH = petHeightPx()
        petOffsetX = 0
        petView.layoutParams = FrameLayout.LayoutParams(petW, petH, Gravity.TOP or Gravity.START)
        // v1.2.2 視窗縮至人物不透明 bbox＋小邊距（網格晃動不裁），
        // 透明層不蓋桌面；petView 以 translation 對齊原錨點，人物不跳位
        val ins = visibleInsets()
        val margin = dp(12)
        val insL = if (petView.mirrored) ins[2] else ins[0]
        val insR = if (petView.mirrored) ins[0] else ins[2]
        winOffX = (insL - margin).coerceAtLeast(0)
        winOffY = (ins[1] - margin).coerceAtLeast(0)
        val winW = (petW - insL - insR + margin * 2).coerceIn(dp(48), petW)
        val winH = (petH - ins[1] - ins[3] + margin * 2).coerceIn(dp(48), petH)
        petView.translationX = -winOffX.toFloat()
        petView.translationY = -winOffY.toFloat()
        val newGeom = intArrayOf(winW, winH, anchorLeft + winOffX, anchorBottom - petH + winOffY)
        val old = intArrayOf(params.width, params.height, params.x, params.y)
        params.width = newGeom[0]; params.height = newGeom[1]
        params.x = newGeom[2]; params.y = newGeom[3]
        if (!old.contentEquals(newGeom)) {
            try { wm.updateViewLayout(root, params) } catch (_: Exception) { }
        }
        updateBubbleWindow()
    }

    /** 對話框窗定位：尾尖距頭頂約 dp(3~10)，朝向/切齊規則同 v1.1.4
     *  （左朝右切頭左緣、右朝左切頭右緣，跨中線即時翻）。 */
    private fun updateBubbleWindow() {
        if (!bubbleAttached) return
        if (bubbleRoot.visibility == View.GONE) {
            if (bubbleParams.width != 1 || bubbleParams.height != 1) {
                bubbleParams.width = 1; bubbleParams.height = 1
                bubbleParams.flags = bubbleParams.flags or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                try { wm.updateViewLayout(bubbleRoot, bubbleParams) } catch (_: Exception) { }
            }
            return
        }
        bubbleParams.flags = bubbleParams.flags and
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        val petW = petWidthPx(); val petH = petHeightPx()
        bubbleBox.measure(
            View.MeasureSpec.makeMeasureSpec(dp(300), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dp(200), View.MeasureSpec.AT_MOST)
        )
        val bubbleW = bubbleBox.measuredWidth
        val bubbleH = bubbleBox.measuredHeight + dp(2)
        if (bubbleW <= 0 || bubbleH <= 0) return
        // 框水平置中於角色，夾在螢幕內
        var bx = anchorLeft + petW / 2 - bubbleW / 2
        bx = bx.coerceIn(0, maxOf(0, screenW() - bubbleW))
        // 尾尖在框底上方約 dp(6)，頭頂 = anchorBottom-petH+visibleTop
        val headTop = anchorBottom - petH + visibleInsets()[1]
        val by = headTop - bubbleH + dp(5)
        val onRightHalf = anchorLeft + petW / 2 >= screenW() / 2
        bubbleDrawable.tailOnLeft = onRightHalf
        val headHalf = petW * 0.081f
        val petCenterX = anchorLeft + petW / 2f
        val lean = dp(7) * HandDrawnBubbleDrawable.TAIL_LEAN
        val tipTargetX = if (onRightHalf) petCenterX + headHalf else petCenterX - headHalf
        val baseCx = tipTargetX + if (onRightHalf) lean else -lean
        val pad = dp(6).toFloat()
        val frac = ((baseCx - bx - pad) / (bubbleW - 2 * pad)).coerceIn(0.14f, 0.86f)
        if (frac != bubbleDrawable.tailCxFraction) bubbleDrawable.tailCxFraction = frac
        bubble.invalidate()
        val old = intArrayOf(bubbleParams.width, bubbleParams.height, bubbleParams.x, bubbleParams.y)
        bubbleParams.width = bubbleW; bubbleParams.height = bubbleH
        bubbleParams.x = bx; bubbleParams.y = by
        if (!old.contentEquals(intArrayOf(bubbleW, bubbleH, bx, by))) {
            try { wm.updateViewLayout(bubbleRoot, bubbleParams) } catch (_: Exception) { }
        }
    }

    /** 目前圖不透明像素 bbox 的四邊透明邊距（pet view px）。素材方形畫布有透明邊，
     *  邊界以「看得見的角色」為準，透明邊可出螢幕，角色才能真正貼邊（v1.0.9）。 */
    private fun visibleInsets(): IntArray {
        // v1.2.1：以 MeshPetView 正規化後實際顯示幾何為準
        // v1.2.2：以目前設定尺寸計算，尺寸變更當下不依賴舊 view 尺寸
        if (petView.bitmap != null && petView.bitmap === currentBitmap)
            return petView.visibleInsetsPx(petWidthPx(), petHeightPx())
        return intArrayOf(0, 0, 0, 0)
    }

    private fun floorBottom(): Int = screenH() + visibleInsets()[3]

    private fun clampPosition() {
        if (!anchorInit) return
        val petW = petWidthPx()
        val ins = visibleInsets()
        anchorLeft = anchorLeft.coerceIn(-ins[0], maxOf(-ins[0], screenW() - petW + ins[2]))
        anchorBottom = anchorBottom.coerceIn(petHeightPx() - ins[1], floorBottom())
        params.x = anchorLeft + winOffX
        params.y = anchorBottom - petHeightPx() + winOffY
    }

    private fun petLeft(): Int = anchorLeft
    private fun petBottom(): Int = anchorBottom
    private fun isOnFloor(): Boolean = petBottom() >= floorBottom() - dp(2)
    private fun savePosition() {
        Prefs.setPetPosition(prefs, anchorLeft, anchorBottom - petHeightPx())
    }

    private fun movePetTo(left: Int, bottom: Int) {
        anchorLeft = left
        anchorBottom = bottom
        clampPosition()
        params.x = anchorLeft + winOffX
        params.y = anchorBottom - petHeightPx() + winOffY
        if (viewAttached) {
            try { wm.updateViewLayout(root, params) } catch (_: Exception) { }
            // v1.2.0 對話框窗同幀跟隨；跨中線尾巴即時翻
            if (bubbleRoot.visibility != View.GONE) updateBubbleWindow()
        }
    }

    private fun applySettings() {
        root.alpha = Prefs.alphaPercent(prefs) / 100f
        bubbleRoot.alpha = Prefs.alphaPercent(prefs) / 100f
        updateLayout()
        if (!Prefs.hidden(prefs)) attachView()
    }

    // ---------- 觸控：拖曳 / 點擊 / 長按 ----------

    private fun setupTouch() {
        var downRawX = 0f
        var downRawY = 0f
        var downPetLeft = 0
        var downPetBottom = 0
        var moved = false
        var longPressed = false
        var downAt = 0L

        val longPressRunnable = Runnable {
            if (!moved && dragging) {
                longPressed = true
                // 長按開啟衣櫥（設定頁的衣櫥清單）
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(MainActivity.EXTRA_OPEN_WARDROBE, true)
                }
                startActivity(intent)
            }
        }

        petView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!isOpaqueAt(event.x, event.y)) return@setOnTouchListener false
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downPetLeft = petLeft()
                    downPetBottom = petBottom()
                    moved = false
                    longPressed = false
                    downAt = System.currentTimeMillis()
                    dragging = true
                    walking = false
                    handler.postDelayed(longPressRunnable, 600)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moved && (abs(dx) > dp(8) || abs(dy) > dp(8))) {
                        moved = true
                        sequenceToken++; playingSequence = false
                        handler.removeCallbacks(longPressRunnable)
                        hideBubble() // 拖曳立即關框，不等淡出
                        setActionImage("pet_drag.png")
                    }
                    if (moved) {
                        movePetTo(
                            downPetLeft + dx.roundToInt(),
                            downPetBottom + dy.roundToInt()
                        )
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    dragging = false
                    val heldMs = System.currentTimeMillis() - downAt
                    when {
                        longPressed -> setActionImage("pet_idle.png")
                        moved -> onDragReleased()
                        heldMs < 500 -> onTapped()
                        else -> setActionImage("pet_idle.png")
                    }
                    true
                }
                else -> false
            }
        }
    }

    /** 觸摸點是否落在角色不透明像素上（透明背景不觸發）。 */
    private fun isOpaqueAt(viewX: Float, viewY: Float): Boolean {
        val bmp = currentBitmap ?: return true
        if (petView.width == 0 || petView.height == 0) return true
        // v1.2.1 映射含 bbox 正規化幾何與鏡像
        val frac = petView.fractionAt(viewX, viewY) ?: return true
        if (frac[0] < 0f || frac[0] >= 1f || frac[1] < 0f || frac[1] >= 1f) return false
        val bx = (frac[0] * bmp.width).toInt().coerceIn(0, bmp.width - 1)
        val by = (frac[1] * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        return android.graphics.Color.alpha(bmp.getPixel(bx, by)) > 40
    }

    private fun onDragReleased() {
        savePosition()
        // 靠近左右邊緣就吸附邊緣；不在地板上就落下
        val left = petLeft()
        when {
            left < dp(28) - visibleInsets()[0] -> movePetTo(-visibleInsets()[0], petBottom())
            left > screenW() - petWidthPx() + visibleInsets()[2] - dp(28) ->
                movePetTo(screenW() - petWidthPx() + visibleInsets()[2], petBottom())
        }
        if (!isOnFloor() && !Prefs.hoverMode(prefs)) {
            falling = true
            fallVelocity = 0f
            handler.post(fallRunnable)
        } else {
            setActionImage("pet_idle.png")
            savePosition()
            maybeSpeak("drag", chance = 0.6)
        }
        scheduleNextAction()
    }

    private val fallRunnable = object : Runnable {
        override fun run() {
            if (!falling) return
            fallVelocity += dp(2).toFloat() // 重力（px/frame^2，約 60fps）
            val newBottom = petBottom() + fallVelocity.roundToInt()
            if (newBottom >= floorBottom()) {
                movePetTo(petLeft(), floorBottom())
                falling = false
                setActionImage("pet_idle.png")
                savePosition()
                maybeSpeak("drag", chance = 0.6)
                scheduleNextAction()
            } else {
                movePetTo(petLeft(), newBottom)
                handler.postDelayed(this, 16)
            }
        }
    }

    private fun onTapped() {
        val now = System.currentTimeMillis()
        if (now - tapWindowStart > 3000) {
            tapWindowStart = now
            tapCount = 0
        }
        tapCount++
        if (tapCount >= 5) {
            tapCount = 0
            setActionImage("pet_shy.png")
            speak("tap_many") ?: speak("tap")
        } else {
            setActionImage(if (tapCount % 2 == 1) "pet_happy.png" else "pet_shy.png")
            speak("tap")
        }
        actionUntil = now + 1600
        handler.postDelayed({
            if (!dragging && !falling && !walking &&
                System.currentTimeMillis() >= actionUntil
            ) {
                setActionImage("pet_idle.png")
                scheduleNextAction()
            }
        }, 1700)
    }

    // ---------- 行為狀態機 ----------

    private fun scheduleInitialTimers() {
        val now = System.currentTimeMillis()
        nextActionAt = now + Random.nextLong(6_000, 14_000)
        nextWalkAt = now + Random.nextLong(20_000, 50_000)
        nextIdleTalkAt = now + idleTalkInterval()
        nextMinuteCheckAt = now + 5_000
    }

    private fun scheduleNextAction() {
        nextActionAt = System.currentTimeMillis() + Random.nextLong(8_000, 20_000)
    }

    private fun idleTalkInterval(): Long = when (Prefs.talkFrequency(prefs)) {
        0 -> Long.MAX_VALUE / 2 // 安靜：不主動閒聊（時間情境仍會，見 minuteCheck）
        2 -> Random.nextLong(45_000, 90_000)
        else -> Random.nextLong(150_000, 300_000)
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (viewAttached && !dragging && !falling) {
                if (!walking && now >= nextActionAt && now >= actionUntil) {
                    doRandomIdleAction()
                }
                if (!walking && Prefs.wanderEnabled(prefs) && (isOnFloor() || Prefs.hoverMode(prefs)) &&
                    now >= nextWalkAt && now >= actionUntil
                ) {
                    startWalk()
                }
                if (now >= nextIdleTalkAt) {
                    nextIdleTalkAt = now + idleTalkInterval()
                    if (Prefs.talkFrequency(prefs) > 0) maybeSpeak("idle", chance = 0.8)
                }
            }
            if (now >= nextMinuteCheckAt) {
                nextMinuteCheckAt = now + 60_000
                minuteCheck()
            }
            handler.postDelayed(this, 500)
        }
    }

    private fun doRandomIdleAction() {
        val outfit = repo.outfitInfo(Prefs.outfit(prefs))
        // 候選池：(圖片, 權重, 持續秒數, 特典動作或 null)
        data class Candidate(
            val image: String, val weight: Int, val durationSec: Int,
            val special: SpecialAction? = null
        )
        val pool = mutableListOf(
            Candidate("pet_idle.png", 5, Random.nextInt(6, 13)),
            Candidate("pet_sit.png", 3, Random.nextInt(8, 16)),
            Candidate("pet_stretch.png", 2, if (outfit.sequences.values.any { it.trigger == "pet_stretch.png" }) 4 else 3),
            Candidate("pet_sleep.png", 2, Random.nextInt(12, 25)),
            Candidate("pet_watch.png", 2, Random.nextInt(8, 16))
        )
        // 表情變體（pet_idle_<expr>.png 存在才入池，缺圖跳過）
        for (expr in outfit.expressions) {
            if (expr == "closed") continue
            val img = "pet_idle_$expr.png"
            if (repo.hasOwnPetImage(outfit.name, img)) {
                pool.add(Candidate(img, 1, Random.nextInt(4, 8)))
            }
        }
        for (special in outfit.specialActions) {
            // 特典圖不存在就跳過，不崩潰（規格要求）
            if (repo.hasPetImage(outfit.name, special.image)) {
                pool.add(Candidate(special.image, special.weight, special.durationSec, special))
            }
        }
        val totalWeight = pool.sumOf { it.weight }
        var roll = Random.nextInt(totalWeight)
        var chosen = pool.first()
        for (c in pool) {
            if (roll < c.weight) { chosen = c; break }
            roll -= c.weight
        }
        setActionImage(chosen.image)
        chosen.special?.let { sp ->
            if (sp.frames.size > 1) {
                var idx = 0
                val until = System.currentTimeMillis() + chosen.durationSec * 1000L
                val frameRun = object : Runnable {
                    override fun run() {
                        if (dragging || falling || System.currentTimeMillis() >= until) return
                        idx = (idx + 1) % sp.frames.size
                        applyActionImage(sp.frames[idx], force = true)
                        handler.postDelayed(this, 500)
                    }
                }
                handler.postDelayed(frameRun, 500)
            }
        }
        actionUntil = System.currentTimeMillis() + chosen.durationSec * 1000L
        nextActionAt = actionUntil + Random.nextLong(4_000, 12_000)
        chosen.special?.dialogue?.let { line ->
            if (System.currentTimeMillis() >= notificationBubbleUntil)
                showBubble(line, chosen.special?.sticker, seconds = 5)
        }
    }

    private fun startWalk() {
        // 水平走動（v1.0.9：懸停時在目前高度走，不只地板；範圍以可見角色貼邊為準）
        val ins = visibleInsets()
        val minLeft = -ins[0]
        val maxLeft = screenW() - petWidthPx() + ins[2]
        if (maxLeft <= minLeft) return
        walkBottom = petBottom()
        walkTargetX = Random.nextInt(minLeft, maxLeft)
        if (abs(walkTargetX - petLeft()) < dp(40)) {
            nextWalkAt = System.currentTimeMillis() + Random.nextLong(20_000, 45_000)
            return
        }
        walking = true
        facingLeft = walkTargetX < petLeft()
        // v1.2.1 朝向修正：原圖臉朝左，向左走不翻、向右走才鏡像（舊版反了變倒退跳）
        petView.mirrored = !facingLeft
        setActionImage("pet_walk.png")
        handler.post(walkRunnable)
    }

    private val walkRunnable = object : Runnable {
        override fun run() {
            if (!walking || dragging || falling) {
                walking = false
                petView.translationY = 0f
                return
            }
            val step = dp(2) // 約 60dp/秒（33ms 一幀）
            val left = petLeft()
            val diff = walkTargetX - left
            if (abs(diff) <= step) {
                movePetTo(walkTargetX, walkBottom)
                walking = false
                petView.translationY = 0f
                facingLeft = false; petView.mirrored = false
                setActionImage("pet_idle.png")
                savePosition()
                nextWalkAt = System.currentTimeMillis() + Random.nextLong(25_000, 60_000)
                scheduleNextAction()
                return
            }
            movePetTo(left + if (diff > 0) step else -step, walkBottom)
            // v1.2.1 不再上下彈跳（像跳）；步伐感交給 MeshPetView 身體輕晃+頭髮拖尾
            petView.translationY = 0f
            handler.postDelayed(this, 33)
        }
    }

    /** 每分鐘檢查：時間情境台詞、低電量、自動換裝。 */
    private fun minuteCheck() {
        val now = System.currentTimeMillis()
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

        val context = when (hour) {
            in 7..9 -> "morning"
            in 12..12 -> "lunch"
            in 22..23 -> "night"
            in 0..4 -> "late_night"
            else -> null
        }
        if (context != null && viewAttached &&
            now - Prefs.lastContextAt(prefs, context) >= 3_600_000L
        ) {
            if (speak(context) != null) {
                Prefs.setLastContextAt(prefs, context, now)
            }
        }

        // 低電量（<20% 且未充電），同樣 1 小時冷卻
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (battery != null && viewAttached) {
            val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            if (level >= 0 && scale > 0 && !charging && level * 100 / scale < 20 &&
                now - Prefs.lastContextAt(prefs, "battery_low") >= 3_600_000L
            ) {
                if (speak("battery_low") != null) {
                    Prefs.setLastContextAt(prefs, "battery_low", now)
                }
            }
        }

        // 自動換裝：手動換裝優先，直到下一個整點
        if (Prefs.autoOutfitEnabled(prefs) && now >= Prefs.manualOutfitUntil(prefs)) {
            val minute = Calendar.getInstance().get(Calendar.MINUTE)
            val nowMinutes = hour * 60 + minute
            val target = repo.listOutfits().firstOrNull { outfit ->
                outfit.autoTime?.let { inTimeRange(it, nowMinutes) } == true
            }
            if (target != null && target.name != Prefs.outfit(prefs)) {
                Prefs.setOutfit(prefs, target.name, manual = false)
                repo.clearCache()
                applyActionImage(currentImage, force = true)
            }
        }
    }

    /** "07:00-22:00" 或跨午夜 "22:00-07:00" */
    private fun inTimeRange(range: String, nowMinutes: Int): Boolean {
        val parts = range.split("-")
        if (parts.size != 2) return false
        fun parse(s: String): Int? {
            val hm = s.trim().split(":")
            if (hm.size != 2) return null
            val h = hm[0].toIntOrNull() ?: return null
            val m = hm[1].toIntOrNull() ?: return null
            return h * 60 + m
        }
        val start = parse(parts[0]) ?: return false
        val end = parse(parts[1]) ?: return false
        return if (start <= end) nowMinutes in start until end
        else nowMinutes >= start || nowMinutes < end
    }

    // ---------- 圖片與對話框 ----------

    /** v1.2.2 動作切換/恢復站位前先淡出關對話框，避免框蓋到人物（萊姆建議，
     *  不改對話框位置）。keepBubble 給「動作＋新對話」配對的通知用；
     *  淡出期間若有新對話跳出（點擊台詞），showBubble 會先套用 pending 動作
     *  再顯示新框，不誤關正常對話。 */
    private fun setActionImage(
        imageFile: String, force: Boolean = false, keepBubble: Boolean = false
    ) {
        // 連續幀序列：觸發圖命中 sequences 定義且幀圖齊全時依序播放（缺圖跳過不破圖）
        if (!playingSequence) {
            val info = repo.outfitInfo(Prefs.outfit(prefs))
            val seq = info.sequences.values.firstOrNull { it.trigger == imageFile }
            if (seq != null && !info.staticOnly &&
                seq.frames.all { repo.hasOwnPetImage(info.name, it) }) {
                if (!keepBubble && bubbleRoot.visibility == View.VISIBLE)
                    closeBubbleThen { playSequence(seq) }
                else playSequence(seq)
                return
            }
        }
        if (!force && imageFile == currentImage && petView.bitmap != null) return
        if (!keepBubble && bubbleRoot.visibility == View.VISIBLE) {
            closeBubbleThen { applyActionImage(imageFile, force) }
            return
        }
        applyActionImage(imageFile, force)
    }

    private fun closeBubbleThen(action: () -> Unit) {
        if (bubbleRoot.visibility != View.VISIBLE) { action(); return }
        val token = ++bubbleFadeToken
        val alreadyFading = pendingAction != null
        pendingAction = action
        if (!alreadyFading) bubble.alpha = 1f
        bubble.animate().cancel()
        bubble.animate().alpha(0f).setDuration(180).withEndAction {
            if (token != bubbleFadeToken) return@withEndAction
            pendingAction = null
            hideBubble()
            action()
        }.start()
    }

    private fun applyActionImage(imageFile: String, force: Boolean = false) {
        if (!force && imageFile == currentImage && petView.bitmap != null) return
        currentImage = imageFile
        val outfitName = Prefs.outfit(prefs)
        if (outfitName != lastDialogueOutfit) reloadDialogue()
        val info = repo.outfitInfo(outfitName)
        petView.staticOnly = info.staticOnly || !info.animationEnabled
        petView.outfitScale = info.displayScale
        petView.actionScales = info.actionScales
        petView.actionImage = imageFile
        petView.closedBitmap = if (repo.hasOwnPetImage(outfitName, "pet_idle_closed.png"))
            repo.loadPetBitmap(outfitName, "pet_idle_closed.png") else null
        val bmp = repo.loadPetBitmap(outfitName, imageFile)
        if (bmp != null && bmp !== currentBitmap) {
            currentBitmap = bmp
            petView.bitmap = bmp
        }
        // 缺圖時保留上一張，不崩潰
        // v1.2.2 視窗隨動作 bbox 縮放（橫式 sleep/watch 與直式 idle 寬高不同）；
        // 連續幀播放中不逐幀縮放免抖動，序列結束回 idle 時再更新
        if (viewAttached && !playingSequence) updateLayout()
    }

    private fun playSequence(seq: SequenceDef) {
        val token = ++sequenceToken
        playingSequence = true
        var idx = 0
        val step = object : Runnable {
            override fun run() {
                if (token != sequenceToken || dragging || falling) {
                    playingSequence = false
                    return
                }
                if (idx >= seq.frames.size) {
                    playingSequence = false
                    setActionImage("pet_idle.png", force = true)
                    scheduleNextAction()
                    return
                }
                applyActionImage(seq.frames[idx], force = true)
                val dur = seq.durationsMs.getOrElse(idx) { 500L }
                idx++
                handler.postDelayed(this, dur)
            }
        }
        handler.post(step)
    }

    // 網格動畫迴圈：約30fps，隱藏/靜態套降頻；眨眼隨機排程（開→半閉→閉→半閉→開）
    private var nextBlinkAt = 0L
    private var blinkStartAt = 0L
    private val animRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (viewAttached && !petView.staticOnly) {
                if (currentImage == "pet_idle.png" && petView.closedBitmap != null) {
                    if (blinkStartAt == 0L && now >= nextBlinkAt) blinkStartAt = now
                    if (blinkStartAt != 0L) {
                        val el = now - blinkStartAt
                        petView.blinkPhase = when {
                            el < 70 -> 0.5f
                            el < 210 -> 1f
                            el < 280 -> 0.5f
                            else -> { blinkStartAt = 0L
                                nextBlinkAt = now + Random.nextLong(2400, 5600); 0f }
                        }
                    }
                } else petView.blinkPhase = 0f
                petView.invalidate()
                handler.postDelayed(this, 33)
            } else {
                handler.postDelayed(this, 250)
            }
        }
    }

    private var lastDialogueOutfit: String? = null
    /** 台詞載入（v1.2.0）：選「跟隨服裝」時用目前服裝 dialogue.json，
     *  無專屬退回預設；手動選台詞包時手動優先，不受換裝影響。 */
    private fun reloadDialogue() {
        val selection = Prefs.dialoguePack(prefs)
        lastDialogueOutfit = Prefs.outfit(prefs)
        dialogue = if (selection == "follow_outfit") {
            repo.loadOutfitDialogue(Prefs.outfit(prefs))
                .ifEmpty { repo.loadDialogue("default") }
        } else repo.loadDialogue(selection)
    }

    private fun speak(context: String): DialogueLine? {
        // 通知框顯示期間不准台詞蓋掉通知原文（v1.1.0）
        if (System.currentTimeMillis() < notificationBubbleUntil) return null
        val lines = dialogue[context]
        if (lines.isNullOrEmpty()) return null
        val line = lines.random()
        showBubble(line.text, line.sticker, seconds = 5)
        return line
    }

    private fun maybeSpeak(context: String, chance: Double) {
        if (Random.nextDouble() < chance) speak(context)
    }

    private fun showBubble(text: String, sticker: String?, seconds: Int, isNotification: Boolean = false) {
        if (!viewAttached) return
        // v1.2.2 新對話優先：取消進行中的淡出關框，先套用 pending 動作再顯示新框
        bubbleFadeToken++
        bubble.animate().cancel()
        bubble.alpha = 1f
        pendingAction?.let { pendingAction = null; it() }
        bubblePendingIntent = null
        bubblePackage = null
        bubbleText.text = text
        val stickerBmp = sticker?.let { repo.loadSticker(it) }
        if (stickerBmp != null) {
            bubbleSticker.setImageBitmap(stickerBmp)
            bubbleSticker.visibility = View.VISIBLE
        } else {
            bubbleSticker.visibility = View.GONE
        }
        // 尾巴翻邊（v1.1.4）：以螢幕中心判斷，桌寵在左側尾巴朝右（尾尖切齊頭左緣），
        // 在右側尾巴朝左（尾尖切齊頭右緣）。tailOnLeft=true 代表尾巴朝左。
        bubbleDrawable.tailOnLeft = petLeft() + petWidthPx() / 2 >= screenW() / 2
        bubble.invalidate()
        // v1.2.0 對話框獨立窗：先量測定位再顯示，本體窗幾何不動、不閃不拉人
        bubbleRoot.visibility = View.INVISIBLE
        updateBubbleWindow()
        bubbleRoot.visibility = View.VISIBLE
        updateBubbleWindow()
        if (isNotification) notificationBubbleUntil =
            System.currentTimeMillis() + seconds * 1000L
        handler.removeCallbacks(hideBubbleRunnable)
        handler.postDelayed(hideBubbleRunnable, seconds * 1000L)
    }

    private val hideBubbleRunnable = Runnable { hideBubble() }

    private fun hideBubble() {
        bubble.animate().cancel()
        bubble.alpha = 1f
        if (bubbleRoot.visibility != View.VISIBLE) return
        notificationBubbleUntil = 0L
        bubbleRoot.visibility = View.GONE
        bubblePendingIntent = null
        bubblePackage = null
        updateBubbleWindow() // 縮成 1x1 不可觸摸，本體窗不動
        // 淡出途中被逾時/點擊先關框時，pending 動作仍要套用不遺失
        pendingAction?.let { pendingAction = null; it() }
    }

    private fun onBubbleClicked() {
        val pending = bubblePendingIntent
        val pkg = bubblePackage
        hideBubble()
        when {
            pending != null -> try { pending.send() } catch (_: Exception) { }
            pkg != null -> {
                val launch = packageManager.getLaunchIntentForPackage(pkg)
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launch)
                }
            }
        }
    }

    private fun showNotificationBubble(intent: Intent) {
        @Suppress("DEPRECATION")
        showNotificationBubble(
            intent.getStringExtra(EXTRA_NOTIF_TITLE).orEmpty(),
            intent.getStringExtra(EXTRA_NOTIF_TEXT).orEmpty(),
            intent.getStringExtra(EXTRA_NOTIF_PACKAGE).orEmpty(),
            intent.getParcelableExtra(EXTRA_NOTIF_PENDING_INTENT)
        )
    }

    private fun showNotificationBubble(title: String, text: String, pkg: String, pending: PendingIntent?) {
        if (!viewAttached) attachView()
        if (!viewAttached) return
        // v1.1.0 顯示通知原文（標題+內文），不換成桌寵台詞
        val display = listOf(title, text).filter { it.isNotEmpty() }.joinToString("\n")
        if (display.isEmpty()) return
        showBubble(display, Prefs.notifySticker(prefs), Prefs.notifyShowSeconds(prefs),
            isNotification = true)
        bubblePendingIntent = pending
        bubblePackage = pkg.ifEmpty { null }
        setActionImage("pet_happy.png", keepBubble = true)
        actionUntil = System.currentTimeMillis() + 2000
        handler.postDelayed({
            if (!dragging && !falling && !walking &&
                System.currentTimeMillis() >= actionUntil
            ) setActionImage("pet_idle.png", keepBubble = true)
        }, 2100)
    }
}

/** 粉嫩手繪風對話框底圖：奶油底、粉色微抖描邊、小愛心與星星裝飾，任意尺寸拉伸不糊。 */
class HandDrawnBubbleDrawable(
    private val strokeW: Float,
    private val tailH: Float = 0f
) : android.graphics.drawable.Drawable() {
    var tailOnLeft: Boolean = true // true=尾尖朝左（桌寵在右半）、false=朝右（左半）
    var tailCxFraction: Float = 0.5f // 基部中心位置，由 PetService 依尾尖切齊頭緣反推（v1.1.4 朝向反側）

    companion object {
        // v1.1.3 尾尖水平偏移 = tailH * TAIL_LEAN。舊版 0.18（約 1dp）幾乎看不出朝向，
        // 萊姆截圖說尾巴還是沒修；改 0.85 讓尾巴明顯勾向該側，PetService 對齊尾尖時共用此值。
        const val TAIL_LEAN = 0.85f
    }
    // v1.0.8 向量手繪對話框：黑線微抖、兩側小弧線，隨文字伸縮即時繪製，尾巴不拉歪
    private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFBF5.toInt(); style = android.graphics.Paint.Style.FILL }
    private val stroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF222222.toInt(); style = android.graphics.Paint.Style.STROKE
        strokeWidth = strokeW; strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND }

    override fun draw(canvas: android.graphics.Canvas) {
        val b = bounds
        val pad = strokeW * 3f
        val left = b.left + pad; val top = b.top + pad
        val right = b.right - pad; val bottom = b.bottom - pad - tailH
        val r = minOf((bottom - top) * 0.42f, 44f)
        // 微抖圓角框：各邊中點略偏移，模擬手繪
        val path = android.graphics.Path().apply {
            moveTo(left + r, top + 1f)
            quadTo((left + right) / 2, top - 1.5f, right - r, top + 1f)
            quadTo(right + 1f, top + 1f, right - 1f, top + r)
            quadTo(right + 1.5f, (top + bottom) / 2, right - 1f, bottom - r)
            quadTo(right - 1f, bottom - 1f, right - r, bottom + 1f)
            // 尾巴連著下緣一筆畫出（v1.0.9）：下緣走到尾巴基部，微抖曲線下探成尖再回下緣
            run {
                val tailCx = left + (right - left) * tailCxFraction
                val halfBase = tailH * 0.55f // 小尾巴：基部窄（照萊姆手繪）
                // v1.1.3 明顯勾向：尾尖偏移 TAIL_LEAN*tailH，兩側弧不對稱——
                // 朝向側弧線較陡直下探、背向側弧線較平緩拉長，方向一眼可辨。
                val dir = if (tailOnLeft) -1f else 1f // 朝左=-1、朝右=+1
                val tipX = tailCx + dir * tailH * TAIL_LEAN
                quadTo((right - r + tailCx + halfBase) / 2, bottom + 1.5f, tailCx + halfBase, bottom - 0.5f)
                quadTo(tailCx + halfBase * 0.55f + dir * tailH * 0.35f, bottom + tailH * 0.62f,
                    tipX, bottom + tailH)
                quadTo(tailCx - halfBase * 0.72f + dir * tailH * 0.30f, bottom + tailH * 0.42f,
                    tailCx - halfBase, bottom - 0.5f)
                quadTo((tailCx - halfBase + left + r) / 2, bottom + 1.5f, left + r, bottom - 1f)
            }
            quadTo(left - 1f, bottom - 1f, left + 1f, bottom - r)
            quadTo(left - 1.5f, (top + bottom) / 2, left + 1f, top + r)
            quadTo(left + 1f, top + 1f, left + r, top + 1f)
            close()
        }
        canvas.drawPath(path, fill)
        canvas.drawPath(path, stroke)
        // 兩側小弧線（右上、左下，照萊姆手繪圖）
        val arc = android.graphics.Path().apply {
            moveTo(right - r * 0.35f, top - pad * 0.75f)
            quadTo(right + pad * 0.55f, top + r * 0.10f, right + pad * 0.35f, top + r * 0.62f)
            moveTo(left + r * 0.35f, bottom + pad * 0.75f)
            quadTo(left - pad * 0.55f, bottom - r * 0.10f, left - pad * 0.35f, bottom - r * 0.62f)
        }
        canvas.drawPath(arc, stroke)
    }

    override fun setAlpha(alpha: Int) { fill.alpha = alpha; stroke.alpha = alpha }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {
        fill.colorFilter = cf; stroke.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}
