package com.svaug.livresaudio

import android.app.Activity
import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Appel à l'API Claude (Anthropic) avec ta clé personnelle, saisie dans Réglages.
 * Une seule fonction : on envoie une question, on reçoit le texte de la réponse.
 */
object Claude {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)      // une réponse longue peut prendre du temps
        .build()

    /** À appeler HORS du fil principal (appel réseau bloquant). */
    fun ask(ctx: Context, prompt: String, maxTokens: Int = 2000): String {
        val key = Store.str(ctx, Store.CLAUDE_KEY)
        if (key.isBlank()) throw IOException("Ajoute ta clé API dans ⋮ → Réglages (section IA).")
        val model = Store.str(ctx, Store.CLAUDE_MODEL).ifBlank { Store.DEFAULT_MODEL }

        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", maxTokens)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))

        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", key)
            .header("anthropic-version", "2023-06-01")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(req).execute().use { r ->
            val txt = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(txt).getJSONObject("error").getString("message") }
                    .getOrDefault(txt.take(200))
                throw IOException("IA (${r.code}) : $msg")
            }
            // La réponse contient une liste de blocs ; on garde le texte
            val content = JSONObject(txt).getJSONArray("content")
            return (0 until content.length()).map { content.getJSONObject(it) }
                .filter { it.optString("type") == "text" }
                .joinToString("") { it.getString("text") }
                .trim()
        }
    }

    /** Lance une tâche en arrière-plan puis revient sur l'écran avec le résultat (ou l'erreur). */
    fun <T> async(activity: Activity, work: () -> T, done: (Result<T>) -> Unit) {
        Thread {
            val r = runCatching(work)
            activity.runOnUiThread { if (!activity.isFinishing) done(r) }
        }.start()
    }

    // ------------------------------------------------------------------
    // Les deux usages de l'appli
    // ------------------------------------------------------------------

    /**
     * Résumé sans spoiler.
     * - whole = true : tout ce qui a été écouté depuis le début jusqu'à l'endroit actuel ;
     * - whole = false : seulement le dernier chapitre / épisode écouté.
     * Si on vient juste de commencer un fichier (moins de 3 min), le "dernier chapitre" est le précédent.
     */
    fun summary(ctx: Context, book: Book, cat: Category, index: Int, positionMs: Long, whole: Boolean): String {
        val current = book.tracks.getOrNull(index)?.name ?: "début"
        val where = "J'en suis au fichier « $current » (${index + 1} sur ${book.tracks.size}), " +
            "à ${formatTime(positionMs)} de ce fichier."
        val request = if (whole) {
            """
            Fais-moi un résumé de tout ce qui s'est passé depuis le début jusqu'à cet endroit,
            pour me remettre l'histoire en tête (10 à 15 phrases, dans l'ordre chronologique).
            """
        } else {
            val justStarted = positionMs < 3 * 60_000 && index > 0
            val chapter = if (justStarted) book.tracks[index - 1].name else current
            """
            Résume uniquement le dernier chapitre / épisode que j'ai écouté : « $chapter »
            ${if (justStarted) "(je l'ai fini)." else "(je suis en train de l'écouter, arrête-toi à l'endroit où j'en suis)."}
            5 à 8 phrases.
            """
        }
        val prompt = """
            J'écoute « ${book.displayTitle} » (${cat.label.lowercase()}, en audio).
            $where
            ${request.trimIndent()}
            NE DÉVOILE RIEN de ce qui se passe après cet endroit.
            Si tu ne connais pas assez bien cette œuvre, dis-le simplement au lieu d'inventer.
            Réponds en français, en texte simple sans markdown (ni étoiles ni #).
        """.trimIndent()
        return ask(ctx, prompt, 1500)
    }

    /**
     * Question libre sur le livre ("Qui est ce personnage ?", "Pourquoi a-t-il fait ça ?"…).
     * L'IA sait où on en est et ne dévoile pas la suite, sauf si la question le demande clairement.
     */
    fun question(ctx: Context, book: Book, cat: Category, index: Int, positionMs: Long, q: String): String {
        val current = book.tracks.getOrNull(index)?.name ?: "début"
        val prompt = """
            J'écoute « ${book.displayTitle} » (${cat.label.lowercase()}, en audio).
            J'en suis au fichier « $current » (${index + 1} sur ${book.tracks.size}), à ${formatTime(positionMs)}.
            Ma question : $q
            Réponds en t'appuyant sur ce que tu sais de cette œuvre, sans rien dévoiler de ce qui se passe
            après l'endroit où j'en suis (sauf si ma question le demande explicitement).
            Si tu ne sais pas, dis-le simplement au lieu d'inventer.
            Réponds en français, en texte simple sans markdown (ni étoiles ni #), assez court.
        """.trimIndent()
        return ask(ctx, prompt, 1200)
    }

    /** Personnages rencontrés jusqu'au fichier en cours, sans rien dévoiler de la suite. */
    fun characters(ctx: Context, book: Book, cat: Category, trackIndex: Int): List<Character> {
        val track = book.tracks.getOrNull(trackIndex)?.name ?: "début"
        val prompt = """
            J'écoute « ${book.displayTitle} » (${cat.label.lowercase()}, en audio).
            J'en suis au fichier « $track » (${trackIndex + 1} sur ${book.tracks.size}).
            Liste les personnages importants que j'ai pu rencontrer jusqu'ici, avec 1 à 2 phrases chacun
            pour me rappeler qui ils sont. NE DÉVOILE RIEN de ce qui se passe après ce point.
            Réponds UNIQUEMENT avec du JSON, sans texte autour :
            [{"nom": "…", "description": "…"}]
        """.trimIndent()
        val text = ask(ctx, prompt)
        // On isole le tableau JSON, au cas où Claude ajoute quelques mots autour
        val json = text.substring(text.indexOf('[').coerceAtLeast(0), text.lastIndexOf(']') + 1)
        val arr = JSONArray(json)
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { Character(it.optString("nom"), it.optString("description")) }
            .filter { it.name.isNotBlank() }
    }

    /**
     * Pitch façon quatrième de couverture / bande-annonce : donner envie d'écouter, SANS spoiler.
     * On donne quelques noms de fichiers pour aider l'IA à reconnaître l'œuvre (saison, tome…).
     */
    fun pitch(ctx: Context, book: Book, cat: Category): String {
        val files = book.tracks.take(5).joinToString(", ") { it.name }
        val length = if (book.totalMs > 0) "durée totale : ${formatHours(book.totalMs)}" else ""
        val prompt = """
            J'hésite à écouter « ${book.displayTitle} » (${cat.label.lowercase()}, en audio seul sur mon téléphone).
            ${book.tracks.size} fichier(s) ; premiers fichiers : $files. $length
            Fais-moi un pitch qui donne vraiment envie, comme une bande-annonce ou une quatrième de couverture :
            - une accroche percutante en une phrase ;
            - le point de départ de l'histoire (uniquement le tout début, AUCUN spoiler) ;
            - l'ambiance, le genre, ce qui rend l'œuvre unique ;
            - pourquoi ça passe bien en audio, et pour quel moment (trajet, avant de dormir…).
            6 à 8 phrases en tout, ton enthousiaste mais honnête.
            Si tu ne connais pas cette œuvre, dis-le en une phrase et propose seulement ce que le titre laisse deviner,
            sans inventer d'histoire.
            Réponds en français, en texte simple sans markdown (ni étoiles ni #).
        """.trimIndent()
        return ask(ctx, prompt, 900)
    }

    /** "Que écouter ensuite ?" à partir de toute la bibliothèque et de ce qui a été écouté. */
    fun recommend(ctx: Context, from: Book?): String {
        val hidden = Store.hidden(ctx)
        val books = Library.books.filter { it.id !in hidden }
        fun names(s: Status) = books.filter { Store.status(ctx, it.id) == s }
            .take(60).joinToString("; ") { "${it.displayTitle} (${Store.category(ctx, it).label})" }
            .ifEmpty { "aucun" }
        val prompt = """
            J'écoute des livres audio, des séries et des films (le son seul) sur mon téléphone.
            Terminés : ${names(Status.DONE)}
            En cours : ${names(Status.IN_PROGRESS)}
            Dans ma bibliothèque, pas encore commencés : ${names(Status.NEW)}
            ${if (from != null) "Je pense à ce que je pourrais écouter après « ${from.displayTitle} »." else ""}
            Propose-moi quoi écouter ensuite :
            1) 3 titres pris dans mes « pas encore commencés », avec une phrase pour chacun ;
            2) 3 suggestions hors de ma bibliothèque, qui passent bien en audio seul.
            Réponds en français, en texte simple sans markdown (ni étoiles ni #), court.
        """.trimIndent()
        return ask(ctx, prompt, 1200)
    }
}
