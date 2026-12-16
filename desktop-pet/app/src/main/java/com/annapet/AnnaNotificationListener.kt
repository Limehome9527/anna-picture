package com.annapet

import android.app.Notification
import android.content.ComponentName
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * 本體連動：桌寵自己盯通知。
 *
 * 隱私原則（規格書明定）：
 * - 只處理設定中指定 package 的通知；其他 App 的通知立即丟棄，
 *   不讀內容、不儲存、不記錄。
 * - 指定來源的通知也只即時轉交給 PetService 顯示，不落地儲存。
 * - 連動關閉或未填來源 package 時，完全不處理。
 */
class AnnaNotificationListener : NotificationListenerService() {

    private var lastKey: String? = null
    private var lastText: String? = null
    private var lastPostedAt: Long = 0L

    override fun onListenerConnected() {
        super.onListenerConnected()
        Prefs.setNotifyListenerConnectedAt(Prefs.of(this), System.currentTimeMillis())
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        // 更新安裝後監聽器常被系統斷開未重連：主動要求 rebind（v1.1.1）
        try {
            requestRebind(ComponentName(this, AnnaNotificationListener::class.java))
        } catch (_: Exception) { }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        // 桌寵自身前景通知（「正在陪你」）不是來源通知，永遠忽略
        if (sbn.packageName == packageName) return
        val prefs = Prefs.of(this)
        var source = Prefs.notifySourcePackage(prefs)
        // v1.1.2：來源若被選成桌寵自己，永遠收不到（自身通知被忽略），視同未設定重找
        if (source == packageName) source = ""
        if (source.isEmpty()) {
            // 來源未設定時自動找 Muse 本體：排除自己、名稱完全等於 Muse 優先，
            // 其次名稱以 Muse 開頭、package 含 muse（避免誤選名稱含 muse 的其他 App）
            val candidates = packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .filter { it.activityInfo.packageName != packageName }
                .map { it.activityInfo.packageName to
                    it.loadLabel(packageManager).toString().trim() }
                .distinctBy { it.first }
            val muse = candidates.firstOrNull { it.second.equals("Muse", true) }
                ?: candidates.firstOrNull { it.second.startsWith("Muse", true) }
                ?: candidates.firstOrNull { it.first.contains("muse", true) }
            if (muse == null) {
                Prefs.setNotifyLastEvent(prefs, "來源未設定且找不到 Muse", sbn.packageName)
                return
            }
            source = muse.first
            Prefs.setNotifySourcePackage(prefs, source)
        }
        // 不是指定來源：內容不讀，只記 package 供診斷核對來源是否選錯（v1.1.2）
        if (sbn.packageName != source) {
            Prefs.setNotifyLastEvent(prefs, "非來源已忽略（設定來源：$source）", sbn.packageName)
            return
        }
        if (!Prefs.notifyLinkEnabled(prefs)) {
            Prefs.setNotifyLastEvent(prefs, "連動未開啟", sbn.packageName)
            return
        }

        // 防吵：同一則通知更新（同 key）不重複跳；
        // 短時間多則只顯示最新一則（PetService 端直接取代目前對話框，不排隊）。
        val extras = sbn.notification.extras
        var title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (title.isEmpty())
            title = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.trim().orEmpty()
        if (title.isEmpty())
            title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        // v1.1.0 取通知原文：優先 MessagingStyle 最後一則 / BIG_TEXT（完整內文），
        // 再退 TEXT_LINES / TEXT / SUB_TEXT，避免只拿到摘要或被台詞取代
        var text = ""
        try {
            @Suppress("DEPRECATION")
            val arr = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            val last = arr?.lastOrNull() as? android.os.Bundle
            text = last?.getCharSequence("text")?.toString()?.trim().orEmpty()
        } catch (_: Exception) { }
        if (text.isEmpty()) text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            @Suppress("DEPRECATION")
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            text = lines?.lastOrNull()?.toString()?.trim().orEmpty()
        }
        if (text.isEmpty()) text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) text = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) text = extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) text = extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) text = sbn.notification.tickerText?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) {
            Prefs.setNotifyLastEvent(prefs, "內容為空未顯示", sbn.packageName)
            return
        }
        // 群組摘要且無內文不跳，避免空框
        if (text.isEmpty() &&
            (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) {
            Prefs.setNotifyLastEvent(prefs, "群組摘要無內文未顯示", sbn.packageName)
            return
        }

        val now = System.currentTimeMillis()
        val dedupeKey = title + "|" + text
        if (sbn.key == lastKey && dedupeKey == lastText && now - lastPostedAt < 10_000L) {
            Prefs.setNotifyLastEvent(prefs, "同內容去重未顯示", sbn.packageName)
            return
        }
        lastKey = sbn.key
        lastText = dedupeKey
        lastPostedAt = now

        val intent = Intent(this, PetService::class.java).apply {
            action = PetService.ACTION_NOTIFICATION
            putExtra(PetService.EXTRA_NOTIF_TITLE, title.take(80))
            putExtra(PetService.EXTRA_NOTIF_TEXT, text.take(200))
            putExtra(PetService.EXTRA_NOTIF_PACKAGE, sbn.packageName)
            // 點對話框時觸發通知原本的 PendingIntent 跳回本體
            sbn.notification.contentIntent?.let {
                putExtra(PetService.EXTRA_NOTIF_PENDING_INTENT, it)
            }
        }
        // 同 process 直達 PetService（背景 startService 在 Android 12+ 會被擋，這是收不到主因）
        val handler = PetService.notificationHandler
        if (handler != null) {
            handler(title.take(80), text.take(200), sbn.packageName,
                sbn.notification.contentIntent)
            Prefs.setNotifyLastEvent(prefs, "已顯示原文", sbn.packageName)
            return
        }
        Prefs.setNotifyLastEvent(prefs, "桌寵未執行，嘗試拉起", sbn.packageName)
        // 桌寵沒在跑：用 startForegroundService 拉起（通知監聽器屬豁免情境，失敗就放棄）
        try {
            startForegroundService(intent)
        } catch (_: Exception) {
            try { startService(intent) } catch (_: Exception) { }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // 不處理移除事件；對話框逾時自動消失
    }
}
