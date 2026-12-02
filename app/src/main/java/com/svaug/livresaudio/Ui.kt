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
    /**
     * Fenêtre d'attente animée pendant que l'IA travaille :
     * une roue qui tourne, le message principal, et une petite phrase qui change
     * toutes les 2,5 s avec le temps écoulé, pour montrer que ça avance.
     * La fenêtre s'arrête toute seule (animation comprise) quand on appelle dismiss().
     */
    fun aiWait(a: Activity, text: String): androidx.appcompat.app.AlertDialog {
        val tips = listOf(
            "Je rassemble ce que je sais du livre…",
            "Je fais attention à ne rien dévoiler de la suite…",
            "Je cherche les points clés…",
            "Je mets tout ça en forme…",
            "Encore un petit instant…",
        )
        val spinner = android.widget.ProgressBar(a).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(a, R.color.accent))
        }
        val main = TextView(a).apply {
            this.text = text
            textSize = 17f
            setTextColor(ContextCompat.getColor(a, R.color.text))
            gravity = android.view.Gravity.CENTER
            setPadding(0, dp(a, 16), 0, dp(a, 6))
        }
        val sub = TextView(a).apply {
            this.text = tips[0]
            textSize = 14f
            alpha = 0.7f
            setTextColor(ContextCompat.getColor(a, R.color.text))
            gravity = android.view.Gravity.CENTER
        }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(dp(a, 24), dp(a, 28), dp(a, 24), dp(a, 24))
            addView(spinner, LinearLayout.LayoutParams(dp(a, 56), dp(a, 56)))
            addView(main)
            addView(sub)
        }
        val dlg = androidx.appcompat.app.AlertDialog.Builder(a).setView(box).setCancelable(false).create()
        // Toutes les 2,5 s : phrase suivante (en fondu) + secondes écoulées
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val start = android.os.SystemClock.elapsedRealtime()
        var i = 0
        val tick = object : Runnable {
            override fun run() {
                i++
                val secs = (android.os.SystemClock.elapsedRealtime() - start) / 1000
                sub.animate().alpha(0f).setDuration(200).withEndAction {
                    sub.text = "${tips[i % tips.size]}  (${secs} s)"
                    sub.animate().alpha(0.7f).setDuration(200).start()
                }.start()
                handler.postDelayed(this, 2500)
            }
        }
        dlg.setOnShowListener { handler.postDelayed(tick, 2500) }
        dlg.setOnDismissListener { handler.removeCallbacks(tick) }   // on arrête l'animation
        dlg.show()
        return dlg
    }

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
            setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 16))
        }
        // Titre (nom du livre)
        box.addView(Ui.text(a, title, 16, R.color.text, bold = true).apply {
            setPadding(Ui.dp(a, 20), Ui.dp(a, 6), Ui.dp(a, 20), Ui.dp(a, 2))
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
                topMargin = Ui.dp(a, 4); bottomMargin = Ui.dp(a, 0)
            })
            // Petit titre du groupe, en capitales
            box.addView(Ui.text(a, name.uppercase(), 11, R.color.accent, bold = true).apply {
                letterSpacing = 0.08f
                setPadding(Ui.dp(a, 20), Ui.dp(a, 6), Ui.dp(a, 20), Ui.dp(a, 0))
            })
            opts.forEach { o ->
                box.addView(Ui.text(a, o.label, 15, R.color.text).apply {
                    setPadding(Ui.dp(a, 20), Ui.dp(a, 7), Ui.dp(a, 20), Ui.dp(a, 7))
                    setBackgroundResource(ripple)
                    setOnClickListener { dlg.dismiss(); o.action() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        dlg.setContentView(ScrollView(a).apply { addView(box) })
        dlg.show()
    }
}
