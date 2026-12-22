package com.svaug.livresaudio

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton

/**
 * Affichage "joli" d'une réponse de l'IA (résumé, pitch, réponse à une question…),
 * dans un panneau qui monte du bas de l'écran (on le ferme en le glissant vers le bas).
 *
 * Le texte brut de l'IA est découpé en blocs, chacun avec son style :
 *   - « Résumé à 41 % du livre (fait le …) »  → petite pastille teal en haut ;
 *   - « L'histoire jusque-là : » etc.          → titre de partie (avec emoji, en teal) ;
 *   - « • point »                               → puce ; celles de « À retenir » sont groupées dans un encadré ;
 *   - le reste                                  → paragraphe aéré.
 * En bas, des boutons arrondis : Écouter / Actualiser / Fermer.
 */
object AiTextSheet {

    /** Les différents types de blocs reconnus dans la réponse. */
    private sealed class Block {
        data class Meta(val text: String) : Block()
        data class Heading(val text: String) : Block()
        data class Para(val text: String) : Block()
        data class Bullets(val items: List<String>, val keyPoints: Boolean) : Block()
    }

    /** Emoji placé devant les titres de partie connus. */
    private fun emojiFor(h: String) = when {
        h.startsWith("L'histoire", true) -> "📖"
        h.startsWith("Juste avant", true) -> "⏪"
        h.startsWith("À retenir", true) || h.startsWith("A retenir", true) -> "📌"
        h.startsWith("Personnage", true) -> "👥"
        else -> "✦"
    }

