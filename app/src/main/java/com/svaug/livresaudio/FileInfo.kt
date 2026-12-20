package com.svaug.livresaudio

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * « Infos du fichier » : détails techniques du fichier en cours de lecture
 * (format, débit, fréquence, mono/stéréo, taille, étiquettes…) et une note de qualité.
 *
 * D'où viennent les informations ?
 *  1. Le lecteur (ExoPlayer) connaît déjà le format du fichier qu'il joue : c'est instantané.
 *  2. Android sait lire l'en-tête du fichier (MediaMetadataRetriever / MediaExtractor) :
 *     débit, étiquettes ID3, pochette intégrée… Pour un fichier du NAS, ça demande un peu
 *     de réseau : on le fait donc en arrière-plan.
 *  3. La taille vient du téléphone (fichier local) ou de la réponse du NAS (en-tête Content-Length).
 */
object FileInfo {

    /** Tout ce qu'on a pu apprendre sur le fichier (null = inconnu). */
    data class Info(
        var source: String = "",
        var sizeBytes: Long? = null,
        var durationMs: Long? = null,
        var mime: String? = null,          // ex. audio/mpeg
        var codec: String? = null,         // ex. mp4a.40.2 (AAC-LC)
        var bitrateKbps: Int? = null,
        var bitrateEstimated: Boolean = false,   // true = calculé à partir de taille ÷ durée
        var sampleRateHz: Int? = null,
        var channels: Int? = null,
        var bitsPerSample: Int? = null,
        var title: String? = null,
        var artist: String? = null,
        var album: String? = null,
        var year: String? = null,
        var genre: String? = null,
        var hasCover: Boolean = false,
    )

    /**
     * Point d'entrée : affiche le panneau d'infos du fichier [index] du livre [book].
     * [player] sert à récupérer tout de suite le format connu du lecteur (si c'est le fichier joué).
     */
    fun show(a: Activity, book: Book, index: Int, player: Player?) {
        val track = book.tracks.getOrNull(index) ?: return
        // 1) Ce que le lecteur sait déjà (uniquement si ce fichier est celui en cours)
        val live = if (player != null && player.currentMediaItemIndex == index) audioFormat(player) else null
        val known = Info().apply {
            durationMs = track.duration.takeIf { it > 0 }
                ?: player?.duration?.takeIf { player.currentMediaItemIndex == index && it != C.TIME_UNSET && it > 0 }
            live?.let { f ->
                mime = f.sampleMimeType
                codec = f.codecs
                sampleRateHz = f.sampleRate.takeIf { it != Format.NO_VALUE }
                channels = f.channelCount.takeIf { it != Format.NO_VALUE }
                // averageBitrate = débit moyen (fichiers à débit variable), sinon débit annoncé
                val br = listOf(f.averageBitrate, f.bitrate, f.peakBitrate).firstOrNull { it != Format.NO_VALUE && it > 0 }
                bitrateKbps = br?.let { it / 1000 }
            }
        }

        // 2) Lecture de l'en-tête du fichier en arrière-plan, avec un petit message d'attente
        val wait = androidx.appcompat.app.AlertDialog.Builder(a)
            .setMessage("📄  Lecture des infos du fichier…")
            .setCancelable(true)
            .show()
        Claude.async(a, { read(a, track, known) }) { r ->
            wait.dismiss()
            // Même en cas d'erreur réseau, on montre ce qu'on sait déjà
            sheet(a, book, index, track, r.getOrDefault(known))
        }
    }

