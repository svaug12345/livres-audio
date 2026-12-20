package com.svaug.livresaudio

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.android.material.snackbar.BaseTransientBottomBar
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture
import com.svaug.livresaudio.databinding.ActivityMainBinding
import java.util.Locale
import kotlin.math.abs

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

    /** Vitesses proposées (volontairement peu nombreuses). */
    private val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    /** Retour de la bibliothèque : le livre choisi. */
    private val pickBook = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val id = r.data?.getStringExtra(LibraryActivity.EXTRA_BOOK_ID) ?: return@registerForActivityResult
        NightBook.userChose(id)          // choix fait à la main : le livre de nuit ne le remplace pas
        val restart = r.data?.getBooleanExtra(LibraryActivity.EXTRA_RESTART, false) ?: false
        // On charge le livre SANS lancer la lecture : le son d'une autre appli n'est pas coupé
        if (controller != null) openBook(id, play = false, restart = restart)
        else { pendingBookId = id; pendingRestart = restart }   // traité dès la connexion
    }

    /** Choix d'un fichier EPUB à la main (quand il n'est pas dans le dossier du livre). */
    private var epubFor: Book? = null
    private val pickEpub = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val bk = epubFor ?: return@registerForActivityResult
        if (uri != null) importEpub(bk, uri)
    }

    /** Dictée vocale (doit être créée avec l'écran). */
    private val dictation = Dictation(this)

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        padForSystemBars(b.content)

        // Flou de la jaquette en fond (Android 12+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.bgCover.setRenderEffect(RenderEffect.createBlurEffect(80f, 80f, Shader.TileMode.CLAMP))
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)

        SleepTimer.init(this)
        VolumeBoost.init(this)
        setupButtons()
        updateBoost()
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
        SummaryJobs.listener = null      // un résumé qui finit maintenant sera annoncé au retour
        stopSummaryPulse()
        summaryIconState = ""            // force le redessin des étoiles au retour
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }   // le service, lui, continue
        controller = null
        super.onStop()
    }

    private fun onConnected() {
        val c = controller ?: return
        pendingBookId?.let { id ->
            pendingBookId = null
            openBook(id, play = false, restart = pendingRestart)
        }
        if (c.mediaItemCount > 0) {
            book = Library.find(this, Playback.bookIdOf(c.currentMediaItem))
        } else {
            // Rien de chargé : dernier livre écouté, ou livre de nuit si l'option le demande
            val lastId = Store.currentBookId(this)
            val nightId = NightBook.bookToResume(this, lastId)
            val last = Library.find(this, nightId ?: lastId)
            if (last != null) openBook(last.id, play = false, remember = nightId == null)
            else if (!autoOpenedLibrary) { autoOpenedLibrary = true; openLibrary() }
        }
        refreshAll()
        ui.post(tickUi)
        SummaryJobs.listener = { onSummaryDone(it) }   // annonce aussi un résumé fini pendant l'absence
        // Durées manquantes calculées en arrière-plan (pour le temps restant)
        Library.computeDurationsAsync(this) {
            runOnUiThread { book = Library.find(this, book?.id); updatePosition() }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            // Le service a pu changer de livre tout seul (option « Livre de nuit ») :
            // l'écran suit le livre réellement chargé.
            val id = Playback.bookIdOf(player.currentMediaItem)
            if (id != null && id != book?.id) book = Library.find(this@MainActivity, id) ?: book
            refreshAll()
        }
    }

    // ------------------------------------------------------------------
    // Ouvrir un livre
    // ------------------------------------------------------------------

    /** [remember] = false : ne pas en faire le « livre en cours » (cas du livre de nuit ouvert automatiquement). */
    private fun openBook(id: String, play: Boolean, restart: Boolean = false, remember: Boolean = true) {
        val c = controller ?: run { pendingBookId = id; pendingRestart = restart; return }
        val bk = Library.find(this, id) ?: return

        if (Playback.bookIdOf(c.currentMediaItem) == bk.id && c.mediaItemCount > 0) {
            if (restart) c.seekTo(0, 0)
            if (play) c.play()            // le service recule de 10 s tout seul après une pause
            book = bk
            refreshAll()
            return
        }

        saveCurrent()
        // Le lecteur garde son état "en lecture" quand on remplace les fichiers :
        // si l'ancien livre jouait, le nouveau démarrerait tout seul. On met donc en pause d'abord.
        if (!play) c.pause()
        var p = Store.progress(this, bk.id)
        if (p.finished || restart) p = Progress(speed = p.speed)
        val items = Playback.mediaItems(this, bk)
        // Reprise 10 s avant l'endroit où on s'était arrêté
        val start = (p.position - Playback.RESUME_REWIND_MS).coerceAtLeast(0)
        c.setMediaItems(items, p.index.coerceIn(0, items.size - 1), start)
        c.setPlaybackSpeed(p.speed)
        c.prepare()
        if (play) c.play()

        book = bk
        if (remember) Store.setCurrentBookId(this, bk.id)
        refreshAll()
    }

    private fun saveCurrent() {
        val c = controller ?: return
        val id = Playback.bookIdOf(c.currentMediaItem) ?: return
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
        // Appui long sur ⏮ ou ⏭ : liste des fichiers pour sauter directement à l'un d'eux
        // (remplace l'ancien chevron à côté du nom du fichier).
        b.btnPrev.setOnLongClickListener { showTrackList(); true }
        b.btnNext.setOnLongClickListener { showTrackList(); true }
        b.btnSpeed.setOnClickListener { showSpeedDialog() }
        b.btnTimer.setOnClickListener { showTimerDialog() }
        b.txtTimer.setOnClickListener { showTimerDialog() } // le temps remplace la lune quand le minuteur tourne
        // Marque-page : appui = en poser un à l'endroit actuel, appui long = la liste
        b.btnBookmark.setOnClickListener { addBookmark() }
        b.btnBookmark.setOnLongClickListener { showBookmarks(); true }
        // Résumé IA, même logique que le marque-page :
        // appui = résumé de tout ce qui a été écouté, appui long = résumé du dernier chapitre.
        // (Si un résumé est déjà enregistré, summary() l'affiche tout de suite sans rappeler l'IA ;
        // sinon il se prépare en arrière-plan, et les étoiles changent de couleur : voir updateSummaryIcon.)
        b.btnSummary.setOnClickListener { summaryHere(whole = true) }
        b.btnSummary.setOnLongClickListener { summaryHere(whole = false); true }
        b.btnMore.setOnClickListener { showMoreMenu() }
        // Appui sur le nom du fichier = détails techniques et qualité du fichier (voir FileInfo.kt)
        b.txtTrack.setOnClickListener { showFileInfo() }
        b.btnBoost.setOnClickListener {
            // Palier suivant ; le service l'applique dans la seconde
            val db = VolumeBoost.next(this)
            android.widget.Toast.makeText(this, if (db == 0) "Volume normal" else "Sur-volume +$db dB", android.widget.Toast.LENGTH_SHORT).show()
            updateBoost()
        }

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
            if (c.playbackState == Player.STATE_ENDED) c.seekTo(0, 0)
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    /** Avance / recule de "ms" en traversant les chapitres : avant le début → fichier précédent, après la fin → fichier suivant. */
    private fun seekBy(ms: Long) {
        val c = controller ?: return
        val bk = book
        val current = c.currentMediaItemIndex

        // Durée d'un fichier : celle donnée par le lecteur pour le fichier en cours,
        // sinon celle connue dans la bibliothèque, sinon la durée moyenne des fichiers connus.
        val known = bk?.tracks?.map { it.duration }?.filter { it > 0 } ?: emptyList()
        val average = if (known.isEmpty()) 0L else known.sum() / known.size
        fun durationOf(i: Int): Long {
            if (i == current) c.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { return it }
            return bk?.tracks?.getOrNull(i)?.duration?.takeIf { it > 0 } ?: average
        }

        var index = current
        var pos = c.currentPosition + ms

        // Recul : si on passe sous 0, on continue dans le fichier précédent (et ainsi de suite)
        while (pos < 0 && index > 0) {
            val d = durationOf(index - 1)
            if (d <= 0) { pos = 0; break }          // durée inconnue : on s'arrête au début du fichier
            index--
            pos += d
        }
        if (pos < 0) pos = 0                         // tout début du livre

        // Avance : si on dépasse la fin du fichier, on continue dans le suivant
        while (true) {
            val d = durationOf(index)
            if (d <= 0 || pos < d) break
            if (index >= c.mediaItemCount - 1) { pos = d; break }   // fin du livre
            pos -= d
            index++
        }

        if (index == current) c.seekTo(pos) else c.seekTo(index, pos)
    }

    /** Appui sur le nom du fichier : liste des fichiers du livre. */
    private fun showTrackList() {
        val c = controller ?: return
        val bk = book ?: return
        AlertDialog.Builder(this)
            .setTitle(bk.displayTitle)
            .setSingleChoiceItems(bk.tracks.map { it.name }.toTypedArray(), c.currentMediaItemIndex) { d, which ->
                c.seekTo(which, 0)
                c.play()
                d.dismiss()
            }
            .setNegativeButton("Fermer", null)
            .show()
    }

    private fun showSpeedDialog() {
        val c = controller ?: return
        val current = speeds.indexOfFirst { abs(it - c.playbackParameters.speed) < 0.01f }
        AlertDialog.Builder(this)
            .setTitle("Vitesse de lecture")
            .setSingleChoiceItems(speeds.map { speedLabel(it) }.toTypedArray(), current) { d, which ->
                c.setPlaybackSpeed(speeds[which])     // mémorisée par livre par le service
                d.dismiss()
            }
            .show()
    }

    /**
     * Minuteur : durée mémorisée et relancée à chaque lecture.
     * Secouer = relancer ; juste après l'arrêt, secouer = reprendre la lecture.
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
            .setTitle("Minuteur de sommeil")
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

    // ------------------------------------------------------------------
    // Marque-pages
    // ------------------------------------------------------------------

    /** Pose un marque-page à la position actuelle (typiquement : en se couchant). */
    private fun addBookmark() {
        val c = controller ?: return
        val bk = book ?: run { openLibrary(); return }
        if (c.mediaItemCount == 0) return
        val bm = Store.Bookmark(
            index = c.currentMediaItemIndex,
            position = c.currentPosition,
            track = c.currentMediaItem?.mediaMetadata?.title?.toString() ?: "",
            time = System.currentTimeMillis(),
        )
        Store.addBookmark(this, bk.id, bm)
        android.widget.Toast.makeText(
            this, "🔖 Marque-page posé à ${bookmarkWhere(bk, bm)}\n(appui long pour la liste)",
            android.widget.Toast.LENGTH_SHORT,
        ).show()
        updateBookmarkIcon()
    }

    /**
     * Liste des marque-pages du livre, du plus récent au plus ancien.
     * Appui = y aller (sans lancer la lecture : on appuie sur ▶ quand on est prêt).
     * Appui long = supprimer celui-ci.
     */
    private fun showBookmarks() {
        val c = controller ?: return
        val bk = book ?: return
        val list = Store.bookmarks(this, bk.id)
        val builder = AlertDialog.Builder(this).setTitle("🔖 Marque-pages")
        if (list.isEmpty()) {
            builder.setMessage("Aucun marque-page pour ce livre.\n\nTouche 🔖 en haut de l'écran pour en poser un, par exemple au moment de t'endormir.")
        } else {
            // Liste "aérée" : chaque marque-page dans sa propre ligne avec de l'espace
            // au-dessus et en dessous, et un trait fin entre deux marque-pages.
            val labels = list.map { bookmarkLabel(bk, it) }
            val adapter = object : android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
                override fun getView(pos: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                    val v = super.getView(pos, convertView, parent) as android.widget.TextView
                    val h = Ui.dp(this@MainActivity, 24)       // marge gauche/droite
                    val vert = Ui.dp(this@MainActivity, 14)    // espace au-dessus / en dessous
                    v.setPadding(h, vert, h, vert)
                    v.setLineSpacing(Ui.dp(this@MainActivity, 4).toFloat(), 1f)  // air entre la date et le minutage
                    return v
                }
            }
            builder.setAdapter(adapter) { _, which ->
                val bm = list[which]
                saveCurrent()
                c.seekTo(bm.index.coerceIn(0, (c.mediaItemCount - 1).coerceAtLeast(0)), bm.position)
                android.widget.Toast.makeText(this, "Retour au marque-page. Appuie sur ▶ pour écouter.", android.widget.Toast.LENGTH_SHORT).show()
            }
            builder.setNeutralButton("Tout effacer") { _, _ ->
                AlertDialog.Builder(this)
                    .setMessage("Effacer les ${list.size} marque-pages de ce livre ?")
                    .setPositiveButton("Effacer") { _, _ -> Store.clearBookmarks(this, bk.id); updateBookmarkIcon() }
                    .setNegativeButton("Annuler", null)
                    .show()
            }
        }
        builder.setPositiveButton("Poser ici") { _, _ -> addBookmark() }
        builder.setNegativeButton("Fermer", null)
        val dlg = builder.show()
        // Séparateur discret entre les marque-pages
        dlg.listView?.apply {
            divider = android.graphics.drawable.ColorDrawable(0x33FFFFFF)   // blanc à 20 % d'opacité
            dividerHeight = Ui.dp(this@MainActivity, 1)
        }
        // Appui long sur une ligne = supprimer ce marque-page
        dlg.listView?.setOnItemLongClickListener { _, _, pos, _ ->
            Store.removeBookmark(this, bk.id, list[pos])
            updateBookmarkIcon()
            dlg.dismiss()
            showBookmarks()   // on rouvre la liste à jour
            true
        }
    }

    /**
     * Où se trouve le marque-page, sans le nom du chapitre : "42 % · 3:12:05".
     * Le minutage est compté depuis le début du LIVRE (fichiers précédents + position
     * dans le fichier), pas depuis le début du chapitre : sinon, sans le nom du chapitre,
     * "12:30" ne voudrait rien dire.
     */
    private fun bookmarkWhere(bk: Book, bm: Store.Bookmark): String {
        val pct = Claude.percent(bk, bm.index, bm.position)   // % du livre entier
        val elapsed = bk.elapsedMs(Progress(index = bm.index, position = bm.position))
        return "$pct % · ${formatTime(elapsed)}"
    }

    /** "Hier 23:05" / "Aujourd'hui 08:12" / "27/11 22:40", puis le % et le minutage. */
    private fun bookmarkLabel(bk: Book, bm: Store.Bookmark): String {
        val cal = java.util.Calendar.getInstance()
        val today = cal.get(java.util.Calendar.DAY_OF_YEAR) to cal.get(java.util.Calendar.YEAR)
        cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
        val yesterday = cal.get(java.util.Calendar.DAY_OF_YEAR) to cal.get(java.util.Calendar.YEAR)
        cal.timeInMillis = bm.time
        val day = cal.get(java.util.Calendar.DAY_OF_YEAR) to cal.get(java.util.Calendar.YEAR)
        val hour = java.text.SimpleDateFormat("HH:mm", Locale.FRANCE).format(java.util.Date(bm.time))
        val date = when (day) {
            today -> "Aujourd'hui $hour"
            yesterday -> "Hier $hour"
            else -> java.text.SimpleDateFormat("d/MM HH:mm", Locale.FRANCE).format(java.util.Date(bm.time))
        }
        return "$date\n${bookmarkWhere(bk, bm)}"
    }

    /** Icône 🔖 en teal quand le livre a au moins un marque-page. */
    private fun updateBookmarkIcon() {
        val has = book?.let { Store.bookmarks(this, it.id).isNotEmpty() } == true
        b.btnBookmark.setColorFilter(ContextCompat.getColor(this, if (has) R.color.accent else R.color.text))
    }

    /** Détails du fichier en cours : format, débit, fréquence, taille… et note de qualité. */
    private fun showFileInfo() {
        val bk = book ?: return
        FileInfo.show(this, bk, controller?.currentMediaItemIndex ?: 0, controller)
    }

    /** Menu ⋮ : options rangées par groupes (ce livre / IA / appli), séparés par un trait. */
    private fun showMoreMenu() {
        val bk = book
        val c = controller
        val refresh = { book = Library.find(this, bk?.id); refreshAll() }
        val groups = mutableListOf<Pair<String, List<Opt>>>()
        if (bk != null) {
            groups += "Ce livre" to listOf(
                Opt("🔖  Marque-pages") { showBookmarks() },
                Opt("ℹ️  Infos du fichier (qualité)") { showFileInfo() },
            ) +
                BookActions.presentation(this, bk, refresh)
            val index = c?.currentMediaItemIndex ?: 0
            val pos = c?.currentPosition ?: 0L
            groups += "IA" to listOf(
                Opt("🎬  Donne-moi envie (pitch)") { BookActions.pitch(this, bk) },
                Opt("💬  Poser une question  🎤") { BookActions.askQuestion(this, bk, index, pos, dictation) },
                Opt("📖  Résumé de ce que j'ai écouté") { summary(bk, index, pos, whole = true) },
                Opt("🔖  Résumé du dernier chapitre") { summary(bk, index, pos, whole = false) },
                Opt("👥  Personnages") {
                    startActivity(Intent(this, CharactersActivity::class.java)
                        .putExtra(CharactersActivity.EXTRA_BOOK_ID, bk.id)
                        .putExtra(CharactersActivity.EXTRA_TRACK, index)
                        .putExtra(CharactersActivity.EXTRA_POS, pos))
                },
                Opt("✨  Que écouter ensuite ?") { BookActions.recommend(this, bk) },
            )
            groups += "Livre numérique" to ebookOptions(bk)
        }
        groups += "Appli" to listOf(
            Opt("📊  Statistiques") { startActivity(Intent(this, StatsActivity::class.java)) },
            Opt("⚙️  Réglages (IA, NAS)") { startActivity(Intent(this, SettingsActivity::class.java)) },
            Opt("ℹ️  À propos") {
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.app_name))
                    .setMessage(
                        "Version ${BuildConfig.VERSION_NAME}\n\n" +
                            "• Un dossier = un livre, une série ou un film ; en stand-up, un fichier = un spectacle.\n" +
                            "• La lecture reprend 10 s avant l'arrêt.\n" +
                            "• ✨ : un appui résume ce que tu as écouté, un appui long résume le dernier chapitre. Étoiles dorées = résumé à jour, clignotantes = en préparation.\n" +
                            "• 🔖 : un appui pose un marque-page, un appui long affiche la liste.\n" +
                            "• 🔍 dans la bibliothèque : cherche un titre ou un nom de fichier.\n" +
                            "• Minuteur : secoue pour le relancer ; juste après l'arrêt, secoue pour reprendre."
                    )
                    .setPositiveButton("OK", null)
                    // Vérification des mises à jour (Play Store ou GitHub), faite par l'écran Réglages
                    .setNeutralButton("🔄 Mises à jour") { _, _ ->
                        startActivity(Intent(this, SettingsActivity::class.java)
                            .putExtra(SettingsActivity.EXTRA_CHECK_UPDATES, true))
                    }
                    .show()
            },
        )
        OptionsSheet.show(this, bk?.displayTitle ?: getString(R.string.app_name), groups)
    }

    // ------------------------------------------------------------------
    // Livre numérique (EPUB) : texte du livre pour les résumés, le suivi, le recalage
    // ------------------------------------------------------------------

    /** Options du menu ⋮ → « Livre numérique ». */
    private fun ebookOptions(bk: Book): List<Opt> {
        fun open(mode: String) = startActivity(Intent(this, EbookTextActivity::class.java)
            .putExtra(EbookTextActivity.EXTRA_BOOK_ID, bk.id)
            .putExtra(EbookTextActivity.EXTRA_MODE, mode))
        if (!Ebook.has(this, bk)) return listOf(Opt("📚  Associer le livre numérique (EPUB)") { findOrPickEpub(bk) })
        return listOf(
            Opt("📖  Suivre la lecture") { open(EbookTextActivity.FOLLOW) },
            Opt("😴  Où je me suis endormi ?") { open(EbookTextActivity.RESUME) },
            Opt("🎯  Recaler le texte") { open(EbookTextActivity.CALIBRATE) },
            Opt("📚  Livre numérique associé…") { showEbookInfo(bk) },
        )
    }

    /** Cherche d'abord un .epub dans le dossier du livre ; sinon, ouvre le sélecteur de fichiers. */
    private fun findOrPickEpub(bk: Book) {
        android.widget.Toast.makeText(this, "Recherche d'un EPUB dans le dossier du livre…", android.widget.Toast.LENGTH_SHORT).show()
        val app = applicationContext
        Thread {
            val t = Ebook.autoImport(app, bk, force = true)
            runOnUiThread {
                if (t != null) epubDone(t)
                else {
                    epubFor = bk
                    // Certains gestionnaires de fichiers ne connaissent pas le type EPUB : on accepte aussi « octet-stream »
                    runCatching { pickEpub.launch(arrayOf("application/epub+zip", "application/octet-stream")) }
                }
            }
        }.start()
    }

    /** Import d'un EPUB choisi à la main (lecture du fichier hors du fil principal). */
    private fun importEpub(bk: Book, uri: android.net.Uri) {
        val app = applicationContext
        // Nom du fichier, pour l'afficher ensuite (« Téléphone › Mon livre.epub »)
        val name = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: "fichier choisi"
        Thread {
            val r = runCatching {
                val input = app.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Fichier illisible.")
                Ebook.import(app, bk, input, "Téléphone › $name")
            }
            runOnUiThread {
                r.onSuccess { epubDone(it) }
                r.onFailure { android.widget.Toast.makeText(this, "EPUB impossible à lire : ${it.message}", android.widget.Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun epubDone(t: Ebook.Text) {
        val name = t.title.ifBlank { "Livre numérique" }
        AlertDialog.Builder(this)
            .setTitle("📚 $name")
            .setMessage("Associé : ${t.chapters.size} chapitres, environ ${"%,d".format(Locale.FRANCE, t.words)} mots.\n\n" +
                "Les résumés ✨ s'appuieront maintenant sur le texte. Dans ⋮ → Livre numérique : suivre la lecture, " +
                "retrouver où tu t'es endormi, et recaler si le texte est décalé par rapport à l'audio.")
            .setPositiveButton("OK", null)
            .show()
    }

    /** Infos sur l'EPUB associé, avec « Changer » et « Retirer ». */
    private fun showEbookInfo(bk: Book) {
        val t = Ebook.load(this, bk) ?: return
        val anchors = Ebook.anchors(this, bk).size
        AlertDialog.Builder(this)
            .setTitle("📚 ${t.title.ifBlank { "Livre numérique" }}")
            .setMessage("Source : ${t.source}\n${t.chapters.size} chapitres, environ ${"%,d".format(Locale.FRANCE, t.words)} mots.\n" +
                if (anchors == 0) "Pas encore recalé (correspondance audio = texte en %)." else "Recalé $anchors fois.")
            .setPositiveButton("Fermer", null)
            .setNeutralButton("Changer") { _, _ -> epubFor = bk; runCatching { pickEpub.launch(arrayOf("application/epub+zip", "application/octet-stream")) } }
            .setNegativeButton("Retirer") { _, _ -> Ebook.remove(this, bk); android.widget.Toast.makeText(this, "Livre numérique retiré.", android.widget.Toast.LENGTH_SHORT).show() }
            .show()
    }

    /**
     * Bouton ✨ du haut de l'écran : résumé à la position de lecture actuelle.
     * On lit l'endroit où on en est (fichier + position) dans le lecteur, puis on
     * réutilise summary(), la même fonction que les entrées du menu ⋮ → IA.
     */
    private fun summaryHere(whole: Boolean) {
        val bk = book ?: run {
            android.widget.Toast.makeText(this, "Ouvre d'abord un livre.", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val c = controller
        summary(bk, c?.currentMediaItemIndex ?: 0, c?.currentPosition ?: 0L, whole)
    }

    /** Panneau de résumé ouvert en ce moment (et de quel résumé il s'agit), pour mettre à jour son bouton ↻. */
    private var summaryPanel: AiTextSheet.Handle? = null
    private var summaryPanelFor: Pair<String, Boolean>? = null   // (livre, tout le livre ?)

    /**
     * Résumé de tout ce qui a été écouté (whole) ou du dernier chapitre.
     * - Déjà un résumé enregistré : on l'affiche tout de suite, MÊME si une mise à jour est en cours.
     * - Aucun résumé : on le demande à l'IA en arrière-plan, sans bloquer l'écran.
     */
    private fun summary(bk: Book, index: Int, pos: Long, whole: Boolean) {
        val running = SummaryJobs.isRunning(bk.id, whole)
        val saved = Store.summary(this, bk.id, whole)
        if (saved == null) {
            SummaryJobs.start(this, bk, index, pos, whole)      // sans effet si déjà en cours
            updateSummaryIcon()
            android.widget.Toast.makeText(this, "✨ Résumé en préparation : tu peux continuer à écouter.", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        SummaryJobs.markRead(bk.id, whole)
        val pct = Claude.percent(bk, index, pos)              // où on en est maintenant, en % du livre
        val date = java.text.SimpleDateFormat("d/MM à HH:mm", Locale.FRANCE).format(java.util.Date(saved.time))
        // « Tu as avancé » dès que le % a bougé d'au moins 1 point (ou de fichier, pour les anciens résumés)
        val advanced = if (saved.percent >= 0) pct > saved.percent else saved.index != index
        val moved = when {
            running -> "\nTu en es à $pct % : mise à jour en cours."
            advanced -> "\nTu en es à $pct % : ↻ pour mettre à jour."
            else -> ""
        }
        val at = if (saved.percent >= 0) "à ${saved.percent} % du livre" else "jusqu'à « ${saved.track} »"
        val panel = BookActions.showText(this, if (whole) "Jusqu'ici" else "Dernier chapitre",
            "Résumé $at (fait le $date)${if (Ebook.has(this, bk)) ", d'après le texte" else ""}.$moved\n\n${saved.text}",
            refresh = {
                // La lecture a pu avancer pendant qu'on lisait : on repart de la position du moment
                val (i, p) = positionIn(bk)
                SummaryJobs.start(this, bk, i, p, whole)
                summaryPanel?.setBusy(true)
                updateSummaryIcon()
            },
            keepOpen = true)
        panel.setBusy(running)
        summaryPanel = panel
        summaryPanelFor = bk.id to whole
        updateSummaryIcon()
    }

    /** Fichier + position actuels dans ce livre : dans le lecteur s'il y est chargé, sinon la position enregistrée. */
    private fun positionIn(bk: Book): Pair<Int, Long> {
        val c = controller
        if (c != null && Playback.bookIdOf(c.currentMediaItem) == bk.id) return c.currentMediaItemIndex to c.currentPosition
        val p = Store.progress(this, bk.id)
        return p.index to p.position
    }

    /** Un résumé vient de se terminer (ou d'échouer) en arrière-plan. */
    private fun onSummaryDone(d: SummaryJobs.Done) {
        updateSummaryIcon()
        val bk = Library.find(this, d.bookId) ?: return
        val open = { val (i, p) = positionIn(bk); summary(bk, i, p, d.whole) }
        val panel = summaryPanel?.takeIf { it.isShowing && summaryPanelFor == (d.bookId to d.whole) }
        when {
            // L'ancien résumé est ouvert : on ne coupe pas la lecture, seul le bouton change
            panel != null && d.error == null -> panel.setReady(open)
            panel != null -> {
                panel.setBusy(false)
                android.widget.Toast.makeText(this, "Résumé impossible : ${d.error}", android.widget.Toast.LENGTH_LONG).show()
            }
            d.error == null -> banner(
                if (d.whole) "✨ Résumé prêt (${d.percent} % du livre)" else "✨ Résumé du dernier chapitre prêt", "Lire", open)
            else -> banner("Résumé impossible : ${d.error}", "Réessayer") {
                val (i, p) = positionIn(bk)
                SummaryJobs.start(this, bk, i, p, d.whole)
                updateSummaryIcon()
            }
        }
    }

    /** Petit bandeau sous la barre du haut (pas en bas : il cacherait les boutons de lecture). Il disparaît tout seul. */
    private fun banner(text: String, action: String, onClick: () -> Unit) {
        val bar = Snackbar.make(b.root, text, 8000)
        bar.animationMode = BaseTransientBottomBar.ANIMATION_MODE_FADE
        bar.setTextMaxLines(5)
        bar.setBackgroundTint(ContextCompat.getColor(this, R.color.tealSoft))
        bar.setTextColor(ContextCompat.getColor(this, R.color.text))
        bar.setActionTextColor(ContextCompat.getColor(this, R.color.gold))
        bar.setAction(action) { onClick() }
        (bar.view.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.gravity = Gravity.TOP
            lp.topMargin = b.content.paddingTop + Ui.dp(this, 56)   // barre d'état + barre du haut (52dp)
            bar.view.layoutParams = lp
        }
        bar.show()
    }

    // ---------- Couleur des étoiles ✨ ----------

    private var summaryPulse: ObjectAnimator? = null
    private var summaryIconState = ""        // dernier état dessiné : évite de tout recalculer 2 fois par seconde

    /**
     * Étoiles ✨ du haut de l'écran :
     * - teal qui clignote doucement = un résumé se prépare ;
     * - dorées = résumé à jour (il correspond à l'endroit où on en est, ou il vient d'arriver) ;
     * - blanches = pas de résumé, ou on a avancé depuis.
     */
    private fun updateSummaryIcon() {
        val bk = book
        val pct = if (bk == null) 0 else positionIn(bk).let { (i, p) -> Claude.percent(bk, i, p) }
        val running = bk != null && (SummaryJobs.isRunning(bk.id, true) || SummaryJobs.isRunning(bk.id, false))
        val unread = bk != null && SummaryJobs.isUnread(bk.id, true)
        val state = "${bk?.id}|$pct|$running|$unread"
        if (state == summaryIconState) return
        summaryIconState = state

        // 1 % de tolérance en arrière : la reprise recule de 10 s et peut faire perdre 1 point.
        // Au-delà (livre recommencé), le résumé raconterait la suite : il n'est plus « à jour ».
        val saved = bk?.let { Store.summary(this, it.id, true) }
        val fresh = saved != null && (unread || (saved.percent >= 0 && pct in (saved.percent - 1)..saved.percent))

        b.btnSummary.setColorFilter(ContextCompat.getColor(this,
            if (running) R.color.accent else if (fresh) R.color.gold else R.color.text))
        b.btnSummary.contentDescription = "Résumé par l'IA" +
            (if (running) " (en préparation)" else if (fresh) " (à jour)" else "")
        if (running) {
            if (summaryPulse == null) summaryPulse = ObjectAnimator.ofFloat(b.btnSummary, View.ALPHA, 1f, 0.35f).apply {
                duration = 800
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        } else stopSummaryPulse()
    }

    private fun stopSummaryPulse() {
        summaryPulse?.cancel()
        summaryPulse = null
        b.btnSummary.alpha = 1f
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
        updateBookmarkIcon()
        updateSummaryIcon()
        updatePosition()
    }

    private val tickUi = object : Runnable {
        override fun run() {
            updatePosition()
            updateSummaryIcon()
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
            b.bookProgress.progress = (bk.fraction(p) * 1000).toInt()
            // Temps restant dans le livre, à la vitesse actuelle
            val left = bk.remainingMs(p)
            val speed = c.playbackParameters.speed
            if (left < 0) {
                b.txtBookLeft.text = ""
                b.txtBookLeftCaption.text = "calcul de la durée…"
            } else {
                b.txtBookLeft.text = (if (bk.durationApprox) "≈ " else "") + formatHours((left / speed).toLong())
                // % écouté du livre entier
                val pct = (bk.fraction(p) * 100).toInt()
                b.txtBookLeftCaption.text =
                    if (abs(speed - 1f) < 0.01f) "restantes / ${formatHours(bk.totalMs)} · $pct %"
                    else "restantes à ${speedLabel(speed)} · $pct %"
            }
        } else {
            b.bookProgress.progress = 0
            b.txtBookLeft.text = ""
            b.txtBookLeftCaption.text = ""
        }
    }

    private fun updateTimes(pos: Long, dur: Long) {
        b.txtElapsed.text = formatTime(pos)
        b.txtRemaining.text = "-" + formatTime(dur - pos)
    }

    /**
     * Minuteur de sommeil : soit la lune (minuteur arrêté), soit le temps restant à sa place.
     * Jamais les deux : la barre du haut est trop étroite pour les mettre côte à côte.
     */
    private fun updateTimerLabel() {
        val label = when {
            SleepTimer.endAt > 0 -> formatTime(SleepTimer.remainingMs())   // décompte : « 29:59 »
            SleepTimer.endOfTrack -> "fin"                                  // s'arrête à la fin du fichier
            SleepTimer.armedMinutes > 0 -> "${SleepTimer.armedMinutes} min" // réglé, démarre avec la lecture
            else -> ""
        }
        val active = label.isNotEmpty()
        b.txtTimer.text = label
        b.txtTimer.visibility = if (active) View.VISIBLE else View.GONE
        b.btnTimer.visibility = if (active) View.GONE else View.VISIBLE
    }

    /** Bouton sur-volume : teal + "+6" / "+12" quand il est actif. */
    private fun updateBoost() {
        val on = VolumeBoost.db > 0
        b.boostLabel.text = if (on) "+${VolumeBoost.db}" else ""
        b.boostIcon.setColorFilter(ContextCompat.getColor(this, if (on) R.color.accent else R.color.text))
    }

    /** 1.0 → "1.0x", 1.25 → "1.25x". */
    private fun speedLabel(s: Float): String {
        val oneDecimal = abs(s * 10 - Math.round(s * 10)) < 0.01f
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
