package com.svaug.livresaudio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Accès au NAS Synology par WebDAV (paquet « WebDAV Server » de DSM, port 5005 en http).
 * WebDAV = une extension du web qui permet de lister des dossiers (requête PROPFIND)
 * et de lire les fichiers par simple téléchargement http — ExoPlayer sait donc les lire en streaming.
 */
object Nas {

    data class Config(val url: String, val user: String, val pass: String, val roots: List<String>)

    /** Un élément d'un dossier du NAS. path = chemin "décodé" (avec espaces, accents…). */
    data class Entry(val path: String, val isDir: Boolean) {
        val name get() = path.trimEnd('/').substringAfterLast('/')
        val ext get() = name.substringAfterLast('.', "").lowercase()
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Réglages du NAS, ou null s'ils ne sont pas remplis. */
    fun config(ctx: Context): Config? {
        // Corrige les erreurs de saisie courantes :
        // "192.168.1.161:5005" → "http://192.168.1.161:5005" ; "/volume1/Naslouseb/…" → "/Naslouseb/…"
        var url = Store.str(ctx, Store.NAS_URL).trim().trimEnd('/')
        if (url.isNotEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) url = "http://$url"
        val roots = Store.str(ctx, Store.NAS_ROOTS).lines().map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }
            .map { r -> ("/" + r.trimStart('/')).replace(Regex("^/volume\\d+/"), "/") }
        if (url.isEmpty()) return null
        return Config(url, Store.str(ctx, Store.NAS_USER), Store.str(ctx, Store.NAS_PASS), roots)
    }

    /** En-tête d'identification "Basic" = utilisateur:motdepasse encodé en base64. */
    fun headers(ctx: Context): Map<String, String> {
        val c = config(ctx) ?: return emptyMap()
        if (c.user.isEmpty()) return emptyMap()
        val token = Base64.encodeToString("${c.user}:${c.pass}".toByteArray(), Base64.NO_WRAP)
        return mapOf("Authorization" to "Basic $token")
    }

