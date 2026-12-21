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
        // Livre numérique (EPUB) associé : l'IA lit les vraies pages au lieu de résumer de mémoire
        Ebook.load(ctx, book)?.let { return summaryFromText(ctx, book, cat, it, index, positionMs, whole) }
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

    // ------------------------------------------------------------------
    // Résumés à partir du texte du livre (EPUB)
    // ------------------------------------------------------------------

    /** Taille de l'extrait « récent » envoyé tel quel (≈ 3 500 mots ≈ 25 min d'écoute). */
    private const val RECENT_CHARS = 22_000

    /**
     * Résumé fait à partir des VRAIES pages du livre.
     * - whole : les parties déjà dépassées sont résumées une fois pour toutes (≈ 8 000 mots chacune,
     *   gardées en mémoire), puis on envoie tel quel le texte depuis la dernière partie résumée
     *   jusqu'à l'endroit où j'en suis. Le coût reste donc modéré même tard dans un long livre.
     * - dernier chapitre : le texte du fichier audio en cours (ou du précédent si on vient de le commencer).
     */
    private fun summaryFromText(ctx: Context, book: Book, cat: Category, t: Ebook.Text,
                                index: Int, positionMs: Long, whole: Boolean): String {
        val s = t.content
        val end = Ebook.charAt(ctx, book, t, index, positionMs)
        if (end < 300) return "Tu es tout au début du livre : il n'y a encore rien à résumer."
        val head = "J'écoute « ${book.displayTitle} » (${cat.label.lowercase()}, en audio). " +
            "Voici le texte du livre que j'ai entendu, jusqu'à l'endroit exact où je me suis arrêté " +
            "(la correspondance audio/texte est une estimation à quelques phrases près)."
        val rules = """
            Appuie-toi UNIQUEMENT sur ces textes, n'invente rien et ne dévoile rien de la suite.
            Commence directement par le résumé, sans phrase d'introduction.
            Réponds en français, en texte simple sans markdown (ni étoiles ni #).
        """.trimIndent()
        val prompt = if (whole) {
            // Parties entièrement avant l'extrait récent : résumées (et gardées) une par une
            val fullParts = ((end - RECENT_CHARS).coerceAtLeast(0)) / Ebook.PART_CHARS
            val parts = partSummaries(ctx, book, t, fullParts)
            val rawStart = Ebook.paragraphStart(s, fullParts * Ebook.PART_CHARS)
            val earlier = if (parts.isEmpty()) "" else
                "RÉSUMÉ DES PARTIES PRÉCÉDENTES :\n" + parts.mapIndexed { i, p -> "Partie ${i + 1} : $p" }.joinToString("\n\n") + "\n\n"
            val early = if (end < 40_000) "" else
                "1) Une ligne « L'histoire jusque-là : » puis UN paragraphe de 120 mots maximum qui condense tout ce qui précède les dernières pages.\n"
            val n = if (early.isEmpty()) 1 else 2
            """
$head

${earlier}TEXTE (la fin de ce texte est l'endroit où je me suis arrêté) :
<<<
${s.substring(rawStart, end)}
>>>

Fais-moi un résumé pour reprendre l'écoute. Le plus important : ce qui se passe dans les DERNIÈRES pages
(je me suis peut-être endormi pendant ce passage).
$early$n) Une ligne « Juste avant ton arrêt : » puis 2 paragraphes courts (150 à 200 mots en tout) qui racontent
   les dernières scènes dans l'ordre, jusqu'à la toute dernière phrase du texte.
${n + 1}) Une ligne « À retenir : » suivie de 3 ou 4 points clés, un par ligne, chacun commençant par « • ».
Sépare chaque partie et chaque paragraphe par une ligne vide. Sois concis.
$rules
            """.trim()
        } else {
            // Le « chapitre » = le fichier audio en cours (ou le précédent si on vient de le commencer)
            val justStarted = positionMs < 3 * 60_000 && index > 0
            val from = Ebook.charAt(ctx, book, t, if (justStarted) index - 1 else index, 0L)
            val to = if (justStarted) Ebook.charAt(ctx, book, t, index, 0L) else end
            val start = Ebook.paragraphStart(s, maxOf(from, to - 60_000))     // au plus ≈ 10 000 mots
            """
$head

TEXTE DU DERNIER CHAPITRE ÉCOUTÉ${if (justStarted) " (je l'ai fini)" else " (je suis en train de l'écouter)"} :
<<<
${s.substring(start, to.coerceAtLeast(start))}
>>>

Résume ce passage : 2 ou 3 paragraphes courts séparés par une ligne vide (200 mots maximum en tout),
en insistant sur la fin, puis une ligne « À retenir : » suivie de 2 ou 3 points clés, un par ligne,
chacun commençant par « • ».
$rules
            """.trim()
        }
        return ask(ctx, prompt, 4000)
    }

    /**
     * Résumés des « parties » 1..count du livre. Ceux déjà faits sont réutilisés ;
     * les autres sont demandés à l'IA (une seule fois par partie) puis enregistrés.
     */
    private fun partSummaries(ctx: Context, book: Book, t: Ebook.Text, count: Int): List<String> {
        val list = Ebook.partSummaries(ctx, book)
        while (list.size < count) {
            val i = list.size
            val a = Ebook.paragraphStart(t.content, i * Ebook.PART_CHARS)
            val b = Ebook.paragraphStart(t.content, ((i + 1) * Ebook.PART_CHARS).coerceAtMost(t.length))
            val prev = list.lastOrNull()?.let { "Pour le contexte, résumé de la partie précédente : $it\n\n" } ?: ""
            val prompt = """
Voici la partie ${i + 1} du livre « ${book.displayTitle} ».
$prev<<<
${t.content.substring(a, b.coerceAtLeast(a))}
>>>
Résume cette partie en 120 à 160 mots : événements dans l'ordre, personnages (avec leurs noms), lieux, révélations.
Uniquement ce qui est dans ce texte. Texte simple en français, sans markdown, sans introduction.
            """.trim()
            list += ask(ctx, prompt, 1000)
            Ebook.savePartSummaries(ctx, book, list)      // enregistré au fur et à mesure (rien de perdu si ça coupe)
        }
        return list.take(count)
    }

    /**
     * Question libre sur le livre ("Qui est ce personnage ?", "Pourquoi a-t-il fait ça ?"…).
     * L'IA sait où on en est et ne dévoile pas la suite, sauf si la question le demande clairement.
     */
    fun question(ctx: Context, book: Book, cat: Category, index: Int, positionMs: Long, q: String): String {
        // Avec l'EPUB : on joint les dernières pages entendues et les résumés de parties déjà faits
        val fromText = Ebook.load(ctx, book)?.let { t ->
            val end = Ebook.charAt(ctx, book, t, index, positionMs)
            val start = Ebook.paragraphStart(t.content, (end - 15_000).coerceAtLeast(0))
            val parts = Ebook.partSummaries(ctx, book).take(start / Ebook.PART_CHARS)
            val earlier = if (parts.isEmpty()) "" else
                "Résumé de ce qui précède, partie par partie :\n" + parts.mapIndexed { i, p -> "Partie ${i + 1} : $p" }.joinToString("\n") + "\n"
            "Voici le texte du livre, pour t'appuyer dessus (rien au-delà de l'endroit où j'en suis) :\n" +
                earlier + "Dernières pages entendues :\n<<<\n${t.content.substring(start, end)}\n>>>"
        } ?: ""
        val prompt = """
            J'écoute « ${book.displayTitle} » (${cat.label.lowercase()}, en audio).
            ${whereAmI(book, index, positionMs)}
            $fromText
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

        // Livre numérique (EPUB) associé : l'IA s'appuie sur le VRAI texte au lieu de sa mémoire
        // (sans ça, elle avait fait de Carl un « ancien mineur de charbon » alors qu'il est ex-garde-côte).
        // On importe l'EPUB au passage s'il vient d'être posé dans le dossier (on est hors du fil principal).
        val t = Ebook.autoImport(ctx, book)
        val fromText = if (t == null) "" else {
            val end = Ebook.charAt(ctx, book, t, trackIndex, positionMs)
            // Même découpage que pour les résumés : parties déjà dépassées résumées (et gardées),
            // puis le texte brut depuis la dernière partie résumée jusqu'à l'endroit où j'en suis.
            val fullParts = ((end - RECENT_CHARS).coerceAtLeast(0)) / Ebook.PART_CHARS
            val parts = partSummaries(ctx, book, t, fullParts)
            val rawStart = Ebook.paragraphStart(t.content, fullParts * Ebook.PART_CHARS)
            val earlier = if (parts.isEmpty()) "" else
                "Résumé des parties précédentes :\n" + parts.mapIndexed { i, p -> "Partie ${i + 1} : $p" }.joinToString("\n") + "\n"
            "Voici le texte du livre que j'ai entendu (la fin du texte = l'endroit où j'en suis).\n" + earlier +
                "<<<\n${t.content.substring(rawStart, end.coerceAtLeast(rawStart))}\n>>>\n" +
                "Appuie-toi UNIQUEMENT sur ces textes. Si une description de ma liste contredit le texte, corrige-la " +
                "(sauf si elle dit « ajouté à la main »)."
        }
        val prompt = """
            J'écoute « ${book.displayTitle} » (${cat.label.lowercase()}, en audio).
            ${whereAmI(book, trackIndex, positionMs)}
$fromText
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
