package com.svaug.livresaudio

import android.content.ComponentName
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spannable
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.text.BreakIterator
import java.util.Locale

/**
 * Le texte du livre (EPUB) affiché autour de l'endroit où on en est. Trois usages :
 *  - FOLLOW    : suivre la lecture — la phrase estimée est surlignée et le texte défile tout seul ;
 *  - RESUME    : « où je me suis endormi ? » — les ~40 dernières minutes en texte ; on touche
 *                la dernière phrase dont on se souvient, et l'audio repart de là ;
 *  - CALIBRATE : « recaler » — on touche la phrase qu'on entend en ce moment,
 *                l'appli retient le décalage entre l'audio et le texte.
 *
 * Chaque phrase est un lien invisible (ClickableSpan) : un simple appui suffit.
 * L'écran se connecte lui-même au service de lecture (comme le lecteur) pour connaître
 * la position exacte et pouvoir y déplacer l'écoute.
 */
class EbookTextActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "book_id"
        const val EXTRA_MODE = "mode"
        const val FOLLOW = "follow"
        const val RESUME = "resume"
        const val CALIBRATE = "calibrate"

        /** Durée d'écoute remontée en mode RESUME (le minuteur de sommeil fait 30 min par défaut). */
        private const val RESUME_BACK_MS = 40 * 60_000L
        /** Après un défilement à la main, le suivi automatique attend ce délai avant de reprendre. */
        private const val USER_SCROLL_PAUSE_MS = 8_000L
    }

    /** Un paragraphe affiché : sa vue, sa place dans le texte complet, et ses phrases. */
    private class Para(val view: TextView, val start: Int, val end: Int, val sentences: List<IntRange>)

    private lateinit var book: Book
    private lateinit var mode: String
    private var text: Ebook.Text? = null

    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var info: TextView

    private val paras = mutableListOf<Para>()
    private var winStart = 0
    private var winEnd = 0

    // Surlignage de la phrase en cours (les mêmes objets sont déplacés d'un paragraphe à l'autre)
    private val hlBack by lazy { BackgroundColorSpan(ContextCompat.getColor(this, R.color.tealSoft)) }
    private val hlFore by lazy { ForegroundColorSpan(ContextCompat.getColor(this, R.color.text)) }
    private var hlPara: Para? = null
    private var hlRange: IntRange? = null
    private var lastScrollLine = -1

    private var lastUserTouch = 0L
    private val ui = Handler(Looper.getMainLooper())

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        book = Library.find(this, intent.getStringExtra(EXTRA_BOOK_ID)) ?: run { finish(); return }
        mode = intent.getStringExtra(EXTRA_MODE) ?: FOLLOW
        val title = when (mode) {
            RESUME -> "Où je me suis endormi ?"
            CALIBRATE -> "Recaler le texte"
            else -> "Suivre la lecture"
        }
        content = Ui.screen(this, title)
        scroll = content.parent as ScrollView
        // Bande d'explication fixe, au-dessus du texte qui défile
        val root = scroll.parent as LinearLayout
        info = Ui.text(this, "Chargement du texte…", 14, R.color.muted).apply {
            val p = Ui.dp(this@EbookTextActivity, 16)
            setPadding(p, 0, p, Ui.dp(this@EbookTextActivity, 8))
        }
        root.addView(info, 1)
        if (mode == FOLLOW) {
            addFollowBar(root)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // l'écran reste allumé pendant le suivi
        }
        // On repère les défilements faits au doigt : le suivi automatique se met alors en pause
        scroll.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_MOVE) lastUserTouch = System.currentTimeMillis()
            false
        }

        // Le texte se charge hors du fil principal (fichier, voire EPUB à chercher sur le NAS)
        Thread {
            val t = Ebook.load(this, book) ?: Ebook.autoImport(this, book, force = true)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                text = t
                if (t == null) {
                    info.text = "Aucun livre numérique (EPUB) associé à ce livre.\n\n" +
                        "Pose le fichier .epub dans le dossier du livre, ou ⋮ → « Associer le livre numérique »."
                } else {
                    info.text = when (mode) {
                        RESUME -> "Les ~40 dernières minutes, en texte. Touche la dernière phrase dont tu te souviens : l'écoute reprendra là."
                        CALIBRATE -> "Touche la phrase que tu entends en ce moment. Le surlignage, c'est l'estimation actuelle."
                        else -> "La phrase surlignée suit l'écoute (estimation). Touche une phrase pour y aller ou pour recaler."
                    }
                    render(currentChar())
                }
            }
        }.start()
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
            controller = runCatching { future.get() }.getOrNull()
            if (mode == FOLLOW) ui.post(tick)
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        ui.removeCallbacks(tick)
        controllerFuture?.let { MediaController.releaseFuture(it) }   // la lecture, elle, continue
        controller = null
        super.onStop()
    }

    /** Le lecteur est-il sur CE livre ? (sinon on se rabat sur la position enregistrée) */
    private fun playerOnBook(): MediaController? =
        controller?.takeIf { Playback.bookIdOf(it.currentMediaItem) == book.id }

    /** (fichier, position) actuels dans ce livre. */
    private fun position(): Pair<Int, Long> {
        playerOnBook()?.let { return it.currentMediaItemIndex to it.currentPosition }
        val p = Store.progress(this, book.id)
        return p.index to p.position
    }

    /** Position actuelle traduite en caractère du texte. */
    private fun currentChar(): Int {
        val t = text ?: return 0
        val (i, p) = position()
        return Ebook.charAt(this, book, t, i, p)
    }

    // ------------------------------------------------------------------
    // Affichage du texte
    // ------------------------------------------------------------------

    /** Construit les paragraphes de la « fenêtre » de texte à afficher autour de cur. */
    private fun render(cur: Int) {
        val t = text ?: return
        val s = t.content
        when (mode) {
            RESUME -> {
                // Début : là où on en était 40 minutes d'écoute plus tôt
                val (i, p) = position()
                val elapsed = book.elapsedMs(Progress(index = i, position = p))
                val backAudio = if (book.totalMs > 0) (elapsed - RESUME_BACK_MS).toDouble() / book.totalMs
                else Ebook.audioFraction(book, i, p) - 0.03
                winStart = Ebook.charAt(this, book, t, backAudio.coerceAtLeast(0.0))
                winEnd = cur
            }
            CALIBRATE -> { winStart = cur - 4_000; winEnd = cur + 4_000 }      // l'estimation peut être en avance ou en retard
            else -> { winStart = cur - 6_000; winEnd = cur + 14_000 }           // un peu de passé, beaucoup d'avenir
        }
        winStart = Ebook.paragraphStart(s, winStart.coerceIn(0, s.length))
        winEnd = winEnd.coerceIn(winStart, s.length)
        // On termine sur une fin de paragraphe (en mode RESUME, on s'arrête pile à la position actuelle)
        if (mode != RESUME) s.indexOf("\n\n", winEnd).let { if (it >= 0) winEnd = it }

        content.removeAllViews()
        paras.clear()
        hlPara = null; hlRange = null; lastScrollLine = -1
        if (winEnd <= winStart) {
            content.addView(Ui.text(this, "Tu es tout au début du livre : rien à afficher pour l'instant.", 15, R.color.muted))
            return
        }
        // Découpe en paragraphes (séparés par une ligne vide)
        var a = winStart
        while (a < winEnd) {
            val b = s.indexOf("\n\n", a).let { if (it < 0 || it > winEnd) winEnd else it }
            if (b > a) addParagraph(s, a, b)
            a = b + 2
        }
        // Chapitre en cours (au-dessus du texte) : aide à se repérer
        t.chapters.lastOrNull { it.start <= cur }?.let { ch ->
            content.addView(Ui.text(this, ch.title, 13, R.color.accent, bold = true).apply {
                setPadding(0, 0, 0, Ui.dp(this@EbookTextActivity, 8))
            }, 0)
        }
        highlight(cur, scrollNow = true)
    }

    /** Un paragraphe = un TextView où chaque phrase est un lien invisible. */
    private fun addParagraph(s: String, start: Int, end: Int) {
        val raw = s.substring(start, end)
        val span = SpannableString(raw)
        val sentences = mutableListOf<IntRange>()
        val bi = BreakIterator.getSentenceInstance(Locale.FRENCH).apply { setText(raw) }
        var from = bi.first()
        var to = bi.next()
        while (to != BreakIterator.DONE) {
            val absStart = start + from
            sentences += from until to
            span.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = onSentence(absStart)
                // Pas de soulignement ni de couleur de lien : le texte reste lisible comme un livre
                override fun updateDrawState(ds: TextPaint) { ds.isUnderlineText = false }
            }, from, to, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            from = to
            to = bi.next()
        }
        val v = TextView(this).apply {
            setText(span, TextView.BufferType.SPANNABLE)
            textSize = 18f
            setLineSpacing(Ui.dp(this@EbookTextActivity, 5).toFloat(), 1f)
            setTextColor(ContextCompat.getColor(this@EbookTextActivity, R.color.text))
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
            setPadding(0, 0, 0, Ui.dp(this@EbookTextActivity, 14))
        }
        content.addView(v)
        paras += Para(v, start, end, sentences)
    }

    /** Surligne la phrase qui contient cur ; en mode suivi, le texte encore à venir est grisé. */
    private fun highlight(cur: Int, scrollNow: Boolean = false) {
        val para = paras.lastOrNull { it.start <= cur } ?: paras.firstOrNull() ?: return
        val rel = (cur - para.start).coerceIn(0, (para.end - para.start - 1).coerceAtLeast(0))
        val range = para.sentences.firstOrNull { rel in it } ?: para.sentences.lastOrNull() ?: return
        if (para !== hlPara || range != hlRange) {
            (hlPara?.view?.text as? Spannable)?.apply { removeSpan(hlBack); removeSpan(hlFore) }
            (para.view.text as? Spannable)?.apply {
                setSpan(hlBack, range.first, range.last + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(hlFore, range.first, range.last + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (mode == FOLLOW && para !== hlPara) {
                paras.forEach { p ->
                    p.view.setTextColor(ContextCompat.getColor(this, if (p.start > para.start) R.color.muted else R.color.text))
                }
            }
            hlPara = para
            hlRange = range
        }
        // Défilement : la phrase surlignée vers le tiers haut de l'écran
        val userBusy = System.currentTimeMillis() - lastUserTouch < USER_SCROLL_PAUSE_MS
        if (scrollNow || !userBusy) {
            para.view.post {
                val layout = para.view.layout ?: return@post
                val line = layout.getLineForOffset(range.first)
                if (!scrollNow && line == lastScrollLine && hlPara === para) return@post
                lastScrollLine = line
                val y = para.view.top + layout.getLineTop(line) - scroll.height / 3
                if (scrollNow) scroll.scrollTo(0, y.coerceAtLeast(0)) else scroll.smoothScrollTo(0, y.coerceAtLeast(0))
            }
        }
    }

    /** Suivi : toutes les secondes, on recalcule la phrase en cours (et on recharge la fenêtre si on en sort). */
    private val tick = object : Runnable {
        override fun run() {
            if (text != null && paras.isNotEmpty()) {
                val cur = currentChar()
                if (cur < winStart || cur > winEnd - 3_000) render(cur) else highlight(cur)
            }
            ui.postDelayed(this, 1000)
        }
    }

    /** Barre du bas en mode suivi : reculer, lecture/pause, revenir à la phrase en cours. */
    private fun addFollowBar(root: LinearLayout) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val p = Ui.dp(this@EbookTextActivity, 8)
            setPadding(p, p, p, p)
            setBackgroundColor(ContextCompat.getColor(this@EbookTextActivity, R.color.surface))
        }
        fun btn(label: String, action: () -> Unit) = bar.addView(Button(this).apply {
            text = label
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btn("−10 s") { playerOnBook()?.let { it.seekTo((it.currentPosition - 10_000).coerceAtLeast(0)) } }
        btn("⏯") {
            val c = playerOnBook() ?: return@btn toast("Ouvre ce livre dans le lecteur d'abord.")
            if (c.isPlaying) c.pause() else c.play()
        }
        btn("📍 Ici") { lastUserTouch = 0; highlight(currentChar(), scrollNow = true) }
        root.addView(bar)
    }

    // ------------------------------------------------------------------
    // Appui sur une phrase
    // ------------------------------------------------------------------

    private fun onSentence(absStart: Int) {
        when (mode) {
            CALIBRATE -> { calibrate(absStart); finish() }
            RESUME -> { if (seekTo(absStart)) finish() }
            else -> AlertDialog.Builder(this)
                .setItems(arrayOf("▶  Écouter à partir de cette phrase", "🎯  C'est ce que j'entends en ce moment (recaler)")) { _, which ->
                    if (which == 0) seekTo(absStart) else calibrate(absStart)
                    lastUserTouch = 0
                    highlight(currentChar(), scrollNow = true)
                }
                .show()
        }
    }

    /** Recalage : « la position audio actuelle correspond à cette phrase ». */
    private fun calibrate(absStart: Int) {
        val t = text ?: return
        val (i, p) = position()
        Ebook.addAnchor(this, book, Ebook.audioFraction(book, i, p), absStart.toDouble() / t.length)
        toast("🎯 Recalé : les résumés et le suivi partiront de cette phrase.")
    }

    /** Déplace l'écoute au début de cette phrase (3 s avant, pour ne pas rater le début). */
    private fun seekTo(absStart: Int): Boolean {
        val t = text ?: return false
        val c = playerOnBook() ?: run { toast("Ouvre ce livre dans le lecteur d'abord."); return false }
        val (i, p) = Ebook.positionAt(book, Ebook.audioAt(this, book, t, absStart))
        c.seekTo(i.coerceIn(0, (c.mediaItemCount - 1).coerceAtLeast(0)), (p - 3_000).coerceAtLeast(0))
        toast(if (c.isPlaying) "Écoute déplacée à cette phrase." else "Prêt à reprendre à cette phrase : appuie sur ▶.")
        return true
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
