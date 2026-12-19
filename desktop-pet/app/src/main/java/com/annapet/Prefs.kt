package com.annapet

import android.content.Context
import android.content.SharedPreferences

/** 所有使用者設定集中在這裡，MainActivity 與 PetService 共用同一份。 */
object Prefs {
    private const val NAME = "pet_prefs"

    fun of(context: Context): SharedPreferences =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    // 角色大小 v1.2.1：連續滑桿 dp。舊三段（小110/中150/大200）遷移不跳大小，
    // 舊「大」200dp 成為滑桿中間值，往上可放大到 320dp 看表情細節，往下縮到 80dp。
    const val SIZE_MIN_DP = 80
    const val SIZE_MAX_DP = 320
    fun sizeDp(p: SharedPreferences): Int {
        if (!p.contains("size_dp")) {
            val migrated = when (p.getInt("size_index", 1)) { 0 -> 110; 2 -> 200; else -> 150 }
            p.edit().putInt("size_dp", migrated).apply()
            return migrated
        }
        return p.getInt("size_dp", 150).coerceIn(SIZE_MIN_DP, SIZE_MAX_DP)
    }
    fun setSizeDp(p: SharedPreferences, v: Int) =
        p.edit().putInt("size_dp", v.coerceIn(SIZE_MIN_DP, SIZE_MAX_DP)).apply()

    /** 角色寬度 dp（本體窗為方形，高度=寬度） */
    fun petWidthDp(p: SharedPreferences): Int = sizeDp(p)

    fun alphaPercent(p: SharedPreferences) = p.getInt("alpha_percent", 100).coerceIn(30, 100)
    fun setAlphaPercent(p: SharedPreferences, v: Int) =
        p.edit().putInt("alpha_percent", v.coerceIn(30, 100)).apply()

    fun wanderEnabled(p: SharedPreferences) = p.getBoolean("wander", true)
    fun setWanderEnabled(p: SharedPreferences, v: Boolean) = p.edit().putBoolean("wander", v).apply()

    // 對話頻率：0=安靜 1=普通 2=吵鬧
    fun talkFrequency(p: SharedPreferences) = p.getInt("talk_freq", 1)
    fun setTalkFrequency(p: SharedPreferences, v: Int) = p.edit().putInt("talk_freq", v).apply()

    fun outfit(p: SharedPreferences): String = p.getString("outfit", "default") ?: "default"
    fun setOutfit(p: SharedPreferences, name: String, manual: Boolean) {
        val e = p.edit().putString("outfit", name)
        if (manual) {
            // 手動換裝優先於自動換裝，直到下一個整點（時段切換點的近似）
            val now = System.currentTimeMillis()
            val nextHour = (now / 3_600_000L + 1) * 3_600_000L
            e.putLong("manual_outfit_until", nextHour)
        }
        e.apply()
    }
    fun manualOutfitUntil(p: SharedPreferences) = p.getLong("manual_outfit_until", 0L)

    fun autoOutfitEnabled(p: SharedPreferences) = p.getBoolean("auto_outfit", false)
    fun setAutoOutfitEnabled(p: SharedPreferences, v: Boolean) =
        p.edit().putBoolean("auto_outfit", v).apply()

    // 台詞包選擇："follow_outfit" = 跟隨服裝專屬台詞（v1.2.0 預設），
    // "all" = 全部混用，否則為檔名；手動選的優先於服裝專屬
    fun dialoguePack(p: SharedPreferences): String =
        p.getString("dialogue_pack", "follow_outfit") ?: "follow_outfit"
    fun setDialoguePack(p: SharedPreferences, v: String) =
        p.edit().putString("dialogue_pack", v).apply()

    // 本體通知連動
    fun notifyLinkEnabled(p: SharedPreferences) = p.getBoolean("notify_link", false)
    fun setNotifyLinkEnabled(p: SharedPreferences, v: Boolean) =
        p.edit().putBoolean("notify_link", v).apply()

