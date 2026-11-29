package com.svaug.livresaudio

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import java.io.File
import kotlin.math.abs

/**
 * Téléchargement des livres du NAS sur le téléphone, pour les écouter sans réseau.
 *
 * On confie le travail au "DownloadManager" d'Android : il télécharge en arrière-plan
 * (même appli fermée), reprend après une coupure et affiche la progression en notification.
 * Les fichiers vont dans le dossier privé de l'appli (Android/data/com.svaug.livresaudio/files/hors-ligne),
 * effacé si on désinstalle l'appli. Le lecteur utilise le fichier local dès qu'il est complet.
 */
object Offline {

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hors_ligne", Context.MODE_PRIVATE)
    private fun dm(ctx: Context) = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    /** Fichiers déjà vérifiés complets (évite de redemander à Android à chaque affichage). */
    private val done = HashSet<String>()

    private fun dir(ctx: Context) = File(ctx.getExternalFilesDir(null), "hors-ligne").apply { mkdirs() }

    /** Nom de fichier local unique pour une adresse du NAS. */
    fun fileFor(ctx: Context, t: Track): File {
        val ext = t.name.substringAfterLast('.', "mp3").lowercase()
        return File(dir(ctx), "${abs(t.uri.hashCode())}_${t.uri.length}.$ext")
    }

    /** true si le fichier est entièrement téléchargé. */
    fun isReady(ctx: Context, t: Track): Boolean {
        if (!t.uri.startsWith("http")) return false
        val f = fileFor(ctx, t)
        if (!f.exists() || f.length() == 0L) return false
        if (f.path in done) return true
        val id = prefs(ctx).getLong(f.name, -1)
        if (id == -1L) { done += f.path; return true }                 // fini (id déjà oublié)
        return when (status(ctx, id)) {
            DownloadManager.STATUS_SUCCESSFUL -> {
                prefs(ctx).edit().remove(f.name).apply()
                done += f.path
                true
            }
            else -> false
        }
    }

    /** true si le téléchargement est en cours ou en attente. */
    private fun isPending(ctx: Context, t: Track): Boolean {
        val id = prefs(ctx).getLong(fileFor(ctx, t).name, -1)
        if (id == -1L) return false
        return when (status(ctx, id)) {
            DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED -> true
            else -> false
        }
    }

    private fun status(ctx: Context, id: Long): Int {
        dm(ctx).query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (c.moveToFirst()) return c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
        }
        return DownloadManager.STATUS_FAILED
    }

    /** Adresse à donner au lecteur : le fichier local s'il est prêt, sinon le NAS (streaming). */
    fun uriFor(ctx: Context, t: Track): String =
        if (isReady(ctx, t)) Uri.fromFile(fileFor(ctx, t)).toString() else t.uri

    /** Lance le téléchargement des fichiers manquants ; renvoie le nombre de fichiers mis en file. */
    fun download(ctx: Context, book: Book): Int {
        val headers = Nas.headers(ctx)
        var n = 0
        book.tracks.forEachIndexed { i, t ->
            if (!t.uri.startsWith("http") || isReady(ctx, t) || isPending(ctx, t)) return@forEachIndexed
            val f = fileFor(ctx, t)
            f.delete()                                                   // reste d'un essai raté
            val req = DownloadManager.Request(Uri.parse(t.uri))
                .setTitle("${book.displayTitle} (${i + 1}/${book.tracks.size})")
                .setDescription("Livres audio — téléchargement")
                .setDestinationUri(Uri.fromFile(f))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            headers.forEach { (k, v) -> req.addRequestHeader(k, v) }    // mot de passe du NAS
            prefs(ctx).edit().putLong(f.name, dm(ctx).enqueue(req)).apply()
            n++
        }
        return n
    }

    /** (fichiers prêts, nombre total) pour un livre du NAS. */
    fun progress(ctx: Context, book: Book): Pair<Int, Int> =
        book.tracks.count { isReady(ctx, it) } to book.tracks.size

    /** Place occupée sur le téléphone, en Mo. */
    fun sizeMb(ctx: Context, book: Book): Long =
        book.tracks.sumOf { fileFor(ctx, it).let { f -> if (f.exists()) f.length() else 0L } } / (1024 * 1024)

    /** Supprime les fichiers du téléphone (et annule les téléchargements en cours). */
    fun delete(ctx: Context, book: Book) {
        book.tracks.forEach { t ->
            val f = fileFor(ctx, t)
            val id = prefs(ctx).getLong(f.name, -1)
            if (id != -1L) dm(ctx).remove(id)
            prefs(ctx).edit().remove(f.name).apply()
            done -= f.path
            f.delete()
        }
    }
}
