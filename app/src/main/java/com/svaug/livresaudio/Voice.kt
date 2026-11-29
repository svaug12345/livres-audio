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
 * - "chirp"   : voix Google (Chirp 3 HD via Cloud Text-to-Speech, ou Gemini TTS avec une clé AI Studio).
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
    // Voix Google : Chirp 3 HD (Cloud Text-to-Speech) ou Gemini TTS (clé AI Studio)
    // ------------------------------------------------------------------

    /**
     * Fabrique l'audio morceau par morceau et commence à jouer dès que le premier est prêt
     * (pas besoin d'attendre tout le texte). Les morceaux suivants arrivent pendant la lecture.
     */
    private fun speakChirp(ctx: Context, text: String, id: Int) {
        val parts = chunks(text, 1200)
        val ready = mutableListOf<File>()
        var producing = true
        var playingIndex = -1          // -1 = rien en cours

        fun playNext() {
            if (id != session) return
            val next = playingIndex + 1
            if (next < ready.size) {
                playingIndex = next
                playFile(ctx, ready[next], id) { playNext() }
            } else if (!producing) {
                finish(ctx, true)          // tout est lu
            } else {
                playingIndex = next - 1    // en attente du morceau suivant
                waiting = true
            }
        }
        waitingCallback = { playNext() }

        Thread {
            try {
                parts.forEachIndexed { i, part ->
                    if (id != session) return@Thread
                    val (bytes, ext) = synthesize(ctx, part)
                    val f = File(ctx.cacheDir, "ia_voix_$i.$ext").apply { writeBytes(bytes) }
                    main.post {
                        if (id != session) return@post
                        ready += f
                        if (i == 0 || waiting) { waiting = false; playNext() }
                    }
                }
                main.post { producing = false; if (waiting) { waiting = false; playNext() } }
            } catch (e: Exception) {
                main.post {
                    if (id != session) return@post
                    android.widget.Toast.makeText(ctx, "Voix Google indisponible (${e.message?.take(80)}) : voix du téléphone", android.widget.Toast.LENGTH_LONG).show()
                    speakAndroid(ctx, text, id)
                }
            }
        }.start()
    }

    @Volatile private var waiting = false
    private var waitingCallback: (() -> Unit)? = null

    /**
     * Texte → audio avec la clé Google.
     * 1) Chirp 3 HD (Cloud Text-to-Speech) ;
     * 2) si la clé est refusée (clé AI Studio « Gemini »), Gemini TTS avec les mêmes voix.
     * L'appli retient la méthode qui a marché pour ne pas réessayer la mauvaise à chaque fois.
     * Renvoie les octets et l'extension du fichier ("mp3" ou "wav").
     */
    fun synthesize(ctx: Context, text: String): Pair<ByteArray, String> {
        val key = Store.str(ctx, Store.CHIRP_KEY)
        if (key.isBlank()) throw IOException("clé Google manquante")
        if (Store.str(ctx, Store.GOOGLE_TTS_MODE) == "gemini") return synthesizeGemini(ctx, key, text) to "wav"
        return try {
            synthesizeChirp(ctx, key, text) to "mp3"
        } catch (e: IOException) {
            // Clé non acceptée par Cloud Text-to-Speech : on tente Gemini TTS
            val wav = synthesizeGemini(ctx, key, text)
            Store.setStr(ctx, Store.GOOGLE_TTS_MODE, "gemini")
            wav to "wav"
        }
    }

    private fun voiceName(ctx: Context) = Store.str(ctx, Store.CHIRP_VOICE).ifBlank { "Charon" }

    /** Cloud Text-to-Speech, voix Chirp 3 HD : renvoie directement un MP3 (en base64). */
    private fun synthesizeChirp(ctx: Context, key: String, text: String): ByteArray {
        val body = JSONObject()
            .put("input", JSONObject().put("text", text))
            .put("voice", JSONObject().put("languageCode", "fr-FR").put("name", "fr-FR-Chirp3-HD-" + voiceName(ctx)))
            .put("audioConfig", JSONObject().put("audioEncoding", "MP3"))
        val req = Request.Builder()
            .url("https://texttospeech.googleapis.com/v1/text:synthesize")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val json = call(req)
        return Base64.decode(json.getString("audioContent"), Base64.DEFAULT)
    }

    /**
     * Gemini TTS (API Gemini, clé Google AI Studio) : renvoie du son brut "PCM"
     * qu'on emballe dans un petit en-tête WAV pour pouvoir le jouer.
     * On essaie le modèle actuel puis l'ancien, au cas où l'un n'existe plus.
     */
    private fun synthesizeGemini(ctx: Context, key: String, text: String): ByteArray {
        // Gemini TTS peut croire qu'on lui parle ("Bonjour !…") et essayer de répondre par écrit,
        // ce qu'il refuse ("Model tried to generate text"). On lui dit donc clairement de LIRE le texte.
        val prompt = "Lis à voix haute, mot pour mot, d'un ton naturel et posé, le texte suivant :\n\n$text"
        val body = JSONObject()
            .put("contents", org.json.JSONArray().put(JSONObject().put("parts",
                org.json.JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject()
                .put("responseModalities", org.json.JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig", JSONObject()
                    .put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName(ctx))))))
        var last: Exception? = null
        // Chaque modèle est essayé 2 fois : la génération est un peu aléatoire,
        // un 2e essai suffit souvent quand il s'est "trompé" (texte au lieu d'audio).
        val attempts = listOf("gemini-3.1-flash-tts-preview", "gemini-3.1-flash-tts-preview",
            "gemini-2.5-flash-preview-tts", "gemini-2.5-flash-preview-tts")
        for (model in attempts) {
            try {
                val req = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                    .header("x-goog-api-key", key)
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                val data = call(req).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData")
                // ex. "audio/L16;codec=pcm;rate=24000" : on lit la fréquence
                val rate = Regex("rate=(\\d+)").find(data.optString("mimeType"))?.groupValues?.get(1)?.toInt() ?: 24000
                return wav(Base64.decode(data.getString("data"), Base64.DEFAULT), rate)
            } catch (e: Exception) {
                last = e
            }
        }
        throw IOException(last?.message ?: "Gemini TTS indisponible")
    }

    /** Envoie la requête ; en cas d'erreur, renvoie le message de Google. */
    private fun call(req: Request): JSONObject =
        Nas.client.newCall(req).execute().use { r ->
            val txt = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(txt).getJSONObject("error").getString("message") }.getOrDefault("erreur ${r.code}")
                throw IOException(msg)
            }
            JSONObject(txt)
        }

    /** Ajoute l'en-tête WAV (44 octets) devant du son PCM 16 bits mono. */
    private fun wav(pcm: ByteArray, rate: Int): ByteArray {
        val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)      // PCM, mono
        h.putInt(rate).putInt(rate * 2).putShort(2).putShort(16)           // octets/s, bloc, 16 bits
        h.put("data".toByteArray()).putInt(pcm.size)
        return h.array() + pcm
    }

    /** Joue un fichier audio, puis appelle next. */
    private fun playFile(ctx: Context, f: File, id: Int, next: () -> Unit) {
        if (id != session) return
        try {
            player = MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(f.absolutePath)
                setOnCompletionListener { mp -> mp.release(); if (player == mp) player = null; next() }
                setOnErrorListener { _, _, _ -> finish(ctx, true); true }
                prepare()
                start()
            }
        } catch (e: Exception) {
            finish(ctx, true)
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
