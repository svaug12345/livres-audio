package com.svaug.livresaudio

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

/** Outils partagés entre l'écran du lecteur, le service et le widget. */
object Playback {

    /** On reprend toujours 10 s avant l'endroit où l'écoute s'est arrêtée. */
    const val RESUME_REWIND_MS = 10_000L

    /**
     * Transforme un livre en liste de "MediaItem" pour le lecteur.
     * L'identifiant "idDuLivre::numéro" permet de retrouver le livre depuis n'importe quel fichier.
     * L'adresse est mise deux fois : dans uri (lecture directe par le service) et dans
     * requestMetadata (car Media3 ne la transmet pas quand c'est l'écran qui envoie les fichiers).
     * Fichier du NAS déjà téléchargé : on lit la copie du téléphone (pas besoin de réseau).
     */
    fun mediaItems(ctx: Context, book: Book): List<MediaItem> {
        val artwork = book.cover?.let(Uri::parse)
        return book.tracks.mapIndexed { i, t ->
            val uri = Offline.uriFor(ctx, t)
            MediaItem.Builder()
                .setMediaId("${book.id}::$i")
                .setUri(uri)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(uri)).build())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(t.name)
                        .setArtist(book.displayTitle)
                        .setAlbumTitle(book.displayTitle)
                        .setArtworkUri(artwork)
                        .build()
                )
                .build()
        }
    }

    fun bookIdOf(item: MediaItem?): String? =
        item?.mediaId?.substringBeforeLast("::")?.takeIf { it.isNotEmpty() }
}
