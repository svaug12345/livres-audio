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

        // Le réseau du téléphone peut couper la connexion en cours de route
        // (« Software caused connection abort » : changement Wi-Fi/4G, écran qui s'éteint…).
        // On réessaie alors jusqu'à 2 fois, après une courte pause, avant d'abandonner.
        var attempt = 0
        while (true) {
            attempt++
            try {
                return send(req)
            } catch (e: IOException) {
                if (e is ApiError || attempt >= 3) {
                    if (e is ApiError) throw e
                    throw IOException("Connexion interrompue (réseau instable ou écran éteint). Réessaie dans un instant.")
                }
                Thread.sleep(1500L * attempt)
            }
        }
    }

    /** Erreur renvoyée par l'IA elle-même (clé invalide, quota…) : inutile de réessayer. */
    private class ApiError(msg: String) : IOException(msg)

    /** Un envoi de la requête et la lecture de la réponse. */
    private fun send(req: Request): String {
        client.newCall(req).execute().use { r ->
            val txt = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(txt).getJSONObject("error").getString("message") }
                    .getOrDefault(txt.take(200))
                throw ApiError("IA (${r.code}) : $msg")
            }
            // La réponse contient une liste de blocs ; on garde le texte
            val json = JSONObject(txt)
            val content = json.getJSONArray("content")
            val text = (0 until content.length()).map { content.getJSONObject(it) }
                .filter { it.optString("type") == "text" }
                .joinToString("") { it.getString("text") }
                .trim()
            // Si l'IA a atteint la limite de longueur, sa réponse est coupée : on le signale
            // au lieu d'afficher une phrase qui s'arrête au milieu d'un mot.
            if (json.optString("stop_reason") != "max_tokens") return text
            // Réponse coupée : plutôt qu'une phrase qui s'arrête au milieu d'un mot,
            // on garde le texte jusqu'à la dernière phrase complète.
            val end = maxOf(text.lastIndexOf(". "), text.lastIndexOf(".\n"), text.lastIndexOf("!"), text.lastIndexOf("?"))
            return (if (end > 0) text.substring(0, end + 1) else text) + "\n\n(La suite a été coupée : touche ↻ Actualiser.)"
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
    // Où j'en suis dans le livre (repère commun à toutes les demandes)
    // ------------------------------------------------------------------

    /**
     * Phrase qui dit à l'IA où on en est, en POURCENTAGE du livre entier.
     * Exemple : « J'en suis à 37 % du livre (4 h 10 écoutées sur ≈ 11 h 15),
     *            dans le fichier « Chapitre 12 » (12 sur 40), à 18:32 de ce fichier. »
     *
     * Pourquoi le % : si un livre n'a que 2 ou 3 gros fichiers, « fichier 1 sur 3 »
     * ne dit presque rien à l'IA ; « 37 % du livre » lui permet de savoir où s'arrêter.
     * Le calcul réutilise Book.fraction() : au temps si les durées sont connues,
     * sinon (durées pas encore lues) au nombre de fichiers.
     */
    /** Avancement en % du livre entier (0..100, arrondi vers le bas), pour l'IA et pour l'affichage. */
    fun percent(book: Book, index: Int, positionMs: Long): Int =
        (book.fraction(Progress(index = index, position = positionMs)) * 100).toInt()

    private fun whereAmI(book: Book, index: Int, positionMs: Long): String {
        val p = Progress(index = index, position = positionMs)
        val pct = percent(book, index, positionMs)
        val current = book.tracks.getOrNull(index)?.name ?: "début"
        // Les heures ne sont ajoutées que si on connaît (au moins approximativement) la durée totale
        val hours = if (book.totalMs > 0)
            " (${formatHours(book.elapsedMs(p))} écoutées sur ${book.hours(book.totalMs)})" else ""
        return "J'en suis à $pct % du livre$hours, dans le fichier « $current » " +
            "(${index + 1} sur ${book.tracks.size}), à ${formatTime(positionMs)} de ce fichier."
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
        val where = whereAmI(book, index, positionMs)        // repère en % du livre
        val request = if (whole) {
            // Ce qui compte, c'est le passage juste avant l'arrêt (souvent écouté à moitié
            // endormi). Le début, lui, est condensé : plus on avance dans le livre, plus
            // il est résumé "de loin". Les budgets en mots gardent la réponse courte,
            // donc jamais coupée.
            val pct = percent(book, index, positionMs)
            val earlyWords = when {
                pct < 10 -> 0       // tout début : pas de partie "avant", seulement le récent
                pct < 30 -> 80
                pct < 60 -> 100
                else -> 120         // même avec beaucoup d'histoire, le début reste bref
            }
            val early = if (earlyWords == 0) "" else """
            1) Une ligne « L'histoire jusque-là : » puis UN seul paragraphe de $earlyWords mots maximum,
               qui condense tout le début : seulement l'essentiel (personnages principaux, situation, grands tournants).
            """
            """
            Fais-moi un résumé pour reprendre l'écoute. Le but : que je maîtrise les points clés pour suivre la suite.
            Le plus important est ce qui s'est passé JUSTE AVANT l'endroit où je me suis arrêté
            (je me suis peut-être endormi pendant ce passage).
            ${early.trimIndent()}
            ${if (earlyWords == 0) "1)" else "2)"} Une ligne « Juste avant ton arrêt : » puis 2 paragraphes courts (150 à 200 mots en tout)
               qui racontent en détail les dernières scènes avant cet endroit, dans l'ordre, jusqu'au moment exact où j'en suis.
            ${if (earlyWords == 0) "2)" else "3)"} Une ligne « À retenir : » suivie de 3 ou 4 points clés, un par ligne, chacun commençant par « • ».
            Sépare chaque partie et chaque paragraphe par une ligne vide.
            Au total, pas plus de ${earlyWords + 260} mots : sois concis.
            """
        } else {
            val justStarted = positionMs < 3 * 60_000 && index > 0
            val chapter = if (justStarted) book.tracks[index - 1].name else current
            """
            Résume uniquement le dernier chapitre / épisode que j'ai écouté : « $chapter »
            ${if (justStarted) "(je l'ai fini)." else "(je suis en train de l'écouter, arrête-toi à l'endroit où j'en suis)."}
            Le but : que je maîtrise les points clés de ce passage pour bien suivre la suite.
            2 ou 3 paragraphes courts séparés par une ligne vide (200 mots maximum en tout),
            en insistant sur la fin du passage, puis une ligne « À retenir : »
            suivie de 2 ou 3 points clés, un par ligne, chacun commençant par « • ».
            """
        }
        val prompt = """
            J'écoute « ${book.displayTitle} » (${cat.label.lowercase()}, en audio).
            $where
            ${request.trimIndent()}
            NE DÉVOILE RIEN de ce qui se passe après cet endroit.
            Commence directement par le résumé : pas de phrase d'introduction ni d'avertissement
            sur la précision de l'endroit où j'en suis (l'appli affiche déjà le % au-dessus).
            Si tu ne connais pas assez bien cette œuvre, dis-le simplement au lieu d'inventer.
            Réponds en français, en texte simple sans markdown (ni étoiles ni #).
        """.trimIndent()
        return ask(ctx, prompt, 8000)     // très large marge : la consigne en mots garde la réponse courte
    }

    /**
     * Question libre sur le livre ("Qui est ce personnage ?", "Pourquoi a-t-il fait ça ?"…).
     * L'IA sait où on en est et ne dévoile pas la suite, sauf si la question le demande clairement.
     */
    fun question(ctx: Context, book: Book, cat: Category, index: Int, positionMs: Long, q: String): String {
        val prompt = """
            J'écoute « ${book.displayTitle} » (${cat.label.lowercase()}, en audio).
            ${whereAmI(book, index, positionMs)}
            Ma question : $q
            Réponds en t'appuyant sur ce que tu sais de cette œuvre, sans rien dévoiler de ce qui se passe
            après l'endroit où j'en suis (sauf si ma question le demande explicitement).
            Si tu ne sais pas, dis-le simplement au lieu d'inventer.
            Réponds en français, en texte simple sans markdown (ni étoiles ni #), assez court.
        """.trimIndent()
        return ask(ctx, prompt, 1200)
    }

    /**
     * Personnages rencontrés jusqu'à l'endroit où on en est (en % du livre), sans rien dévoiler de la suite.
     *
     * On envoie aussi la liste DÉJÀ connue : l'IA renvoie alors la liste COMPLÈTE remise au propre
     * (doublons fusionnés, descriptions complétées, nouveaux personnages ajoutés).
     * Sans ça, un même personnage revenait sous deux noms différents
     * (« Big Brother » / « Big Brother (Grand Frère) ») et n'était pas reconnu comme doublon.
     */
    fun characters(ctx: Context, book: Book, cat: Category, trackIndex: Int, positionMs: Long,
                   known: List<Character> = emptyList()): List<Character> {
        // Liste actuelle transmise en JSON (vide si c'est la première fois)
        val knownJson = JSONArray().apply {
            known.forEach { put(JSONObject().put("nom", it.name).put("description", it.description)) }
        }
        val update = if (known.isEmpty()) "" else """
            Voici ma liste actuelle (une partie a pu être ajoutée à la main) :
            $knownJson
            Renvoie la liste COMPLÈTE mise à jour :
            - garde chaque personnage de ma liste (complète sa description si besoin) ;
            - FUSIONNE les doublons : un même personnage sous deux noms ou deux descriptions
              (ex. « Big Brother » et « Big Brother (Grand Frère) », ou « la jeune femme brune »
              et « la fille aux cheveux noirs ») ne doit apparaître qu'UNE seule fois ;
            - si on apprend plus tard le vrai nom d'un personnage, utilise ce nom ;
            - ajoute les nouveaux personnages rencontrés depuis.
        """.trimIndent()
        val prompt = """
            J'écoute « ${book.displayTitle} » (${cat.label.lowercase()}, en audio).
            ${whereAmI(book, trackIndex, positionMs)}
            Liste les personnages importants que j'ai pu rencontrer jusqu'ici, avec 1 à 2 phrases chacun
            pour me rappeler qui ils sont. Chaque personnage n'apparaît qu'une seule fois.
            NE DÉVOILE RIEN de ce qui se passe après ce point.
            $update
            Réponds UNIQUEMENT avec du JSON, sans texte autour :
            [{"nom": "…", "description": "…"}]
        """.trimIndent()
        // Plus la liste grandit, plus la réponse est longue : avec 3000 « tokens », la réponse
        // était coupée avant le « ] » final, d'où l'erreur « End of input at character 0 ».
        // On laisse donc beaucoup plus de place, et on sait récupérer une réponse coupée.
        val text = ask(ctx, prompt, 8000)
        val arr = parseJsonArray(text)
            ?: throw java.io.IOException("L'IA n'a pas renvoyé de liste de personnages. Réessaie dans un instant.")
        val found = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .map { Character(it.optString("nom").trim(), it.optString("description").trim()) }
            .filter { it.name.isNotBlank() }
        return dedupe(found)
    }

    /**
     * Extrait le tableau JSON « [ {…}, {…} ] » de la réponse de l'IA, même :
     *  - s'il y a du texte ou des ```json autour ;
     *  - si la réponse a été coupée en plein milieu : on garde alors tous les personnages
     *    complets (jusqu'au dernier « } ») et on referme le tableau nous-mêmes.
     * Renvoie null si on ne trouve rien d'exploitable.
     */
    private fun parseJsonArray(text: String): JSONArray? {
        val start = text.indexOf('[')
        if (start < 0) return null
        val end = text.lastIndexOf(']')
        // 1) Cas normal : le tableau est complet
        if (end > start) runCatching { return JSONArray(text.substring(start, end + 1)) }
        // 2) Réponse coupée : on coupe après le dernier objet complet et on ajoute « ] »
        val lastObj = text.lastIndexOf('}')
        if (lastObj > start) runCatching { return JSONArray(text.substring(start, lastObj + 1) + "]") }
        return null
    }

    /**
     * Filet de sécurité côté appli : supprime les doublons évidents même si l'IA en laisse passer.
     * Deux noms sont « identiques » une fois en minuscules, sans accents et sans ce qui est entre
     * parenthèses : « Big Brother (Grand Frère) » == « big brother ».
     * On garde la description la plus longue (souvent la plus complète).
     */
    fun dedupe(list: List<Character>): List<Character> {
        fun key(n: String) = java.text.Normalizer.normalize(n, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")          // enlève les accents
            .replace(Regex("\\(.*?\\)"), "")          // enlève « (Grand Frère) »
            .lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
        val out = LinkedHashMap<String, Character>()  // garde l'ordre d'apparition
        for (c in list) {
            val k = key(c.name).ifEmpty { c.name.lowercase() }
            val prev = out[k]
            out[k] = when {
                prev == null -> c
                c.description.length > prev.description.length -> prev.copy(description = c.description)
                else -> prev
            }
        }
        return out.values.toList()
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
