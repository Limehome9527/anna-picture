package com.annapet

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * 網格變形桌寵圖（v1.2.0，規格書 v2.4 第10節）。
 * 整身圖不切部件，以 drawBitmapMesh 連續扭像素：區域權重、幅度小寧小勿大。
 * - idle/walk：呼吸（胸口帶）+ 髮擺（越往下越大、頭近乎不動）
 * - watch（趴姿）：只有翹起小腿區域左右晃，臉錨定，呼吸只動軀幹
 * - happy：雙腳錨定彈跳（scaleY 脈衝）；drag：鐘擺；sit：小腿晃；sleep：慢呼吸
 * - 眨眼：閉眼圖只疊眼睛窄帶，alpha 0→0.5→1→0.5→0（半閉中間幀）
 * - staticOnly 套完全不動。幀率由 PetService 節制（約30fps）。
 */
class MeshPetView(context: Context) : View(context) {

    var bitmap: Bitmap? = null
        set(value) { field = value; invalidate() }
    var closedBitmap: Bitmap? = null
    var actionImage: String = "pet_idle.png"
    /** 是否鏡像翻面（原圖臉朝左，向右走時翻面朝右，v1.2.1 修正倒退跳） */
    var mirrored: Boolean = false
        set(value) { field = value; invalidate() }
    /** outfit.json scale / action_scales 覆寫倍率（v1.2.1） */
    var outfitScale: Float = 1f
    var actionScales: Map<String, Float> = emptyMap()
    var staticOnly: Boolean = false
    /** 眨眼相位 0=開眼，1=全閉；由 PetService 排程，僅 idle 生效。 */
    var blinkPhase: Float = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val meshW = 12
    private val meshH = 16
    private val verts = FloatArray((meshW + 1) * (meshH + 1) * 2)
    private val startAt = SystemClock.uptimeMillis()
    private var bboxBitmap: Bitmap? = null
    private var bboxFrac = floatArrayOf(0f, 0f, 1f, 1f) // 不透明 bbox / 圖尺寸 L,T,R,B