    /** Format audio actuellement décodé par le lecteur (null si inconnu). */
    private fun audioFormat(player: Player): Format? {
        for (group in player.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) if (group.isTrackSelected(i)) return group.getTrackFormat(i)
            if (group.length > 0) return group.getTrackFormat(0)
        }
        return null
    }

    /** Complète [info] en lisant le fichier lui-même. Appelé hors de l'écran (peut être lent sur le NAS). */
    private fun read(ctx: Context, track: Track, info: Info): Info {
        val uriStr = Offline.uriFor(ctx, track)         // copie hors ligne si elle existe
        val uri = Uri.parse(uriStr)
        val isHttp = uriStr.startsWith("http")
        val headers = if (isHttp) Nas.headers(ctx) else emptyMap()

        info.source = when {
            isHttp -> "NAS (lu en streaming)"
            track.uri.startsWith("http") -> "NAS, téléchargé sur le téléphone"
            else -> "Téléphone"
        }

        // ----- Taille -----
        info.sizeBytes = sizeOf(ctx, track, headers)

        // ----- Étiquettes et débit (MediaMetadataRetriever) -----
        runCatching {
            val mmr = MediaMetadataRetriever()
            try {
                if (isHttp) mmr.setDataSource(uriStr, headers) else mmr.setDataSource(ctx, uri)
                fun k(key: Int) = mmr.extractMetadata(key)?.trim()?.takeIf { it.isNotEmpty() }
                if (info.bitrateKbps == null) info.bitrateKbps = k(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()?.div(1000)
                if (info.durationMs == null) info.durationMs = k(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                if (info.mime == null) info.mime = k(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                if (Build.VERSION.SDK_INT >= 31) {
                    if (info.sampleRateHz == null) info.sampleRateHz = k(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()
                    info.bitsPerSample = k(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull()?.takeIf { it > 0 }
                }
                info.title = k(MediaMetadataRetriever.METADATA_KEY_TITLE)
                info.artist = k(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: k(MediaMetadataRetriever.METADATA_KEY_AUTHOR)
                info.album = k(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                info.year = k(MediaMetadataRetriever.METADATA_KEY_YEAR)
                info.genre = k(MediaMetadataRetriever.METADATA_KEY_GENRE)
                info.hasCover = mmr.embeddedPicture != null
            } finally {
                mmr.release()
            }
        }

        // ----- Fréquence et canaux (MediaExtractor), si le lecteur ne les a pas donnés -----
        if (info.sampleRateHz == null || info.channels == null || info.mime == null) runCatching {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(ctx, uri, if (isHttp) headers else null)
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                    if (!m.startsWith("audio/")) continue
                    if (info.mime == null) info.mime = m
                    if (info.sampleRateHz == null && f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) info.sampleRateHz = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (info.channels == null && f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) info.channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (info.bitrateKbps == null && f.containsKey(MediaFormat.KEY_BIT_RATE)) info.bitrateKbps = f.getInteger(MediaFormat.KEY_BIT_RATE) / 1000
                    break
                }
            } finally {
                ex.release()
            }
        }

        // ----- Dernier recours pour le débit : taille × 8 ÷ durée -----
        val size = info.sizeBytes
        val dur = info.durationMs
        if ((info.bitrateKbps == null || info.bitrateKbps == 0) && size != null && dur != null && dur > 0) {
            info.bitrateKbps = (size * 8 / dur).toInt()      // octets → bits, ÷ ms = kbit/s
            info.bitrateEstimated = true
        }
        return info
    }

    /**
     * Taille d'un fichier en octets (null si inconnue).
     * file:// → le fichier lui-même ; content:// → on demande à Android ; http (NAS) → requête HEAD.
     */
    private fun sizeOf(ctx: Context, track: Track, headers: Map<String, String>): Long? {
        val uriStr = Offline.uriFor(ctx, track)
        val uri = Uri.parse(uriStr)
        return runCatching {
            when (uri.scheme) {
                "file" -> File(uri.path!!).length()
                "content" -> ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
                }
                "http", "https" -> httpSize(uriStr, headers)
                else -> null
            }
        }.getOrNull()?.takeIf { it > 0 }
    }

    /** Résultat du calcul « livre complet ». */
    private data class BookTotal(val bytes: Long, val counted: Int, val durationMs: Long, val durationsKnown: Int)

    /**
     * Additionne la taille et la durée de tous les fichiers du livre.
     * Pour le NAS, une petite requête par fichier : ça peut prendre quelques secondes,
     * d'où l'appel en arrière-plan et l'affichage « calcul… » en attendant.
     */
    private fun bookTotal(ctx: Context, book: Book): BookTotal {
        val headers = Nas.headers(ctx)
        var bytes = 0L
        var counted = 0
        for (t in book.tracks) {
            val s = sizeOf(ctx, t, headers) ?: continue
            bytes += s
            counted++
        }
        val known = book.tracks.filter { it.duration > 0 }
        return BookTotal(bytes, counted, known.sumOf { it.duration }, known.size)
    }

    /**
     * Emplacement lisible au lieu de l'adresse technique :
     *  content://…/document/primary:1 - Audiobook/Livre/06.mp3 → « Téléphone › 1 - Audiobook › Livre »
     *  http://nas:5005/Livres/Livre/06.mp3 → « NAS › Livres › Livre »
     */
    private fun place(uriStr: String): String {
        val uri = Uri.parse(uriStr)
        val path = when (uri.scheme) {
            "content" -> runCatching { android.provider.DocumentsContract.getDocumentId(uri) }.getOrNull()
                ?.let { id ->
                    val vol = id.substringBefore(':')
                    (if (vol == "primary") "Téléphone/" else "Carte SD/") + id.substringAfter(':')
                } ?: (uri.path ?: uriStr)
            "http", "https" -> "NAS" + (uri.path ?: "")
            else -> uri.path ?: uriStr
        }
        // On enlève le nom du fichier (déjà en titre) et on sépare les dossiers par « › »
        return path.substringBeforeLast('/').split('/').filter { it.isNotBlank() }.joinToString("  ›  ")
    }

    /** Taille d'un fichier du NAS : on demande seulement l'en-tête (requête HEAD), sans télécharger. */
    private fun httpSize(url: String, headers: Map<String, String>): Long? {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.requestMethod = "HEAD"
            c.connectTimeout = 8000
            c.readTimeout = 8000
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (c.responseCode in 200..299) c.contentLengthLong.takeIf { it > 0 } else null
        } finally {
            c.disconnect()
        }
    }

    // ------------------------------------------------------------------
    // Qualité
    // ------------------------------------------------------------------

    /** Nom lisible du format, à partir du type MIME, du codec et de l'extension du fichier. */
    private fun formatName(info: Info, fileName: String): String {
        val m = (info.mime ?: "").lowercase()
        val c = (info.codec ?: "").lowercase()
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when {
            m.contains("mpeg") && !m.contains("mp4") || ext == "mp3" -> "MP3"
            m.contains("flac") || ext == "flac" -> "FLAC (sans perte)"
            m.contains("opus") || ext == "opus" -> "Opus"
            m.contains("vorbis") || ext == "ogg" -> "Ogg Vorbis"
            m.contains("wav") || m.contains("raw") || ext == "wav" -> "WAV (non compressé)"
            m.contains("alac") -> "ALAC (sans perte)"
            m.contains("mp4a") || m.contains("aac") || c.startsWith("mp4a") || ext in listOf("m4a", "m4b", "aac") ->
                (if (c.contains("40.5") || c.contains("40.29")) "AAC HE" else "AAC") + (if (ext == "m4b") " (livre audio M4B)" else "")
            ext.isNotEmpty() -> ext.uppercase()
            else -> "Inconnu"
        }
    }

    /**
     * Note de qualité de 1 à 5 étoiles + phrase d'explication.
     * On compare des débits « équivalents MP3 stéréo » :
     *  - AAC, Opus, Vorbis compressent mieux que le MP3 → on multiplie leur débit ;
     *  - en mono, tout le débit sert à une seule voie → on le compte double.
     * Repère : un livre audio du commerce est souvent en 64 kbit/s mono (≈ 128 « équivalent »).
     */
    private fun rating(info: Info, format: String): Pair<Int, String> {
        if (format.contains("sans perte") || format.startsWith("WAV")) return 5 to "Sans perte : qualité maximale (fichiers lourds)."
        val kbps = info.bitrateKbps ?: return 0 to "Débit inconnu : impossible de noter la qualité."
        val factor = when {
            format.startsWith("Opus") -> 2.0
            format.startsWith("AAC HE") -> 1.8
            format.startsWith("AAC") -> 1.4
            format.startsWith("Ogg") -> 1.3
            else -> 1.0
        }
        val mono = if (info.channels == 1) 2.0 else 1.0
        val eq = kbps * factor * mono
        var (stars, text) = when {
            eq >= 256 -> 5 to "Excellente : bien au-delà de ce qu'il faut pour une voix."
            eq >= 160 -> 4 to "Très bonne : musique et voix sans défaut audible."
            eq >= 96 -> 3 to "Bonne : parfait pour un livre audio (qualité des livres du commerce)."
            eq >= 48 -> 2 to "Correcte pour la voix ; la musique peut sonner « métallique »."
            else -> 1 to "Faible : son étouffé ou métallique possible."
        }
        // Fréquence d'échantillonnage basse = aigus coupés (son « téléphone »)
        val sr = info.sampleRateHz
        if (sr != null && sr < 22050 && stars > 2) {
            stars = 2
            text += " Fréquence basse (${khz(sr)}) : les aigus sont coupés."
        }
        return stars to text
    }

    private fun khz(hz: Int) = String.format(Locale.FRANCE, "%.1f kHz", hz / 1000.0).replace(",0 ", " ")

    private fun size(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(Locale.FRANCE, "%.2f Go", bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> String.format(Locale.FRANCE, "%.1f Mo", bytes / (1L shl 20).toDouble())
        else -> String.format(Locale.FRANCE, "%d Ko", bytes / 1024)
    }

    private fun duration(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.FRANCE, "%d h %02d min %02d s", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.FRANCE, "%d min %02d s", s / 60, s % 60)
    }

    // ------------------------------------------------------------------
    // Affichage : panneau qui monte du bas de l'écran
    // ------------------------------------------------------------------

    private fun sheet(a: Activity, book: Book, index: Int, track: Track, info: Info) {
        val col = { id: Int -> ContextCompat.getColor(a, id) }
        val dp = { v: Int -> Ui.dp(a, v) }
        val format = formatName(info, track.name)
        val (stars, verdict) = rating(info, format)

        val list = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(28))
            background = GradientDrawable().apply {
                setColor(col(R.color.bg))
                val r = dp(24).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }

        // Titre : nom du fichier + position dans le livre
        list.addView(TextView(a).apply {
            text = "📄  " + track.name
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(col(R.color.text))
        })
        list.addView(TextView(a).apply {
            text = "Fichier ${index + 1} sur ${book.tracks.size} · ${book.displayTitle}"
            textSize = 13f
            setTextColor(col(R.color.muted))
            setPadding(0, dp(4), 0, dp(14))
        })

        // Encadré « Qualité » avec les étoiles
        list.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(col(R.color.surface)) }
            addView(TextView(a).apply {
                text = if (stars == 0) "Qualité : ?" else "Qualité  " + "★".repeat(stars) + "☆".repeat(5 - stars)
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(col(R.color.accent))
            })
            addView(TextView(a).apply {
                text = verdict
                textSize = 14f
                setTextColor(col(R.color.text))
                setPadding(0, dp(4), 0, 0)
            })
        })

        // Lignes « libellé : valeur » (on n'affiche que ce qu'on connaît)
        fun row(label: String, value: String?) {
            if (value.isNullOrBlank()) return
            list.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(9), 0, dp(9))
                addView(TextView(a).apply {
                    text = label
                    textSize = 14f
                    setTextColor(col(R.color.muted))
                }, LinearLayout.LayoutParams(dp(120), LinearLayout.LayoutParams.WRAP_CONTENT))
                addView(TextView(a).apply {
                    text = value
                    textSize = 14f
                    setTextColor(col(R.color.text))
                    gravity = Gravity.START
                    // Pas de setTextIsSelectable ici : un texte sélectionnable prend le « focus »
                    // et la page défilait toute seule jusqu'à lui (haut de la page coupé).
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        fun section(title: String) = list.addView(TextView(a).apply {
            text = title
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(col(R.color.accent))
            setPadding(0, dp(18), 0, dp(2))
        })

        section("SON")
        row("Format", format + (info.codec?.let { " · $it" } ?: ""))
        row("Débit", info.bitrateKbps?.let { "$it kbit/s" + if (info.bitrateEstimated) " (estimé)" else "" })
        row("Fréquence", info.sampleRateHz?.let { khz(it) })
        row("Canaux", info.channels?.let { when (it) { 1 -> "Mono"; 2 -> "Stéréo"; else -> "$it canaux" } })
        row("Résolution", info.bitsPerSample?.let { "$it bits" })

        section("FICHIER")
        row("Durée", info.durationMs?.let { duration(it) })
        row("Taille", info.sizeBytes?.let { size(it) })
        row("Source", info.source)
        row("Emplacement", place(track.uri))

        // ----- Livre complet : nombre de fichiers, durée, taille totale, débit moyen -----
        section("LIVRE COMPLET")
        row("Fichiers", "${book.tracks.size}")
        val totalSize = TextView(a)          // rempli quand le calcul est fini
        val avgRate = TextView(a)
        fun liveRow(label: String, value: TextView) {
            list.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(9), 0, dp(9))
                addView(TextView(a).apply { text = label; textSize = 14f; setTextColor(col(R.color.muted)) },
                    LinearLayout.LayoutParams(dp(120), LinearLayout.LayoutParams.WRAP_CONTENT))
                addView(value.apply { text = "calcul…"; textSize = 14f; setTextColor(col(R.color.text)) },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        val knownDur = book.tracks.filter { it.duration > 0 }
        if (knownDur.isNotEmpty()) row("Durée totale",
            duration(knownDur.sumOf { it.duration }) + if (knownDur.size < book.tracks.size) " (${knownDur.size} fichiers mesurés)" else "")
        liveRow("Taille totale", totalSize)
        liveRow("Débit moyen", avgRate)

        if (listOf(info.title, info.artist, info.album, info.year, info.genre).any { it != null } || info.hasCover) {
            section("ÉTIQUETTES (ID3)")
            row("Titre", info.title)
            row("Artiste", info.artist)
            row("Album", info.album)
            row("Année", info.year)
            row("Genre", info.genre)
            row("Pochette", if (info.hasCover) "Intégrée au fichier" else null)
        }

        // Marge en bas pour ne pas finir sous la barre de navigation (boutons ■ ● ◀)
        list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, dp(72))

        val dlg = BottomSheetDialog(a)
        dlg.setContentView(ScrollView(a).apply {
            // La page s'ouvre toujours en haut, même si un élément voudrait le « focus »
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            addView(list)
        })
        dlg.window?.findViewById<android.view.View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)   // laisse voir nos coins arrondis
        // Ouvert en grand directement (sinon il s'arrête à mi-hauteur)
        dlg.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dlg.behavior.skipCollapsed = true
        dlg.show()

        // Calcul du livre complet en arrière-plan, puis mise à jour des deux lignes
        Claude.async(a, { bookTotal(a, book) }) { r ->
            if (!dlg.isShowing) return@async
            val t = r.getOrNull()
            if (t == null || t.counted == 0) {
                totalSize.text = "inconnue"; avgRate.text = "inconnu"; return@async
            }
            totalSize.text = size(t.bytes) + if (t.counted < book.tracks.size) " (${t.counted}/${book.tracks.size} fichiers)" else ""
            // Débit moyen = taille × 8 ÷ durée (seulement si toutes les durées sont connues)
            avgRate.text = if (t.durationMs > 0 && t.durationsKnown == book.tracks.size && t.counted == book.tracks.size)
                "${t.bytes * 8 / t.durationMs} kbit/s" else "inconnu"
        }
    }
}
