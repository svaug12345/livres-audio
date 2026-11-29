package com.svaug.livresaudio

import android.app.Activity
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * Petits outils pour construire des écrans simples directement en code
 * (plus court qu'un fichier XML pour des écrans "liste de textes").
 */
object Ui {
    fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()

    /** Écran = barre de titre avec retour + zone qui défile. Renvoie le conteneur où ajouter le contenu. */
    fun screen(a: Activity, title: String): LinearLayout {
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(a, R.color.bg))
        }
        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(a, 4), 0, dp(a, 16), 0)
        }
        val back = android.widget.ImageButton(a).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(ContextCompat.getColor(a, R.color.text))
            background = null
            setPadding(dp(a, 12), dp(a, 12), dp(a, 12), dp(a, 12))
            contentDescription = "Retour"
            setOnClickListener { a.finish() }
        }
        bar.addView(back)
        bar.addView(text(a, title, 22, R.color.text, bold = true))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 56)))

        val content = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 16), dp(a, 8), dp(a, 16), dp(a, 24))
        }
        val scroll = ScrollView(a).apply { addView(content) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        a.setContentView(root)
        padForSystemBars(root)
        return content
    }

    fun text(a: Activity, s: String, sizeSp: Int, color: Int, bold: Boolean = false) = TextView(a).apply {
        text = s
        textSize = sizeSp.toFloat()
        setTextColor(ContextCompat.getColor(a, color))
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    /** Titre de section (marge au-dessus). */
    fun section(a: Activity, parent: LinearLayout, s: String) {
        parent.addView(text(a, s, 18, R.color.text, bold = true).apply { setPadding(0, dp(a, 20), 0, dp(a, 6)) })
    }
}