    /** Chemin → adresse web : chaque morceau est encodé ("Mes livres" → "Mes%20livres"). */
    fun urlFor(c: Config, path: String): String =
        c.url + path.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    /** Liste le contenu d'un dossier (PROPFIND avec "Depth: 1" = un seul niveau). */
    fun list(ctx: Context, c: Config, path: String): List<Entry> {
        val body = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""
        val req = Request.Builder()
            .url(urlFor(c, path.trimEnd('/') + "/"))
            .method("PROPFIND", body.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .header("Depth", "1")
            .apply { headers(ctx).forEach { (k, v) -> header(k, v) } }
            .build()
        client.newCall(req).execute().use { r ->
            // Un serveur WebDAV répond "207 Multi-Status" à PROPFIND ; tout le reste a une explication
            when {
                r.code == 401 -> throw IOException("identifiant ou mot de passe refusé (401)")
                r.code == 403 -> throw IOException("accès interdit à « $path » (403) : ton utilisateur n'a pas le droit de lire ce dossier partagé")
                r.code == 404 -> throw IOException("dossier « $path » introuvable (404) : il doit commencer par le nom du dossier partagé, ex. /Naslouseb/1 - Series")
                r.code == 405 || r.code == 501 -> throw IOException("cette adresse n'est pas le serveur WebDAV (${r.code}) : vérifie le port (5005 / 5006) ou la règle de proxy inversé")
                r.code in 300..399 -> throw IOException("redirection (${r.code}) vers ${r.header("Location")} : l'adresse mène sans doute à la page de connexion DSM, pas à WebDAV")
                r.code != 207 -> throw IOException("réponse inattendue (${r.code}) : l'adresse ne répond pas comme un serveur WebDAV")
            }
            val self = path.trimEnd('/')
            return parse(r.body!!.string()).filter { it.path.trimEnd('/') != self }
        }
    }

    /** Lit la réponse XML : pour chaque <response>, son <href> et s'il contient <collection/> (= dossier). */
    private fun parse(xml: String): List<Entry> {
        val p = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        p.setInput(xml.reader())
        val out = mutableListOf<Entry>()
        var href: String? = null
        var isDir = false
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG) {
                when (p.name) {
                    "response" -> { href = null; isDir = false }
                    "href" -> href = p.nextText()
                    "collection" -> isDir = true
                }
            } else if (p.eventType == XmlPullParser.END_TAG && p.name == "response") {
                href?.let { h ->
                    // href peut être une adresse complète ou un chemin ; Uri.path le décode
                    val decoded = Uri.parse(if (h.startsWith("http")) h else "http://x$h").path ?: h
                    out += Entry(decoded, isDir)
                }
            }
        }
        return out
    }

    private val AUDIO_EXT = setOf("mp3", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "wav", "wma")
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp")

    /** Dossiers à ignorer (dossiers techniques de Synology, corbeille, fichiers cachés). */
    private fun skip(name: String) = name.startsWith("@") || name.startsWith("#") || name.startsWith(".")

    fun isAudio(e: Entry) = !e.isDir && e.ext in AUDIO_EXT

    /**
     * Dossier choisi à la main : on le parcourt avec tous ses sous-dossiers (5 niveaux max),
     * et CHAQUE dossier qui contient directement des fichiers audio devient un livre à part.
     * Ex. « Hacks (2021) » → « Saison 1 », « Saison 2 »… = autant de livres.
     * Les chemins de "excluded" (livres retirés à la main) sont ignorés.
     */
    fun scanTree(ctx: Context, c: Config, root: String, excluded: Set<String> = emptySet()): List<Book> {
        val books = mutableListOf<Book>()
        fun walk(p: String, depth: Int) {
            val entries = list(ctx, c, p)
            val audio = entries.filter { isAudio(it) }
            val clean = p.trimEnd('/')
            if (audio.isNotEmpty() && clean !in excluded) {
                val id = "nas:$clean"
                val tracks = audio.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
                    .map { Track(urlFor(c, it.path), it.name) }
                val images = entries.filter { !it.isDir && it.ext in IMAGE_EXT }
                books += Book(id, clean.substringAfterLast('/'), localCover(ctx, c, id, images, tracks.first()), tracks)
            }
            if (depth < 5) entries.filter { it.isDir && !skip(it.name) }.forEach { walk(it.path, depth + 1) }
        }
        walk(root, 0)
        return books
    }

    /** Sous-dossiers d'un dossier (pour l'écran de navigation), triés, + nombre d'audios directement dedans. */
    fun browse(ctx: Context, c: Config, path: String): Pair<List<Entry>, Int> {
        val entries = list(ctx, c, path)
        val dirs = entries.filter { it.isDir && !skip(it.name) }.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
        return dirs to entries.count { isAudio(it) }
    }

    /**
     * La jaquette d'un livre du NAS est copiée sur le téléphone (une seule fois) :
     * affichage rapide, disponible hors de la maison et dans la notification.
     */
    private fun localCover(ctx: Context, c: Config, id: String, images: List<Entry>, first: Track): String? {
        val f = File(File(ctx.filesDir, "covers").apply { mkdirs() }, "nas_${id.hashCode()}.jpg")
        if (f.exists() && f.length() > 0) return Uri.fromFile(f).toString()
        try {
            val img = images.minByOrNull { e ->
                listOf("cover", "folder", "front", "poster").indexOfFirst { e.name.lowercase().contains(it) }
                    .let { if (it < 0) 9 else it }
            }
            val bytes: ByteArray? = if (img != null) {
                val req = Request.Builder().url(urlFor(c, img.path))
                    .apply { headers(ctx).forEach { (k, v) -> header(k, v) } }.build()
                client.newCall(req).execute().use { if (it.isSuccessful) it.body?.bytes() else null }
            } else {
                // Pas d'image : pochette intégrée au premier MP3 (lue à distance)
                val r = MediaMetadataRetriever()
                try { r.setDataSource(first.uri, headers(ctx)); r.embeddedPicture } finally { r.release() }
            }
            if (bytes == null || bytes.isEmpty()) return null
            f.writeBytes(bytes)
            return Uri.fromFile(f).toString()
        } catch (e: Exception) {
            return null
        }
    }

    /** Test de connexion pour l'écran Réglages : renvoie un message lisible. */
    /**
     * Test de connexion pour l'écran Réglages, étape par étape, avec un message clair
     * à chaque problème (adresse, réseau, certificat, identifiants, dossier).
     */
    fun test(ctx: Context): String {
        val c = config(ctx) ?: return "Renseigne l'adresse du NAS."
        val out = StringBuilder("Adresse utilisée : ${c.url}\n")
        if (c.user.isEmpty()) out.append("⚠ Pas d'utilisateur renseigné.\n")
        for (root in c.roots.ifEmpty { listOf("/") }) {
            out.append("\n$root\n")
            try {
                val n = list(ctx, c, root).size
                out.append("✓ OK : $n élément(s)\n")
            } catch (e: java.net.UnknownHostException) {
                out.append("✗ adresse inconnue : vérifie le nom (ou l'entrée DNS chez OVH)\n"); break
            } catch (e: java.net.ConnectException) {
                out.append("✗ connexion refusée : WebDAV Server n'est pas lancé, mauvais port, ou port non ouvert sur la box\n"); break
            } catch (e: java.net.SocketTimeoutException) {
                out.append("✗ pas de réponse : hors de la maison, l'adresse 192.168… ne marche pas ; sinon port bloqué\n"); break
            } catch (e: javax.net.ssl.SSLException) {
                out.append("✗ problème de certificat https : ${e.message}\n"); break
            } catch (e: Exception) {
                out.append("✗ ${e.message}\n")
            }
        }
        return out.toString().trim()
    }
}
