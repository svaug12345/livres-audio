package com.svaug.livresaudio

import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** Réglages : clé API de l'IA (Anthropic) et accès au NAS (WebDAV). Enregistrés sur le téléphone uniquement. */
class SettingsActivity : AppCompatActivity() {

    private lateinit var content: LinearLayout
    private val fields = mutableMapOf<String, EditText>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = Ui.screen(this, "Réglages")

        Ui.section(this, content, "IA (résumés, personnages, recommandations)")
        field(Store.CLAUDE_KEY, "Clé API Anthropic (sk-ant-…)", secret = true)
        field(Store.CLAUDE_MODEL, "Modèle (vide = ${Store.DEFAULT_MODEL})")
        hint("La clé se crée sur console.anthropic.com → API Keys. Elle reste sur ce téléphone.")

        Ui.section(this, content, "NAS (WebDAV)")
        field(Store.NAS_URL, "Adresse, ex. http://192.168.1.161:5005")
        field(Store.NAS_USER, "Utilisateur")
        field(Store.NAS_PASS, "Mot de passe", secret = true)
        field(Store.NAS_ROOTS, "Dossiers (un par ligne), ex. /Naslouseb/1 - Series", multi = true)
        hint("Sur le NAS : Centre de paquets → « WebDAV Server » → activer HTTP (port 5005). " +
            "Les dossiers commencent par le nom du dossier partagé. Un dossier qui contient des MP3 = un livre.")

        content.addView(Button(this).apply {
            text = "Tester la connexion au NAS"
            setOnClickListener { testNas() }
        })
        content.addView(Button(this).apply {
            text = "Enregistrer"
            setOnClickListener { saveAll(); finish() }
        })
    }

    private fun field(key: String, label: String, secret: Boolean = false, multi: Boolean = false) {
        val e = EditText(this).apply {
            hint = label
            setText(Store.str(this@SettingsActivity, key))
            inputType = when {
                secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                multi -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            if (multi) minLines = 2
        }
        fields[key] = e
        content.addView(e)
    }

    private fun hint(s: String) = content.addView(Ui.text(this, s, 13, R.color.muted))

    private fun saveAll() = fields.forEach { (k, e) -> Store.setStr(this, k, e.text.toString()) }

    override fun onPause() {
        super.onPause()
        saveAll()          // on enregistre aussi en quittant par le bouton retour
    }

    private fun testNas() {
        saveAll()
        val wait = AlertDialog.Builder(this).setMessage("Connexion au NAS…").setCancelable(false).show()
        Claude.async(this, { Nas.test(this) }) { r ->
            wait.dismiss()
            AlertDialog.Builder(this)
                .setTitle("Test du NAS")
                .setMessage(r.getOrElse { "✗ ${it.message}" } +
                    "\n\nPense à actualiser la bibliothèque (↻) pour ajouter les livres du NAS.")
                .setPositiveButton("OK", null)
                .show()
        }
    }
}
