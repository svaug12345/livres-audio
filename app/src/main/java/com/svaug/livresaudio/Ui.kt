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

/** Une option d'un menu : son texte et ce qu'elle fait. */
data class Opt(val label: String, val action: () -> Unit)

/**
 * Menu d'options qui monte du bas de l'écran ("bottom sheet"), rangé par groupes :
 * chaque groupe a un petit titre, et un trait sépare les groupes.
 */
object OptionsSheet {
    fun show(a: Activity, title: String, groups: List<Pair<String, List<Opt>>>) {
        val dlg = com.google.android.material.bottomsheet.BottomSheetDialog(a)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 24))
        }
        // Titre (nom du livre)
        box.addView(Ui.text(a, title, 18, R.color.text, bold = true).apply {
            setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), Ui.dp(a, 4))
            maxLines = 2
        })
        // Fond "qui réagit au toucher" standard d'Android
        val ripple = android.util.TypedValue().also {
            a.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
        }.resourceId

        groups.filter { it.second.isNotEmpty() }.forEachIndexed { i, (name, opts) ->
            if (i > 0) box.addView(android.view.View(a).apply {
                setBackgroundColor(ContextCompat.getColor(a, R.color.track))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 1)).apply {
                topMargin = Ui.dp(a, 6); bottomMargin = Ui.dp(a, 2)
            })
            // Petit titre du groupe, en capitales
            box.addView(Ui.text(a, name.uppercase(), 12, R.color.accent, bold = true).apply {
                letterSpacing = 0.08f
                setPadding(Ui.dp(a, 20), Ui.dp(a, 10), Ui.dp(a, 20), Ui.dp(a, 4))
            })
            opts.forEach { o ->
                box.addView(Ui.text(a, o.label, 16, R.color.text).apply {
                    setPadding(Ui.dp(a, 20), Ui.dp(a, 12), Ui.dp(a, 20), Ui.dp(a, 12))
                    setBackgroundResource(ripple)
                    setOnClickListener { dlg.dismiss(); o.action() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        dlg.setContentView(ScrollView(a).apply { addView(box) })
        dlg.show()
    }
}
