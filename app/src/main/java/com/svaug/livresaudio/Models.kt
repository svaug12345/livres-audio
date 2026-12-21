package com.svaug.livresaudio

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * Un fichier audio d'un livre.
 * uri = "content://…" (téléphone) ou "http://…" (NAS) ; duration en ms (0 = pas encore connue).
 */
data class Track(val uri: String, val name: String, val duration: Long = 0)

/** Les rubriques (onglets) de la bibliothèque, dans l'ordre d'affichage. */
enum class Category(val label: String) {
    SERIES("Séries"), BOOK("Livres"), FILM("Films"), STANDUP("Stand-up"), OTHER("Autres")
}

/**
 * Un livre = un dossier contenant des fichiers audio.
 * id = adresse du dossier ("content://…" pour le téléphone, "nas:/chemin" pour le NAS).
 * autoCover = jaquette trouvée automatiquement ; customCover = jaquette choisie à la main.
 */
data class Book(
    val id: String,
    val title: String,
    val autoCover: String?,
    val tracks: List<Track>,
    val customCover: String? = null,
    val customTitle: String? = null,
    /** Rubrique imposée (spectacles issus d'un dossier de stand-up découpé). */
    val forcedCategory: Category? = null,
    /** Pour un spectacle découpé : l'identifiant du dossier d'origine. */
    val parentId: String? = null,
) {
    /** La jaquette affichée : celle choisie à la main en priorité. */
    val cover: String? get() = customCover ?: autoCover

    val isNas: Boolean get() = id.startsWith("nas:")

    /** Titre affiché : celui choisi à la main, sinon le nom du dossier "nettoyé". */
    val displayTitle: String
        get() = customTitle ?: cleanTitle

    /** Nom du dossier "propre" : "S - Hacks (2021) - mp3" → "Hacks (2021)". */
    val cleanTitle: String
        get() = title
            .replace(Regex("^[A-Za-z]{1,2}\\s+-\\s+"), "")     // préfixe "S - ", "F - ", "SU - "…
            .replace(Regex("\\s*-\\s*mp3$", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { title }

    /**
     * Rubrique proposée par défaut (modifiable à la main ensuite) :
     * préfixe du dossier "S - " / "F - " / "SU - " (stand-up) / "L - ", mots "stand-up" ou "spectacle",
     * ou dossier du NAS ("1 - Series", "1 - Films").
     */
    val defaultCategory: Category
        get() {
            val path = id.lowercase()
            forcedCategory?.let { return it }
            val t = title.lowercase()
            return when {
                title.startsWith("SU - ") || t.contains("stand-up") || t.contains("standup") ||
                    t.contains("spectacle") || (isNas && path.contains("stand")) -> Category.STANDUP
                title.startsWith("S - ") -> Category.SERIES
                title.startsWith("F - ") -> Category.FILM
                title.startsWith("L - ") -> Category.BOOK
                isNas && path.contains("serie") -> Category.SERIES
                isNas && path.contains("film") -> Category.FILM
                else -> Category.BOOK
            }
        }

    /**
     * Durée moyenne des fichiers dont on connaît la durée : sert à ESTIMER ceux qui manquent
     * (certains fichiers ne donnent leur durée qu'à la lecture). 0 si aucune durée connue.
     */
    private val avgMs: Long
        get() = tracks.filter { it.duration > 0 }.let { k -> if (k.isEmpty()) 0 else k.sumOf { it.duration } / k.size }

    /** Durée d'un fichier : la vraie si connue, sinon l'estimation. */
    private fun dur(t: Track) = if (t.duration > 0) t.duration else avgMs

    /** true si la durée totale est une estimation (à afficher avec « ≈ »). */
    val durationApprox: Boolean get() = tracks.any { it.duration <= 0 }

    /** Durée totale (estimée si besoin), ou 0 si aucune durée n'est encore connue. */
    val totalMs: Long
        get() = if (avgMs == 0L) 0 else tracks.sumOf { dur(it) }

    /** Temps déjà écouté (fichiers précédents + position dans le fichier en cours). */
    fun elapsedMs(p: Progress): Long =
        if (p.finished) totalMs
        else tracks.take(p.index.coerceIn(0, tracks.size)).sumOf { dur(it) } + p.position

    /** "12 h 05" ou "≈ 12 h 05" si estimé. */
    fun hours(ms: Long) = (if (durationApprox) "≈ " else "") + formatHours(ms)

    /** Temps restant dans le livre (vitesse 1x), ou -1 si inconnu. */
    fun remainingMs(p: Progress): Long =
        if (totalMs > 0) (totalMs - elapsedMs(p)).coerceAtLeast(0) else -1

    /** Avancement 0..1 : au temps si on connaît les durées, sinon au nombre de fichiers. */
    fun fraction(p: Progress): Float =
        if (p.finished) 1f
        else if (totalMs > 0) (elapsedMs(p).toDouble() / totalMs).toFloat().coerceIn(0f, 1f)
        else p.fraction(tracks.size)
}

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
    fun filesDone(): Double = index + if (duration > 0) position.toDouble() / duration else 0.0

    fun fraction(count: Int): Float =
        if (finished) 1f else if (count == 0) 0f else (filesDone() / count).toFloat().coerceIn(0f, 1f)
}

/** Un personnage (nom + description), pour s'y retrouver dans l'histoire. */
data class Character(val name: String, val description: String)

/**
 * Toutes les petites données sauvegardées sur le téléphone (SharedPreferences).
 * Clés : "p:" progression, "n:" nb de lectures, "c:" couverture, "k:" rubrique,
 * "t:" dernière écoute, "s:" temps écouté, "ch:" personnages (+ id du livre).
 */
object Store {
    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("livres_audio", Context.MODE_PRIVATE)

    fun rootUri(ctx: Context): Uri? = prefs(ctx).getString("root", null)?.let(Uri::parse)
    fun setRootUri(ctx: Context, uri: Uri) = prefs(ctx).edit().putString("root", uri.toString()).apply()

    fun currentBookId(ctx: Context): String? = prefs(ctx).getString("current", null)
    fun setCurrentBookId(ctx: Context, id: String) = prefs(ctx).edit().putString("current", id).apply()

    // ---------- Progression ----------

    fun progress(ctx: Context, bookId: String): Progress {
        val raw = prefs(ctx).getString("p:$bookId", null) ?: return Progress()
        return try {
            val o = JSONObject(raw)
            Progress(o.optInt("i"), o.optLong("p"), o.optLong("d"), o.optDouble("s", 1.0).toFloat(), o.optBoolean("f"))
        } catch (e: Exception) {
            Progress()
        }
    }

    /**
     * Sauvegarde la progression et la date de dernière écoute.
     * Si le livre passe à "terminé" : compteur de lectures +1 et date de fin notée (statistiques).
     */
    @Synchronized
    fun saveProgress(ctx: Context, bookId: String, p: Progress) {
        val old = progress(ctx, bookId)
        val o = JSONObject()
            .put("i", p.index).put("p", p.position).put("d", p.duration)
            .put("s", p.speed.toDouble()).put("f", p.finished)
        val edit = prefs(ctx).edit()
            .putString("p:$bookId", o.toString())
            .putLong("t:$bookId", System.currentTimeMillis())
        if (p.finished && !old.finished) {
            edit.putInt("n:$bookId", readCount(ctx, bookId) + 1)
            val events = doneEvents(ctx).put(JSONObject().put("id", bookId).put("t", System.currentTimeMillis()))
            edit.putString("done", events.toString())
        }
        edit.apply()
    }

    fun resetProgress(ctx: Context, bookId: String) {
        val speed = progress(ctx, bookId).speed
        prefs(ctx).edit().remove("p:$bookId").apply()
        if (speed != 1f) saveProgress(ctx, bookId, Progress(speed = speed))
    }

    fun status(ctx: Context, bookId: String): Status {
        val p = progress(ctx, bookId)
        return when {
            p.finished -> Status.DONE
            p.index == 0 && p.position < 5_000 -> Status.NEW
            else -> Status.IN_PROGRESS
        }
    }

    fun lastPlayed(ctx: Context, bookId: String): Long = prefs(ctx).getLong("t:$bookId", 0)
    fun readCount(ctx: Context, bookId: String): Int = prefs(ctx).getInt("n:$bookId", 0)

    // ---------- Couverture, nom, rubrique, masquage ----------

    fun customTitle(ctx: Context, bookId: String): String? = prefs(ctx).getString("r:$bookId", null)
    fun setCustomTitle(ctx: Context, bookId: String, name: String?) {
        val e = prefs(ctx).edit()
        if (name.isNullOrBlank()) e.remove("r:$bookId") else e.putString("r:$bookId", name.trim())
        e.apply()
    }

    fun customCover(ctx: Context, bookId: String): String? = prefs(ctx).getString("c:$bookId", null)
    fun setCustomCover(ctx: Context, bookId: String, uri: String?) {
        val e = prefs(ctx).edit()
        if (uri == null) e.remove("c:$bookId") else e.putString("c:$bookId", uri)
        e.apply()
    }

    fun category(ctx: Context, book: Book): Category =
        prefs(ctx).getString("k:${book.id}", null)
            ?.let { runCatching { Category.valueOf(it) }.getOrNull() }
            ?: book.defaultCategory

    fun setCategory(ctx: Context, bookId: String, c: Category) =
        prefs(ctx).edit().putString("k:$bookId", c.name).apply()

    /** Un dossier de stand-up est découpé en un spectacle par fichier (oui par défaut). */
    fun splitStandup(ctx: Context, folderId: String): Boolean = prefs(ctx).getBoolean("split:$folderId", true)
    fun setSplitStandup(ctx: Context, folderId: String, split: Boolean) =
        prefs(ctx).edit().putBoolean("split:$folderId", split).apply()

    // ---------- NAS : dossiers choisis à la main, livres « à trier » ----------

    /** Chemins des dossiers du NAS choisis comme livres (ex. "/Naslouseb/1 - Series/Hacks (2021)"). */
    fun nasSelected(ctx: Context): Set<String> = prefs(ctx).getStringSet("nas_sel", emptySet())!!.toSet()
    fun setNasSelected(ctx: Context, path: String, on: Boolean) {
        val set = nasSelected(ctx).toMutableSet()
        if (on) set += path else set -= path
        prefs(ctx).edit().putStringSet("nas_sel", set).apply()
    }

    /** Dossiers du NAS retirés un par un (ils ne reviennent pas à l'actualisation). */
    fun nasExcluded(ctx: Context): Set<String> = prefs(ctx).getStringSet("nas_excl", emptySet())!!.toSet()
    fun setNasExcluded(ctx: Context, paths: Set<String>) = prefs(ctx).edit().putStringSet("nas_excl", paths).apply()

    /** true si ce chemin est un dossier choisi, ou se trouve dedans. */
    fun nasCovered(ctx: Context, path: String): Boolean =
        nasSelected(ctx).any { path == it || path.startsWith("$it/") }

    /**
     * Livres du TÉLÉPHONE retirés de la bibliothèque sans effacer leurs fichiers
     * (identifiants de dossier, ou "split:…" pour un spectacle) : ils ne reviennent pas à l'actualisation.
     */
    fun phoneExcluded(ctx: Context): Set<String> = prefs(ctx).getStringSet("phone_excl", emptySet())!!.toSet()
    fun addPhoneExcluded(ctx: Context, id: String) =
        prefs(ctx).edit().putStringSet("phone_excl", phoneExcluded(ctx) + id).apply()

    /** Section « Lus » en bas de chaque onglet de la bibliothèque : repliée ou dépliée (mémorisé). */
    fun doneFolded(ctx: Context): Boolean = prefs(ctx).getBoolean("done_folded", false)
    fun setDoneFolded(ctx: Context, f: Boolean) = prefs(ctx).edit().putBoolean("done_folded", f).apply()

    /** Livres ajoutés mais pas encore triés (onglet « À trier »). */
    fun inbox(ctx: Context): Set<String> = prefs(ctx).getStringSet("inbox", emptySet())!!.toSet()
    fun setInbox(ctx: Context, bookId: String, on: Boolean) {
        val set = inbox(ctx).toMutableSet()
        if (on) set += bookId else set -= bookId
        prefs(ctx).edit().putStringSet("inbox", set).apply()
    }

    fun hidden(ctx: Context): Set<String> = prefs(ctx).getStringSet("hidden", emptySet())!!.toSet()
    fun setHidden(ctx: Context, bookId: String, hide: Boolean) {
        val set = hidden(ctx).toMutableSet()          // copie obligatoire : Android interdit de modifier l'original
        if (hide) set += bookId else set -= bookId
        prefs(ctx).edit().putStringSet("hidden", set).apply()
    }

    /** Dernier onglet ouvert dans la bibliothèque (nom de la rubrique, ou "HIDDEN"). */
    fun libraryTab(ctx: Context): String? = prefs(ctx).getString("tab_key", null)
    fun setLibraryTab(ctx: Context, key: String) = prefs(ctx).edit().putString("tab_key", key).apply()

    /** Amplification du volume en décibels (0 = désactivée). */
    fun boostDb(ctx: Context): Int = prefs(ctx).getInt("boost", 0)
    fun setBoostDb(ctx: Context, db: Int) = prefs(ctx).edit().putInt("boost", db).apply()

    /** Tri dans chaque rubrique : 0 = écoutés récemment d'abord, 1 = alphabétique. */
    fun sortMode(ctx: Context): Int = prefs(ctx).getInt("sort", 0)
    fun setSortMode(ctx: Context, m: Int) = prefs(ctx).edit().putInt("sort", m).apply()

    // ---------- Minuteur ----------

    /**
     * Minuteur de sommeil mémorisé : 30 min tant que l'utilisateur n'a rien choisi,
     * puis son dernier choix devient le nouveau réglage par défaut.
     * 0 = désactivé, -1 = « fin du fichier en cours ».
     */
    fun sleepMinutes(ctx: Context): Int = prefs(ctx).getInt("sleep", 30)
    fun setSleepMinutes(ctx: Context, m: Int) = prefs(ctx).edit().putInt("sleep", m).apply()

    // ---------- Statistiques ----------

    /** Temps écouté par jour : {"2026-11-29": 3600000, …} */
    fun listenDays(ctx: Context): JSONObject =
        runCatching { JSONObject(prefs(ctx).getString("days", "{}")!!) }.getOrDefault(JSONObject())

    fun bookListenMs(ctx: Context, bookId: String): Long = prefs(ctx).getLong("s:$bookId", 0)

    /** Ajoute du temps d'écoute (appelé par le service toutes les 30 s environ). */
    @Synchronized
    fun addListening(ctx: Context, bookId: String, ms: Long) {
        if (ms <= 0) return
        val days = listenDays(ctx)
        val today = LocalDate.now().toString()
        days.put(today, days.optLong(today) + ms)
        prefs(ctx).edit()
            .putString("days", days.toString())
            .putLong("s:$bookId", bookListenMs(ctx, bookId) + ms)
            .apply()
    }

    /** Livres terminés : [{"id": …, "t": date en ms}, …] */
    fun doneEvents(ctx: Context): JSONArray =
        runCatching { JSONArray(prefs(ctx).getString("done", "[]")!!) }.getOrDefault(JSONArray())

    // ---------- Personnages ----------

    fun characters(ctx: Context, bookId: String): List<Character> {
        val arr = runCatching { JSONArray(prefs(ctx).getString("ch:$bookId", "[]")!!) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { Character(it.optString("n"), it.optString("d")) }
    }

    fun setCharacters(ctx: Context, bookId: String, list: List<Character>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("n", it.name).put("d", it.description)) }
        prefs(ctx).edit().putString("ch:$bookId", arr.toString()).apply()
    }

    // ---------- Résumés de l'IA gardés en mémoire ----------

    /**
     * Un résumé enregistré : texte, fichier atteint au moment du résumé, date,
     * et % du livre écouté à ce moment-là (-1 = résumé fait avant la v1.11.2, % inconnu).
     */
    data class Summary(val text: String, val index: Int, val track: String, val time: Long, val percent: Int = -1)

    private fun summaryKey(bookId: String, whole: Boolean) = (if (whole) "sumA:" else "sumL:") + bookId

    fun summary(ctx: Context, bookId: String, whole: Boolean): Summary? {
        val raw = prefs(ctx).getString(summaryKey(bookId, whole), null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            Summary(o.getString("text"), o.optInt("i"), o.optString("tr"), o.optLong("t"), o.optInt("pc", -1))
        }.getOrNull()
    }

    fun saveSummary(ctx: Context, bookId: String, whole: Boolean, s: Summary) {
        val o = JSONObject().put("text", s.text).put("i", s.index).put("tr", s.track).put("t", s.time).put("pc", s.percent)
        prefs(ctx).edit().putString(summaryKey(bookId, whole), o.toString()).apply()
    }

    // ---------- Pitch de l'IA (« donne-moi envie ») ----------

    /** Le pitch est gardé pour ne pas repayer l'IA à chaque fois (bouton ↻ pour en redemander un). */
    fun pitch(ctx: Context, bookId: String): String? = prefs(ctx).getString("pitch:$bookId", null)
    fun setPitch(ctx: Context, bookId: String, text: String) =
        prefs(ctx).edit().putString("pitch:$bookId", text).apply()

    // ---------- Marque-pages ----------

    /**
     * Un marque-page : fichier (index + nom), position dans ce fichier, et date de pose.
     * Usage prévu : on en pose un en se couchant, le lendemain on y revient
     * et on avance jusqu'au passage dont on ne se souvient plus.
     */
    data class Bookmark(val index: Int, val position: Long, val track: String, val time: Long)

    /** On garde au plus 30 marque-pages par livre (les plus anciens partent en premier). */
    private const val MAX_BOOKMARKS = 30

    /** Marque-pages d'un livre, du plus récent au plus ancien. Stockés en JSON sous "bm:<id>". */
    fun bookmarks(ctx: Context, bookId: String): List<Bookmark> {
        val arr = runCatching { JSONArray(prefs(ctx).getString("bm:$bookId", "[]")!!) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { Bookmark(it.optInt("i"), it.optLong("p"), it.optString("tr"), it.optLong("t")) }
            .sortedByDescending { it.time }
    }

    private fun saveBookmarks(ctx: Context, bookId: String, list: List<Bookmark>) {
        val arr = JSONArray()
        list.take(MAX_BOOKMARKS).forEach {
            arr.put(JSONObject().put("i", it.index).put("p", it.position).put("tr", it.track).put("t", it.time))
        }
        prefs(ctx).edit().putString("bm:$bookId", arr.toString()).apply()
    }

    fun addBookmark(ctx: Context, bookId: String, b: Bookmark) =
        saveBookmarks(ctx, bookId, listOf(b) + bookmarks(ctx, bookId))

    fun removeBookmark(ctx: Context, bookId: String, b: Bookmark) =
        saveBookmarks(ctx, bookId, bookmarks(ctx, bookId).filter { it != b })

    fun clearBookmarks(ctx: Context, bookId: String) = prefs(ctx).edit().remove("bm:$bookId").apply()

    /** Date de la dernière mise à jour des personnages par l'IA (0 = jamais). */
    fun charactersAiTime(ctx: Context, bookId: String): Long = prefs(ctx).getLong("chT:$bookId", 0)
    fun charactersAiTrack(ctx: Context, bookId: String): String = prefs(ctx).getString("chF:$bookId", "") ?: ""
    /** % du livre atteint lors de la dernière mise à jour des personnages (-1 = inconnu). */
    fun charactersAiPercent(ctx: Context, bookId: String): Int = prefs(ctx).getInt("chP:$bookId", -1)
    fun setCharactersAi(ctx: Context, bookId: String, track: String, percent: Int) =
        prefs(ctx).edit().putLong("chT:$bookId", System.currentTimeMillis())
            .putString("chF:$bookId", track).putInt("chP:$bookId", percent).apply()

    /** Affichage de la bibliothèque : true = grille 2 colonnes (affiches), false = liste. */
    fun gridView(ctx: Context): Boolean = prefs(ctx).getBoolean("grid", false)
    fun setGridView(ctx: Context, g: Boolean) = prefs(ctx).edit().putBoolean("grid", g).apply()

    // ---------- Réglages : Claude et NAS ----------

    fun str(ctx: Context, key: String, def: String = ""): String = prefs(ctx).getString(key, def) ?: def
    fun setStr(ctx: Context, key: String, value: String) = prefs(ctx).edit().putString(key, value.trim()).apply()

    const val CLAUDE_KEY = "claude_key"
    const val CLAUDE_MODEL = "claude_model"
    const val NAS_URL = "nas_url"
    const val NAS_USER = "nas_user"
    const val NAS_PASS = "nas_pass"
    const val NAS_ROOTS = "nas_roots"
    const val DEFAULT_MODEL = "claude-sonnet-5-5"
    const val VOICE_ENGINE = "voice_engine"     // "android" (défaut) ou "chirp"
    const val CHIRP_KEY = "chirp_key"           // clé API Google Cloud (Text-to-Speech)
    const val CHIRP_VOICE = "chirp_voice"       // ex. "Charon"
    const val GOOGLE_TTS_MODE = "google_tts_mode" // retenu automatiquement : "" (Chirp) ou "gemini"
}

/**
 * Minuteur de sommeil, partagé entre l'écran et le service de lecture (même processus).
 * - armedMinutes : durée choisie, mémorisée ; le décompte repart à chaque lecture.
 * - endAt : fin du décompte en cours (0 = pas de décompte).
 * - stoppedAt : moment où le minuteur a mis en pause (secouer dans les 30 s = reprise).
 */
object SleepTimer {
    const val FADE_MS = 60_000L          // le son baisse pendant la dernière minute
    const val SHAKE_RESUME_MS = 30_000L  // fenêtre pour reprendre en secouant

    @Volatile var armedMinutes = 0
    @Volatile var endAt = 0L
    @Volatile var endOfTrack = false
    @Volatile var stoppedAt = 0L
    private var initDone = false

    fun init(ctx: Context) {
        if (initDone) return
        initDone = true
        val saved = Store.sleepMinutes(ctx)
        if (saved == -1) endOfTrack = true            // « fin du fichier » mémorisé
        else armedMinutes = saved.coerceAtLeast(0)
    }

    fun arm(ctx: Context, minutes: Int, playingNow: Boolean) {
        armedMinutes = minutes
        endOfTrack = false
        Store.setSleepMinutes(ctx, minutes)
        if (playingNow) restart() else endAt = 0
    }

    fun armEndOfTrack(ctx: Context) {
        armedMinutes = 0
        Store.setSleepMinutes(ctx, -1)                // mémorisé comme nouveau choix par défaut
        endAt = 0
        endOfTrack = true
    }

    fun disarm(ctx: Context) {
        armedMinutes = 0
        Store.setSleepMinutes(ctx, 0)
        endAt = 0
        endOfTrack = false
    }

    fun restart() {
        if (armedMinutes > 0) endAt = SystemClock.elapsedRealtime() + armedMinutes * 60_000L
    }

    fun remainingMs(): Long =
        if (endAt > 0) (endAt - SystemClock.elapsedRealtime()).coerceAtLeast(0) else 0
}

/** "m:ss" ou "h:mm:ss" (pour le curseur). */
fun formatTime(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** "12 h 05" ou "35 min". */
fun formatHours(ms: Long): String {
    val totalMin = (ms.coerceAtLeast(0) + 30_000) / 60_000
    val h = totalMin / 60
    val m = totalMin % 60
    return if (h > 0) "%d h %02d".format(h, m) else "$m min"
}

/**
 * Amplification du volume ("sur-volume"), partagée entre l'écran et le service.
 * Le service applique la valeur avec un "LoudnessEnhancer" (effet audio d'Android
 * qui augmente le gain au-delà du volume maximum du téléphone).
 */
object VolumeBoost {
    /** Paliers proposés par le bouton, en décibels. +6 dB ≈ deux fois plus fort perçu. */
    val LEVELS = intArrayOf(0, 6, 12)

    @Volatile var db = 0
    private var initDone = false

    fun init(ctx: Context) {
        if (initDone) return
        initDone = true
        db = Store.boostDb(ctx)
    }

    /** Passe au palier suivant (0 → +6 → +12 → 0) et le mémorise. */
    fun next(ctx: Context): Int {
        val i = LEVELS.indexOf(db)
        db = LEVELS[(i + 1) % LEVELS.size]
        Store.setBoostDb(ctx, db)
        return db
    }
}
