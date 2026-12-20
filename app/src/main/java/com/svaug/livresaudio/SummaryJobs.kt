package com.svaug.livresaudio

import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * Prépare les résumés de l'IA EN ARRIÈRE-PLAN : aucune fenêtre ne bloque l'écran,
 * on peut continuer à écouter, avancer, reculer ou relire l'ancien résumé.
 *
 * C'est un « object » (un seul exemplaire pour toute l'appli) et non un morceau de MainActivity :
 * la demande continue donc même si on change d'écran, et son résultat est toujours enregistré.
 *
 * Règle simple : tout se passe sur le fil principal, sauf l'appel réseau (dans un Thread).
 * Pas besoin de verrou, car running et unread ne sont jamais touchés par deux fils à la fois.
 */
object SummaryJobs {

    /** Fin d'une demande : error = null si le résumé est prêt (et déjà enregistré). */
    data class Done(val bookId: String, val whole: Boolean, val percent: Int, val error: String?)

    private val main = Handler(Looper.getMainLooper())
    private val running = mutableSetOf<String>()     // demandes en cours
    private val unread = mutableSetOf<String>()      // résumés prêts mais pas encore ouverts
    private var pending: Done? = null                // fini pendant que le lecteur n'était pas affiché

    /** L'écran du lecteur, quand il est visible. S'il arrive après la fin, il reçoit le résultat en attente. */
    var listener: ((Done) -> Unit)? = null
        set(value) {
            field = value
            val p = pending
            if (value != null && p != null) { pending = null; value(p) }
        }

    private fun key(bookId: String, whole: Boolean) = "$whole:$bookId"

    fun isRunning(bookId: String, whole: Boolean) = key(bookId, whole) in running
    fun isUnread(bookId: String, whole: Boolean) = key(bookId, whole) in unread
    fun markRead(bookId: String, whole: Boolean) { unread -= key(bookId, whole) }

    /** Lance la demande (sans effet si la même est déjà en cours : on ne paie pas l'IA deux fois). */
    fun start(ctx: Context, book: Book, index: Int, positionMs: Long, whole: Boolean) {
        val k = key(book.id, whole)
        if (!running.add(k)) return
        val app = ctx.applicationContext              // ne retient pas l'écran en mémoire
        val pct = Claude.percent(book, index, positionMs)
        val track = book.tracks.getOrNull(index)?.name ?: ""
        Thread {
            val r = runCatching {
                // EPUB posé dans le dossier du livre ? On l'importe au passage (une vérification par jour)
                Ebook.autoImport(app, book)
                val text = Claude.summary(app, book, Store.category(app, book), index, positionMs, whole)
                // L'ancien résumé n'est remplacé qu'ici, une fois le nouveau bien reçu
                Store.saveSummary(app, book.id, whole, Store.Summary(text, index, track, System.currentTimeMillis(), pct))
            }
            main.post {
                running -= k
                if (r.isSuccess) unread += k
                val done = Done(book.id, whole, pct, r.exceptionOrNull()?.let { it.message ?: "erreur inconnue" })
                val l = listener
                if (l != null) l(done) else pending = done
            }
        }.start()
    }
}
