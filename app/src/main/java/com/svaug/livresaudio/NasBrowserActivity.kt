package com.svaug.livresaudio

import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * Navigation dans les dossiers du NAS pour choisir, un par un, ceux qui deviennent des livres.
 * Un dossier ajouté inclut ses sous-dossiers ; il arrive dans l'onglet « À trier » de la bibliothèque.
 */
class NasBrowserActivity : AppCompatActivity() {

    private lateinit var content: LinearLayout
    private lateinit var cfg: Nas.Config
    private var path = "/"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Nas.config(this) ?: run {
            Toast.makeText(this, "Règle d'abord l'adresse du NAS dans ⋮ → Réglages", Toast.LENGTH_LONG).show()
            finish(); return
        }
        content = Ui.screen(this, "Dossiers du NAS")
        // Départ : le premier dossier indiqué dans les Réglages, sinon la racine (dossiers partagés)
        open(cfg.roots.firstOrNull() ?: "/")
    }

    /** Ouvre un dossier : liste chargée en arrière-plan (réseau). */
    private fun open(p: String) {
        path = p
        content.removeAllViews()
        content.addView(Ui.text(this, "Chargement de $p…", 15, R.color.muted))
        Claude.async(this, { Nas.browse(this, cfg, p) }) { r ->
            r.onSuccess { (dirs, audioHere) -> render(dirs, audioHere) }
            r.onFailure {
                content.removeAllViews()
                content.addView(Ui.text(this, "Impossible d'ouvrir $p :\n${it.message}", 15, R.color.text))
                if (p != "/") addRow("⬆  Dossier parent", null) { open(parent(p)) }
            }
        }
    }

    private fun parent(p: String) = p.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }

    private fun render(dirs: List<Nas.Entry>, audioHere: Int) {
        content.removeAllViews()
        val selected = Store.nasSelected(this)

        // Chemin actuel
        content.addView(Ui.text(this, path, 14, R.color.muted).apply {
            setPadding(0, 0, 0, Ui.dp(this@NasBrowserActivity, 6))
        })
        if (path != "/") addRow("⬆  Dossier parent", null) { open(parent(path)) }

        // Ajouter le dossier ouvert lui-même : lui (s'il a de l'audio) + chaque sous-dossier avec de l'audio
        if (path != "/") {
            val here = path.trimEnd('/')
            val covered = Store.nasCovered(this, here)
            addRow(
                if (covered) "✓  Ce dossier est dans la bibliothèque"
                else "＋  Ajouter ce dossier" + if (audioHere > 0) " ($audioHere fichiers ici)" else "",
                null, accent = true,
            ) { if (!covered) add(here) }
            content.addView(Ui.text(this,
                "Chaque dossier (ou sous-dossier) qui contient des fichiers audio devient un livre séparé.",
                13, R.color.muted))
        }

        Ui.section(this, content, "Sous-dossiers (${dirs.size})")
        if (dirs.isEmpty()) content.addView(Ui.text(this, "Aucun sous-dossier.", 14, R.color.muted))
        dirs.forEach { d ->
            val p = d.path.trimEnd('/')
            val on = p in selected                          // choisi lui-même
            val inside = !on && Store.nasCovered(this, p)   // inclus via un dossier parent
            // Appui sur le nom = ouvrir ; appui sur ＋ / ✓ = ajouter / retirer
            addRow("📁  ${d.name}", if (on || inside) "✓" else "＋",
                onAction = {
                    when {
                        on -> remove(p)
                        inside -> Toast.makeText(this, "Déjà inclus par un dossier parent", Toast.LENGTH_SHORT).show()
                        else -> add(p)
                    }
                }) { open(p) }
        }
    }

    /** Ligne : texte cliquable + petit bouton d'action à droite (facultatif). */
    private fun addRow(label: String, action: String?, accent: Boolean = false, onAction: (() -> Unit)? = null, onClick: () -> Unit) {
        val ripple = android.util.TypedValue().also {
            theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
        }.resourceId
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(Ui.text(this, label, 16, if (accent) R.color.accent else R.color.text).apply {
            setPadding(0, Ui.dp(this@NasBrowserActivity, 11), 0, Ui.dp(this@NasBrowserActivity, 11))
            setBackgroundResource(ripple)
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (action != null) {
            row.addView(Ui.text(this, action, 22, R.color.accent, bold = true).apply {
                gravity = Gravity.CENTER
                setBackgroundResource(ripple)
                setTextColor(ContextCompat.getColor(this@NasBrowserActivity, if (action == "✓") R.color.accent else R.color.text))
                setOnClickListener { onAction?.invoke() }
            }, LinearLayout.LayoutParams(Ui.dp(this, 52), Ui.dp(this, 48)))
        }
        content.addView(row)
    }

    /** Ajoute un dossier (analyse de ses sous-dossiers en arrière-plan). */
    private fun add(p: String) {
        val wait = AlertDialog.Builder(this).setMessage("Analyse de « ${p.substringAfterLast('/')} »…").setCancelable(false).show()
        Claude.async(this, { Library.addNasFolder(this, p) }) { r ->
            wait.dismiss()
            val msg = r.fold(
                { list -> if (list.isEmpty()) "Aucun fichier audio dans ce dossier ni ses sous-dossiers."
                          else "${list.size} livre(s) ajouté(s) dans « À trier »." },
                { "Impossible : ${it.message}" },
            )
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            open(path)
        }
    }

    private fun remove(p: String) {
        AlertDialog.Builder(this)
            .setMessage("Retirer « ${p.substringAfterLast('/')} » et tous les livres qu'il contient ?\n(Les fichiers du NAS ne sont pas touchés.)")
            .setPositiveButton("Retirer") { _, _ -> Library.removeNasFolder(this, p); open(path) }
            .setNegativeButton("Annuler", null)
            .show()
    }

    @Deprecated("Retour : remonte d'un dossier avant de quitter")
    override fun onBackPressed() {
        if (path != "/" && path != (cfg.roots.firstOrNull() ?: "/")) open(parent(path)) else super.onBackPressed()
    }
}
