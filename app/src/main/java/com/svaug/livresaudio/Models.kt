package com.svaug.livresaudio

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import org.json.JSONObject

/**
 * Un fichier audio d'un livre (uri = adresse "content://" donnée par Android).
 * duration = durée en ms, 0 tant qu'on ne la connaît pas encore.
 */
data class Track(val uri: String, val name: String, val duration: Long = 0)

/**
 * Un livre = un sous-dossier du dossier racine.
 * id = l'adresse du dossier (unique et stable tant qu'on ne le renomme pas).
 * autoCover = jaquette trouvée dans le dossier ; customCover = jaquette choisie à la main.
 */
data class Book(
    val id: String,
    val title: String,
    val autoCover: String?,
    val tracks: List<Track>,
    val customCover: String? = null,
) {
    /** La jaquette affichée : celle choisie à la main en priorité. */
    val cover: String? get() = customCover ?: autoCover

    /** Titre "propre" : "S - Hacks (2021) - mp3" → "Hacks (2021)". */
    val displayTitle: String
        get() = title
            .replace(Regex("^[A-Za-z]\\s+-\\s+"), "")          // préfixe "S - ", "F - "
            .replace(Regex("\\s*-\\s*mp3$", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { title }

    /** Type déduit du préfixe de dossier : "S - …" = série, "F - …" = film. */
    val kind: String?
        get() = when {
            title.startsWith("S - ") -> "Série"
            title.startsWith("F - ") -> "Film"
            else -> null
        }

    /** Durée totale, ou 0 si on ne connaît pas encore la durée de tous les fichiers. */
    val totalMs: Long
        get() = if (tracks.isNotEmpty() && tracks.all { it.duration > 0 }) tracks.sumOf { it.duration } else 0

    /** Temps déjà écouté (fichiers précédents + position dans le fichier en cours). */
    fun elapsedMs(p: Progress): Long =
        if (p.finished) totalMs
        else tracks.take(p.index.coerceIn(0, tracks.size)).sumOf { it.duration } + p.position

    /** Temps restant dans le livre (vitesse 1x), ou -1 si inconnu. */
    fun remainingMs(p: Progress): Long =
        if (totalMs > 0) (totalMs - elapsedMs(p)).coerceAtLeast(0) else -1

    /** Avancement 0..1 : au temps si on connaît les durées, sinon au nombre de fichiers. */
    fun fraction(p: Progress): Float =
        if (p.finished) 1f
        else if (totalMs > 0) (elapsedMs(p).toDouble() / totalMs).toFloat().coerceIn(0f, 1f)
        else p.fraction(tracks.size)
}

/** Statut d'un livre, comme dans Smart AudioBook Player. */
enum class Status { NEW, IN_PROGRESS, DONE }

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

    /** Avancement de 0 à 1 compté en fichiers (quand on ne connaît pas les durées). */
    fun fraction(count: Int): Float =
        if (finished) 1f else if (count == 0) 0f else (filesDone() / count).toFloat().coerceIn(0f, 1f)
}

/**
 * Petites données sauvegardées sur le téléphone (SharedPreferences) :
 * dossier racine, livre en cours, progression, couvertures choisies,
 * livres masqués, compteur de lectures, minuteur.
 */
object Store {
    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("livres_audio", Context.MODE_PRIVATE)

    fun rootUri(ctx: Context): Uri? = prefs(ctx).getString("root", null)?.let(Uri::parse)
    fun setRootUri(ctx: Context, uri: Uri) = prefs(ctx).edit().putString("root", uri.toString()).apply()

    fun currentBookId(ctx: Context): String? = prefs(ctx).getString("current", null)
    fun setCurrentBookId(ctx: Context, id: String) = prefs(ctx).edit().putString("current", id).apply()

    // ---------- Progression ----------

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

    /**
     * Sauvegarde la progression. Si le livre passe de "en cours" à "terminé",
     * on augmente son compteur de lectures (une seule fois par écoute complète).
     */
    @Synchronized
    fun saveProgress(ctx: Context, bookId: String, p: Progress) {
        val old = progress(ctx, bookId)
        val o = JSONObject()
            .put("i", p.index).put("p", p.position).put("d", p.duration)
            .put("s", p.speed.toDouble()).put("f", p.finished)
        val edit = prefs(ctx).edit().putString("p:$bookId", o.toString())
        if (p.finished && !old.finished) edit.putInt("n:$bookId", readCount(ctx, bookId) + 1)
        edit.apply()
    }

    /** Remet un livre à l'état "nouveau" (on garde la vitesse choisie). */
    fun resetProgress(ctx: Context, bookId: String) {
        val speed = progress(ctx, bookId).speed
        prefs(ctx).edit().remove("p:$bookId").apply()
        if (speed != 1f) saveProgress(ctx, bookId, Progress(speed = speed))
    }

    fun status(ctx: Context, bookId: String): Status {
        val p = progress(ctx, bookId)
        return when {
            p.finished -> Status.DONE
            p.index == 0 && p.position < 5_000 -> Status.NEW   // moins de 5 s écoutées = pas commencé
            else -> Status.IN_PROGRESS
        }
    }

    // ---------- Compteur de lectures complètes ----------

    fun readCount(ctx: Context, bookId: String): Int = prefs(ctx).getInt("n:$bookId", 0)

    // ---------- Couverture choisie à la main ----------

    fun customCover(ctx: Context, bookId: String): String? = prefs(ctx).getString("c:$bookId", null)
    fun setCustomCover(ctx: Context, bookId: String, uri: String?) {
        val e = prefs(ctx).edit()
        if (uri == null) e.remove("c:$bookId") else e.putString("c:$bookId", uri)
        e.apply()
    }

    // ---------- Livres masqués ----------

    fun hidden(ctx: Context): Set<String> = prefs(ctx).getStringSet("hidden", emptySet())!!.toSet()
    fun setHidden(ctx: Context, bookId: String, hide: Boolean) {
        val set = hidden(ctx).toMutableSet()          // copie obligatoire : Android interdit de modifier l'original
        if (hide) set += bookId else set -= bookId
        prefs(ctx).edit().putStringSet("hidden", set).apply()
    }

    // ---------- Divers ----------

    fun sleepMinutes(ctx: Context): Int = prefs(ctx).getInt("sleep", 0)
    fun setSleepMinutes(ctx: Context, m: Int) = prefs(ctx).edit().putInt("sleep", m).apply()

    fun libraryTab(ctx: Context): Int = prefs(ctx).getInt("tab", -1)
    fun setLibraryTab(ctx: Context, t: Int) = prefs(ctx).edit().putInt("tab", t).apply()
}

/**
 * Minuteur de sommeil, partagé entre l'écran et le service de lecture
 * (ils tournent dans le même processus, donc un simple objet suffit).
 *
 * - armedMinutes : la durée choisie, mémorisée. Le décompte repart de cette durée
 *   à chaque fois que la lecture démarre (comme Smart AudioBook Player).
 * - endAt : fin du décompte en cours (0 = pas de décompte en ce moment).
 * C'est le service qui surveille tout ça chaque seconde.
 */
object SleepTimer {
    /** Les 60 dernières secondes : le son baisse progressivement. */
    const val FADE_MS = 60_000L

    @Volatile var armedMinutes = 0
    @Volatile var endAt = 0L
    /** true = s'arrêter à la fin du fichier en cours. */
    @Volatile var endOfTrack = false
    private var initDone = false

    /** Recharge la durée mémorisée (une seule fois au démarrage). */
    fun init(ctx: Context) {
        if (initDone) return
        initDone = true
        armedMinutes = Store.sleepMinutes(ctx)
    }

    /** L'utilisateur choisit une durée : on la mémorise. */
    fun arm(ctx: Context, minutes: Int, playingNow: Boolean) {
        armedMinutes = minutes
        endOfTrack = false
        Store.setSleepMinutes(ctx, minutes)
        if (playingNow) restart() else endAt = 0
    }

    fun armEndOfTrack(ctx: Context) {
        armedMinutes = 0
        Store.setSleepMinutes(ctx, 0)
        endAt = 0
        endOfTrack = true
    }

    fun disarm(ctx: Context) {
        armedMinutes = 0
        Store.setSleepMinutes(ctx, 0)
        endAt = 0
        endOfTrack = false
    }

    /** (Re)lance le décompte depuis le début de la durée choisie. */
    fun restart() {
        if (armedMinutes > 0) endAt = SystemClock.elapsedRealtime() + armedMinutes * 60_000L
    }

    fun remainingMs(): Long =
        if (endAt > 0) (endAt - SystemClock.elapsedRealtime()).coerceAtLeast(0) else 0
}

/** Formate une durée en "m:ss" ou "h:mm:ss" (pour le curseur). */
fun formatTime(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** Formate une longue durée façon "12 h 05" ou "35 min". */
fun formatHours(ms: Long): String {
    val totalMin = (ms.coerceAtLeast(0) + 30_000) / 60_000
    val h = totalMin / 60
    val m = totalMin % 60
    return if (h > 0) "%d h %02d".format(h, m) else "$m min"
}
