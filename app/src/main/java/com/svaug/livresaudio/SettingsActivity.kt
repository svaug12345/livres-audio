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

    companion object {
        /** true = lancer tout de suite la vérification des mises à jour (depuis le menu ⋮ du lecteur). */
        const val EXTRA_CHECK_UPDATES = "check_updates"
    }

    private lateinit var content: LinearLayout
    private val fields = mutableMapOf<String, EditText>()

    /** Écran de mise à jour du Play Store (il revient ici quand il se ferme). */
    private val playUpdate = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = Ui.screen(this, "Réglages")

        Ui.section(this, content, "IA (résumés, personnages, recommandations)")
        field(Store.CLAUDE_KEY, "Clé API Anthropic (sk-ant-…)", secret = true)
        field(Store.CLAUDE_MODEL, "Modèle (vide = ${Store.DEFAULT_MODEL})")
        hint("La clé se crée sur console.anthropic.com → API Keys. Elle reste sur ce téléphone.")

        voiceSection()

        Ui.section(this, content, "NAS (WebDAV)")
        field(Store.NAS_URL, "Adresse, ex. http://192.168.1.161:5005")
        field(Store.NAS_USER, "Utilisateur")
        field(Store.NAS_PASS, "Mot de passe", secret = true)
        field(Store.NAS_ROOTS, "Dossier de départ pour parcourir (facultatif), ex. /Naslouseb", multi = true)
        hint("Sur le NAS : Centre de paquets → « WebDAV Server » → activer HTTP (port 5005). " +
            "Ensuite, choisis tes livres dossier par dossier : chaque dossier ajouté (avec ses sous-dossiers) arrive dans « À trier ».")
        content.addView(Button(this).apply {
            text = "📂 Choisir des dossiers sur le NAS"
            setOnClickListener {
                saveAll()
                startActivity(android.content.Intent(this@SettingsActivity, NasBrowserActivity::class.java))
            }
        })

        content.addView(Button(this).apply {
            text = "Tester la connexion au NAS"
            setOnClickListener { testNas() }
        })
        // ----- Mises à jour -----
        Ui.section(this, content, "Mises à jour")
        hint("Version installée : ${BuildConfig.VERSION_NAME}" +
            if (Updates.fromPlayStore(this)) " (Play Store)" else " (APK GitHub)")
        content.addView(Button(this).apply {
            text = "🔄 Vérifier les mises à jour"
            setOnClickListener { checkUpdates() }
        })

        content.addView(Button(this).apply {
            text = "Enregistrer"
            setOnClickListener { saveAll(); finish() }
        })
        if (intent.getBooleanExtra(EXTRA_CHECK_UPDATES, false)) checkUpdates()
    }

    /**
     * Installée par le Play Store : on demande à Google Play s'il a une version plus récente,
     * et si oui on ouvre son écran de mise à jour.
     * Installée avec l'APK : on compare avec la dernière version publiée sur GitHub.
     */
    private fun checkUpdates() {
        if (Updates.fromPlayStore(this)) {
            val manager = com.google.android.play.core.appupdate.AppUpdateManagerFactory.create(this)
            manager.appUpdateInfo
                .addOnSuccessListener { info ->
                    val type = com.google.android.play.core.install.model.AppUpdateType.IMMEDIATE
                    if (info.updateAvailability() == com.google.android.play.core.install.model.UpdateAvailability.UPDATE_AVAILABLE &&
                        info.isUpdateTypeAllowed(type)
                    ) {
                        manager.startUpdateFlowForResult(
                            info, playUpdate,
                            com.google.android.play.core.appupdate.AppUpdateOptions.newBuilder(type).build(),
                        )
                    } else {
                        message("À jour", "Tu as la dernière version disponible sur le Play Store (${BuildConfig.VERSION_NAME}).\n\n" +
                            "Une version tout juste publiée peut mettre quelques heures à apparaître (validation de Google).")
                    }
                }
                .addOnFailureListener { message("Vérification impossible", "Google Play ne répond pas : ${it.message}") }
            return
        }
        // APK GitHub
        val wait = AlertDialog.Builder(this).setMessage("Vérification…").setCancelable(false).show()
        Claude.async(this, { Updates.latestOnGitHub() }) { r ->
            wait.dismiss()
            r.onFailure { message("Vérification impossible", it.message ?: "Pas de réponse de GitHub") }
            r.onSuccess { latest ->
                if (Updates.compare(latest, BuildConfig.VERSION_NAME) > 0) {
                    AlertDialog.Builder(this)
                        .setTitle("Mise à jour disponible")
                        .setMessage("Version $latest disponible (tu as ${BuildConfig.VERSION_NAME}).\n\n" +
                            "La page s'ouvre : télécharge le fichier .apk puis installe-le par-dessus, ta progression est conservée.")
                        .setPositiveButton("Télécharger") { _, _ ->
                            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse(Updates.RELEASES_URL)))
                        }
                        .setNegativeButton("Plus tard", null)
                        .show()
                } else {
                    message("À jour", "Tu as la dernière version (${BuildConfig.VERSION_NAME}).")
                }
            }
        }
    }

    private fun message(title: String, text: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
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

    /** Voix de l'IA : moteur du téléphone ou Google Chirp 3 HD, choix de la voix, test. */
    private fun voiceSection() {
        Ui.section(this, content, "Voix de l'IA (réponses lues à voix haute)")
        val group = android.widget.RadioGroup(this)
        val phone = android.widget.RadioButton(this).apply { text = "Voix du téléphone (gratuite, sans internet)"; id = 1 }
        val chirp = android.widget.RadioButton(this).apply { text = "Voix Google : Chirp 3 HD / Gemini (plus naturelle)"; id = 2 }
        group.addView(phone)
        group.addView(chirp)
        group.check(if (Store.str(this, Store.VOICE_ENGINE) == "chirp") 2 else 1)
        group.setOnCheckedChangeListener { _, checked ->
            Store.setStr(this, Store.VOICE_ENGINE, if (checked == 2) "chirp" else "android")
        }
        content.addView(group)

        field(Store.CHIRP_KEY, "Clé API Google (Cloud ou AI Studio)", secret = true)

        // Liste des voix Chirp françaises (H = homme, F = femme)
        val names = Voice.CHIRP_VOICES
        val spinner = android.widget.Spinner(this)
        spinner.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            names.map { "$it (${if (it in Voice.FEMALE) "F" else "H"})" },
        )
        spinner.setSelection(names.indexOf(Store.str(this, Store.CHIRP_VOICE).ifBlank { "Charon" }).coerceAtLeast(0))
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) =
                Store.setStr(this@SettingsActivity, Store.CHIRP_VOICE, names[pos])
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        content.addView(Ui.text(this, "Voix Chirp :", 14, R.color.muted))
        content.addView(spinner)
        hint("Deux sortes de clés marchent : clé Google Cloud (API « Cloud Text-to-Speech » activée) → voix Chirp 3 HD ; " +
            "ou clé Google AI Studio (aistudio.google.com → Get API key) → voix Gemini, mêmes timbres. " +
            "L'appli trouve toute seule laquelle utiliser. En cas de souci : voix du téléphone.")
        content.addView(Button(this).apply {
            text = "🔊 Tester la voix"
            setOnClickListener {
                saveAll()
                Store.setStr(this@SettingsActivity, Store.GOOGLE_TTS_MODE, "")   // nouvelle clé : on re-teste Chirp d'abord
                Voice.speak(this@SettingsActivity, "Bonjour ! Voici la voix qui lira les réponses de l'IA.")
            }
        })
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
                    "\n\nEnsuite : « 📂 Choisir des dossiers sur le NAS ».")
                .setPositiveButton("OK", null)
                .show()
        }
    }
}
