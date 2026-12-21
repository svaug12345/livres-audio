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

    /**
     * Deux listes :
     * - raw   : les dossiers trouvés (enregistrés dans library.json) ;
     * - books : ce qui est affiché. En général la même chose, sauf pour le stand-up :
     *           un dossier de stand-up est découpé en un "livre" par fichier (un spectacle = un fichier).
     */
    @Volatile private var raw: List<Book> = emptyList()

    @Volatile
    var books: List<Book> = emptyList()
        private set
    private var loaded = false

    /** Préfixe des identifiants des spectacles issus d'un dossier découpé. */
    const val SPLIT = "split:"

    private val AUDIO_EXT = setOf("mp3", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "wav", "wma")
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp")

    private fun file(ctx: Context) = File(ctx.filesDir, "library.json")

    /** Charge la liste sauvegardée (une seule fois). */
    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = file(ctx)
        if (f.exists()) try {
            val arr = JSONArray(f.readText())
            raw = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val t = o.getJSONArray("tracks")
                Book(
                    id = o.getString("id"),
                    title = o.getString("title"),
                    autoCover = if (o.isNull("cover")) null else o.getString("cover"),
                    tracks = (0 until t.length()).map { j ->
                        val to = t.getJSONObject(j)
                        Track(to.getString("u"), to.getString("n"), to.optLong("d"))
                    },
                )
            }
        } catch (e: Exception) {
            raw = emptyList()
        }
        rebuild(ctx)
    }

    /**
     * Recalcule la liste affichée à partir des dossiers :
     * découpage du stand-up, noms et couvertures choisis à la main, tri alphabétique.
     * À rappeler après tout changement de rubrique ou de découpage.
     */
    @Synchronized
    fun rebuild(ctx: Context) {
        val selected = Store.nasSelected(ctx)
        val excluded = Store.nasExcluded(ctx)
        // Livres du NAS : seulement ceux qui sont dans un dossier choisi et pas retirés
        // (nettoie aussi les anciennes analyses automatiques)
        val phoneExcl = Store.phoneExcluded(ctx)
        fun keep(b: Book): Boolean {
            if (!b.isNas) return b.id !in phoneExcl          // livre du téléphone retiré à la main
            val p = b.id.removePrefix("nas:")
            return p !in excluded && selected.any { p == it || p.startsWith("$it/") }
        }
        books = raw.filter { keep(it) }.flatMap { b ->
            if (b.tracks.size > 1 && Store.category(ctx, b) == Category.STANDUP && Store.splitStandup(ctx, b.id)) {
                // Un "livre" par fichier : même jaquette que le dossier, titre = nom du fichier sans extension
                b.tracks.map { t ->
                    Book(
                        id = SPLIT + t.uri,
                        title = t.name.substringBeforeLast('.'),
                        autoCover = b.autoCover,
                        tracks = listOf(t),
                        forcedCategory = Category.STANDUP,
                        parentId = b.id,
                    )
                }
            } else listOf(b)
        }.filter { it.id !in phoneExcl }                      // spectacle retiré à la main
            .map { it.copy(customCover = Store.customCover(ctx, it.id), customTitle = Store.customTitle(ctx, it.id)) }
            .sortedWith { a, b -> NaturalOrder.compare(a.displayTitle, b.displayTitle) }
    }

    /** Cherche un livre affiché, ou à défaut un dossier (ex. le dossier d'origine d'un spectacle). */
    fun find(ctx: Context, id: String?): Book? {
        if (id == null) return null
        load(ctx)
        return books.firstOrNull { it.id == id } ?: raw.firstOrNull { it.id == id }
    }

    @Synchronized
    private fun save(ctx: Context) {
        val arr = JSONArray()
        for (b in raw) {
            val t = JSONArray()
            b.tracks.forEach { t.put(JSONObject().put("u", it.uri).put("n", it.name).put("d", it.duration)) }
            arr.put(
                JSONObject().put("id", b.id).put("title", b.title)
                    .put("cover", b.autoCover ?: JSONObject.NULL).put("tracks", t)
            )
        }
        file(ctx).writeText(arr.toString())
    }

    /** Applique la durée connue d'un fichier (repéré par son adresse) dans les dossiers. */
    @Synchronized
    private fun setDurations(ctx: Context, durations: Map<String, Long>) {
        if (durations.isEmpty()) return
        raw = raw.map { b ->
            if (b.tracks.none { it.uri in durations }) b
            else b.copy(tracks = b.tracks.map { t -> durations[t.uri]?.let { t.copy(duration = it) } ?: t })
        }
        save(ctx)
        rebuild(ctx)
    }

    /**
     * Ajoute un dossier du NAS : chacun de ses (sous-)dossiers contenant de l'audio devient un livre,
     * rangé dans « À trier ». Appel réseau : hors du fil principal. Renvoie les livres trouvés.
     */
    fun addNasFolder(ctx: Context, path: String): List<Book> {
        val cfg = Nas.config(ctx) ?: return emptyList()
        // Si on rajoute un dossier, on oublie les retraits faits dedans auparavant
        Store.setNasExcluded(ctx, Store.nasExcluded(ctx).filterNot { it == path || it.startsWith("$path/") }.toSet())
        val found = Nas.scanTree(ctx, cfg, path)
        if (found.isEmpty()) return found
        load(ctx)
        val ids = found.map { it.id }.toSet()
        val before = raw.map { it.id }.toSet()
        synchronized(this) {
            val known = raw.flatMap { it.tracks }.filter { it.duration > 0 }.associate { it.uri to it.duration }
            raw = raw.filter { it.id !in ids } + found.map { b ->
                b.copy(tracks = b.tracks.map { t -> known[t.uri]?.let { t.copy(duration = it) } ?: t })
            }
        }
        Store.setNasSelected(ctx, path, true)
        found.filter { it.id !in before }.forEach { Store.setInbox(ctx, it.id, true) }   // les nouveaux sont « à trier »
        save(ctx)
        rebuild(ctx)
        return found
    }

    /** Retire UN livre du NAS (il ne reviendra pas à l'actualisation) et efface sa copie téléchargée. */
    fun removeNasBook(ctx: Context, id: String) {
        raw.firstOrNull { it.id == id }?.let { Offline.delete(ctx, it) }
        Store.setNasExcluded(ctx, Store.nasExcluded(ctx) + id.removePrefix("nas:"))
        Store.setInbox(ctx, id, false)
        synchronized(this) { raw = raw.filter { it.id != id } }
        save(ctx)
        rebuild(ctx)
    }

    /**
     * Retire un livre du TÉLÉPHONE.
     * - deleteFiles = false : il disparaît de la bibliothèque, ses fichiers restent (et il ne revient pas à l'actualisation) ;
     * - deleteFiles = true  : ses fichiers sont effacés du téléphone (définitif).
     * Pour un spectacle découpé (id "split:…"), il s'agit d'un seul fichier.
     * À appeler HORS du fil principal (effacer un dossier peut prendre un moment).
     * Lève une exception si Android refuse l'effacement (droit d'écriture sur le dossier non accordé).
     */
    fun removePhoneBook(ctx: Context, book: Book, deleteFiles: Boolean) {
        val cr = ctx.contentResolver
        val isSplit = book.id.startsWith(SPLIT)
        if (deleteFiles) {
            val root = Store.rootUri(ctx)?.toString()
            if (isSplit || book.id == root) {
                // Un fichier seul, ou des fichiers posés en vrac à la racine : on efface fichier par fichier
                // (on ne supprime JAMAIS le dossier racine choisi)
                book.tracks.forEach { DocumentsContract.deleteDocument(cr, Uri.parse(it.uri)) }
            } else {
                // Un dossier de livre : Android efface le dossier et tout ce qu'il contient
                DocumentsContract.deleteDocument(cr, Uri.parse(book.id))
            }
        } else {
            Store.addPhoneExcluded(ctx, book.id)
        }
        // On l'enlève aussi de la liste enregistrée (library.json)
        synchronized(this) {
            raw = if (isSplit) {
                val uri = book.id.removePrefix(SPLIT)
                if (deleteFiles) raw.map { b -> if (b.id == book.parentId) b.copy(tracks = b.tracks.filter { it.uri != uri }) else b }
                    .filter { it.tracks.isNotEmpty() }
                else raw
            } else raw.filter { it.id != book.id }
        }
        Store.setHidden(ctx, book.id, false)
        save(ctx)
        rebuild(ctx)
    }

    /** Retire un dossier choisi ET tous les livres qu'il contient. */
    fun removeNasFolder(ctx: Context, path: String) {
        val inside = raw.filter { it.isNas && it.id.removePrefix("nas:").let { p -> p == path || p.startsWith("$path/") } }
        inside.forEach { Offline.delete(ctx, it); Store.setInbox(ctx, it.id, false) }
        Store.setNasSelected(ctx, path, false)
        synchronized(this) { raw = raw - inside.toSet() }
        save(ctx)
        rebuild(ctx)
    }

    /** Change la couverture d'un livre (null = revenir à celle du dossier). */
    fun setCover(ctx: Context, id: String, uri: String?) {
        Store.setCustomCover(ctx, id, uri)
        rebuild(ctx)
    }

    /** Renomme un livre (null ou vide = revenir au nom du dossier). */
    fun setTitle(ctx: Context, id: String, name: String?) {
        Store.setCustomTitle(ctx, id, name)
        rebuild(ctx)
    }

    /** Le lecteur connaît la durée d'un fichier : on la note si on ne l'avait pas. */
    fun learnDuration(ctx: Context, id: String, index: Int, duration: Long) {
        val t = find(ctx, id)?.tracks?.getOrNull(index) ?: return
        if (duration <= 0 || t.duration > 0) return
        setDurations(ctx, mapOf(t.uri to duration))
    }

    // ------------------------------------------------------------------
    // Calcul des durées en arrière-plan (pour afficher le temps restant)
    // ------------------------------------------------------------------

    @Volatile private var computing = false

    /**
     * Lit la durée de chaque fichier qui ne l'a pas encore (MediaMetadataRetriever
     * lit juste l'en-tête du fichier). Livre en cours d'abord. Une seule tâche à la fois.
     * onBookDone est appelé (dans le fil secondaire) après chaque dossier complété.
     */
    fun computeDurationsAsync(ctx: Context, onBookDone: () -> Unit) {
        if (computing) return
        computing = true
        val app = ctx.applicationContext
        Thread {
            try {
                load(app)
                val current = find(app, Store.currentBookId(app))
                val currentUris = current?.tracks?.map { it.uri }?.toSet() ?: emptySet()
                fun isCurrent(b: Book) = b.tracks.any { it.uri in currentUris }
                // NAS : seulement le livre en cours (lecture à distance plus lente, NAS parfois injoignable)
                val todo = raw.filter { b -> b.tracks.any { it.duration <= 0 } && (!b.isNas || isCurrent(b)) }
                    .sortedBy { if (isCurrent(it)) 0 else 1 }
                for (b in todo) {
                    val found = b.tracks.filter { it.duration <= 0 }
                        .associate { it.uri to readDuration(app, it.uri) }
                        .filterValues { it > 0 }
                    setDurations(app, found)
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
        return Book(id, title, cover, sorted)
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
        // NAS : on ne relit QUE les dossiers choisis à la main (rapide, pas de bazar).
        // Un dossier injoignable garde sa version précédente.
        val excluded = Store.nasExcluded(ctx)
        val before = raw.map { it.id }.toSet()
        val nas = Nas.config(ctx)?.let { cfg ->
            Store.nasSelected(ctx).flatMap { root ->
                try {
                    Nas.scanTree(ctx, cfg, root, excluded)
                } catch (e: Exception) {
                    nasError = e.message ?: "NAS injoignable"
                    raw.filter { it.isNas && it.id.removePrefix("nas:").let { p -> p == root || p.startsWith("$root/") } }
                }
            }.distinctBy { it.id }
        } ?: emptyList()
        // Nouveaux dossiers apparus sur le NAS depuis la dernière fois : « à trier »
        nas.filter { it.id !in before }.forEach { Store.setInbox(ctx, it.id, true) }

        // On garde les durées déjà connues (fichiers identiques = même adresse)
        val known = raw.flatMap { it.tracks }.filter { it.duration > 0 }.associate { it.uri to it.duration }
        val merged = (phone + nas).map { b ->
            b.copy(tracks = b.tracks.map { t -> known[t.uri]?.let { t.copy(duration = it) } ?: t })
        }
        synchronized(this) {
            raw = merged
            loaded = true
        }
        save(ctx)
        rebuild(ctx)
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
