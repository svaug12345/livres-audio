package com.svaug.livresaudio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Lecture à voix haute des réponses de l'IA. Deux moteurs au choix (Réglages) :
 * - "android" : la synthèse vocale du téléphone (gratuite, sans internet) ;
 * - "chirp"   : Google Cloud Text-to-Speech, voix Chirp 3 HD (plus naturelle, clé API Google Cloud).
 *
 * Pendant la lecture, on demande le "focus audio" temporaire : le livre se met en pause
 * tout seul, puis reprend à la fin (c'est ExoPlayer qui gère ça).
 */
object Voice {

    val CHIRP_VOICES = listOf(
        "Charon", "Achird", "Algenib", "Algieba", "Alnilam", "Enceladus", "Fenrir", "Iapetus", "Orus", "Puck",
        "Rasalgethi", "Sadachbia", "Sadaltager", "Schedar", "Umbriel", "Zubenelgenubi",
        "Achernar", "Aoede", "Autonoe", "Callirrhoe", "Despina", "Erinome", "Gacrux", "Kore", "Laomedeia",
        "Leda", "Pulcherrima", "Sulafat", "Vindemiatrix", "Zephyr",
    )
    val FEMALE = setOf("Achernar", "Aoede", "Autonoe", "Callirrhoe", "Despina", "Erinome", "Gacrux", "Kore",
        "Laomedeia", "Leda", "Pulcherrima", "Sulafat", "Vindemiatrix", "Zephyr")

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var onEnd: (() -> Unit)? = null
    /** Numéro de la lecture en cours : un "stop" annule les morceaux encore en préparation. */
    @Volatile private var session = 0

    var speaking = false
        private set

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Lit le texte ; onDone est appelé à la fin (ou à l'arrêt), sur le fil principal. */
    fun speak(ctx: Context, text: String, onDone: () -> Unit = {}) {
        stop(ctx)
        val app = ctx.applicationContext
        val clean = text.replace(Regex("[*#_`]"), "").trim()
        if (clean.isEmpty()) return
        speaking = true
        onEnd = onDone
        val id = ++session
        requestFocus(app)
        if (Store.str(app, Store.VOICE_ENGINE) == "chirp") speakChirp(app, clean, id)
        else speakAndroid(app, clean, id)
    }

    fun stop(ctx: Context) {
        session++
        tts?.stop()
        player?.run { try { stop() } catch (_: Exception) {}; release() }
        player = null
        finish(ctx.applicationContext, notify = true)
    }

    private fun finish(ctx: Context, notify: Boolean) {
        if (!speaking) return
        speaking = false
        focus?.let { (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(it) }
        focus = null
        val cb = onEnd
        onEnd = null
        if (notify) main.post { cb?.invoke() }
    }

    /** Focus "temporaire" : les autres sons (notre livre) se mettent en pause le temps de la réponse. */
    private fun requestFocus(ctx: Context) {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attrs).build()
        (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).requestAudioFocus(req)
        focus = req
    }

    // ------------------------------------------------------------------
    // Moteur Android (TextToSpeech)
    // ------------------------------------------------------------------

    private fun speakAndroid(ctx: Context, text: String, id: Int) {
        val ready = tts
        if (ready == null || !ttsReady) {
            // Première fois : le moteur met un instant à démarrer, on parle dès qu'il est prêt
            tts = TextToSpeech(ctx) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady && id == session) speakAndroid(ctx, text, id)
                else if (!ttsReady) finish(ctx, notify = true)
            }
            return
        }
        ready.setLanguage(Locale.FRANCE)
        ready.setAudioAttributes(attrs)
        ready.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { if (utteranceId == "last") main.post { finish(ctx, true) } }
            @Deprecated("ancienne version") override fun onError(utteranceId: String?) { main.post { finish(ctx, true) } }
        })
        // Le moteur accepte des textes limités en longueur : on découpe par phrases
        val parts = chunks(text, TextToSpeech.getMaxSpeechInputLength() - 100)
        parts.forEachIndexed { i, part ->
            ready.speak(part, TextToSpeech.QUEUE_ADD, null, if (i == parts.lastIndex) "last" else "p$i")
        }
    }

    // ------------------------------------------------------------------
    // Moteur Google Chirp 3 HD (API REST Text-to-Speech)
    // ------------------------------------------------------------------

    private fun speakChirp(ctx: Context, text: String, id: Int) {
        Thread {
            try {
                // L'API accepte 5000 octets max par requête : morceaux de ~1500 caractères
                val files = chunks(text, 1500).mapIndexed { i, part ->
                    if (id != session) return@Thread
                    File(ctx.cacheDir, "ia_voix_$i.mp3").apply { writeBytes(synthesize(ctx, part)) }
                }
                main.post { if (id == session) playFiles(ctx, files, 0, id) }
            } catch (e: Exception) {
                // Problème (clé, réseau…) : on se rabat sur la voix du téléphone
                main.post {
                    if (id != session) return@post
                    android.widget.Toast.makeText(ctx, "Voix Chirp indisponible (${e.message}) : voix du téléphone", android.widget.Toast.LENGTH_LONG).show()
                    speakAndroid(ctx, text, id)
                }
            }
        }.start()
    }

    /** Appelle Google : texte → MP3 (renvoyé en base64 dans la réponse JSON). */
    fun synthesize(ctx: Context, text: String): ByteArray {
        val key = Store.str(ctx, Store.CHIRP_KEY)
        if (key.isBlank()) throw IOException("clé Google Cloud manquante")
        val voice = "fr-FR-Chirp3-HD-" + Store.str(ctx, Store.CHIRP_VOICE).ifBlank { "Charon" }
        val body = JSONObject()
            .put("input", JSONObject().put("text", text))
            .put("voice", JSONObject().put("languageCode", "fr-FR").put("name", voice))
            .put("audioConfig", JSONObject().put("audioEncoding", "MP3"))
        val req = Request.Builder()
            .url("https://texttospeech.googleapis.com/v1/text:synthesize?key=$key")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        Nas.client.newCall(req).execute().use { r ->
            val txt = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(txt).getJSONObject("error").getString("message") }.getOrDefault("erreur ${r.code}")
                throw IOException(msg)
            }
            return Base64.decode(JSONObject(txt).getString("audioContent"), Base64.DEFAULT)
        }
    }

    /** Joue les morceaux MP3 l'un après l'autre. */
    private fun playFiles(ctx: Context, files: List<File>, i: Int, id: Int) {
        if (id != session) return
        if (i >= files.size) { finish(ctx, true); return }
        player = MediaPlayer().apply {
            setAudioAttributes(attrs)
            setDataSource(files[i].absolutePath)
            setOnCompletionListener { mp -> mp.release(); if (player == mp) player = null; playFiles(ctx, files, i + 1, id) }
            setOnErrorListener { _, _, _ -> finish(ctx, true); true }
            prepare()
            start()
        }
    }

    /** Découpe un texte en morceaux de taille max, de préférence à la fin d'une phrase. */
    private fun chunks(text: String, max: Int): List<String> {
        val out = mutableListOf<String>()
        var rest = text
        while (rest.length > max) {
            val cut = rest.lastIndexOfAny(charArrayOf('.', '!', '?', '\n'), max).takeIf { it > max / 3 } ?: max
            out += rest.substring(0, cut + 1).trim()
            rest = rest.substring(cut + 1)
        }
        if (rest.isNotBlank()) out += rest.trim()
        return out
    }
}
