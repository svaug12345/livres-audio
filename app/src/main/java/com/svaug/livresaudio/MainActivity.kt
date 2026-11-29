package com.svaug.livresaudio

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.RenderEffect
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.svaug.livresaudio.databinding.ActivityMainBinding
import java.util.Locale

/** L'écran du lecteur (inspiré de Smart AudioBook Player). */
class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private var controllerFuture: ListenableFuture<MediaController>? = null
    /** La "télécommande" du service de lecture (null tant qu'on n'est pas connecté). */
    private var controller: MediaController? = null
    private var book: Book? = null
    private var pendingBookId: String? = null
    private var pendingRestart = false
    private var userSeeking = false
    private var autoOpenedLibrary = false
    private val ui = Handler(Looper.getMainLooper())

    /** Retour de la bibliothèque : le livre choisi. */
    private val pickBook = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val id = r.data?.getStringExtra(LibraryActivity.EXTRA_BOOK_ID) ?: return@registerForActivityResult
        val restart = r.data?.getBooleanExtra(LibraryActivity.EXTRA_RESTART, false) ?: false
        if (controller != null) openBook(id, play = true, restart = restart)
        else { pendingBookId = id; pendingRestart = restart }   // traité dès la connexion
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        padForSystemBars(b.content)
        padForSystemBars(b.lockOverlay)

        // Flou de la jaquette en fond (disponible à partir d'Android 12)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.bgCover.setRenderEffect(RenderEffect.createBlurEffect(80f, 80f, Shader.TileMode.CLAMP))
        }

        // Android 13+ : demander l'autorisation d'afficher la notification de lecture
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)

        SleepTimer.init(this)
        setupButtons()
    }

    // ------------------------------------------------------------------
    // Connexion au service de lecture
    // ------------------------------------------------------------------

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            controller = future.get().also { it.addListener(playerListener) }
            onConnected()
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        ui.removeCallbacks(tickUi)
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }   // le service, lui, continue de jouer
        controller = null
        super.onStop()
    }

    private fun onConnected() {
        val c = controller ?: return
        // 1) Un livre vient d'être choisi dans la bibliothèque
        pendingBookId?.let { id ->
            pendingBookId = null
            openBook(id, play = true, restart = pendingRestart)
        }
        if (c.mediaItemCount > 0) {
            // 2) Le service joue déjà quelque chose : on l'affiche
            book = Library.find(this, bookIdOf(c))
        } else {
            // 3) Rien en cours : on recharge le dernier livre écouté (sans lancer la lecture)
            val last = Library.find(this, Store.currentBookId(this))
            if (last != null) openBook(last.id, play = false)
            else if (!autoOpenedLibrary) { autoOpenedLibrary = true; openLibrary() }
        }
        refreshAll()
        ui.post(tickUi)
        // Calcule en arrière-plan les durées manquantes (pour le temps restant du livre)
        Library.computeDurationsAsync(this) {
            runOnUiThread { book = Library.find(this, book?.id); updatePosition() }
        }
    }

    /** Ré-affiche tout quand l'état du lecteur change (piste, lecture/pause, vitesse…). */
    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refreshAll()
    }

    private fun bookIdOf(c: Player): String? =
        c.currentMediaItem?.mediaId?.substringBeforeLast("::")?.takeIf { it.isNotEmpty() }

    // ------------------------------------------------------------------
    // Ouvrir un livre
    // ------------------------------------------------------------------

    private fun openBook(id: String, play: Boolean, restart: Boolean = false) {
        val c = controller ?: run { pendingBookId = id; pendingRestart = restart; return }
        val bk = Library.find(this, id) ?: return

        // Même livre que celui en cours : on reprend simplement
        if (bookIdOf(c) == bk.id && c.mediaItemCount > 0) {
            if (restart) c.seekTo(0, 0)
            if (play) c.play()
            book = bk
            refreshAll()
            return
        }

        saveCurrent()   // on mémorise où on en était dans l'ancien livre
        var p = Store.progress(this, bk.id)
        if (p.finished || restart) p = Progress(speed = p.speed)   // livre fini : on recommence au début

        val artwork = bk.cover?.let(Uri::parse)
        val items = bk.tracks.mapIndexed { i, t ->
            MediaItem.Builder()
                .setMediaId("${bk.id}::$i")
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(t.uri)).build())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(t.name)               // affiché dans la notification
                        .setArtist(bk.displayTitle)
                        .setAlbumTitle(bk.displayTitle)
                        .setArtworkUri(artwork)         // jaquette dans la notification / écran verrouillé
                        .build()
                )
                .build()
        }
        c.setMediaItems(items, p.index.coerceIn(0, items.size - 1), p.position)
        c.setPlaybackSpeed(p.speed)
        c.prepare()
        if (play) c.play()

        book = bk
        Store.setCurrentBookId(this, bk.id)
        refreshAll()
    }

    private fun saveCurrent() {
        val c = controller ?: return
        val id = bookIdOf(c) ?: return
        Store.saveProgress(
            this, id,
            Progress(
                index = c.currentMediaItemIndex,
                position = c.currentPosition,
                duration = c.duration.takeIf { it != C.TIME_UNSET } ?: 0L,
                speed = c.playbackParameters.speed,
                finished = c.playbackState == Player.STATE_ENDED,
            ),
        )
    }

    private fun openLibrary() {
        saveCurrent()
        pickBook.launch(Intent(this, LibraryActivity::class.java).putExtra(LibraryActivity.EXTRA_CURRENT, book?.id))
    }

    // ------------------------------------------------------------------
    // Boutons
    // ------------------------------------------------------------------

    private fun setupButtons() {
        b.btnLibrary.setOnClickListener { openLibrary() }
        b.btnPlay.setOnClickListener { togglePlay() }
        b.coverBox.setOnClickListener { togglePlay() }
        b.btnPrev.setOnClickListener { controller?.let { if (it.hasPreviousMediaItem()) it.seekToPreviousMediaItem() else it.seekTo(0) } }
        b.btnNext.setOnClickListener { controller?.let { if (it.hasNextMediaItem()) it.seekToNextMediaItem() } }
        b.btnBack60.setOnClickListener { seekBy(-60_000) }
        b.btnBack10.setOnClickListener { seekBy(-10_000) }
        b.btnFwd10.setOnClickListener { seekBy(10_000) }
        b.btnFwd60.setOnClickListener { seekBy(60_000) }
        b.txtTrack.setOnClickListener { showTrackList() }
        b.btnSpeed.setOnClickListener { showSpeedDialog() }
        b.btnTimer.setOnClickListener { showTimerDialog() }
        b.btnLock.setOnClickListener { setLocked(true) }
        b.btnUnlock.setOnClickListener { setLocked(false) }
        b.btnMore.setOnClickListener { showMoreMenu(it) }

        b.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) updateTimes(progress.toLong(), s.max.toLong())
            }
            override fun onStartTrackingTouch(s: SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(s: SeekBar) {
                userSeeking = false
                controller?.seekTo(s.progress.toLong())
            }
        })
    }

    private fun togglePlay() {
        val c = controller ?: return
        if (c.mediaItemCount == 0) { openLibrary(); return }
        if (c.isPlaying) {
            c.pause()
        } else {
            if (c.playbackState == Player.STATE_ENDED) c.seekTo(0, 0)   // livre terminé : on recommence
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    /** Avance / recule de "ms" ; en dépassant la fin, on passe au fichier suivant. */
    private fun seekBy(ms: Long) {
        val c = controller ?: return
        val dur = c.duration.takeIf { it != C.TIME_UNSET } ?: return
        val target = c.currentPosition + ms
        when {
            target < 0 -> c.seekTo(0)
            target > dur && c.hasNextMediaItem() -> c.seekTo(c.currentMediaItemIndex + 1, target - dur)
            else -> c.seekTo(target.coerceAtMost(dur))
        }
    }

    /** Liste des fichiers du livre : un appui pour y aller. */
    private fun showTrackList() {
        val c = controller ?: return
        val bk = book ?: return
        val names = bk.tracks.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(bk.displayTitle)
            .setSingleChoiceItems(names, c.currentMediaItemIndex) { d, which ->
                c.seekTo(which, 0)
                c.play()
                d.dismiss()
            }
            .setNegativeButton("Fermer", null)
            .show()
    }

    private fun showSpeedDialog() {
        val c = controller ?: return
        val speeds = floatArrayOf(0.75f, 0.9f, 1.0f, 1.1f, 1.2f, 1.25f, 1.3f, 1.4f, 1.5f, 1.75f, 2.0f, 2.5f)
        val labels = speeds.map { speedLabel(it) }.toTypedArray()
        val current = speeds.indexOfFirst { kotlin.math.abs(it - c.playbackParameters.speed) < 0.01f }
        AlertDialog.Builder(this)
            .setTitle("Vitesse de lecture")
            .setSingleChoiceItems(labels, current) { d, which ->
                c.setPlaybackSpeed(speeds[which])     // sauvegardée par livre par le service
                d.dismiss()
            }
            .show()
    }

    /**
     * Minuteur : la durée choisie est mémorisée et relancée à chaque lecture.
     * Secouer le téléphone relance le décompte (bip si on était dans la dernière minute).
     */
    private fun showTimerDialog() {
        val minutes = intArrayOf(5, 10, 15, 20, 30, 45, 60, 90)
        val labels = mutableListOf("Désactiver")
        labels += minutes.map { "$it min" }
        labels += "Fin du fichier en cours"
        val checked = when {
            SleepTimer.endOfTrack -> labels.size - 1
            SleepTimer.armedMinutes > 0 -> minutes.indexOf(SleepTimer.armedMinutes).let { if (it >= 0) it + 1 else -1 }
            else -> 0
        }
        val playing = controller?.playWhenReady == true
        AlertDialog.Builder(this)
            .setTitle("Minuteur (relancé à chaque lecture, secouer = relancer)")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, which ->
                when (which) {
                    0 -> SleepTimer.disarm(this)
                    labels.size - 1 -> SleepTimer.armEndOfTrack(this)
                    else -> SleepTimer.arm(this, minutes[which - 1], playing)
                }
                updateTimerLabel()
                d.dismiss()
            }
            .show()
    }

    private fun showMoreMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, "Recommencer le livre")
        menu.menu.add(0, 2, 1, "Liste des fichiers")
        menu.menu.add(0, 3, 2, "Bibliothèque")
        menu.menu.add(0, 4, 3, "À propos")
        menu.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> controller?.let { c -> c.seekTo(0, 0); c.play() }
                2 -> showTrackList()
                3 -> openLibrary()
                4 -> AlertDialog.Builder(this)
                    .setTitle(getString(R.string.app_name))
                    .setMessage("Version ${BuildConfig.VERSION_NAME}\n\nUn sous-dossier = un livre ou une série.\nLa position est mémorisée pour chaque livre.")
                    .setPositiveButton("OK", null)
                    .show()
            }
            true
        }
        menu.show()
    }

    /** Verrouillage : un voile bloque tous les appuis, sauf le cadenas pour déverrouiller. */
    private fun setLocked(locked: Boolean) {
        b.lockOverlay.visibility = if (locked) View.VISIBLE else View.GONE
        if (locked) Toast.makeText(this, "Écran verrouillé : touche le cadenas pour déverrouiller", Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------
    // Affichage
    // ------------------------------------------------------------------

    private fun refreshAll() {
        val c = controller
        val bk = book
        b.txtBook.text = bk?.displayTitle ?: "Aucun livre — touche ☰ pour choisir"
        if (b.cover.tag != "${bk?.cover}@1000") {          // ne recharge la jaquette que si elle change
            Covers.load(this, bk?.cover, b.cover, 1000)
            Covers.load(this, bk?.cover, b.bgCover, 200)
            if (bk?.cover == null) b.bgCover.setImageDrawable(null)
        }
        val playing = c?.isPlaying == true
        b.btnPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        b.coverPlayIcon.visibility = if (playing || bk == null) View.GONE else View.VISIBLE
        b.btnSpeed.text = speedLabel(c?.playbackParameters?.speed ?: 1f)
        b.txtTrack.text = c?.currentMediaItem?.mediaMetadata?.title ?: ""
        updatePosition()
    }

    /** Rafraîchit position, barres et minuteur toutes les 0,5 s. */
    private val tickUi = object : Runnable {
        override fun run() {
            updatePosition()
            updateTimerLabel()
            ui.postDelayed(this, 500)
        }
    }

    private fun updatePosition() {
        val c = controller ?: return
        val bk = book
        val dur = c.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        val pos = c.currentPosition
        if (!userSeeking) {
            b.seek.max = dur.toInt().coerceAtLeast(1)
            b.seek.progress = pos.toInt()
            updateTimes(pos, dur)
        }
        if (bk != null && c.mediaItemCount > 0) {
            val p = Progress(c.currentMediaItemIndex, pos, dur, finished = c.playbackState == Player.STATE_ENDED)
            val n = bk.tracks.size
            b.bookProgress.progress = (bk.fraction(p) * 1000).toInt()
            val done = if (p.finished) n.toDouble() else p.filesDone()
            b.txtFiles.text = String.format(Locale.FRANCE, "Lecture %.1f de %d fichiers", done, n)
            // Temps restant dans le livre, ajusté à la vitesse de lecture
            val left = bk.remainingMs(p)
            val speed = c.playbackParameters.speed
            b.txtBookLeft.text = when {
                left < 0 -> "Calcul de la durée du livre…"
                kotlin.math.abs(speed - 1f) < 0.01f -> "Reste ${formatHours(left)} sur ${formatHours(bk.totalMs)}"
                else -> "Reste ${formatHours((left / speed).toLong())} à ${speedLabel(speed)} (${formatHours(left)} à 1x)"
            }
        } else {
            b.bookProgress.progress = 0
            b.txtFiles.text = ""
            b.txtBookLeft.text = ""
        }
    }

    private fun updateTimes(pos: Long, dur: Long) {
        b.txtElapsed.text = formatTime(pos)
        b.txtRemaining.text = "-" + formatTime(dur - pos)
    }

    private fun updateTimerLabel() {
        // En cours : temps restant ; en attente de lecture : durée mémorisée
        b.txtTimer.text = when {
            SleepTimer.endAt > 0 -> formatTime(SleepTimer.remainingMs())
            SleepTimer.endOfTrack -> "fin fichier"
            SleepTimer.armedMinutes > 0 -> "${SleepTimer.armedMinutes} min"
            else -> ""
        }
        val active = SleepTimer.endAt > 0 || SleepTimer.endOfTrack || SleepTimer.armedMinutes > 0
        b.btnTimer.setColorFilter(ContextCompat.getColor(this, if (active) R.color.accent else R.color.text))
    }

    /** 1.0 → "1.0x", 1.25 → "1.25x" (2 décimales seulement si nécessaire). */
    private fun speedLabel(s: Float): String {
        val oneDecimal = kotlin.math.abs(s * 10 - Math.round(s * 10)) < 0.01f
        return String.format(Locale.US, if (oneDecimal) "%.1fx" else "%.2fx", s)
    }
}

/** Ajoute des marges pour ne pas passer sous la barre d'état / de navigation (Android 15+). */
fun padForSystemBars(v: View) {
    val l = v.paddingLeft; val t = v.paddingTop; val r = v.paddingRight; val bt = v.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(v) { view, insets ->
        val s = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        view.setPadding(l + s.left, t + s.top, r + s.right, bt + s.bottom)
        insets
    }
}
