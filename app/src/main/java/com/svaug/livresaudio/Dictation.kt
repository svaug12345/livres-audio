package com.svaug.livresaudio

import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Dictée : ouvre la reconnaissance vocale de Google (la petite fenêtre "Parlez maintenant")
 * et renvoie le texte compris. Pas besoin d'autorisation micro : c'est l'appli Google qui écoute.
 * À créer comme propriété d'un écran (l'enregistrement doit se faire avant son affichage).
 */
class Dictation(private val activity: ComponentActivity) {

    private var callback: ((String) -> Unit)? = null

    private val launcher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!text.isNullOrBlank()) callback?.invoke(text)
    }

    fun listen(prompt: String, onText: (String) -> Unit) {
        callback = onText
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        try {
            launcher.launch(i)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(activity, "Reconnaissance vocale indisponible sur ce téléphone", Toast.LENGTH_LONG).show()
        }
    }
}
