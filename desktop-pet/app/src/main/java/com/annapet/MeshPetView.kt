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
    var facingLeft: Boolean = false
        set(value) { field = value; invalidate() }
    var staticOnly: Boolean = false
    /** 眨眼相位 0=開眼，1=全閉；由 PetService 排程，僅 idle 生效。 */
    var blinkPhase: Float = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val meshW = 12
    private val meshH = 16
    private val verts = FloatArray((meshW + 1) * (meshH + 1) * 2)
    private val startAt = SystemClock.uptimeMillis()

    private fun shapedSin(t: Double, period: Double): Double {
        val s = sin(2 * PI * t / period)
        return if (s >= 0) abs(s).pow(0.8) else -abs(s).pow(0.8) // 兩端停頓感
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: return
        val vw = width.toFloat(); val vh = height.toFloat()
        if (vw <= 0 || vh <= 0) return
        // FIT_CENTER 等比置中（與舊 ImageView 一致，觸摸映射不變）
        val scale = min(vw / bmp.width, vh / bmp.height)
        val dw = bmp.width * scale; val dh = bmp.height * scale
        val left = (vw - dw) / 2; val top = (vh - dh) / 2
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
                        action.startsWith("idle") || action == "walk" -> {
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
        if (facingLeft) canvas.scale(-1f, 1f, vw / 2, vh / 2)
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