    /** Découpe le texte de l'IA en blocs. */
    private fun parse(text: String): List<Block> {
        val out = mutableListOf<Block>()
        val bullets = mutableListOf<String>()
        var lastHeading = ""
        fun flushBullets() {
            if (bullets.isNotEmpty()) {
                out += Block.Bullets(bullets.toList(), keyPoints = lastHeading.contains("retenir", true))
                bullets.clear()
            }
        }
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                // Ligne d'info ajoutée par l'appli : « Résumé à 41 % du livre (…) »
                (out.isEmpty() && line.startsWith("Résumé")) ||
                    (out.all { it is Block.Meta } && out.isNotEmpty() && line.startsWith("Tu en es à")) -> {
                    out += Block.Meta(line.trimEnd('.'))
                }
                // Puce « • … » ou « - … »
                line.startsWith("•") || line.startsWith("- ") || line.startsWith("* ") -> {
                    bullets += line.drop(1).trim()
                }
                // Titre seul sur sa ligne : court et terminé par « : »
                line.endsWith(":") && line.length <= 45 -> {
                    flushBullets()
                    lastHeading = line.trimEnd(':', ' ', ' ')
                    out += Block.Heading(lastHeading)
                }
                // Titre suivi du texte sur la même ligne : « À retenir : bla bla »
                Regex("^(L'histoire jusque-là|Juste avant ton arrêt|À retenir)\\s*:\\s*(.+)$").find(line) != null -> {
                    flushBullets()
                    val m = Regex("^(L'histoire jusque-là|Juste avant ton arrêt|À retenir)\\s*:\\s*(.+)$").find(line)!!
                    lastHeading = m.groupValues[1]
                    out += Block.Heading(lastHeading)
                    out += Block.Para(m.groupValues[2])
                }
                else -> { flushBullets(); out += Block.Para(line) }
            }
        }
        flushBullets()
        return out
    }

    /**
     * « Télécommande » d'un panneau ouvert : permet de changer son bouton ↻
     * pendant qu'un nouveau résumé se prépare, sans fermer le texte qu'on est en train de lire.
     */
    class Handle(private val dlg: BottomSheetDialog, private val again: MaterialButton?) {
        val isShowing get() = dlg.isShowing
        fun dismiss() = dlg.dismiss()

        /** busy = true : bouton grisé « En cours… » ; false : retour à « Actualiser ». */
        fun setBusy(busy: Boolean) {
            again?.text = if (busy) "✨  En cours…" else "↻  Actualiser"
            again?.isEnabled = !busy
            again?.alpha = if (busy) 0.6f else 1f
        }

        /** Le nouveau texte est prêt : le bouton devient doré et sert à l'ouvrir. */
        fun setReady(open: () -> Unit) {
            val btn = again ?: return
            setBusy(false)
            btn.text = "✨  Nouveau"
            val gold = ContextCompat.getColor(btn.context, R.color.gold)
            btn.setTextColor(gold)
            btn.strokeColor = ColorStateList.valueOf(gold)
            btn.setOnClickListener { dlg.dismiss(); open() }
        }
    }

    /** keepOpen = true : ↻ ne ferme pas le panneau (la mise à jour se fait en arrière-plan). */
    fun show(
        a: Activity, title: String, text: String, speakNow: Boolean, refresh: (() -> Unit)?, keepOpen: Boolean = false,
    ): Handle {
        val c = { id: Int -> ContextCompat.getColor(a, id) }
        val dp = { v: Int -> Ui.dp(a, v) }
        val dlg = BottomSheetDialog(a)

        // ----- Racine : fond en dégradé, coins arrondis en haut -----
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(c(R.color.surface), c(R.color.bg))).apply {
                val r = dp(28).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)   // seulement les 2 coins du haut
            }
        }

        // Petite poignée grise (indique qu'on peut glisser le panneau)
        root.addView(View(a).apply {
            background = GradientDrawable().apply { cornerRadius = dp(3).toFloat(); setColor(c(R.color.track)) }
        }, LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(10) })

        // Titre
        root.addView(TextView(a).apply {
            this.text = title
            textSize = 22f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(c(R.color.text))
            setPadding(dp(24), dp(16), dp(24), dp(4))
        })

        // ----- Contenu qui défile -----
        val body = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(4), dp(24), dp(12))
        }
        for (b in parse(text)) body.addView(render(a, b))

        // Le panneau ne dépasse pas ~72 % de l'écran : au-delà, le texte défile et les boutons restent visibles
        val maxH = (a.resources.displayMetrics.heightPixels * 0.72f).toInt()
        val scroll = MaxHeightScrollView(a, maxH).apply {
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(28))
            addView(body)
        }
        root.addView(scroll)

        // Fin trait de séparation au-dessus des boutons
        root.addView(View(a).apply { setBackgroundColor(c(R.color.track)) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))

        // ----- Boutons arrondis -----
        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        val listen = pill(a, "🔊  Écouter", filled = true)
        bar.addView(listen, LinearLayout.LayoutParams(0, dp(48), 1f))
        val again = if (refresh != null) pill(a, "↻  Actualiser", filled = false) else null
        if (again != null && refresh != null) {
            again.setOnClickListener { if (!keepOpen) dlg.dismiss(); refresh() }
            bar.addView(again, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(10) })
        }
        val close = pill(a, "Fermer", filled = false)
        close.setOnClickListener { dlg.dismiss() }
        bar.addView(close, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginStart = dp(10) })
        root.addView(bar)

        // Écouter / Arrêter la lecture à voix haute
        fun label() { listen.text = if (Voice.speaking) "⏹  Arrêter" else "🔊  Écouter" }
        fun play() { Voice.speak(a, text) { label() }; label() }
        listen.setOnClickListener { if (Voice.speaking) Voice.stop(a) else play(); label() }

        dlg.setContentView(root)
        dlg.setOnDismissListener { Voice.stop(a) }      // fermer = arrêter la voix
        dlg.setOnShowListener {
            // La barre de navigation d'Android (◀ ● ■) passait PAR-DESSUS les boutons :
            // on ajoute sa hauteur sous les boutons pour qu'ils restent bien visibles et cliquables.
            val nav = androidx.core.view.ViewCompat.getRootWindowInsets(a.window.decorView)
                ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            bar.setPadding(dp(16), dp(12), dp(16), dp(16) + nav)
            // Le cadre par défaut du panneau devient transparent : c'est notre fond arrondi qui se voit
            dlg.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            dlg.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            dlg.behavior.skipCollapsed = true
            if (speakNow) play()
        }
        dlg.show()
        return Handle(dlg, again)
    }

    /** Transforme un bloc en vue. */
    private fun render(a: Activity, b: Block): View {
        val c = { id: Int -> ContextCompat.getColor(a, id) }
        val dp = { v: Int -> Ui.dp(a, v) }
        fun para(s: String, size: Float = 17f, color: Int = R.color.text) = TextView(a).apply {
            text = s
            textSize = size
            setLineSpacing(0f, 1.22f)
            setTextColor(c(color))
            setTextIsSelectable(true)          // on peut copier un passage
        }
        fun lp(top: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) }

        return when (b) {
            // Pastille d'info (largeur ajustée au texte)
            is Block.Meta -> TextView(a).apply {
                text = "✨  " + b.text
                textSize = 13f
                setTextColor(c(R.color.accent))
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(c(R.color.tealSoft)) }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(6) }
            }

            // Titre de partie : emoji + texte teal en petites capitales espacées
            is Block.Heading -> TextView(a).apply {
                text = "${emojiFor(b.text)}  ${b.text.uppercase()}"
                textSize = 13f
                letterSpacing = 0.08f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(c(R.color.accent))
                layoutParams = lp(22)
            }

            is Block.Para -> para(b.text).apply { layoutParams = lp(8) }

            // Puces : point teal + texte ; « À retenir » → dans un encadré teal doux
            is Block.Bullets -> LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                if (b.keyPoints) {
                    setPadding(dp(16), dp(10), dp(16), dp(14))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(18).toFloat()
                        setColor(c(R.color.tealSoft))
                    }
                }
                b.items.forEach { item ->
                    addView(LinearLayout(a).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(View(a).apply {
                            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c(R.color.accent)) }
                        }, LinearLayout.LayoutParams(dp(7), dp(7)).apply { topMargin = dp(10); marginEnd = dp(12) })
                        addView(para(item, 16f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    }, lp(6))
                }
                layoutParams = lp(10)
            }
        }
    }

    /** Bouton en forme de pilule : plein (teal) ou contour discret. */
    private fun pill(ctx: Context, label: String, filled: Boolean): MaterialButton =
        // Même bouton que dans le reste de l'appli (Ui.button), en forme de pilule dans ce panneau
        Ui.button(ctx as Activity, label, if (filled) Ui.Btn.FILLED else Ui.Btn.OUTLINED).apply {
            textSize = 14f
            cornerRadius = Ui.dp(ctx, 24)
            minHeight = Ui.dp(ctx, 46)
            setPadding(Ui.dp(ctx, 8), 0, Ui.dp(ctx, 8), 0)   // 3 boutons sur une ligne : moins de marge intérieure
        }

    /** Zone qui défile mais ne dépasse jamais une hauteur maximale (sinon elle s'adapte au texte). */
    private class MaxHeightScrollView(ctx: Context, private val maxH: Int) : ScrollView(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
    }
}
