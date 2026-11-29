package com.svaug.livresaudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.Executors

/**
 * Chargement des jaquettes en arrière-plan, réduites à la bonne taille
 * (une photo de 3000 px ferait ramer la liste) et gardées en mémoire (cache).
 */
object Covers {
    private val cache = LruCache<String, Bitmap>(40)          // les 40 dernières jaquettes
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun load(ctx: Context, uri: String?, target: ImageView, sizePx: Int) {
        val key = "$uri@$sizePx"
        target.tag = key                                       // pour ignorer un résultat arrivé trop tard
        if (uri == null) {
            target.setImageResource(R.drawable.cover_placeholder)
            return
        }
        cache.get(key)?.let { target.setImageBitmap(it); return }
        target.setImageResource(R.drawable.cover_placeholder)
        val app = ctx.applicationContext
        pool.execute {
            val bmp = decode(app, uri, sizePx)
            if (bmp != null) cache.put(key, bmp)
            main.post {
                // La ligne a pu être recyclée pour un autre livre entre-temps
                if (target.tag == key && bmp != null) target.setImageBitmap(bmp)
            }
        }
    }

    /** Version directe (sans fil secondaire), utilisée par le widget. */
    fun decodeSync(ctx: Context, uri: String, size: Int): Bitmap? =
        cache.get("$uri@$size") ?: decode(ctx, uri, size)?.also { cache.put("$uri@$size", it) }

    private fun decode(ctx: Context, uri: String, size: Int): Bitmap? = try {
        val u = Uri.parse(uri)
        // 1) On lit seulement les dimensions de l'image
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        // 2) On calcule un facteur de réduction (puissance de 2) pour rester proche de "size"
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= size && bounds.outHeight / (sample * 2) >= size) sample *= 2
        // 3) On décode l'image réduite
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, opts) }
    } catch (e: Exception) {
        null
    }
}
