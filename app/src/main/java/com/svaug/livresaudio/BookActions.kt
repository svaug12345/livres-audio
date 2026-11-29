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
     * Affiche une réponse de l'IA après une petite fenêtre d'attente.
     * Bouton « 🔊 Écouter » / « ⏹ Arrêter » ; speakNow = lecture à voix haute tout de suite
     * (quand la question a été dictée : on reste "mains libres").
     */
    fun askAi(a: Activity, waitText: String, title: String, speakNow: Boolean = false, work: () -> String) {
        val wait = AlertDialog.Builder(a).setMessage(waitText).setCancelable(false).show()
        Claude.async(a, work) { r ->
            wait.dismiss()
            val text = r.getOrElse { "Impossible : ${it.message}" }
            val dlg = AlertDialog.Builder(a)
                .setTitle(title)
                .setMessage(text)
                .setPositiveButton("OK", null)
                .setNeutralButton("🔊 Écouter", null)      // comportement défini plus bas (ne ferme pas la fenêtre)
                .setOnDismissListener { Voice.stop(a) }     // fermer = arrêter la voix
                .create()
            dlg.setOnShowListener {
                val btn = dlg.getButton(AlertDialog.BUTTON_NEUTRAL)
                fun label() { btn.text = if (Voice.speaking) "⏹ Arrêter" else "🔊 Écouter" }
                fun play() { Voice.speak(a, text) { label() }; label() }
                btn.setOnClickListener { if (Voice.speaking) Voice.stop(a) else play(); label() }
                if (speakNow && r.isSuccess) play()
            }
            dlg.show()
        }
    }

    /**
     * Fenêtre pour taper une question, puis réponse de l'IA.
     * index / positionMs = où on en est (pour éviter les spoilers).
     */
    fun askQuestion(a: Activity, book: Book, index: Int, positionMs: Long, dictation: Dictation) {
        val input = EditText(a).apply {
            hint = "Ex. : Qui est ce personnage ? Que s'est-il passé avec… ?"
            minLines = 2
        }
        val box = FrameLayout(a).apply {
            val p = Ui.dp(a, 20)
            setPadding(p, 0, p, 0)
            addView(input)
        }
        val dlg = AlertDialog.Builder(a)
            .setTitle("Question à l'IA")
            .setView(box)
            .setPositiveButton("Demander") { _, _ ->
                val q = input.text.toString().trim()
                if (q.isNotEmpty()) sendQuestion(a, book, index, positionMs, q, spoken = false)
            }
            .setNeutralButton("🎤 Dicter", null)
            .setNegativeButton("Annuler", null)
            .create()
        dlg.setOnShowListener {
            // Dicter : la question comprise est envoyée tout de suite, et la réponse lue à voix haute
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dlg.dismiss()
                askByVoice(a, book, index, positionMs, dictation)
            }
        }
        dlg.show()
        input.requestFocus()
    }

    /** Question 100 % vocale : on dicte, l'IA répond à voix haute. */
    fun askByVoice(a: Activity, book: Book, index: Int, positionMs: Long, dictation: Dictation) {
        dictation.listen("Ta question sur « ${book.displayTitle} »") { q ->
            sendQuestion(a, book, index, positionMs, q, spoken = true)
        }
    }

    private fun sendQuestion(a: Activity, book: Book, index: Int, positionMs: Long, q: String, spoken: Boolean) =
        askAi(a, "L'IA réfléchit…\n\n« $q »", q, speakNow = spoken) {
            Claude.question(a, book, Store.category(a, book), index, positionMs, q)
        }

    fun recommend(a: Activity, book: Book?) =
        askAi(a, "L'IA réfléchit…", "Que écouter ensuite ?") { Claude.recommend(a, book) }
}
