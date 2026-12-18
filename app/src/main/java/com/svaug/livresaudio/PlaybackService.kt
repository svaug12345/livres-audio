package com.svaug.livresaudio

import android.app.PendingIntent
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.ToneGenerator
import android.media.audiofx.LoudnessEnhancer
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.sqrt

/**
 * Le service qui joue vraiment l'audio (même appli fermée ou écran éteint).
 * Media3 gère la notification, l'écran verrouillé et les boutons du casque.
 * Ce service gère en plus : sauvegarde de la position, reprise 10 s avant,
 * minuteur de sommeil (fondu, secousse), statistiques d'écoute et widget.
 */
@OptIn(UnstableApi::class)   // certaines briques de Media3 (sources http) sont marquées "instables"
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private val handler = Handler(Looper.getMainLooper())
    private var lastSave = 0L
    private var pausedAt = 0L            // moment de la dernière pause (pour reculer de 10 s à la reprise)
    private var lastTick = 0L
    private var pendingListenMs = 0L     // temps d'écoute pas encore enregistré dans les stats
    private var lastStatsFlush = 0L
    private var lastWidget = 0L
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        SleepTimer.init(this)
        VolumeBoost.init(this)

        // Les fichiers du NAS se lisent en http avec le mot de passe : on fabrique la "source"
        // à chaque lecture pour toujours utiliser les réglages à jour.
        val httpFactory = DataSource.Factory {
            DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(Nas.headers(this))
                .createDataSource()
        }
        // DefaultDataSource choisit tout seul : content:// (téléphone), file://, http:// (NAS)
        val dataFactory = DefaultDataSource.Factory(this, httpFactory)

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                true,                                   // pause pendant un appel, un GPS…
            )
            .setHandleAudioBecomingNoisy(true)          // pause si le casque se déconnecte
            .setWakeMode(C.WAKE_MODE_NETWORK)           // garde le téléphone ET le wifi éveillés (NAS)
            .setSeekBackIncrementMs(30_000)             // boutons ±30 s du widget et du casque
            .setSeekForwardIncrementMs(30_000)
            .build()
        player.addListener(listener)

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(callback)
            .build()

        lastTick = SystemClock.elapsedRealtime()
        handler.post(tick)
        // Écoute les sons joués sur le téléphone (pour se mettre en pause si une autre appli en joue)
        audioManager.registerAudioPlaybackCallback(playbackWatcher, handler)
    }

    // ------------------------------------------------------------------
    // Une autre appli joue du son → pause
    // ------------------------------------------------------------------
    //
    // Normalement Android gère ça avec le "focus audio" (ExoPlayer se met déjà en pause quand
    // une appli bien élevée le demande). Mais certaines applis jouent du son sans le demander :
    // on surveille donc aussi la liste des sons en cours. Si un 2e son "média" joue en même temps
    // que nous pendant plus d'1,5 s, on se met en pause.

    private val audioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    /** Pas de contrôle avant ce moment (le temps qu'une autre appli s'arrête quand on reprend). */
    private var ignoreOthersUntil = 0L
    /** Une seule pause automatique par reprise de lecture (pas de ping-pong si l'autre appli insiste). */
    private var othersCheckArmed = false

    private val playbackWatcher = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            if (mediaPlayers(configs) < 2 || !shouldCheckOthers()) return
            // On vérifie de nouveau 1,5 s plus tard (évite les faux positifs : changement de fichier, bip…)
            handler.postDelayed({
                if (shouldCheckOthers() && mediaPlayers(audioManager.activePlaybackConfigurations) >= 2) {
                    othersCheckArmed = false
                    player.pause()
                }
            }, 1_500)
        }
    }

    private fun shouldCheckOthers() =
        othersCheckArmed && player.isPlaying && SystemClock.elapsedRealtime() >= ignoreOthersUntil

    /** Nombre de sons "média" (musique, vidéo, jeu…) en cours, nous compris. */
    private fun mediaPlayers(configs: List<AudioPlaybackConfiguration>) = configs.count {
        val u = it.audioAttributes.usage
        u == android.media.AudioAttributes.USAGE_MEDIA || u == android.media.AudioAttributes.USAGE_GAME
    }

    private val callback = object : MediaSession.Callback {
        /** L'écran envoie des fichiers : on remet l'adresse (transmise dans requestMetadata). */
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

        /**
         * "Lecture" demandée alors que rien n'est chargé (widget, bouton du casque,
         * reprise Bluetooth) : on recharge le dernier livre écouté, 10 s avant l'arrêt.
         */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val last = Store.currentBookId(this@PlaybackService)
            // La nuit (option « Livre de nuit ») : on relance le livre de nuit plutôt que le dernier écouté
            val id = NightBook.bookToResume(this@PlaybackService, last) ?: last
            val book = Library.find(this@PlaybackService, id)
                ?: return Futures.immediateFailedFuture(UnsupportedOperationException("Aucun livre"))
            var p = Store.progress(this@PlaybackService, book.id)
            if (p.finished) p = Progress(speed = p.speed)
            player.setPlaybackSpeed(p.speed)
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(
                    Playback.mediaItems(this@PlaybackService, book),
                    p.index.coerceIn(0, book.tracks.size - 1),
                    (p.position - Playback.RESUME_REWIND_MS).coerceAtLeast(0),
                )
            )
        }
    }

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) SleepTimer.endOfTrack = false
            // "playWhenReady" = intention de jouer (ne bascule pas entre deux fichiers, contrairement à isPlaying)
            if (playWhenReady) {
                // Surveillance des autres applis réactivée, après 3 s pour leur laisser le temps de s'arrêter
                othersCheckArmed = true
                ignoreOthersUntil = SystemClock.elapsedRealtime() + 3_000
                // Relance après une longue pause (ou premier ▶ depuis le démarrage du service) :
                // l'option « Livre de nuit » peut changer de livre (voir NightBook).
                val longPause = pausedAt == 0L || SystemClock.elapsedRealtime() - pausedAt > NightBook.LONG_PAUSE_MS
                val switched = longPause && switchBookIfNeeded()
                // Reprise après une pause : on recule de 10 s pour retrouver le fil
                // (inutile si on vient de changer de livre : il démarre déjà 10 s avant)
                if (!switched && pausedAt > 0 && SystemClock.elapsedRealtime() - pausedAt > 2_000) {
                    player.seekTo((player.currentPosition - Playback.RESUME_REWIND_MS).coerceAtLeast(0))
                }
                pausedAt = 0
                SleepTimer.stoppedAt = 0
                SleepTimer.restart()                  // le minuteur repart de sa durée complète
            } else {
                pausedAt = SystemClock.elapsedRealtime()
                SleepTimer.endAt = 0
                player.volume = 1f
                save()
                flushStats()
            }
            updateShakeListener()
            updateWidget()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Nouveau livre chargé : l'écran a déjà appliqué le recul de 10 s
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) pausedAt = 0
            save()
            updateWidget()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) = updateWidget()

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) save()
            if (state == Player.STATE_READY) {
                val id = currentBookId() ?: return
                Library.learnDuration(this@PlaybackService, id, player.currentMediaItemIndex, player.duration)
            }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = save()

        /** Le lecteur a changé de "session audio" : l'amplificateur doit être recréé dessus. */
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            releaseBoost()
            applyBoost()
        }
    }

    // ------------------------------------------------------------------
    // Sur-volume : LoudnessEnhancer augmente le gain au-delà du maximum du téléphone
    // ------------------------------------------------------------------

    private var enhancer: LoudnessEnhancer? = null
    private var appliedDb = -1

    /** Applique le palier choisi (appelé chaque seconde : ne fait rien s'il n'a pas changé). */
    private fun applyBoost() {
        val db = VolumeBoost.db
        if (db == appliedDb && (enhancer != null || db == 0)) return
        try {
            if (db > 0 && enhancer == null && player.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                enhancer = LoudnessEnhancer(player.audioSessionId)   // branché sur le son de NOTRE lecteur
            }
            enhancer?.setTargetGain(db * 100)                         // unité : millibels (100 mB = 1 dB)
            enhancer?.setEnabled(db > 0)
            appliedDb = db
        } catch (e: Exception) {
            enhancer = null                                           // effet indisponible sur ce téléphone
            appliedDb = db
        }
    }

    private fun releaseBoost() {
        try { enhancer?.release() } catch (_: Exception) {}
        enhancer = null
        appliedDb = -1
    }

    /** Boucle chaque seconde : stats, minuteur, sauvegarde, widget. */
    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (player.isPlaying) pendingListenMs += (now - lastTick).coerceAtMost(5_000)
            lastTick = now
            if (now - lastStatsFlush > 30_000) flushStats()
            checkSleepTimer()
            applyBoost()
            if (player.isPlaying && now - lastSave > 3_000) save()
            if (player.isPlaying && now - lastWidget > 30_000) updateWidget()
            handler.postDelayed(this, 1_000)
        }
    }

    private fun currentBookId(): String? = Playback.bookIdOf(player.currentMediaItem)

    /**
     * Option « Livre de nuit » : au moment d'une relance, remplace le livre chargé par
     * le livre de nuit (ou, le matin, par le livre de la journée). Renvoie true si on a changé.
     * La lecture continue toute seule : « playWhenReady » reste vrai quand on change les fichiers.
     */
    private fun switchBookIfNeeded(): Boolean {
        val loaded = currentBookId() ?: return false
        val target = NightBook.bookToResume(this, loaded) ?: return false
        val book = Library.find(this, target) ?: return false
        save()                                          // on mémorise où on en était dans l'autre livre
        var p = Store.progress(this, book.id)
        if (p.finished) p = Progress(speed = p.speed)   // livre terminé : on le reprend au début
        player.setMediaItems(
            Playback.mediaItems(this, book),
            p.index.coerceIn(0, book.tracks.size - 1),
            (p.position - Playback.RESUME_REWIND_MS).coerceAtLeast(0),   // 10 s avant l'arrêt
        )
        player.setPlaybackSpeed(p.speed)
        player.prepare()
        return true
    }

    private fun save() {
        val id = currentBookId() ?: return
        Store.saveProgress(
            this, id,
            Progress(
                index = player.currentMediaItemIndex,
                position = player.currentPosition,
                duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L,
                speed = player.playbackParameters.speed,
                finished = player.playbackState == Player.STATE_ENDED,
            ),
        )
        lastSave = SystemClock.elapsedRealtime()
    }

    /** Enregistre le temps écouté depuis la dernière fois (statistiques). */
    private fun flushStats() {
        lastStatsFlush = SystemClock.elapsedRealtime()
        val id = currentBookId() ?: return
        Store.addListening(this, id, pendingListenMs)
        pendingListenMs = 0
    }

    private fun updateWidget() {
        lastWidget = SystemClock.elapsedRealtime()
        val book = Library.find(this, currentBookId())
        val remaining = book?.let {
            val p = Progress(player.currentMediaItemIndex, player.currentPosition,
                player.duration.takeIf { d -> d != C.TIME_UNSET } ?: 0L)
            val left = it.remainingMs(p)
            if (left < 0) -1L else (left / player.playbackParameters.speed).toLong()
        }
        Widget.update(this, player.playWhenReady, remaining)
    }

    // ------------------------------------------------------------------
    // Minuteur de sommeil
    // ------------------------------------------------------------------

    private fun checkSleepTimer() {
        player.pauseAtEndOfMediaItems = SleepTimer.endOfTrack
        if (SleepTimer.endAt == 0L && SleepTimer.armedMinutes > 0 && player.playWhenReady) SleepTimer.restart()
        if (SleepTimer.endAt > 0) {
            val left = SleepTimer.remainingMs()
            when {
                left <= 0 -> {
                    // Temps écoulé : pause, et on reste attentif 30 s à une secousse pour reprendre
                    SleepTimer.endAt = 0
                    SleepTimer.stoppedAt = SystemClock.elapsedRealtime()
                    keepAwakeForShake()
                    player.pause()
                    player.volume = 1f
                }
                left < SleepTimer.FADE_MS -> player.volume = (left.toFloat() / SleepTimer.FADE_MS).coerceAtLeast(0.05f)
                player.volume < 1f -> player.volume = 1f
            }
        } else if (player.volume < 1f) {
            player.volume = 1f
        }
        if (SleepTimer.stoppedAt > 0 && SystemClock.elapsedRealtime() - SleepTimer.stoppedAt > SleepTimer.SHAKE_RESUME_MS) {
            SleepTimer.stoppedAt = 0
        }
        updateShakeListener()
    }

    /** Écran éteint, le téléphone s'endort et n'envoie plus les mouvements : on le garde éveillé 30 s. */
    private fun keepAwakeForShake() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LivresAudio:secousse").apply {
            setReferenceCounted(false)
            acquire(SleepTimer.SHAKE_RESUME_MS + 1_000)      // se relâche tout seul après 31 s
        }
    }

    // ------------------------------------------------------------------
    // Secousse : relance le minuteur, ou reprend la lecture juste après l'arrêt
    // ------------------------------------------------------------------

    private val sensors by lazy { getSystemService(SENSOR_SERVICE) as SensorManager }
    private var shakeOn = false
    private var lastShake = 0L

    /** L'accéléromètre n'est écouté que quand c'est utile (économie de batterie). */
    private fun updateShakeListener() {
        val want = SleepTimer.endAt > 0 || SleepTimer.stoppedAt > 0
        if (want == shakeOn) return
        val accel = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        if (want) sensors.registerListener(shakeListener, accel, SensorManager.SENSOR_DELAY_UI)
        else sensors.unregisterListener(shakeListener)
        shakeOn = want
    }

    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            // Force en "g" : 1 = téléphone immobile (seulement la pesanteur)
            val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) /
                SensorManager.GRAVITY_EARTH
            val now = SystemClock.elapsedRealtime()
            if (g > 1.35f && now - lastShake > 1_500) {
                lastShake = now
                handler.post { onShake() }
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun onShake() {
        when {
            SleepTimer.endAt > 0 -> {
                val wasFading = SleepTimer.remainingMs() < SleepTimer.FADE_MS
                SleepTimer.restart()
                player.volume = 1f
                if (wasFading) beep()                    // "minuteur relancé"
            }
            SleepTimer.stoppedAt > 0 -> {
                // Le minuteur vient d'arrêter la lecture : on reprend (10 s avant, minuteur relancé)
                SleepTimer.stoppedAt = 0
                beep()
                player.play()
            }
        }
    }

    private fun beep() {
        ignoreOthersUntil = SystemClock.elapsedRealtime() + 3_000   // notre bip n'est pas "une autre appli"
        try {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 250)
            handler.postDelayed({ tone.release() }, 600)
        } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        if (shakeOn) sensors.unregisterListener(shakeListener)
        audioManager.unregisterAudioPlaybackCallback(playbackWatcher)
        wakeLock?.let { if (it.isHeld) it.release() }
        releaseBoost()
        save()
        flushStats()
        Widget.update(this, false, null)
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
