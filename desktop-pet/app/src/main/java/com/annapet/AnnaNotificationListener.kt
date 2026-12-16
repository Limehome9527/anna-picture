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
    private var lastPostedAt: Long = 0L

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (!PetService.isRunning) return // 桌寵沒在跑就不拉起
        val prefs = Prefs.of(this)
        if (!Prefs.notifyLinkEnabled(prefs)) return
        val source = Prefs.notifySourcePackage(prefs)
        if (source.isEmpty()) return
        // 不是指定來源：連內容都不讀，直接丟棄
        if (sbn.packageName != source) return

        // 防吵：同一則通知更新（同 key）不重複跳；
        // 短時間多則只顯示最新一則（PetService 端直接取代目前對話框，不排隊）。
        val now = System.currentTimeMillis()
        if (sbn.key == lastKey && now - lastPostedAt < 10_000L) return
        lastKey = sbn.key
        lastPostedAt = now

        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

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
        try {
            startService(intent)
        } catch (_: Exception) {
            // 桌寵服務未啟動時不強行拉起，避免背景啟動限制與打擾
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // 不處理移除事件；對話框逾時自動消失
    }
}
