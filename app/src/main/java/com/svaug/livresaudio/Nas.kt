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
        val url = Store.str(ctx, Store.NAS_URL).trimEnd('/')
        val roots = Store.str(ctx, Store.NAS_ROOTS).lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (url.isEmpty() || roots.isEmpty()) return null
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
            if (r.code == 401) throw IOException("NAS : identifiant ou mot de passe refusé")
            if (!r.isSuccessful) throw IOException("NAS : erreur ${r.code} sur $path")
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

    /**
     * Cherche les livres : un dossier qui contient directement des fichiers audio = un livre
     * (ex. « Hacks (2021) - mp3 »). Sinon on descend dans ses sous-dossiers (3 niveaux max).
     */
    fun scan(ctx: Context, c: Config): List<Book> {
        val books = mutableListOf<Book>()
        fun walk(path: String, depth: Int) {
            val entries = list(ctx, c, path)
            val audio = entries.filter { !it.isDir && it.ext in AUDIO_EXT }
            if (audio.isNotEmpty()) {
                books += makeBook(ctx, c, path, audio, entries.filter { !it.isDir && it.ext in IMAGE_EXT })
                return
            }
            if (depth >= 3) return
            entries.filter { it.isDir && !it.name.startsWith("@") && !it.name.startsWith("#") && !it.name.startsWith(".") }
                .forEach { walk(it.path, depth + 1) }
        }
        c.roots.forEach { walk(it, 0) }
        return books
    }

    private fun makeBook(ctx: Context, c: Config, path: String, audio: List<Entry>, images: List<Entry>): Book {
        val id = "nas:" + path.trimEnd('/')
        val tracks = audio.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
            .map { Track(urlFor(c, it.path), it.name) }
        return Book(id, path.trimEnd('/').substringAfterLast('/'), localCover(ctx, c, id, images, tracks.first()), tracks)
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
    fun test(ctx: Context): String {
        val c = config(ctx) ?: return "Renseigne l'adresse du NAS et au moins un dossier."
        return try {
            c.roots.joinToString("\n") { root -> "✓ $root : ${list(ctx, c, root).size} élément(s)" }
        } catch (e: Exception) {
            "✗ ${e.message}"
        }
    }
}
