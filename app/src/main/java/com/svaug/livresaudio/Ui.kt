package com.svaug.livresaudio

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

/**
 * Petits outils pour construire des écrans simples directement en code
 * (plus court qu'un fichier XML pour des écrans "liste de textes").
 */
object Ui {
    /**
     * Fenêtre d'attente pendant que l'IA travaille, version "moderne" :
     *  - une carte aux coins très arrondis, fond en dégradé sombre avec un fin liseré teal,
     *    et le fond de l'écran flouté derrière (Android 12 et +) ;
     *  - un orbe animé (halo qui respire, anneau lumineux qui tourne, étincelles) ;
     *  - le message principal, une petite phrase qui change en fondu toutes les 2,5 s ;
     *  - des lignes "fantômes" qui scintillent, comme un texte en train de s'écrire ;
     *  - un petit compteur de secondes discret.
     * Tout s'arrête tout seul (animations comprises) quand on appelle dismiss().
     */
    fun aiWait(a: Activity, text: String): androidx.appcompat.app.AlertDialog {
        val tips = listOf(
            "Je rassemble ce que je sais du livre…",
            "Je fais attention à ne rien dévoiler de la suite…",
            "Je cherche les points clés…",
            "Je mets tout ça en forme…",
            "Encore un petit instant…",
        )
        val textColor = ContextCompat.getColor(a, R.color.text)
        val muted = ContextCompat.getColor(a, R.color.muted)
        val teal = ContextCompat.getColor(a, R.color.accent)

        val orb = AiOrbView(a)
        val main = TextView(a).apply {
            this.text = text
            textSize = 19f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(textColor)
            gravity = android.view.Gravity.CENTER
            setPadding(0, dp(a, 18), 0, dp(a, 6))
        }
        val sub = TextView(a).apply {
            this.text = tips[0]
            textSize = 14f
            setTextColor(muted)
            gravity = android.view.Gravity.CENTER
            minLines = 2          // évite que la carte "saute" quand la phrase change de longueur
        }
        val lines = ShimmerLinesView(a)
        // Petite pastille "⏱ 12 s" en bas, discrète
        val chrono = TextView(a).apply {
            this.text = "0 s"
            textSize = 12f
            setTextColor(teal)
            setPadding(dp(a, 10), dp(a, 3), dp(a, 10), dp(a, 3))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(a, 12).toFloat()
                setColor(ContextCompat.getColor(a, R.color.tealSoft))
            }
        }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(dp(a, 28), dp(a, 32), dp(a, 28), dp(a, 24))
            addView(orb, LinearLayout.LayoutParams(dp(a, 112), dp(a, 112)))
            addView(main)
            addView(sub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(lines, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 38)).apply { topMargin = dp(a, 18) })
            addView(chrono, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(a, 18) })
        }
        val dlg = androidx.appcompat.app.AlertDialog.Builder(a).setView(box).setCancelable(false).create()

        // Habillage de la fenêtre : carte arrondie en dégradé + liseré teal, fond flouté derrière
        dlg.window?.let { w ->
            w.setBackgroundDrawable(android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(ContextCompat.getColor(a, R.color.surface), ContextCompat.getColor(a, R.color.bg))
            ).apply {
                cornerRadius = dp(a, 28).toFloat()
                setStroke(dp(a, 1), android.graphics.Color.argb(90, android.graphics.Color.red(teal), android.graphics.Color.green(teal), android.graphics.Color.blue(teal)))
            })
            w.setDimAmount(0.55f)
            if (android.os.Build.VERSION.SDK_INT >= 31) {          // flou d'arrière-plan : Android 12 minimum
                w.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                w.attributes = w.attributes.apply { blurBehindRadius = dp(a, 24) }
            }
            w.setWindowAnimations(android.R.style.Animation_Dialog)  // apparition en douceur
        }

        // Toutes les 2,5 s : phrase suivante (fondu + léger glissement) ; chaque seconde : le compteur
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val start = android.os.SystemClock.elapsedRealtime()
        var i = 0
        val tipTick = object : Runnable {
            override fun run() {
                i++
                sub.animate().alpha(0f).translationY(-dp(a, 6).toFloat()).setDuration(220).withEndAction {
                    sub.text = tips[i % tips.size]
                    sub.translationY = dp(a, 6).toFloat()
                    sub.animate().alpha(1f).translationY(0f).setDuration(260).start()
                }.start()
                handler.postDelayed(this, 2500)
            }
        }
        val secTick = object : Runnable {
            override fun run() {
                chrono.text = "${(android.os.SystemClock.elapsedRealtime() - start) / 1000} s"
                handler.postDelayed(this, 1000)
            }
        }
        dlg.setOnShowListener {
            // Entrée de l'orbe : petit "pop" (zoom de 60 % à 100 %)
            orb.scaleX = 0.6f; orb.scaleY = 0.6f; orb.alpha = 0f
            orb.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(350)
                .setInterpolator(android.view.animation.OvershootInterpolator()).start()
            handler.postDelayed(tipTick, 2500)
            handler.postDelayed(secTick, 1000)
        }
        dlg.setOnDismissListener { handler.removeCallbacksAndMessages(null) }   // on arrête tout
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

    /**
     * Les 3 sortes de boutons de l'appli (même forme partout : coins arrondis, pas de MAJUSCULES) :
     * - FILLED   : action principale, fond teal plein ;
     * - TONAL    : action secondaire mise en avant, fond teal doux ;
     * - OUTLINED : action discrète, simple contour.
     */
    enum class Btn { FILLED, TONAL, OUTLINED }

    /**
     * Bouton commun à toute l'appli. On part toujours d'un MaterialButton (et pas d'un simple
     * android.widget.Button, gris et en majuscules), puis on applique les couleurs de la charte SV.
     * Le "ripple" (l'effet au toucher) est géré automatiquement par MaterialButton.
     */
    fun button(a: Activity, label: String, kind: Btn = Btn.TONAL, onClick: (() -> Unit)? = null): MaterialButton {
        val b = if (kind == Btn.OUTLINED)
            MaterialButton(a, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        else MaterialButton(a)
        fun c(id: Int) = ContextCompat.getColor(a, id)
        return b.apply {
            text = label
            isAllCaps = false                    // plus doux que TOUT EN MAJUSCULES
            textSize = 15f
            letterSpacing = 0f
            cornerRadius = dp(a, 14)
            insetTop = 0; insetBottom = 0        // MaterialButton ajoute sinon une marge invisible en haut et en bas
            minHeight = dp(a, 50)
            setPadding(dp(a, 16), 0, dp(a, 16), 0)
            maxLines = 1                         // jamais de texte coupé sur deux lignes (« 🔊 » au-dessus de « Écouter »)
            ellipsize = android.text.TextUtils.TruncateAt.END
            when (kind) {
                Btn.FILLED -> {
                    backgroundTintList = ColorStateList.valueOf(c(R.color.accent))
                    setTextColor(c(R.color.onAccent))
                    typeface = Typeface.DEFAULT_BOLD
                }
                Btn.TONAL -> {
                    backgroundTintList = ColorStateList.valueOf(c(R.color.tealSoft))
                    setTextColor(c(R.color.text))
                }
                Btn.OUTLINED -> {
                    setTextColor(c(R.color.accent))
                    strokeColor = ColorStateList.valueOf(c(R.color.track))
                    strokeWidth = dp(a, 1)
                }
            }
            rippleColor = ColorStateList.valueOf(0x33FFFFFF)   // effet au toucher : blanc à 20 %
            if (onClick != null) setOnClickListener { onClick() }
        }
    }

    /** Paramètres de mise en page d'un bouton qui partage une ligne avec d'autres (largeur répartie). */
    fun rowParams(a: Activity, first: Boolean) = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        .apply { if (!first) marginStart = dp(a, 8) }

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