    /** 不透明 bbox（alpha>40），快取每張圖一次。 */
    private fun alphaBbox(bmp: Bitmap): FloatArray {
        if (bmp === bboxBitmap) return bboxFrac
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h); bmp.getPixels(px, 0, w, 0, 0, w, h)
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        for (y in 0 until h) for (x in 0 until w) {
            if (android.graphics.Color.alpha(px[y * w + x]) > 40) {
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            }
        }
        bboxFrac = if (maxX < 0) floatArrayOf(0f, 0f, 1f, 1f) else floatArrayOf(
            minX.toFloat() / w, minY.toFloat() / h,
            (maxX + 1).toFloat() / w, (maxY + 1).toFloat() / h)
        bboxBitmap = bmp
        return bboxFrac
    }

    private fun shapedSin(t: Double, period: Double): Double {
        val s = sin(2 * PI * t / period)
        return if (s >= 0) abs(s).pow(0.8) else -abs(s).pow(0.8) // 兩端停頓感
    }

    /** 顯示幾何 left,top,dw,dh（bbox 正規化+腳底錨定），繪圖/觸摸/insets 共用。 */
    fun displayGeom(vw: Float, vh: Float, bmp: Bitmap): FloatArray {
        val action0 = actionImage.removePrefix("pet_").removeSuffix(".png")
        val fit = min(vw / bmp.width, vh / bmp.height)
        var dw = bmp.width * fit; var dh = bmp.height * fit
        val bb = alphaBbox(bmp)
        val bwFrac = (bb[2] - bb[0]) * dw / vw
        val bhFrac = (bb[3] - bb[1]) * dh / vh
        val apparent = kotlin.math.sqrt(max(0.0001f, bwFrac * bhFrac))
        val normalize = (0.49f / apparent).coerceIn(0.62f, 1.12f)
        val override = outfitScale * (actionScales[action0] ?: 1f)
        dw *= normalize * override; dh *= normalize * override
        val left = vw / 2 - (bb[0] + bb[2]) / 2 * dw
        val top = vh - bb[3] * dh
        return floatArrayOf(left, top, dw, dh)
    }

    /** 目前圖可見 bbox 在 view 內的四邊邊距 px（貼邊/頭頂計算用）。 */
    fun visibleInsetsPx(): IntArray = visibleInsetsPx(width, height)

    /** 指定 view 尺寸下的可見 bbox 邊距（v1.2.2 視窗縮至 bbox 用，
     *  尺寸變更當下 view 尚未 layout 也能先算）。 */
    fun visibleInsetsPx(vw: Int, vh: Int): IntArray {
        val bmp = bitmap ?: return intArrayOf(0, 0, 0, 0)
        if (vw <= 0 || vh <= 0) return intArrayOf(0, 0, 0, 0)
        val g = displayGeom(vw.toFloat(), vh.toFloat(), bmp)
        val bb = alphaBbox(bmp)
        val l = (g[0] + bb[0] * g[2]).toInt()
        val t = (g[1] + bb[1] * g[3]).toInt()
        val r = (vw - (g[0] + bb[2] * g[2])).toInt()
        val b = (vh - (g[1] + bb[3] * g[3])).toInt()
        return intArrayOf(l, t, r, b)
    }

    /** view 座標 -> 圖內分數座標（已含鏡像與正規化），觸摸 alpha 判斷用。 */
    fun fractionAt(viewX: Float, viewY: Float): FloatArray? {
        val bmp = bitmap ?: return null
        if (width <= 0 || height <= 0) return null
        val g = displayGeom(width.toFloat(), height.toFloat(), bmp)
        var fx = (viewX - g[0]) / g[2]
        if (mirrored) fx = 1f - fx
        val fy = (viewY - g[1]) / g[3]
        return floatArrayOf(fx, fy)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: return
        val vw = width.toFloat(); val vh = height.toFloat()
        if (vw <= 0 || vh <= 0) return
        val geom = displayGeom(vw, vh, bmp)
        val left = geom[0]; val top = geom[1]; val dw = geom[2]; val dh = geom[3]
        val t = (SystemClock.uptimeMillis() - startAt) / 1000.0
        val amp = dw / 352f // 以桌寵素材寬 352 為基準換算幅度
        val action = actionImage.removePrefix("pet_").removeSuffix(".png")

        for (row in 0..meshH) {
            val yn = row.toFloat() / meshH
            for (col in 0..meshW) {
                val xn = col.toFloat() / meshW
                var dx = 0f; var dy = 0f
                if (!staticOnly) {
                    when {
                        action == "walk" -> {
                            // v1.2.1 走路不跳：身體左右輕晃 + 頭髮拖尾相位落後，
                            // 上下幾乎不動（網格幫不了腿，靠晃動表達移動）
                            val body = 2.2 * sin(2 * PI * t / 0.9)
                            val hair = 3.6 * sin(2 * PI * t / 0.9 - 0.9)
                            dx += ((body * (0.35 + 0.65 * yn) + hair * yn * yn) * amp).toFloat()
                            dy += (0.5 * sin(2 * PI * t / 0.45) * amp * (1 - yn)).toFloat()
                        }
                        action.startsWith("idle") -> {
                            val breath = sin(2 * PI * t / 4.6)
                            val chest = exp(-((yn - 0.38f) * (yn - 0.38f)) / (2 * 0.10f * 0.10f))
                            dy += (1.6 * breath * chest * amp).toFloat()
                            val sway = 1.8 * sin(2 * PI * t / 4.6 - 0.6)
                            dx += (sway * amp * (yn * yn * 2.2 - 0.25 * (1 - yn))).toFloat()
                        }
                        action == "watch" -> {
                            // 小腿區域權重：以翹起腳 (0.73,0.27) 為中心徑向衰減，臉/身體錨定
                            val dist = kotlin.math.sqrt(
                                (xn - 0.73f) * (xn - 0.73f) +
                                    ((yn - 0.27f) * 1.15f) * ((yn - 0.27f) * 1.15f))
                            var w = max(0f, 1f - dist / 0.29f).pow(1.6f)
                            if (yn > 0.27f + 0.29f * 0.9f) w = 0f
                            dx += (8.0 * shapedSin(t, 1.5) * amp * w).toFloat()
                            val tdist = kotlin.math.sqrt(
                                ((xn - 0.48f) / 0.18f).pow(2) + ((yn - 0.70f) / 0.20f).pow(2))
                            dy += (1.2 * sin(2 * PI * t / 3.0) * amp * max(0f, 1f - tdist)).toFloat()
                        }
                        action == "happy" -> {
                            val pulse = abs(sin(PI * t / 1.0))
                            dy -= (0.02 * pulse * dh * (1 - yn)).toFloat() // 腳錨定、上身彈
                            dx += (2.4 * sin(2 * PI * t / 1.0) * amp * yn * yn).toFloat()
                        }
                        action == "drag" -> {
                            val sway = 4.5 * sin(2 * PI * t / 1.5)
                            dx += (sway * amp * (yn * yn * 2.2 - 0.25 * (1 - yn))).toFloat()
                        }
                        action == "sit" -> {
                            val breath = sin(2 * PI * t / 4.0)
                            val chest = exp(-((yn - 0.38f) * (yn - 0.38f)) / (2 * 0.10f * 0.10f))
                            dy += (1.3 * breath * chest * amp).toFloat()
                            val leg = max(0f, (yn - 0.55f) / 0.45f).pow(2)
                            dx += (2.0 * sin(2 * PI * t / 2.0) * amp * leg).toFloat()
                        }
                        action == "sleep" -> {
                            val tdist = kotlin.math.sqrt(
                                ((xn - 0.48f) / 0.18f).pow(2) + ((yn - 0.70f) / 0.20f).pow(2))
                            dy += (1.8 * sin(2 * PI * t / 5.0) * amp * max(0f, 1f - tdist)).toFloat()
                        }
                        action.startsWith("stretch") -> {
                            val s = 0.018 * (0.5 - 0.5 * cos(2 * PI * t / 2.8))
                            dy -= (s * dh * (1 - yn)).toFloat()
                        }
                        else -> { // shy 與其他：小幅搖晃+呼吸（idle 六成）
                            val breath = sin(2 * PI * t / 4.0)
                            val chest = exp(-((yn - 0.38f) * (yn - 0.38f)) / (2 * 0.10f * 0.10f))
                            dy += (1.2 * breath * chest * amp).toFloat()
                            dx += (1.1 * sin(2 * PI * t / 4.0) * amp * yn * yn).toFloat()
                        }
                    }
                }
                val i = (row * (meshW + 1) + col) * 2
                verts[i] = left + xn * dw + dx
                verts[i + 1] = top + yn * dh + dy
            }
        }

        canvas.save()
        if (mirrored) canvas.scale(-1f, 1f, vw / 2, vh / 2)
        canvas.drawBitmapMesh(bmp, meshW, meshH, verts, 0, null, 0, paint)
        // 眨眼：只疊眼睛窄帶（臉頰額頭不動、膚色不飄），半閉=alpha 0.5
        val closed = closedBitmap
        if (!staticOnly && closed != null && blinkPhase > 0f && action == "idle") {
            val eyeBand = RectF(
                left + dw * 0.30f, top + dh * 0.06f,
                left + dw * 0.72f, top + dh * 0.24f)
            canvas.save()
            canvas.clipRect(eyeBand)
            paint.alpha = (blinkPhase * 255).toInt().coerceIn(0, 255)
            val dst = RectF(left, top, left + dw, top + dh)
            canvas.drawBitmap(closed, null, dst, paint)
            paint.alpha = 255
            canvas.restore()
        }
        canvas.restore()
    }
}
