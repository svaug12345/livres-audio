package com.svaug.livresaudio

import android.app.Activity
import android.content.Intent
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog

/**
 * Les actions sur un livre, partagées entre la bibliothèque (appui long)
 * et le lecteur (menu ⋮). done() est appelé après un changement pour rafraîchir l'écran.
 */
object BookActions {

    /** Options "présentation" : affiche, nom, rubrique, découpage du stand-up. */
    fun presentation(a: Activity, book: Book, done: () -> Unit): List<Opt> {
        val list = mutableListOf(
            Opt("🖼  Changer l'affiche") {
                a.startActivity(Intent(a, CoverSearchActivity::class.java).putExtra(CoverSearchActivity.EXTRA_BOOK_ID, book.id))
            },
            Opt("✏️  Renommer") { rename(a, book, done) },
            Opt("🗂  Rubrique : ${Store.category(a, book).label}…") { category(a, book, done) },
        )
        // Stand-up : un spectacle par fichier, ou tout le dossier ensemble
        val parent = book.parentId
        if (parent != null) {
            list += Opt("📁  Regrouper les spectacles de ce dossier") {
                Store.setSplitStandup(a, parent, false); Library.rebuild(a); done()
            }
        } else if (Store.category(a, book) == Category.STANDUP && book.tracks.size > 1) {
            list += Opt("✂️  Un spectacle par fichier") {
                Store.setSplitStandup(a, book.id, true); Library.rebuild(a); done()
            }
        }
        return list
    }

    /** Options "suivi" : terminé / non commencé / masqué. */
    fun tracking(a: Activity, book: Book, done: () -> Unit): List<Opt> {
        val status = Store.status(a, book.id)
        val hidden = book.id in Store.hidden(a)
        val list = mutableListOf<Opt>()
        if (status != Status.DONE) list += Opt("✓  Marquer comme terminé") {
            val p = Store.progress(a, book.id)
            Store.saveProgress(a, book.id, p.copy(index = book.tracks.size - 1, finished = true))
            done()
        }
        if (status != Status.NEW) list += Opt("↺  Marquer comme non commencé") {
            Store.resetProgress(a, book.id); done()
        }
        list += Opt(if (hidden) "👁  Ne plus masquer" else "🙈  Masquer") {
            Store.setHidden(a, book.id, !hidden); done()
        }
        return list
    }

    fun rename(a: Activity, book: Book, done: () -> Unit) {
        val input = EditText(a).apply {
            setText(book.displayTitle)
            setSelectAllOnFocus(true)
            setSingleLine()
        }
        val box = FrameLayout(a).apply {
            val p = Ui.dp(a, 20)
            setPadding(p, 0, p, 0)
            addView(input)
        }
        AlertDialog.Builder(a)
            .setTitle("Renommer")
            .setMessage("Nom du dossier ou du fichier : ${book.title}")
            .setView(box)
            .setPositiveButton("Enregistrer") { _, _ -> Library.setTitle(a, book.id, input.text.toString()); done() }
            .setNeutralButton("Nom d'origine") { _, _ -> Library.setTitle(a, book.id, null); done() }
            .setNegativeButton("Annuler", null)
            .show()
        input.requestFocus()
    }

    fun category(a: Activity, book: Book, done: () -> Unit) {
        val cats = Category.values()
        AlertDialog.Builder(a)
            .setTitle("Ranger « ${book.displayTitle} » dans…")
            .setSingleChoiceItems(cats.map { it.label }.toTypedArray(), cats.indexOf(Store.category(a, book))) { d, which ->
                Store.setCategory(a, book.id, cats[which])
                Library.rebuild(a)          // le stand-up peut être découpé / regroupé
                d.dismiss()
                done()
            }
            .show()
    }

