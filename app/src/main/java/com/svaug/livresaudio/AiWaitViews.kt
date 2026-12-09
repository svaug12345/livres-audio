package com.svaug.livresaudio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/*
 * Deux petites vues dessinées "à la main" (Canvas) pour la fenêtre d'attente de l'IA.
 * Pas d'image ni de bibliothèque : tout est calculé à chaque image (60 fois par seconde)
 * à partir d'un seul compteur de temps, ce qui garde l'animation fluide et légère.
 */

/**
 * « Orbe » IA : un halo teal qui respire, un anneau lumineux qui tourne (dégradé circulaire),
 * trois petites lucioles en orbite, et les étincelles ✦ au centre qui pulsent.
 */
class AiOrbView(ctx: Context) : View(ctx) {
    private val teal = ContextCompat.getColor(ctx, R.color.accent)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sparkle = ContextCompat.getDrawable(ctx, R.drawable.ic_ai_summary)!!.mutate()
    private val ringRect = RectF()
    private val rotation = Matrix()
    private val start = android.os.SystemClock.elapsedRealtime()
    private var t = 0f   // temps écoulé en secondes (sert à tout animer)

    // Un compteur qui tourne en boucle : à chaque image, on relit l'horloge et on redessine
    // (on se base sur l'horloge et pas sur le nombre d'images : même vitesse sur un écran 60 ou 120 Hz)
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { t = (android.os.SystemClock.elapsedRealtime() - start) / 1000f; invalidate() }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }  // pas d'animation fantôme

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val cx = w / 2f; val cy = h / 2f
        val r = min(w, h) / 2f
        val stroke = r * 0.08f
        ringPaint.strokeWidth = stroke
        ringRect.set(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.72f)
        // Anneau : transparent → teal → presque blanc, comme une comète qui tourne
        ringPaint.shader = SweepGradient(
            cx, cy,
            intArrayOf(Color.TRANSPARENT, withAlpha(teal, 60), teal, Color.WHITE, Color.TRANSPARENT),
            floatArrayOf(0f, 0.35f, 0.75f, 0.92f, 1f)
        )
        // Halo : teal au centre qui s'efface vers le bord
        glowPaint.shader = RadialGradient(cx, cy, r, intArrayOf(withAlpha(teal, 110), withAlpha(teal, 25), Color.TRANSPARENT),
            floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = min(width, height) / 2f

        // 1) Halo qui "respire" (grossit / rétrécit doucement, cycle de ~2,5 s)
        val breath = 0.85f + 0.15f * sin(t * 2.5f)
        c.save(); c.scale(breath, breath, cx, cy); c.drawCircle(cx, cy, r, glowPaint); c.restore()

        // 2) Anneau lumineux qui tourne (un tour par ~1,3 s)
        rotation.setRotate((t * 280f) % 360f, cx, cy)
        ringPaint.shader.setLocalMatrix(rotation)
        c.drawArc(ringRect, 0f, 360f, false, ringPaint)

        // 3) Trois lucioles en orbite, chacune à sa vitesse et sa distance
        for (i in 0 until 3) {
            val speed = 1.1f + i * 0.45f
            val dist = r * (0.86f + 0.06f * i)
            val ang = t * speed + i * 2.1f
            val twinkle = 0.5f + 0.5f * sin(t * 4f + i)          // scintille
            dotPaint.color = withAlpha(if (i == 1) Color.WHITE else teal, (120 + 135 * twinkle).toInt())
            c.drawCircle(cx + dist * cos(ang), cy + dist * sin(ang), r * (0.035f + 0.02f * twinkle), dotPaint)
        }

        // 4) Étincelles au centre, qui pulsent légèrement
        val pulse = 1f + 0.08f * sin(t * 5f)
        val half = (r * 0.36f * pulse).toInt()
        sparkle.setTint(Color.WHITE)
        sparkle.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
        sparkle.draw(c)
    }

    private fun withAlpha(color: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}

/**
 * Lignes "fantômes" qui scintillent (effet shimmer), comme un texte en train de s'écrire :
 * trois barres arrondies de longueurs différentes, balayées par un reflet teal de gauche à droite.
 */
class ShimmerLinesView(ctx: Context) : View(ctx) {
    private val base = ContextCompat.getColor(ctx, R.color.track)
    private val teal = ContextCompat.getColor(ctx, R.color.accent)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shift = Matrix()
    private val widths = floatArrayOf(1f, 0.86f, 0.58f)   // longueur de chaque ligne (en part de la largeur)
    private val rect = RectF()
    private var phase = 0f

    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Reflet : couleur de fond → teal → couleur de fond, sur 60 % de la largeur
        paint.shader = LinearGradient(0f, 0f, w * 0.6f, 0f, intArrayOf(base, teal, base), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        // On fait glisser le reflet de -60 % à +100 % de la largeur
        shift.setTranslate(-width * 0.6f + phase * width * 1.6f, 0f)
        paint.shader.setLocalMatrix(shift)
        val lineH = height / (widths.size * 2f - 1f)          // une ligne, un espace, une ligne…
        widths.forEachIndexed { i, wf ->
            val top = i * lineH * 2f
            rect.set(0f, top, width * wf, top + lineH)
            c.drawRoundRect(rect, lineH / 2f, lineH / 2f, paint)
        }
    }
}
