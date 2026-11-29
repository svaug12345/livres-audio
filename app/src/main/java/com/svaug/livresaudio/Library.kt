package com.svaug.livresaudio

import android.content.ContentResolver
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * La bibliothèque : analyse le dossier racine et garde la liste des livres
 * dans un fichier (library.json) pour ne pas tout réanalyser à chaque ouverture.
 */
object Library {

    @Volatile
    var books: List<Book> = emptyList()
        private set
    private var loaded = false

    private val AUDIO_EXT = setOf("mp3", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "wav", "wma")
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp")

    private fun file(ctx: Context) = File(ctx.filesDir, "library.json")

    /** Charge la liste sauvegardée (une seule fois). */
    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = file(ctx)
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            books = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val t = o.getJSONArray("tracks")
                val id = o.getString("id")
                Book(
                    id = id,
                    title = o.getString("title"),
                    autoCover = if (o.isNull("cover")) null else o.getString("cover"),
                    tracks = (0 until t.length()).map { j ->
                        val to = t.getJSONObject(j)
                        Track(to.getString("u"), to.getString("n"), to.optLong("d"))
                    },
                    customCover = Store.customCover(ctx, id),
                    customTitle = Store.customTitle(ctx, id),
                )
            }
        } catch (e: Exception) {
            books = emptyList()
        }
    }

    fun find(ctx: Context, id: String?): Book? {
        if (id == null) return null
        load(ctx)
        return books.firstOrNull { it.id == id }
    }

    @Synchronized
    private fun save(ctx: Context) {
        val arr = JSONArray()
        for (b in books) {
            val t = JSONArray()
            b.tracks.forEach { t.put(JSONObject().put("u", it.uri).put("n", it.name).put("d", it.duration)) }
            arr.put(
                JSONObject().put("id", b.id).put("title", b.title)
                    .put("cover", b.autoCover ?: JSONObject.NULL).put("tracks", t)
            )
        }
        file(ctx).writeText(arr.toString())
    }

    /** Remplace un livre dans la liste (la liste elle-même n'est jamais modifiée sur place). */
    @Synchronized
    private fun replace(ctx: Context, id: String, change: (Book) -> Book) {
        books = books.map { if (it.id == id) change(it) else it }
        save(ctx)
    }

    /** Change la couverture d'un livre (null = revenir à celle du dossier). */
    fun setCover(ctx: Context, id: String, uri: String?) {
        Store.setCustomCover(ctx, id, uri)
        replace(ctx, id) { it.copy(customCover = uri) }
    }

    /** Renomme un livre (null ou vide = revenir au nom du dossier), puis retrie la liste. */
    @Synchronized
    fun setTitle(ctx: Context, id: String, name: String?) {
        Store.setCustomTitle(ctx, id, name)
        val clean = name?.trim()?.takeIf { it.isNotEmpty() }
        books = books.map { if (it.id == id) it.copy(customTitle = clean) else it }
            .sortedWith { a, b -> NaturalOrder.compare(a.displayTitle, b.displayTitle) }
        save(ctx)
    }

    /** Le lecteur connaît la durée d'un fichier : on la note si on ne l'avait pas. */
    fun learnDuration(ctx: Context, id: String, index: Int, duration: Long) {
        val b = find(ctx, id) ?: return
        if (duration <= 0 || index !in b.tracks.indices || b.tracks[index].duration > 0) return
        replace(ctx, id) { bk ->
            bk.copy(tracks = bk.tracks.mapIndexed { i, t -> if (i == index) t.copy(duration = duration) else t })
        }
    }

    // ------------------------------------------------------------------
    // Calcul des durées en arrière-plan (pour afficher le temps restant)
    // ------------------------------------------------------------------

    @Volatile private var computing = false

    /**
     * Lit la durée de chaque fichier qui ne l'a pas encore (MediaMetadataRetriever
     * lit juste l'en-tête du fichier). Livre en cours d'abord. Une seule tâche à la fois.
     * onBookDone est appelé (dans le fil secondaire) après chaque livre complété.
     */
    fun computeDurationsAsync(ctx: Context, onBookDone: () -> Unit) {
        if (computing) return
        computing = true
        val app = ctx.applicationContext
        Thread {
            try {
                load(app)
                val current = Store.currentBookId(app)
                // NAS : seulement le livre en cours (lecture à distance plus lente, NAS parfois injoignable)
                val todo = books.filter { b -> b.tracks.any { it.duration <= 0 } && (!b.isNas || b.id == current) }
                    .sortedBy { if (it.id == current) 0 else 1 }
                for (b in todo) {
                    val durations = b.tracks.map { t -> if (t.duration > 0) t.duration else readDuration(app, t.uri) }
                    replace(app, b.id) { bk ->
                        if (bk.tracks.size != durations.size) bk
                        else bk.copy(tracks = bk.tracks.mapIndexed { i, t -> t.copy(duration = durations[i]) })
                    }
                    onBookDone()
                }
            } finally {
                computing = false
            }
        }.start()
    }

    private fun readDuration(ctx: Context, uri: String): Long {
        val r = MediaMetadataRetriever()
        return try {
            if (uri.startsWith("http")) r.setDataSource(uri, Nas.headers(ctx))
            else r.setDataSource(ctx, Uri.parse(uri))
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        } catch (e: Exception) {
            0
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------
    // Analyse du dossier (à appeler HORS du fil principal : ça peut être long)
    // ------------------------------------------------------------------

    /** Un élément d'un dossier, tel que renvoyé par Android. */
    private data class Doc(val id: String, val name: String, val mime: String) {
        val isDir get() = mime == Document.MIME_TYPE_DIR
        val ext get() = name.substringAfterLast('.', "").lowercase()
    }

    /** Liste le contenu d'un dossier via le "Storage Access Framework" (rapide, sans permission globale). */
    private fun children(cr: ContentResolver, tree: Uri, parentId: String): List<Doc> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val out = mutableListOf<Doc>()
        cr.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += Doc(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "")
            }
        }
        return out
    }

    /**
     * Parcourt un dossier de livre et ses sous-dossiers (ex. "Saison 1", "CD 2")
     * pour récupérer tous les fichiers audio et les images.
     */
    private fun collect(
        cr: ContentResolver, tree: Uri, folderId: String, prefix: String,
        tracks: MutableList<Pair<String, Track>>, images: MutableList<Pair<String, String>>,
    ) {
        for (d in children(cr, tree, folderId)) {
            if (d.name.startsWith(".")) continue          // fichiers cachés
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, d.id).toString()
            when {
                d.isDir -> collect(cr, tree, d.id, "$prefix${d.name}/", tracks, images)
                d.mime.startsWith("audio/") || d.ext in AUDIO_EXT ->
                    tracks += ("$prefix${d.name}" to Track(uri, d.name))
                d.ext in IMAGE_EXT -> images += (d.name to uri)
            }
        }
    }

    /** Choisit la jaquette : cover/folder/front/poster en priorité, sinon la première image. */
    private fun pickImage(images: List<Pair<String, String>>): String? {
        val keys = listOf("cover", "folder", "front", "poster")
        return images.minByOrNull { (name, _) ->
            val i = keys.indexOfFirst { name.lowercase().contains(it) }
            if (i >= 0) i else keys.size
        }?.second
    }

    /** Pas d'image dans le dossier ? On essaie la pochette intégrée au premier MP3. */
    private fun embeddedCover(ctx: Context, bookId: String, track: Track): String? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, Uri.parse(track.uri))
            val bytes = r.embeddedPicture ?: return null
            val dir = File(ctx.filesDir, "covers").apply { mkdirs() }
            val f = File(dir, "${bookId.hashCode()}.jpg")
            f.writeBytes(bytes)
            Uri.fromFile(f).toString()
        } catch (e: Exception) {
            null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    private fun makeBook(
        ctx: Context, id: String, title: String,
        tracks: List<Pair<String, Track>>, images: List<Pair<String, String>>,
    ): Book {
        // Tri "naturel" : 2 avant 10, S04E05 avant S04E10
        val sorted = tracks.sortedWith { a, b -> NaturalOrder.compare(a.first, b.first) }.map { it.second }
        val cover = pickImage(images) ?: embeddedCover(ctx, id, sorted.first())
        return Book(id, title, cover, sorted, Store.customCover(ctx, id))
    }

    /** Résultat d'une analyse : nombre de livres et éventuel problème avec le NAS. */
    data class ScanResult(val count: Int, val nasError: String?)

    /**
     * Analyse complète : dossier du téléphone + dossiers du NAS.
     * Si le NAS ne répond pas (hors de la maison…), on garde ses livres déjà connus.
     */
    fun scan(ctx: Context): ScanResult {
        load(ctx)
        val phone = Store.rootUri(ctx)?.let { scanPhone(ctx, it) } ?: emptyList()
        var nasError: String? = null
        val nas = Nas.config(ctx)?.let { cfg ->
            try {
                Nas.scan(ctx, cfg)
            } catch (e: Exception) {
                nasError = e.message ?: "NAS injoignable"
                books.filter { it.isNas }          // on garde la liste précédente
            }
        } ?: emptyList()

        // On garde les durées déjà connues (fichiers identiques = même adresse)
        val known = books.flatMap { it.tracks }.filter { it.duration > 0 }.associate { it.uri to it.duration }
        val merged = (phone + nas).map { b ->
            b.copy(
                tracks = b.tracks.map { t -> known[t.uri]?.let { t.copy(duration = it) } ?: t },
                customCover = Store.customCover(ctx, b.id),
                customTitle = Store.customTitle(ctx, b.id),
            )
        }
        synchronized(this) {
            books = merged.sortedWith { a, b -> NaturalOrder.compare(a.displayTitle, b.displayTitle) }
            loaded = true
        }
        save(ctx)
        return ScanResult(books.size, nasError)
    }

    /** Analyse du dossier du téléphone : chaque sous-dossier contenant de l'audio = un livre. */
    private fun scanPhone(ctx: Context, tree: Uri): List<Book> {
        val cr = ctx.contentResolver
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val result = mutableListOf<Book>()
        val looseTracks = mutableListOf<Pair<String, Track>>()
        val looseImages = mutableListOf<Pair<String, String>>()

        for (d in children(cr, tree, rootId)) {
            if (d.name.startsWith(".")) continue
            if (d.isDir) {
                val tracks = mutableListOf<Pair<String, Track>>()
                val images = mutableListOf<Pair<String, String>>()
                collect(cr, tree, d.id, "", tracks, images)
                if (tracks.isNotEmpty()) {
                    val id = DocumentsContract.buildDocumentUriUsingTree(tree, d.id).toString()
                    result += makeBook(ctx, id, d.name, tracks, images)
                }
            } else if (d.mime.startsWith("audio/") || d.ext in AUDIO_EXT) {
                // Fichiers posés directement dans le dossier racine : regroupés en un livre
                looseTracks += (d.name to Track(DocumentsContract.buildDocumentUriUsingTree(tree, d.id).toString(), d.name))
            } else if (d.ext in IMAGE_EXT) {
                looseImages += (d.name to DocumentsContract.buildDocumentUriUsingTree(tree, d.id).toString())
            }
        }
        if (looseTracks.isNotEmpty()) {
            val rootName = rootId.substringAfterLast(':').substringAfterLast('/').ifEmpty { "Dossier racine" }
            result += makeBook(ctx, tree.toString(), rootName, looseTracks, looseImages)
        }

        return result
    }
}

/**
 * Tri "naturel" : compare les nombres comme des nombres et non comme du texte.
 * Ex. "Chapitre 2" < "Chapitre 10" (un tri classique mettrait 10 avant 2).
 */
object NaturalOrder : Comparator<String> {
    private val chunk = Regex("\\d+|\\D+")

    override fun compare(a: String, b: String): Int {
        val x = chunk.findAll(a.lowercase()).map { it.value }.toList()
        val y = chunk.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val p = x[i]
            val q = y[i]
            val c = if (p[0].isDigit() && q[0].isDigit()) {
                val pn = p.trimStart('0')
                val qn = q.trimStart('0')
                // Plus de chiffres = plus grand ; à longueur égale, ordre alphabétique = ordre numérique
                if (pn.length != qn.length) pn.length - qn.length else pn.compareTo(qn)
            } else {
                p.compareTo(q)
            }
            if (c != 0) return c
        }
        return x.size - y.size
    }
}
