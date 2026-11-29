package com.svaug.livresaudio

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver

/**
 * Le widget de l'écran d'accueil. Android l'appelle pour le (re)dessiner ;
 * le service de lecture le met aussi à jour à chaque changement (lecture/pause, fichier…).
 */
class AudioWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        Widget.update(context, false, null)
    }
}

@OptIn(UnstableApi::class)
object Widget {

    /**
     * Redessine tous les widgets posés.
     * Un widget n'est pas une vraie vue : on décrit son contenu avec des "RemoteViews"
     * que le lanceur d'applis affiche à notre place.
     */
    fun update(ctx: Context, playing: Boolean, remainingMs: Long?) {
        val mgr = AppWidgetManager.getInstance(ctx)
        val ids = mgr.getAppWidgetIds(ComponentName(ctx, AudioWidget::class.java))
        if (ids.isEmpty()) return                                    // aucun widget posé

        val book = Library.find(ctx, Store.currentBookId(ctx))
        val v = RemoteViews(ctx.packageName, R.layout.widget)

        v.setTextViewText(R.id.wTitle, book?.displayTitle ?: "Livres audio")
        val left = remainingMs ?: book?.let { it.remainingMs(Store.progress(ctx, it.id)) } ?: -1L
        v.setTextViewText(R.id.wLeft, if (left >= 0) "Reste ${formatHours(left)}" else "")

        // Jaquette (réduite à 300 px : un widget a une taille mémoire limitée)
        val bmp = book?.cover?.let { Covers.decodeSync(ctx, it, 300) }
        if (bmp != null) v.setImageViewBitmap(R.id.wCover, bmp)
        else v.setImageViewResource(R.id.wCover, R.drawable.ic_headphones)

        v.setImageViewResource(R.id.wPlay, if (playing) R.drawable.ic_pause else R.drawable.ic_play)

        // Appui sur la jaquette ou le titre : ouvre l'appli
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        v.setOnClickPendingIntent(R.id.wCover, open)
        v.setOnClickPendingIntent(R.id.wTitle, open)

        // Boutons : on simule les touches "média" d'un casque. Media3 les reçoit,
        // démarre le service si besoin et recharge le dernier livre.
        v.setOnClickPendingIntent(
            R.id.wPlay,
            mediaButton(ctx, if (playing) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY, 1),
        )
        v.setOnClickPendingIntent(R.id.wRew, mediaButton(ctx, KeyEvent.KEYCODE_MEDIA_REWIND, 2))
        v.setOnClickPendingIntent(R.id.wFwd, mediaButton(ctx, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 3))

        mgr.updateAppWidget(ids, v)
    }

    private fun mediaButton(ctx: Context, keyCode: Int, requestCode: Int): PendingIntent {
        val i = Intent(Intent.ACTION_MEDIA_BUTTON)
            .setClass(ctx, MediaButtonReceiver::class.java)
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        return PendingIntent.getBroadcast(
            ctx, requestCode, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
