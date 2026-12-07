package com.kynora.ai

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Cercle holographique de KYNORA. Dessiné à ~30 images/seconde (économie de batterie).
 * Modes : SLEEP (veille), IDLE (prêt), LISTENING (écoute), THINKING (réflexion), SPEAKING (réponse).
 */
class HoloView(ctx: Context) : View(ctx) {

    enum class Mode { SLEEP, IDLE, LISTENING, THINKING, SPEAKING }

    var mode: Mode = Mode.SLEEP
    /** Niveau sonore du micro, 0..1 (alimenté par la reconnaissance vocale). */
    var level: Float = 0f

    private val cyan = Color.parseColor("#00E5FF")
    private val blue = Color.parseColor("#2979FF")
    private val dim = Color.parseColor("#1F4A66")

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val oval = RectF()
    private var t = 0f
    private var running = false
    private var smooth = 0f

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            t += 0.033f
            invalidate()
            postDelayed(this, 33)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        post(ticker)
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val r = min(w, h) * 0.30f

        val main = if (mode == Mode.SLEEP) dim else cyan
        val spin = when (mode) {
            Mode.THINKING -> 260f
            Mode.LISTENING -> 70f
            Mode.SPEAKING -> 50f
            Mode.IDLE -> 25f
            Mode.SLEEP -> 8f
        }
        val pulse = 0.5f + 0.5f * sin(t * (if (mode == Mode.SLEEP) 1.2f else 3f))

        // Halo
        paint.style = Paint.Style.STROKE
        for (i in 1..4) {
            paint.color = main
            paint.alpha = (28 * (5 - i) * (0.5f + 0.5f * pulse)).toInt().coerceIn(0, 255)
            paint.strokeWidth = 6f * i
            c.drawCircle(cx, cy, r + 8f * i, paint)
        }

        // Anneau principal
        paint.color = main
        paint.alpha = 255
        paint.strokeWidth = 5f
        c.drawCircle(cx, cy, r, paint)

        // Arcs tournants
        oval.set(cx - r * 1.25f, cy - r * 1.25f, cx + r * 1.25f, cy + r * 1.25f)
        paint.color = blue
        paint.strokeWidth = 4f
        paint.alpha = 220
        for (k in 0 until 3) c.drawArc(oval, t * spin + k * 120f, 70f, false, paint)

        oval.set(cx - r * 0.78f, cy - r * 0.78f, cx + r * 0.78f, cy + r * 0.78f)
        paint.color = main
        paint.strokeWidth = 3f
        paint.alpha = 200
        for (k in 0 until 4) c.drawArc(oval, -t * spin * 1.4f + k * 90f, 40f, false, paint)

        // Ondes sonores radiales
        val target = when (mode) {
            Mode.LISTENING -> 0.15f + level * 0.85f
            Mode.SPEAKING -> 0.45f + 0.35f * abs(sin(t * 5f))
            Mode.THINKING -> 0.12f
            else -> 0.04f
        }
        smooth += (target - smooth) * 0.25f
        paint.strokeWidth = 4f
        paint.color = cyan
        val bars = 48
        for (i in 0 until bars) {
            val a = (2.0 * PI * i / bars).toFloat()
            val wob = 0.5f + 0.5f * sin(t * 6f + i * 0.7f)
            val len = r * 0.55f * smooth * (0.35f + 0.65f * wob) + 4f
            paint.alpha = if (mode == Mode.SLEEP) 70 else 230
            c.drawLine(
                cx + cos(a) * (r * 1.32f), cy + sin(a) * (r * 1.32f),
                cx + cos(a) * (r * 1.32f + len), cy + sin(a) * (r * 1.32f + len), paint
            )
        }

        // Noyau
        paint.style = Paint.Style.FILL
        paint.color = main
        val flick = if (mode == Mode.THINKING) 0.4f + 0.6f * abs(sin(t * 14f)) else 0.55f + 0.45f * pulse
        paint.alpha = (110 * flick).toInt().coerceIn(0, 255)
        c.drawCircle(cx, cy, r * 0.33f * (0.9f + 0.1f * pulse), paint)
    }
}
