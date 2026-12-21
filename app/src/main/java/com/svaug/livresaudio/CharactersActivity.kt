package com.svaug.livresaudio

import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * Personnages du livre en cours : liste modifiable à la main,
 * ou générée par l'IA jusqu'à l'endroit où tu en es (sans dévoiler la suite).
 */
class CharactersActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "book_id"
        const val EXTRA_TRACK = "track"       // numéro du fichier en cours (pour éviter les spoilers)
        const val EXTRA_POS = "pos"           // position dans ce fichier (ms), pour le % d'avancement
    }

    private lateinit var book: Book
    private lateinit var content: LinearLayout
    private var list = mutableListOf<Character>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        book = Library.find(this, intent.getStringExtra(EXTRA_BOOK_ID)) ?: run { finish(); return }
        content = Ui.screen(this, "Personnages")
        list = Store.characters(this, book.id).toMutableList()
        render()
    }

    private fun render() {
        content.removeAllViews()
        content.addView(Ui.text(this, book.displayTitle, 15, R.color.muted))

        // Deux boutons : ajouter à la main / demander à Claude
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Ui.button(this, "＋  Ajouter", Ui.Btn.OUTLINED) { edit(-1) }, Ui.rowParams(this, first = true))
        val ai = if (Store.charactersAiTime(this, book.id) > 0) "↻  Actualiser (IA)" else "✨  Demander à l'IA"
        row.addView(Ui.button(this, ai, Ui.Btn.TONAL) { generate() }, Ui.rowParams(this, first = false))
        row.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 8))
        content.addView(row)

        // Dernière mise à jour par l'IA (la liste est gardée en mémoire)
        val t = Store.charactersAiTime(this, book.id)
        if (t > 0) {
            val date = java.text.SimpleDateFormat("d/MM à HH:mm", java.util.Locale.FRANCE).format(java.util.Date(t))
            // On affiche le % du livre atteint ; pour une ancienne mise à jour (sans %), le nom du fichier
            val pc = Store.charactersAiPercent(this, book.id)
            val at = if (pc >= 0) "à $pc % du livre" else "jusqu'à « ${Store.charactersAiTrack(this, book.id)} »"
            // « d'après le texte » : un livre numérique (EPUB) est associé, l'IA s'appuie sur les vraies pages
            val src = if (Ebook.has(this, book)) ", d'après le texte" else ""
            content.addView(Ui.text(this, "Personnages vus $at (mis à jour par l'IA le $date$src)", 13, R.color.muted))
        }

        if (list.isEmpty()) {
            content.addView(Ui.text(this,
                "Aucun personnage pour l'instant.\n\n« ✨ IA » propose les personnages rencontrés jusqu'à l'endroit où tu en es, sans rien dévoiler de la suite.",
                15, R.color.muted).apply { setPadding(0, Ui.dp(this@CharactersActivity, 24), 0, 0) })
        }
        list.forEachIndexed { i, c ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, Ui.dp(this@CharactersActivity, 14), 0, Ui.dp(this@CharactersActivity, 4))
                setOnClickListener { edit(i) }               // appui = modifier / supprimer
            }
            item.addView(Ui.text(this, c.name, 17, R.color.accent, bold = true))
            if (c.description.isNotBlank()) item.addView(Ui.text(this, c.description, 15, R.color.text))
            content.addView(item)
        }
    }

    /** Ajout (index = -1) ou modification d'un personnage. */
    private fun edit(index: Int) {
        val old = list.getOrNull(index)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@CharactersActivity, 20), 0, Ui.dp(this@CharactersActivity, 20), 0)
        }
        val name = EditText(this).apply { hint = "Nom"; setText(old?.name ?: "") }
        val desc = EditText(this).apply {
            hint = "Qui est-ce ?"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(old?.description ?: "")
        }
        box.addView(name)
        box.addView(desc)
        val dlg = AlertDialog.Builder(this)
            .setTitle(if (old == null) "Nouveau personnage" else "Modifier")
            .setView(box)
            .setPositiveButton("Enregistrer") { _, _ ->
                val c = Character(name.text.toString().trim(), desc.text.toString().trim())
                if (c.name.isEmpty()) return@setPositiveButton
                if (index >= 0) list[index] = c else list += c
                saveAndRender()
            }
            .setNegativeButton("Annuler", null)
        if (old != null) dlg.setNeutralButton("Supprimer") { _, _ -> list.removeAt(index); saveAndRender() }
        dlg.show()
    }

    private fun saveAndRender() {
        Store.setCharacters(this, book.id, list)
        render()
    }

    /**
     * Demande à l'IA en lui donnant la liste actuelle : elle renvoie la liste complète remise au propre
     * (doublons fusionnés). Ça nettoie aussi les doublons déjà enregistrés.
     */
    private fun generate() {
        val track = intent.getIntExtra(EXTRA_TRACK, 0)
        val pos = intent.getLongExtra(EXTRA_POS, 0L)        // 0 si absent : début du fichier
        val wait = Ui.aiWait(this, "L'IA cherche les personnages…")
        Claude.async(this, { Claude.characters(this, book, Store.category(this, book), track, pos, list) }) { r ->
            wait.dismiss()
            r.onSuccess { found ->
                // Par prudence : si l'IA renvoie une liste vide, on ne perd pas l'ancienne
                if (found.isNotEmpty()) list = found.toMutableList()
                Store.setCharactersAi(this, book.id, book.tracks.getOrNull(track)?.name ?: "",
                    Claude.percent(book, track, pos))
                saveAndRender()
            }
            r.onFailure {
                AlertDialog.Builder(this).setTitle("Impossible").setMessage(it.message).setPositiveButton("OK", null).show()
            }
        }
    }
}
