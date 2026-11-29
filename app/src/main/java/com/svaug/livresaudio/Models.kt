package com.svaug.livresaudio

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import org.json.JSONObject

/** Un fichier audio d'un livre (uri = adresse "content://" donnée par Android). */
data class Track(val uri: String, val name: String)

/**
 * Un livre = un sous-dossier du dossier racine.
 * id = l'adresse du dossier (unique et stable tant qu'on ne le renomme pas).
 */
data class Book(val id: String, val title: String, val cover: String?, val tracks: List<Track>)

/**
 * Où on en est dans un livre.
 * index = numéro du fichier (0 = premier), position/duration en millisecondes.
 */
data class Progress(
    val index: Int = 0,
    val position: Long = 0,
    val duration: Long = 0,
    val speed: Float = 1f,
    val finished: Boolean = false,
) {
    /** Nombre de fichiers écoutés, à virgule : 31.9 = 31 fichiers finis + 90 % du 32e. */
    fun filesDone(): Double =
        index + if (duration > 0) position.toDouble() / duration else 0.0

    /** Avancement de 0 à 1 dans le livre entier (approximation par fichiers). */
    fun fraction(count: Int): Float =
        if (finished) 1f else if (count == 0) 0f else (filesDone() / count).toFloat().coerceIn(0f, 1f)
}

/**
 * Petites données sauvegardées sur le téléphone (SharedPreferences) :
 * dossier racine choisi, livre en cours, et la progression de chaque livre.
 */
object Store {
    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("livres_audio", Context.MODE_PRIVATE)

    fun rootUri(ctx: Context): Uri? = prefs(ctx).getString("root", null)?.let(Uri::parse)
    fun setRootUri(ctx: Context, uri: Uri) = prefs(ctx).edit().putString("root", uri.toString()).apply()

    fun currentBookId(ctx: Context): String? = prefs(ctx).getString("current", null)
    fun setCurrentBookId(ctx: Context, id: String) = prefs(ctx).edit().putString("current", id).apply()

    /** Lit la progression d'un livre (stockée en JSON sous la clé "p:" + id). */
    fun progress(ctx: Context, bookId: String): Progress {
        val raw = prefs(ctx).getString("p:$bookId", null) ?: return Progress()
        return try {
            val o = JSONObject(raw)
            Progress(
                index = o.optInt("i"),
                position = o.optLong("p"),
                duration = o.optLong("d"),
                speed = o.optDouble("s", 1.0).toFloat(),
                finished = o.optBoolean("f"),
            )
        } catch (e: Exception) {
            Progress()
        }
    }

    fun saveProgress(ctx: Context, bookId: String, p: Progress) {
        val o = JSONObject()
            .put("i", p.index).put("p", p.position).put("d", p.duration)
            .put("s", p.speed.toDouble()).put("f", p.finished)
        prefs(ctx).edit().putString("p:$bookId", o.toString()).apply()
    }
}

/**
 * Minuteur de sommeil, partagé entre l'écran et le service de lecture
 * (ils tournent dans le même processus, donc un simple objet suffit).
 * C'est le service qui le surveille chaque seconde et met en pause.
 */
object SleepTimer {
    /** Heure de fin (horloge "depuis le démarrage" du téléphone), 0 = inactif. */
    @Volatile var endAt = 0L
    /** true = s'arrêter à la fin du fichier en cours. */
    @Volatile var endOfTrack = false

    fun start(minutes: Int) {
        endOfTrack = false
        endAt = SystemClock.elapsedRealtime() + minutes * 60_000L
    }

    fun startEndOfTrack() {
        endAt = 0
        endOfTrack = true
    }

    fun cancel() {
        endAt = 0
        endOfTrack = false
    }

    fun remainingMs(): Long =
        if (endAt > 0) (endAt - SystemClock.elapsedRealtime()).coerceAtLeast(0) else 0
}

/** Formate une durée en "m:ss" ou "h:mm:ss". */
fun formatTime(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
