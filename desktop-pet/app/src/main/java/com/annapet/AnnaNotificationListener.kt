package com.annapet

import android.app.Notification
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

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val prefs = Prefs.of(this)
        if (!Prefs.notifyLinkEnabled(prefs)) return
        var source = Prefs.notifySourcePackage(prefs)
        if (source.isEmpty()) {
            // 來源未設定時自動找 Muse（與設定頁相同邏輯），找到就存起來
            val muse = packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .firstOrNull { it.loadLabel(packageManager).toString()
                    .contains("Muse", ignoreCase = true) }
            if (muse == null) return
            source = muse.activityInfo.packageName
            Prefs.setNotifySourcePackage(prefs, source)
        }
        // 不是指定來源：連內容都不讀，直接丟棄
        if (sbn.packageName != source) return

        // 防吵：同一則通知更新（同 key）不重複跳；
        // 短時間多則只顯示最新一則（PetService 端直接取代目前對話框，不排隊）。
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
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
        if (title.isEmpty() && text.isEmpty()) return
        // 群組摘要且無內文不跳，避免空框
        if (text.isEmpty() &&
            (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val now = System.currentTimeMillis()
        val dedupeKey = title + "|" + text
        if (sbn.key == lastKey && dedupeKey == lastText && now - lastPostedAt < 10_000L) return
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
            return
        }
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
