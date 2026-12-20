package com.svaug.livresaudio

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Le livre numérique (EPUB) associé à un livre audio.
 *
 * Idée : 3 % de l'audio ≈ 3 % du texte (la narration avance à vitesse à peu près constante).
 * Avec le texte, l'IA ne résume plus « de mémoire » : elle lit les pages que tu viens d'entendre.
 *
 * Ce fichier s'occupe de :
 *  1. trouver l'EPUB (posé dans le dossier du livre, sur le téléphone ou le NAS) ou l'importer à la main ;
 *  2. en extraire le texte brut UNE SEULE FOIS (gardé dans files/ebooks/) ;
 *  3. faire la correspondance position audio ↔ position dans le texte, corrigée par les « recalages ».
 *
 * Un EPUB, c'est une archive ZIP de pages web (XHTML) :
 *  - META-INF/container.xml dit où est le fichier « .opf » ;
 *  - le .opf liste les pages (manifest) et leur ordre de lecture (spine).
 */
object Ebook {

    /** Le texte du livre : tout le contenu à la suite, et où commence chaque chapitre (en caractères). */
    data class Text(val content: String, val chapters: List<Chapter>, val title: String, val source: String) {
        val length get() = content.length
        /** Nombre de mots approximatif (pour l'affichage). */
        val words get() = content.length / 6
    }

    data class Chapter(val title: String, val start: Int)

    /** Taille d'une « partie » résumée une fois pour toutes (≈ 8 000 mots). */
    const val PART_CHARS = 50_000

    // ------------------------------------------------------------------
    // Stockage : files/ebooks/<empreinte du livre>.txt et .json
    // ------------------------------------------------------------------

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ebooks", Context.MODE_PRIVATE)

    private fun dir(ctx: Context) = File(ctx.filesDir, "ebooks").apply { mkdirs() }