    /**
     * Fenêtre qui affiche un texte de l'IA, avec :
     * - « 🔊 Écouter » / « ⏹ Arrêter » (lecture à voix haute, ne ferme pas la fenêtre) ;
     * - « ↻ Actualiser » si refresh est fourni (redemande à l'IA).
     * speakNow = lecture immédiate (question dictée : on reste "mains libres").
     */
    fun showText(a: Activity, title: String, text: String, speakNow: Boolean = false, refresh: (() -> Unit)? = null) {
        // Texte dans une vraie zone qui défile (au lieu de setMessage) : les longues réponses
        // de l'IA (résumés) restent lisibles en entier, avec une barre de défilement visible
        // et un fondu en bas qui montre qu'il y a une suite.
        val tv = android.widget.TextView(a).apply {
            this.text = text
            textSize = 17f
            setLineSpacing(0f, 1.15f)                       // un peu d'air entre les lignes
            setTextColor(androidx.core.content.ContextCompat.getColor(a, R.color.text))
            setTextIsSelectable(true)                       // on peut copier un passage
            val p = Ui.dp(a, 24)
            setPadding(p, Ui.dp(a, 8), p, Ui.dp(a, 16))
        }
        val scroll = android.widget.ScrollView(a).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false                // barre toujours visible
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(Ui.dp(a, 32))
            addView(tv)
        }
        val b = AlertDialog.Builder(a)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("OK", null)
            .setNeutralButton("🔊 Écouter", null)          // comportement défini plus bas
            .setOnDismissListener { Voice.stop(a) }         // fermer = arrêter la voix
        if (refresh != null) b.setNegativeButton("↻ Actualiser") { _, _ -> refresh() }
        val dlg = b.create()
        dlg.setOnShowListener {
            val btn = dlg.getButton(AlertDialog.BUTTON_NEUTRAL)
            fun label() { btn.text = if (Voice.speaking) "⏹ Arrêter" else "🔊 Écouter" }
            fun play() { Voice.speak(a, text) { label() }; label() }
            btn.setOnClickListener { if (Voice.speaking) Voice.stop(a) else play(); label() }
            if (speakNow) play()
        }
        dlg.show()
    }

    /**
     * Demande à l'IA (petite fenêtre d'attente), puis affiche la réponse.
     * onSuccess permet de la mémoriser (résumés) ; refresh ajoute le bouton « ↻ Actualiser ».
     */
    fun askAi(
        a: Activity, waitText: String, title: String, speakNow: Boolean = false,
        onSuccess: ((String) -> Unit)? = null, refresh: (() -> Unit)? = null,
        header: String = "",                    // ligne affichée au-dessus de la réponse (ex. « Résumé à 37 % du livre »)
        work: () -> String,
    ) {
        val wait = AlertDialog.Builder(a).setMessage(waitText).setCancelable(false).show()
        Claude.async(a, work) { r ->
            wait.dismiss()
            r.onSuccess { onSuccess?.invoke(it) }
            // L'en-tête n'est ajouté qu'en cas de succès (pas devant un message d'erreur)
            val text = r.map { if (header.isBlank()) it else "$header\n\n$it" }
                .getOrElse { "Impossible : ${it.message}" }
            showText(a, title, text, speakNow && r.isSuccess, refresh)
        }
    }

    /**
     * Une seule fenêtre pour poser une question : on l'écrit, ou on touche 🎤 pour la dicter
     * (dictée = envoi immédiat et réponse lue à voix haute).
     * index / positionMs = où on en est (pour éviter les spoilers).
     */
    fun askQuestion(a: Activity, book: Book, index: Int, positionMs: Long, dictation: Dictation) {
        val input = EditText(a).apply {
            hint = "Ta question… (ou 🎤 pour la dire)"
            minLines = 2
        }
        val mic = android.widget.ImageButton(a).apply {
            setImageResource(R.drawable.ic_mic)
            setColorFilter(androidx.core.content.ContextCompat.getColor(a, R.color.accent))
            background = null
            contentDescription = "Dicter la question"
            val p = Ui.dp(a, 10)
            setPadding(p, p, p, p)
        }
        // Champ de texte + micro côte à côte
        val row = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            val p = Ui.dp(a, 20)
            setPadding(p, 0, Ui.dp(a, 8), 0)
            addView(input, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(mic, android.widget.LinearLayout.LayoutParams(Ui.dp(a, 52), Ui.dp(a, 52)))
        }
        val dlg = AlertDialog.Builder(a)
            .setTitle("Question sur « ${book.displayTitle} »")
            .setView(row)
            .setPositiveButton("Demander") { _, _ ->
                val q = input.text.toString().trim()
                if (q.isNotEmpty()) sendQuestion(a, book, index, positionMs, q, spoken = false)
            }
            .setNegativeButton("Annuler", null)
            .create()
        mic.setOnClickListener {
            dlg.dismiss()
            dictation.listen("Ta question sur « ${book.displayTitle} »") { q ->
                sendQuestion(a, book, index, positionMs, q, spoken = true)
            }
        }
        dlg.show()
        input.requestFocus()
    }

    private fun sendQuestion(a: Activity, book: Book, index: Int, positionMs: Long, q: String, spoken: Boolean) =
        askAi(a, "L'IA réfléchit…\n\n« $q »", q, speakNow = spoken) {
            Claude.question(a, book, Store.category(a, book), index, positionMs, q)
        }

    /**
     * « Donne-moi envie » : affiche le pitch déjà enregistré (gratuit, instantané),
     * sinon le demande à l'IA et le garde. ↻ = en demander un nouveau.
     */
    fun pitch(a: Activity, book: Book, force: Boolean = false) {
        val title = "🎬 ${book.displayTitle}"
        val refresh = { pitch(a, book, force = true) }
        val saved = Store.pitch(a, book.id)
        if (saved != null && !force) { showText(a, title, saved, refresh = refresh); return }
        askAi(a, "L'IA prépare un pitch…", title,
            onSuccess = { Store.setPitch(a, book.id, it) },
            refresh = refresh,
        ) { Claude.pitch(a, book, Store.category(a, book)) }
    }

    fun recommend(a: Activity, book: Book?) =
        askAi(a, "L'IA réfléchit…", "Que écouter ensuite ?") { Claude.recommend(a, book) }
}
