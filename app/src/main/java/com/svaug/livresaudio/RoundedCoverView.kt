package com.svaug.livresaudio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView

/**
 * Affiche aux coins arrondis.
 * L'image est affichée en "fitCenter" (entière, sans être coupée) : elle n'occupe donc pas
 * forcément toute la vue. On calcule où elle est VRAIMENT dessinée, et on arrondit ce rectangle-là
 * (sinon les coins arrondis tomberaient dans le vide autour de l'affiche).
 */
class RoundedCoverView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : AppCompatImageView(context, attrs) {

    /** Rayon des coins : 14 dp, comme les cartes de la bibliothèque. */
    private val radius = 14 * resources.displayMetrics.density
    private val path = Path()
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val d = drawable
        if (d == null || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) {
            super.onDraw(canvas)          // image de remplacement (sans taille fixe) : dessin normal
            return
        }
        // Rectangle de l'image une fois mise à l'échelle et centrée (imageMatrix fait ce calcul)
        rect.set(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        imageMatrix.mapRect(rect)
        rect.offset(paddingLeft.toFloat(), paddingTop.toFloat())

        path.reset()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        val save = canvas.save()
        canvas.clipPath(path)             // tout ce qui dépasse des coins arrondis est masqué
        super.onDraw(canvas)
        canvas.restoreToCount(save)
    }
}
