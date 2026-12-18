package com.svaug.livresaudio

import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * Réglages : clé API de l'IA (Anthropic), voix, accès au NAS (WebDAV), mises à jour.
 * Présentés en cartes repliables (fermées par défaut, avec un résumé de l'état).
 * Tout est enregistré sur le téléphone uniquement.
 */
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

    /** Fonctions qui remettent à jour la petite ligne de résumé de chaque carte (appelées à chaque saisie). */
    private val summaries = mutableListOf<() -> Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = Ui.screen(this, "Réglages")

        // Chaque rubrique est une carte repliée par défaut : on voit son titre et un résumé
        // de l'état (ex. « Clé enregistrée ✓ »), un appui l'ouvre pour modifier.

        // ----- IA -----
        card("✨", "Intelligence artificielle", {
            val key = Store.str(this, Store.CLAUDE_KEY).isNotBlank()
            if (key) "Clé enregistrée ✓ · ${Store.str(this, Store.CLAUDE_MODEL).ifBlank { Store.DEFAULT_MODEL }}"
            else "Pas de clé : résumés et personnages désactivés"
        }) { body ->
            field(body, Store.CLAUDE_KEY, "Clé API Anthropic (sk-ant-…)", secret = true)
            field(body, Store.CLAUDE_MODEL, "Modèle", helper = "Vide = ${Store.DEFAULT_MODEL}")
            hint(body, "💡 La clé se crée sur console.anthropic.com → API Keys. Elle reste sur ce téléphone.")
        }

        // ----- Voix -----
        card("🔊", "Voix de l'IA", {
            if (Store.str(this, Store.VOICE_ENGINE) == "chirp")
                "Google · ${Store.str(this, Store.CHIRP_VOICE).ifBlank { "Charon" }}"
            else "Voix du téléphone"
        }) { body -> voiceSection(body) }

        // ----- NAS -----
        card("🗄", "NAS (WebDAV)", {
            val url = Store.str(this, Store.NAS_URL)
            if (url.isBlank()) "Non configuré"
            else "Configuré · " + (runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: url)
        }) { body ->
            field(body, Store.NAS_URL, "Adresse", helper = "ex. http://192.168.1.161:5005")
            field(body, Store.NAS_USER, "Utilisateur")
            field(body, Store.NAS_PASS, "Mot de passe", secret = true)
            field(body, Store.NAS_ROOTS, "Dossier de départ (facultatif)", helper = "ex. /Naslouseb", multi = true)
            hint(body, "💡 Sur le NAS : Centre de paquets → « WebDAV Server » → activer HTTP (port 5005). " +
                "Ensuite, choisis tes livres dossier par dossier : chaque dossier ajouté (avec ses sous-dossiers) arrive dans « À trier ».")
            body.addView(button("📂  Choisir des dossiers sur le NAS", filled = true) {
                saveAll()
                startActivity(android.content.Intent(this@SettingsActivity, NasBrowserActivity::class.java))
            })
            body.addView(button("Tester la connexion") { testNas() })
        }

        // ----- Livre de nuit -----
        card("🌙", "Livre de nuit", { nightSummary() }) { body -> nightSection(body) }

        // ----- Mises à jour -----
        val source = if (Updates.fromPlayStore(this)) "Play Store" else "APK GitHub"
        card("🔄", "Mises à jour", { "Version ${BuildConfig.VERSION_NAME} · $source" }) { body ->
            body.addView(button("Vérifier les mises à jour", filled = true) { checkUpdates() })
        }

        // ----- Bas de page : Enregistrer + version -----
        content.addView(button("Enregistrer", filled = true) { saveAll(); finish() }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = Ui.dp(this@SettingsActivity, 12)
        })
        content.addView(Ui.text(this, "Livres audio · v${BuildConfig.VERSION_NAME}\nEnregistré automatiquement en quittant", 12, R.color.muted).apply {
            gravity = android.view.Gravity.CENTER
            setPadding(0, Ui.dp(this@SettingsActivity, 12), 0, 0)
        })

        if (intent.getBooleanExtra(EXTRA_CHECK_UPDATES, false)) checkUpdates()
    }

    /**
     * Carte repliable :
     *   [ pastille icône ]  Titre                     ⌄
     *                       résumé de l'état
     *   (corps caché, montré avec une petite animation quand on appuie sur l'en-tête)
     * [summary] calcule la ligne de résumé ; [fill] remplit le corps de la carte.
     */
    private fun card(icon: String, title: String, summary: () -> String, fill: (LinearLayout) -> Unit) {
        val dp = { v: Int -> Ui.dp(this, v) }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(color(R.color.surface))
                setStroke(dp(1), color(R.color.track))
            }
            clipToOutline = true      // l'effet d'appui reste dans les coins arrondis
        }

        // En-tête cliquable
        val badge = android.widget.TextView(this).apply {
            text = icon
            textSize = 18f
            gravity = android.view.Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(color(R.color.tealSoft))
            }
        }
        val titleView = Ui.text(this, title, 17, R.color.text).apply {
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        val summaryView = Ui.text(this, summary(), 13, R.color.muted).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleView)
            addView(summaryView)
        }
        val chevron = android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron)
            setColorFilter(color(R.color.muted))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(14))
            // effet d'appui (ondulation) standard d'Android
            val tv = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            addView(badge, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14) })
            addView(chevron, LinearLayout.LayoutParams(dp(24), dp(24)))
        }

        // Corps : replié (GONE) par défaut
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(16))
            visibility = android.view.View.GONE
        }
        fill(body)

        header.setOnClickListener {
            val open = body.visibility != android.view.View.VISIBLE
            // Animation automatique du changement de taille de la carte
            android.transition.TransitionManager.beginDelayedTransition(content,
                android.transition.AutoTransition().setDuration(220))
            body.visibility = if (open) android.view.View.VISIBLE else android.view.View.GONE
            chevron.animate().rotation(if (open) 180f else 0f).setDuration(220).start()
            if (!open) currentFocus?.clearFocus()
        }

        card.addView(header)
        card.addView(body)
        content.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(12) })
        summaries += { summaryView.text = summary() }
    }

    // ------------------------------------------------------------------
    // Livre de nuit (voir NightBook.kt pour le fonctionnement)
    // ------------------------------------------------------------------

    /** Ligne de résumé de la carte : « Activé · Le Hobbit · 21 h → 7 h » ou « Désactivé ». */
    private fun nightSummary(): String {
        if (!NightBook.enabled(this)) return "Désactivé"
        val title = Library.find(this, NightBook.bookId(this))?.displayTitle ?: "aucun livre choisi"
        return "Activé · $title · ${NightBook.startHour(this)} h → ${NightBook.endHour(this)} h"
    }

    /** Corps de la carte : interrupteur, choix du livre, choix des heures. */
    private fun nightSection(body: LinearLayout) {
        hint(body, "La nuit, quand tu relances la lecture (casque, notification, widget ou ▶ après une pause " +
            "de plus de 5 min), c'est ce livre qui repart, pas le dernier écouté. Le matin, on revient au livre de la journée.")

        // Interrupteur Activé / Désactivé
        val toggle = androidx.appcompat.widget.SwitchCompat(this).apply {
            text = "Activer le livre de nuit"
            textSize = 15f
            setTextColor(color(R.color.text))
            isChecked = NightBook.enabled(this@SettingsActivity)
            setOnCheckedChangeListener { _, on ->
                NightBook.setEnabled(this@SettingsActivity, on)
                summaries.forEach { it() }
            }
        }
        body.addView(toggle)

        // Bouton « Livre : … » → liste des livres de la bibliothèque (hors masqués)
        lateinit var bookBtn: Button
        fun bookLabel() = "📖  Livre : " + (Library.find(this, NightBook.bookId(this))?.displayTitle ?: "à choisir")
        bookBtn = button(bookLabel(), filled = true) {
            Library.load(this)
            val hidden = Store.hidden(this)
            val books = Library.books.filter { it.id !in hidden }
            if (books.isEmpty()) { message("Livre de nuit", "Ta bibliothèque est vide."); return@button }
            val current = books.indexOfFirst { it.id == NightBook.bookId(this) }
            AlertDialog.Builder(this)
                .setTitle("Livre de nuit")
                .setSingleChoiceItems(books.map { it.displayTitle }.toTypedArray(), current) { d, i ->
                    NightBook.setBookId(this, books[i].id)
                    // Choisir un livre active l'option (c'est sûrement ce qu'on veut)
                    if (!toggle.isChecked) toggle.isChecked = true
                    bookBtn.text = bookLabel()
                    summaries.forEach { it() }
                    d.dismiss()
                }
                .setNegativeButton("Annuler", null)
                .show()
        }
        body.addView(bookBtn)

        // Bouton « Heures : 21 h → 7 h » → deux petites listes (début, puis fin)
        lateinit var hoursBtn: Button
        fun hoursLabel() = "🕘  Heures de nuit : ${NightBook.startHour(this)} h → ${NightBook.endHour(this)} h"
        hoursBtn = button(hoursLabel()) {
            val hours = (0..23).map { "$it h" }.toTypedArray()
            AlertDialog.Builder(this).setTitle("La nuit commence à…")
                .setSingleChoiceItems(hours, NightBook.startHour(this)) { d1, start ->
                    d1.dismiss()
                    AlertDialog.Builder(this).setTitle("… et finit à")
                        .setSingleChoiceItems(hours, NightBook.endHour(this)) { d2, end ->
                            NightBook.setHours(this, start, end)
                            hoursBtn.text = hoursLabel()
                            summaries.forEach { it() }
                            d2.dismiss()
                        }.show()
                }.show()
        }
        body.addView(hoursBtn)
    }

    /** Recalcule tous les résumés (après chaque saisie, on enregistre puis on met à jour). */
    private fun refreshSummaries() { saveAll(); summaries.forEach { it() } }

    private fun color(id: Int) = androidx.core.content.ContextCompat.getColor(this, id)

    /** Bouton arrondi : plein (teal) pour l'action principale, sinon contour discret. */
    private fun button(label: String, filled: Boolean = false, onClick: () -> Unit): Button {
        val btn = if (filled) com.google.android.material.button.MaterialButton(this)
        else com.google.android.material.button.MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        return btn.apply {
            text = label
            isAllCaps = false                     // plus moderne que TOUT EN MAJUSCULES
            textSize = 15f
            cornerRadius = Ui.dp(this@SettingsActivity, 14)
            minHeight = Ui.dp(this@SettingsActivity, 52)
            if (!filled) {
                setTextColor(color(R.color.accent))
                strokeColor = android.content.res.ColorStateList.valueOf(color(R.color.track))
            }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = Ui.dp(this@SettingsActivity, 8) }
        }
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

    /**
     * Champ de saisie "Material" : cadre arrondi, libellé qui remonte quand on tape,
     * petit œil pour afficher/cacher les clés et mots de passe, aide sous le champ.
     */
    private fun field(parent: LinearLayout, key: String, label: String, helper: String? = null,
                      secret: Boolean = false, multi: Boolean = false) {
        val box = com.google.android.material.textfield.TextInputLayout(this, null,
            com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            hint = label
            helper?.let { helperText = it }
            val r = Ui.dp(this@SettingsActivity, 14).toFloat()
            setBoxCornerRadii(r, r, r, r)
            boxStrokeColor = color(R.color.accent)
            if (secret) endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val e = com.google.android.material.textfield.TextInputEditText(box.context).apply {
            setText(Store.str(this@SettingsActivity, key))
            inputType = when {
                secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                multi -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) = refreshSummaries()
            })
        }
        box.addView(e)
        fields[key] = e
        parent.addView(box, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = Ui.dp(this@SettingsActivity, 10) })
    }

    /**
     * Voix de l'IA : sélecteur à deux segments « Téléphone | Google ».
     * Les réglages Google (clé, choix de la voix) n'apparaissent que si Google est choisi.
     */
    private fun voiceSection(body: LinearLayout) {
        val dp = { v: Int -> Ui.dp(this, v) }
        val group = com.google.android.material.button.MaterialButtonToggleGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        fun segment(id: Int, label: String) = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.id = id
            text = label
            isAllCaps = false
            isCheckable = true
            // fond teal doux quand le segment est choisi, transparent sinon
            backgroundTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(color(R.color.tealSoft), android.graphics.Color.TRANSPARENT))
            setTextColor(color(R.color.text))
            strokeColor = android.content.res.ColorStateList.valueOf(color(R.color.track))
        }
        group.addView(segment(1, "📱  Téléphone"), LinearLayout.LayoutParams(0, dp(52), 1f))
        group.addView(segment(2, "✨  Google HD"), LinearLayout.LayoutParams(0, dp(52), 1f))
        body.addView(group, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(4) })

        val modeHint = Ui.text(this, "", 13, R.color.muted).apply { setPadding(0, dp(8), 0, 0) }
        body.addView(modeHint)

        // Bloc Google (caché si on choisit la voix du téléphone)
        val google = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(google)
        field(google, Store.CHIRP_KEY, "Clé API Google (Cloud ou AI Studio)", secret = true)

        // Liste déroulante des voix Chirp françaises (H = homme, F = femme), dans un champ arrondi
        val names = Voice.CHIRP_VOICES
        val labels = names.map { "$it (${if (it in Voice.FEMALE) "F" else "H"})" }
        val voiceBox = com.google.android.material.textfield.TextInputLayout(this, null,
            com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle).apply {
            hint = "Voix"
            val r = dp(14).toFloat()
            setBoxCornerRadii(r, r, r, r)
            boxStrokeColor = color(R.color.accent)
        }
        val voiceList = com.google.android.material.textfield.MaterialAutoCompleteTextView(voiceBox.context).apply {
            inputType = InputType.TYPE_NULL      // on choisit dans la liste, pas de clavier
            setSimpleItems(labels.toTypedArray())
            val cur = names.indexOf(Store.str(this@SettingsActivity, Store.CHIRP_VOICE).ifBlank { "Charon" }).coerceAtLeast(0)
            setText(labels[cur], false)
            setOnItemClickListener { _, _, pos, _ ->
                Store.setStr(this@SettingsActivity, Store.CHIRP_VOICE, names[pos])
                refreshSummaries()
            }
        }
        voiceBox.addView(voiceList)
        google.addView(voiceBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(10) })
        hint(google, "💡 Deux sortes de clés marchent : clé Google Cloud (API « Cloud Text-to-Speech » activée) → voix Chirp 3 HD ; " +
            "ou clé Google AI Studio (aistudio.google.com → Get API key) → voix Gemini, mêmes timbres. " +
            "L'appli trouve toute seule laquelle utiliser. En cas de souci : voix du téléphone.")

        body.addView(button("🔊  Tester la voix") {
            saveAll()
            Store.setStr(this@SettingsActivity, Store.GOOGLE_TTS_MODE, "")   // nouvelle clé : on re-teste Chirp d'abord
            Voice.speak(this@SettingsActivity, "Bonjour ! Voici la voix qui lira les réponses de l'IA.")
        })

        // Affiche / cache le bloc Google selon le segment choisi
        fun apply(chirp: Boolean) {
            google.visibility = if (chirp) android.view.View.VISIBLE else android.view.View.GONE
            modeHint.text = if (chirp) "Voix Chirp 3 HD / Gemini : plus naturelle, demande une clé Google."
                            else "Gratuite et sans internet, avec la voix installée sur le téléphone."
        }
        val isChirp = Store.str(this, Store.VOICE_ENGINE) == "chirp"
        group.check(if (isChirp) 2 else 1)
        apply(isChirp)
        group.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            Store.setStr(this, Store.VOICE_ENGINE, if (id == 2) "chirp" else "android")
            android.transition.TransitionManager.beginDelayedTransition(content)
            apply(id == 2)
            refreshSummaries()
        }
    }

    /** Petit texte d'aide gris sous les champs. */
    private fun hint(parent: LinearLayout, s: String) = parent.addView(Ui.text(this, s, 13, R.color.muted).apply {
        setPadding(0, Ui.dp(this@SettingsActivity, 10), 0, Ui.dp(this@SettingsActivity, 2))
        setLineSpacing(0f, 1.15f)
    })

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