    /** 只處理這個 package 的通知；空白 = 不處理任何通知。素材方整合時填 Muse App 的 package name。 */
    fun notifySourcePackage(p: SharedPreferences): String =
        (p.getString("notify_source_package", "") ?: "").trim()
    fun setNotifySourcePackage(p: SharedPreferences, v: String) =
        p.edit().putString("notify_source_package", v.trim()).apply()

    fun notifySticker(p: SharedPreferences): String =
        (p.getString("notify_sticker", "excited") ?: "excited").trim().ifEmpty { "excited" }
    fun setNotifySticker(p: SharedPreferences, v: String) =
        p.edit().putString("notify_sticker", v.trim()).apply()

    // 通知診斷（只存時間與結果代碼，不存通知內容）：設定頁顯示監聽器是否活著、上一則來源通知下場
    fun notifyListenerConnectedAt(p: SharedPreferences) = p.getLong("notify_listener_connected_at", 0L)
    fun setNotifyListenerConnectedAt(p: SharedPreferences, at: Long) =
        p.edit().putLong("notify_listener_connected_at", at).apply()
    fun notifyLastEventAt(p: SharedPreferences) = p.getLong("notify_last_event_at", 0L)
    fun notifyLastResult(p: SharedPreferences): String = p.getString("notify_last_result", "") ?: ""
    /** v1.1.2 診斷：實際收到通知的 package（只存 package 與時間，不存內容），
     *  用來核對設定來源是否選錯 Muse 本體。 */
    fun notifyLastPackage(p: SharedPreferences): String =
        p.getString("notify_last_package", "") ?: ""
    fun setNotifyLastEvent(p: SharedPreferences, result: String, pkg: String = "") {
        val e = p.edit().putLong("notify_last_event_at", System.currentTimeMillis())
            .putString("notify_last_result", result)
        if (pkg.isNotEmpty()) e.putString("notify_last_package", pkg)
        e.apply()
    }

    fun notifyShowSeconds(p: SharedPreferences) = p.getInt("notify_show_sec", 15).coerceIn(3, 60)
    fun setNotifyShowSeconds(p: SharedPreferences, v: Int) =
        p.edit().putInt("notify_show_sec", v.coerceIn(3, 60)).apply()

    // 位置記憶
    fun petX(p: SharedPreferences) = p.getInt("pet_x", -1)
    fun petY(p: SharedPreferences) = p.getInt("pet_y", -1)
    fun setPetPosition(p: SharedPreferences, x: Int, y: Int) =
        p.edit().putInt("pet_x", x).putInt("pet_y", y).apply()

    fun petName(p: SharedPreferences): String =
        (p.getString("pet_name", "") ?: "").trim().ifEmpty { "小山杏奈" }
    fun setPetName(p: SharedPreferences, v: String) =
        p.edit().putString("pet_name", v.trim()).apply()
    fun themeIndex(p: SharedPreferences) = p.getInt("theme_index", 0).coerceIn(0, 9)
    fun setThemeIndex(p: SharedPreferences, v: Int) =
        p.edit().putInt("theme_index", v.coerceIn(0, 9)).apply()
    /** true=懸停（預設，拖到哪停哪）；false=重力落下 */
    fun hoverMode(p: SharedPreferences) = p.getBoolean("hover_mode", true)
    fun setHoverMode(p: SharedPreferences, v: Boolean) =
        p.edit().putBoolean("hover_mode", v).apply()

    fun hidden(p: SharedPreferences) = p.getBoolean("hidden", false)
    fun setHidden(p: SharedPreferences, v: Boolean) = p.edit().putBoolean("hidden", v).apply()

    // 情境台詞冷卻（每情境至少 1 小時）
    fun lastContextAt(p: SharedPreferences, context: String) =
        p.getLong("ctx_last_$context", 0L)
    fun setLastContextAt(p: SharedPreferences, context: String, at: Long) =
        p.edit().putLong("ctx_last_$context", at).apply()
}