    /** Empreinte courte de l'identifiant du livre (un id contient des « / » et « : », interdits dans un nom de fichier). */
    private fun key(bookId: String): String =
        MessageDigest.getInstance("SHA-1").digest(bookId.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(20)

    private fun textFile(ctx: Context, bookId: String) = File(dir(ctx), "${key(bookId)}.txt")
    private fun metaFile(ctx: Context, bookId: String) = File(dir(ctx), "${key(bookId)}.json")

    // Le dernier texte lu reste en mémoire : on ne relit pas 1 Mo de fichier à chaque calcul
    private var cacheId: String? = null
    private var cache: Text? = null

    fun has(ctx: Context, book: Book): Boolean = textFile(ctx, book.id).exists()

    @Synchronized
    fun load(ctx: Context, book: Book): Text? {
        if (cacheId == book.id) return cache
        val tf = textFile(ctx, book.id)
        val mf = metaFile(ctx, book.id)
        if (!tf.exists()) return null
        val t = runCatching {
            val meta = if (mf.exists()) JSONObject(mf.readText()) else JSONObject()
            val arr = meta.optJSONArray("chapters") ?: JSONArray()
            Text(
                content = tf.readText(),
                chapters = (0 until arr.length()).map { arr.getJSONObject(it) }
                    .map { Chapter(it.optString("t"), it.optInt("s")) },
                title = meta.optString("title"),
                source = meta.optString("source"),
            )
        }.getOrNull()
        cacheId = book.id
        cache = t
        return t
    }

    /** Retire l'EPUB associé (et tout ce qui en dépend : recalages, résumés des parties). */
    @Synchronized
    fun remove(ctx: Context, book: Book) {
        textFile(ctx, book.id).delete()
        metaFile(ctx, book.id).delete()
        prefs(ctx).edit().remove("a:${book.id}").remove("ps:${book.id}").remove("chk:${book.id}").apply()
        if (cacheId == book.id) { cacheId = null; cache = null }
    }

    @Synchronized
    private fun save(ctx: Context, book: Book, t: Text) {
        textFile(ctx, book.id).writeText(t.content)
        val chapters = JSONArray()
        t.chapters.forEach { chapters.put(JSONObject().put("t", it.title).put("s", it.start)) }
        metaFile(ctx, book.id).writeText(
            JSONObject().put("title", t.title).put("source", t.source).put("chapters", chapters).toString()
        )
        // Nouveau texte : les anciens recalages et résumés de parties ne valent plus rien
        prefs(ctx).edit().remove("a:${book.id}").remove("ps:${book.id}").apply()
        cacheId = book.id
        cache = t
    }

    // ------------------------------------------------------------------
    // Trouver et importer l'EPUB (HORS du fil principal : fichiers et réseau)
    // ------------------------------------------------------------------

    /** Importe un EPUB depuis un flux (fichier choisi à la main, ou trouvé dans le dossier). */
    fun import(ctx: Context, book: Book, input: InputStream, source: String): Text {
        val t = input.use { parse(it, source) }
        if (t.content.length < 2_000) throw IOException("Ce fichier ne contient presque pas de texte (EPUB protégé par DRM ?).")
        save(ctx, book, t)
        return t
    }

    /**
     * Cherche un .epub dans le dossier du livre et l'importe s'il y en a un.
     * force = false : on ne regarde qu'une fois par jour (lister un dossier du NAS prend du temps).
     * Renvoie le texte (déjà présent ou nouvellement importé), ou null si rien trouvé.
     */
    fun autoImport(ctx: Context, book: Book, force: Boolean = false): Text? {
        load(ctx, book)?.let { return it }
        if (book.id.startsWith(Library.SPLIT)) return null          // un spectacle découpé n'a pas de dossier à lui
        val last = prefs(ctx).getLong("chk:${book.id}", 0)
        if (!force && System.currentTimeMillis() - last < 24 * 3600_000L) return null
        prefs(ctx).edit().putLong("chk:${book.id}", System.currentTimeMillis()).apply()
        return runCatching {
            if (book.isNas) {
                val cfg = Nas.config(ctx) ?: return null
                val path = book.id.removePrefix("nas:")
                val epub = Nas.list(ctx, cfg, path).firstOrNull { !it.isDir && it.ext == "epub" } ?: return null
                val req = okhttp3.Request.Builder().url(Nas.urlFor(cfg, epub.path))
                    .apply { Nas.headers(ctx).forEach { (k, v) -> header(k, v) } }.build()
                Nas.client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("NAS : ${r.code}")
                    import(ctx, book, r.body!!.byteStream(), "NAS › ${epub.name}")
                }
            } else {
                val tree = Store.rootUri(ctx) ?: return null
                val cr = ctx.contentResolver
                // Le livre est soit un sous-dossier (son adresse contient son « documentId »),
                // soit le dossier racine lui-même (fichiers posés en vrac)
                val folderId = if (book.id == tree.toString()) DocumentsContract.getTreeDocumentId(tree)
                else DocumentsContract.getDocumentId(Uri.parse(book.id))
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId)
                val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                var found: Pair<String, String>? = null
                cr.query(children, cols, null, null, null)?.use { c ->
                    while (c.moveToNext() && found == null) {
                        val name = c.getString(1) ?: ""
                        if (name.lowercase().endsWith(".epub")) found = c.getString(0) to name
                    }
                }
                val (docId, name) = found ?: return null
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
                import(ctx, book, cr.openInputStream(uri) ?: return null, "Téléphone › $name")
            }
        }.getOrNull()
    }

    // ------------------------------------------------------------------
    // Lecture de l'EPUB
    // ------------------------------------------------------------------

    /** Extensions qu'on garde en mémoire en ouvrant l'archive (on ignore images et polices). */
    private val TEXT_EXT = setOf("xhtml", "html", "htm", "xml", "opf", "ncx")

    private fun parse(input: InputStream, source: String): Text {
        // 1) On lit toutes les entrées « texte » de l'archive dans une table nom → contenu
        val files = HashMap<String, String>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val ext = e.name.substringAfterLast('.', "").lowercase()
                if (!e.isDirectory && ext in TEXT_EXT) files[e.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        if (files.isEmpty()) throw IOException("Ce fichier n'est pas un EPUB lisible.")

        // 2) Où est le .opf ? (indiqué dans META-INF/container.xml)
        val opfPath = files["META-INF/container.xml"]
            ?.let { Regex("full-path\\s*=\\s*\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            ?: files.keys.firstOrNull { it.endsWith(".opf") }
        val opf = opfPath?.let { files[it] }

        // 3) Ordre de lecture : le « spine » du .opf, sinon les pages par ordre alphabétique
        val pages: List<String> = if (opf != null) {
            val base = (opfPath ?: "").substringBeforeLast('/', "")
            val manifest = HashMap<String, String>()          // id → chemin dans l'archive
            Regex("(?is)<item\\b[^>]*>").findAll(opf).forEach { m ->
                val id = attr(m.value, "id")
                val href = attr(m.value, "href")
                if (id != null && href != null) manifest[id] = resolve(base, href)
            }
            Regex("(?is)<itemref\\b[^>]*>").findAll(opf).mapNotNull { m -> attr(m.value, "idref")?.let { manifest[it] } }.toList()
        } else emptyList()
        val order = pages.filter { it in files }.ifEmpty {
            files.keys.filter { it.endsWith("html") || it.endsWith("htm") }.sortedWith(NaturalOrder)
        }
        val title = opf?.let { Regex("(?is)<dc:title[^>]*>(.*?)</dc:title>").find(it)?.groupValues?.get(1) }
            ?.let { decodeEntities(it).trim() } ?: ""

        // 4) Chaque page → texte brut, mis bout à bout. Un titre <h1>/<h2>/<h3> = début de chapitre.
        val sb = StringBuilder()
        val chapters = mutableListOf<Chapter>()
        for (name in order) {
            val html = files[name] ?: continue
            val text = htmlToText(html)
            if (text.length < 40) continue                 // couverture, page blanche…
            val heading = Regex("(?is)<h[1-3][^>]*>(.*?)</h[1-3]>").find(html)?.groupValues?.get(1)
                ?.let { decodeEntities(it.replace(Regex("<[^>]+>"), " ")).replace(Regex("\\s+"), " ").trim() }
            val chTitle = (heading?.takeIf { it.isNotEmpty() } ?: text.lineSequence().first().trim()).take(70)
            if (sb.isNotEmpty()) sb.append("\n\n")
            chapters += Chapter(chTitle, sb.length)
            sb.append(text)
        }
        return Text(sb.toString(), chapters, title, source)
    }

    /** Valeur d'un attribut dans une balise : attr("<item id=\"a\" …>", "id") = "a". */
    private fun attr(tag: String, name: String): String? =
        Regex("(?i)\\s$name\\s*=\\s*[\"']([^\"']*)[\"']").find(tag)?.groupValues?.get(1)

    /** Chemin relatif au dossier du .opf → chemin complet dans l'archive (gère « ../ » et les %20). */
    private fun resolve(base: String, href: String): String {
        val clean = runCatching { URLDecoder.decode(href.substringBefore('#').replace("+", "%2B"), "UTF-8") }
            .getOrDefault(href.substringBefore('#'))
        val parts = ArrayDeque<String>()
        (if (base.isEmpty()) clean else "$base/$clean").split('/').forEach {
            when (it) {
                "", "." -> {}
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(it)
            }
        }
        return parts.joinToString("/")
    }

    /** Page XHTML → texte : paragraphes séparés par une ligne vide, balises retirées, entités décodées. */
    private fun htmlToText(html: String): String {
        val body = Regex("(?is)<body\\b[^>]*>(.*)</body>").find(html)?.groupValues?.get(1) ?: html
        var t = body
            .replace(Regex("(?is)<(script|style)\\b.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|div|h[1-6]|li|blockquote|tr|section)\\s*>"), "\n\n")
            .replace(Regex("(?s)<[^>]+>"), "")
        t = decodeEntities(t)
            .replace(Regex("[ \\t\\u00A0\\u202F]+"), " ")
        return t.lines().joinToString("\n") { it.trim() }
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private val NAMED = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "rsquo" to "’", "lsquo" to "‘", "ldquo" to "“", "rdquo" to "”", "laquo" to "«", "raquo" to "»",
        "hellip" to "…", "mdash" to "—", "ndash" to "–", "shy" to "",
    )

    /** « &eacute; », « &#233; », « &#xE9; » → « é ». */
    private fun decodeEntities(s: String): String =
        Regex("&(#[xX]?[0-9A-Fa-f]+|[A-Za-z][A-Za-z0-9]*);").replace(s) { m ->
            val v = m.groupValues[1]
            when {
                v.startsWith("#x") || v.startsWith("#X") -> v.drop(2).toIntOrNull(16)?.let { String(java.lang.Character.toChars(it)) } ?: m.value
                v.startsWith("#") -> v.drop(1).toIntOrNull()?.let { String(java.lang.Character.toChars(it)) } ?: m.value
                else -> NAMED[v] ?: runCatching {
                    // Les autres entités nommées (é, ç, œ…) : Android sait les décoder
                    android.text.Html.fromHtml(m.value, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
                }.getOrDefault(m.value)
            }
        }

    // ------------------------------------------------------------------
    // Correspondance audio ↔ texte
    // ------------------------------------------------------------------
    //
    // De base : X % de l'audio = X % du texte. Chaque « recalage » ajoute un point fixe
    // (« à 3,1 % de l'audio, j'entendais la phrase qui est à 3,4 % du texte »).
    // Entre deux points, on interpole en ligne droite. Les extrémités (0,0) et (1,1) sont implicites.

    /** Points de recalage [audio, texte] (fractions 0..1), triés. */
    fun anchors(ctx: Context, book: Book): List<Pair<Double, Double>> {
        val arr = runCatching { JSONArray(prefs(ctx).getString("a:${book.id}", "[]")!!) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.getJSONArray(it) }.map { it.getDouble(0) to it.getDouble(1) }.sortedBy { it.first }
    }

    /**
     * Ajoute un recalage. On retire les anciens points trop proches (moins de 0,2 % d'écart)
     * ou incohérents avec le nouveau (qui « croiseraient » : texte plus loin pour un audio plus tôt).
     */
    fun addAnchor(ctx: Context, book: Book, audio: Double, text: Double) {
        val kept = anchors(ctx, book).filter { (a, t) ->
            kotlin.math.abs(a - audio) > 0.002 && !(a < audio && t > text) && !(a > audio && t < text)
        }
        val arr = JSONArray()
        (kept + (audio to text)).sortedBy { it.first }.forEach { arr.put(JSONArray().put(it.first).put(it.second)) }
        prefs(ctx).edit().putString("a:${book.id}", arr.toString()).apply()
    }

    private fun points(ctx: Context, book: Book) = listOf(0.0 to 0.0) + anchors(ctx, book) + (1.0 to 1.0)

    /** Interpolation en ligne droite entre deux points de la liste (x → y). */
    private fun interpolate(pts: List<Pair<Double, Double>>, x: Double): Double {
        for (i in 1 until pts.size) {
            val (x0, y0) = pts[i - 1]
            val (x1, y1) = pts[i]
            if (x <= x1) return if (x1 - x0 < 1e-9) y1 else y0 + (y1 - y0) * (x - x0) / (x1 - x0)
        }
        return pts.last().second
    }

    /** Fraction 0..1 de l'audio écoutée à cette position (fichier + position dans le fichier). */
    fun audioFraction(book: Book, index: Int, positionMs: Long): Double =
        book.fraction(Progress(index = index, position = positionMs)).toDouble()

    /** Position dans le texte (en caractères) qui correspond à cette fraction de l'audio. */
    fun charAt(ctx: Context, book: Book, text: Text, audio: Double): Int =
        (interpolate(points(ctx, book), audio.coerceIn(0.0, 1.0)) * text.length).toInt().coerceIn(0, text.length)

    fun charAt(ctx: Context, book: Book, text: Text, index: Int, positionMs: Long): Int =
        charAt(ctx, book, text, audioFraction(book, index, positionMs))

    /** L'inverse : position dans le texte → fraction de l'audio. */
    fun audioAt(ctx: Context, book: Book, text: Text, char: Int): Double {
        val inv = points(ctx, book).map { it.second to it.first }
        return interpolate(inv, char.toDouble() / text.length.coerceAtLeast(1))
    }

    /**
     * Fraction de l'audio → (numéro du fichier, position dans ce fichier en ms).
     * Utilise les durées des fichiers (estimées si certaines manquent).
     */
    fun positionAt(book: Book, audio: Double): Pair<Int, Long> {
        val n = book.tracks.size
        if (n == 0) return 0 to 0L
        val total = book.totalMs
        if (total <= 0) return (audio * n).toInt().coerceIn(0, n - 1) to 0L    // durées inconnues : au fichier près
        val target = (audio.coerceIn(0.0, 1.0) * total).toLong()
        var i = n - 1
        while (i > 0 && book.elapsedMs(Progress(index = i)) > target) i--
        val start = book.elapsedMs(Progress(index = i))
        val d = book.tracks[i].duration
        val pos = (target - start).coerceAtLeast(0).let { if (d > 0) it.coerceAtMost(d - 1000).coerceAtLeast(0) else it }
        return i to pos
    }

    /** Recule jusqu'au début du paragraphe (ou de la phrase) pour ne pas couper un extrait au milieu d'un mot. */
    fun paragraphStart(s: String, from: Int): Int {
        if (from <= 0) return 0
        val p = s.lastIndexOf("\n\n", from)
        if (p >= 0 && from - p < 1500) return p + 2
        val dot = s.lastIndexOf(". ", from)
        return if (dot >= 0 && from - dot < 400) dot + 2 else from
    }

    // ------------------------------------------------------------------
    // Résumés des « parties » (≈ 8 000 mots), faits une fois puis gardés
    // ------------------------------------------------------------------

    fun partSummaries(ctx: Context, book: Book): MutableList<String> {
        val arr = runCatching { JSONArray(prefs(ctx).getString("ps:${book.id}", "[]")!!) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.optString(it) }.toMutableList()
    }

    fun savePartSummaries(ctx: Context, book: Book, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs(ctx).edit().putString("ps:${book.id}", arr.toString()).apply()
    }
}
