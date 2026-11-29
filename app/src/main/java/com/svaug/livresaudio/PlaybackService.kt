package com.svaug.livresaudio

import android.app.PendingIntent
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.sqrt

/**
 * Le service qui joue vraiment l'audio. Il continue quand l'appli est fermée
 * ou l'écran éteint, et Media3 s'occupe tout seul de :
 * - la notification avec les boutons lecture/pause/suivant,
 * - l'écran verrouillé,
 * - les boutons du casque / des écouteurs Bluetooth.
 *
 * L'écran (MainActivity) ne fait que le piloter via un "MediaController".
 */
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private val handler = Handler(Looper.getMainLooper())
    private var lastSave = 0L
    /** Moment de la dernière pause (pour reculer un peu à la reprise). */
    private var pausedAt = 0L

    override fun onCreate() {
        super.onCreate()
        SleepTimer.init(this)
        player = ExoPlayer.Builder(this)
            // "SPEECH" : profil voix ; true = gère le focus audio (se met en pause pendant un appel, un GPS…)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)   // pause si on débranche le casque / perd le Bluetooth
            .setWakeMode(C.WAKE_MODE_LOCAL)      // le téléphone ne s'endort pas en pleine lecture
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        player.addListener(listener)

        // Appui sur la notification = ouvre le lecteur
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(callback)
            .build()

        handler.post(tick)
    }

    /**
     * Quand l'écran envoie des fichiers à jouer, l'adresse du fichier est transmise
     * dans "requestMetadata.mediaUri" (Media3 ne transmet pas l'uri directement
     * entre l'écran et le service) : on la remet en place ici.
     */
    private val callback = object : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val resolved = mediaItems.map { item ->
                val uri = item.requestMetadata.mediaUri
                if (uri != null) item.buildUpon().setUri(uri).build() else item
            }.toMutableList()
            return Futures.immediateFuture(resolved)
        }
    }

    /** Réagit aux changements du lecteur pour sauvegarder la progression. */
    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                // Reprise après plus d'1 minute de pause : on recule de 5 s pour retrouver le fil
                if (pausedAt > 0 && SystemClock.elapsedRealtime() - pausedAt > 60_000) {
                    player.seekTo((player.currentPosition - 5_000).coerceAtLeast(0))
                }
                pausedAt = 0
            } else {
                pausedAt = SystemClock.elapsedRealtime()
                save()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = save()

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) save()
            // Fichier prêt : on connaît sa durée exacte, on la note pour le temps restant
            if (state == Player.STATE_READY) {
                val id = currentBookId() ?: return
                Library.learnDuration(this@PlaybackService, id, player.currentMediaItemIndex, player.duration)
            }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = save()

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Le minuteur "fin du fichier" a fait son travail : on le désactive
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                SleepTimer.endOfTrack = false
            }
            // On utilise "playWhenReady" (l'intention de jouer) et pas "isPlaying",
            // qui passe brièvement à false entre deux fichiers.
            if (playWhenReady) {
                SleepTimer.restart()          // le minuteur repart de sa durée complète à chaque lecture
            } else {
                SleepTimer.endAt = 0          // en pause : plus de décompte
                player.volume = 1f
            }
            updateShakeListener()
        }
    }

    /** Boucle appelée chaque seconde : minuteur de sommeil + sauvegarde régulière. */
    private val tick = object : Runnable {
        override fun run() {
            checkSleepTimer()
            if (player.isPlaying && SystemClock.elapsedRealtime() - lastSave > 3_000) save()
            handler.postDelayed(this, 1_000)
        }
    }

    private fun checkSleepTimer() {
        player.pauseAtEndOfMediaItems = SleepTimer.endOfTrack
        // Minuteur choisi pendant que ça jouait déjà : on lance le décompte
        if (SleepTimer.endAt == 0L && SleepTimer.armedMinutes > 0 && player.playWhenReady) SleepTimer.restart()
        if (SleepTimer.endAt > 0) {
            val left = SleepTimer.remainingMs()
            when {
                left <= 0 -> {                                   // temps écoulé : pause
                    SleepTimer.endAt = 0
                    player.pause()
                    player.volume = 1f
                }
                // Dernière minute : le son baisse doucement (jusqu'à 5 %)
                left < SleepTimer.FADE_MS -> player.volume = (left.toFloat() / SleepTimer.FADE_MS).coerceAtLeast(0.05f)
                player.volume < 1f -> player.volume = 1f
            }
        } else if (player.volume < 1f) {
            player.volume = 1f                                   // minuteur annulé pendant le fondu
        }
        updateShakeListener()
    }

    // ------------------------------------------------------------------
    // Secouer le téléphone = relancer le minuteur
    // ------------------------------------------------------------------

    private val sensors by lazy { getSystemService(SENSOR_SERVICE) as SensorManager }
    private var shakeOn = false
    private var lastShake = 0L

    /** L'accéléromètre n'est écouté que pendant un décompte (économie de batterie). */
    private fun updateShakeListener() {
        val want = SleepTimer.endAt > 0
        if (want == shakeOn) return
        val accel = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        if (want) sensors.registerListener(shakeListener, accel, SensorManager.SENSOR_DELAY_UI)
        else sensors.unregisterListener(shakeListener)
        shakeOn = want
    }

    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            // Force ressentie en "g" (1 = téléphone immobile, seulement la pesanteur)
            val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) /
                SensorManager.GRAVITY_EARTH
            val now = SystemClock.elapsedRealtime()
            if (g > 1.35f && now - lastShake > 1_500) {           // mouvement net, max 1 fois / 1,5 s
                lastShake = now
                handler.post { onShake() }
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun onShake() {
        if (SleepTimer.endAt == 0L) return
        val wasFading = SleepTimer.remainingMs() < SleepTimer.FADE_MS
        SleepTimer.restart()                                     // le décompte repart du début
        player.volume = 1f                                       // le son revient à la normale
        if (wasFading) beep()                                    // petit bip : "minuteur relancé"
    }

    private fun beep() {
        try {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 250)
            handler.postDelayed({ tone.release() }, 600)
        } catch (_: Exception) {}
    }

    /** L'identifiant du livre est caché dans le mediaId : "idDuLivre::numéroDuFichier". */
    private fun currentBookId(): String? =
        player.currentMediaItem?.mediaId?.substringBeforeLast("::")?.takeIf { it.isNotEmpty() }

    private fun save() {
        val id = currentBookId() ?: return
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        Store.saveProgress(
            this, id,
            Progress(
                index = player.currentMediaItemIndex,
                position = player.currentPosition,
                duration = duration,
                speed = player.playbackParameters.speed,
                finished = player.playbackState == Player.STATE_ENDED,
            ),
        )
        lastSave = SystemClock.elapsedRealtime()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Appli balayée des applis récentes : on s'arrête seulement si rien ne joue. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        if (shakeOn) sensors.unregisterListener(shakeListener)
        save()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
