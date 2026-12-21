package com.svaug.livresaudio

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.svaug.livresaudio.databinding.ActivityLibraryBinding
import com.svaug.livresaudio.databinding.ItemBookBinding
import com.svaug.livresaudio.databinding.ItemBookGridBinding
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.tabs.TabLayout
import kotlin.math.roundToInt

/**
 * Bibliothèque en onglets : Séries, Livres, Films, Stand-up, Autres (et Masqués).
 * Seuls les onglets qui contiennent quelque chose sont affichés.
 * Chaque livre peut être changé de rubrique par un appui long.
 */
class LibraryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "book_id"     // livre choisi (renvoyé au lecteur)
        const val EXTRA_RESTART = "restart"     // true = reprendre depuis le début
        const val EXTRA_CURRENT = "current"     // livre en cours (mis en avant)
        const val HIDDEN_KEY = "HIDDEN"         // clé de la rubrique "Masqués"
        const val INBOX_KEY = "INBOX"           // clé de la rubrique "À trier" (dossiers du NAS juste ajoutés)
    }

    private lateinit var b: ActivityLibraryBinding
    private lateinit var adapter: LibraryAdapter
    private val dictation = Dictation(this)
    /** Clés des onglets affichés (nom de la rubrique, ou HIDDEN), dans l'ordre. */
    private var tabKeys = listOf<String>()
    private var currentTab: String? = null
    private var buildingTabs = false
    /** Texte cherché ("" = pas de recherche : on affiche l'onglet choisi). */
    private var query = ""

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            // Lecture ET écriture : l'écriture sert à « Supprimer les fichiers du téléphone ».
            // (Si le sélecteur n'a accordé que la lecture, on se contente de la lecture.)
            runCatching {
                contentResolver.takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.onFailure { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            Store.setRootUri(this, uri)
            scan()
        }
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(b.root)
        padForSystemBars(b.root)

        adapter = LibraryAdapter(
            currentId = intent.getStringExtra(EXTRA_CURRENT),
            onClick = { choose(it, restart = false) },
            onLongClick = { showActions(it) },
            onToggleDone = { Store.setDoneFolded(this, !Store.doneFolded(this)); show() },
        )
        b.list.adapter = adapter
        applyViewMode()
        // Liste ⇄ grille d'affiches (2 colonnes), mémorisé
        b.btnView.setOnClickListener {
            Store.setGridView(this, !Store.gridView(this))
            applyViewMode()
        }

        b.btnBack.setOnClickListener { finish() }
        setupSearch()
        b.btnFolder.setOnClickListener { chooseSource() }
        b.btnRefresh.setOnClickListener { scan() }
        b.btnSort.setOnClickListener {
            val m = 1 - Store.sortMode(this)
            Store.setSortMode(this, m)
            Toast.makeText(this, if (m == 0) "Tri : écoutés récemment" else "Tri : A → Z", Toast.LENGTH_SHORT).show()
            show()
        }
        b.txtEmpty.setOnClickListener { if (query.isBlank()) pickFolder.launch(Store.rootUri(this)) }

        b.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) {
                if (buildingTabs) return                       // ignore les changements faits par le code
                currentTab = tabKeys.getOrNull(t.position)
                currentTab?.let { Store.setLibraryTab(this@LibraryActivity, it) }
                show()
            }
            override fun onTabUnselected(t: TabLayout.Tab) {}
            override fun onTabReselected(t: TabLayout.Tab) {}
        })

        Library.load(this)
        currentTab = Store.libraryTab(this)
        show()
        if (Store.rootUri(this) == null && Nas.config(this) == null) pickFolder.launch(null)   // premier lancement
        computeDurations()
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    /** Applique le mode d'affichage : grille de 2 colonnes ou liste. */
    private fun applyViewMode() {
        val grid = Store.gridView(this)
        adapter.grid = grid
        b.list.layoutManager = if (grid) GridLayoutManager(this, 2).apply {
            // L'en-tête « Lus » occupe les 2 colonnes ; un livre, une seule
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (adapter.isHeader(position)) 2 else 1
            }
        } else LinearLayoutManager(this)
        b.btnView.setImageResource(if (grid) R.drawable.ic_list else R.drawable.ic_grid)   // icône = l'autre mode
        val pad = Ui.dp(this, if (grid) 7 else 0)
        b.list.setPadding(pad, b.list.paddingTop, pad, b.list.paddingBottom)
        adapter.notifyDataSetChanged()
    }

    /** Livres de chaque onglet (rubriques non vides, puis Masqués), triés selon le réglage. */
    /** Bouton dossier : choisir le dossier du téléphone, ou parcourir le NAS pour ajouter des livres. */
    private fun chooseSource() {
        val opts = mutableListOf(Opt("📱  Dossier du téléphone") { pickFolder.launch(Store.rootUri(this)) })
        if (Nas.config(this) != null) opts += Opt("🗄  Ajouter des dossiers du NAS") {
            startActivity(Intent(this, NasBrowserActivity::class.java))
        } else opts += Opt("🗄  NAS : à régler d'abord dans ⋮ → Réglages") {}
        OptionsSheet.show(this, "Ajouter des livres", listOf("Sources" to opts))
    }

    /** Un livre est "à trier" s'il vient d'être ajouté depuis le NAS (lui ou son dossier d'origine). */
    private fun inInbox(b: Book, inbox: Set<String>) = b.id in inbox || (b.parentId != null && b.parentId in inbox)

    private fun groups(): LinkedHashMap<String, List<Book>> {
        val hidden = Store.hidden(this)
        val inbox = Store.inbox(this)
        val sorted = if (Store.sortMode(this) == 0)
            Library.books.sortedByDescending { Store.lastPlayed(this, it.id) }   // tri stable : A→Z si jamais écouté
        else Library.books
        val out = LinkedHashMap<String, List<Book>>()
        // « À trier » en premier : tant qu'un livre y est, il n'apparaît pas ailleurs
        val toSort = sorted.filter { inInbox(it, inbox) }
        if (toSort.isNotEmpty()) out[INBOX_KEY] = toSort
        for (cat in Category.values()) {
            val list = sorted.filter { it.id !in hidden && !inInbox(it, inbox) && Store.category(this, it) == cat }
            if (list.isNotEmpty()) out[cat.name] = list
        }
        val hiddenBooks = sorted.filter { it.id in hidden && !inInbox(it, inbox) }
        if (hiddenBooks.isNotEmpty()) out[HIDDEN_KEY] = hiddenBooks
        return out
    }

    private fun labelOf(key: String) =
        if (key == HIDDEN_KEY) "Masqués" else if (key == INBOX_KEY) "À trier" else runCatching { Category.valueOf(key).label }.getOrDefault(key)

    /** Reconstruit les onglets (avec leur nombre de livres) puis la liste de l'onglet choisi. */
    private fun show() {
        val groups = groups()
        val keys = groups.keys.toList()
        if (currentTab !in keys) currentTab = keys.firstOrNull()

        buildingTabs = true
        if (keys != tabKeys) {
            b.tabs.removeAllTabs()
            keys.forEach { b.tabs.addTab(b.tabs.newTab()) }
            tabKeys = keys
        }
        keys.forEachIndexed { i, k -> b.tabs.getTabAt(i)?.text = "${labelOf(k)} (${groups[k]!!.size})" }
        b.tabs.getTabAt(keys.indexOf(currentTab).coerceAtLeast(0))?.select()
        buildingTabs = false
        b.tabs.visibility = if (keys.isEmpty()) View.GONE else View.VISIBLE

        // En recherche : on cache les onglets et on montre les résultats de toutes les rubriques
        val searching = query.isNotBlank()
        if (searching) b.tabs.visibility = View.GONE
        if (searching) adapter.rows = search(query)
        else {
            // Les livres terminés descendent dans une section « Lus » en bas de l'onglet
            // (repliable d'un appui sur son titre), pour ne garder en haut que ce qu'on écoute.
            val all = groups[currentTab] ?: emptyList()
            val (done, rest) = all.partition { Store.status(this, it.id) == Status.DONE }
            val folded = Store.doneFolded(this)
            adapter.rows = rest + (if (done.isEmpty()) emptyList()
                else listOf(LibraryAdapter.DoneHeader(done.size, folded)) + (if (folded) emptyList() else done))
        }
        adapter.notifyDataSetChanged()

        if (searching) {
            // Aucun résultat : on le dit (sinon l'écran serait juste vide)
            b.txtEmpty.visibility = if (adapter.items.isEmpty()) View.VISIBLE else View.GONE
            b.txtEmpty.text = "Aucun livre ne correspond à « $query »."
            return
        }
        b.txtEmpty.visibility = if (Library.books.isEmpty()) View.VISIBLE else View.GONE
        b.txtEmpty.text = if (Store.rootUri(this) == null && Nas.config(this) == null)
            "Touche ici pour choisir le dossier qui contient tes livres audio.\n\nChaque sous-dossier = un livre, une série ou un film.\nLe NAS se règle dans ⋮ → Réglages."
        else
            "Aucun fichier audio trouvé.\n\nTouche ici pour choisir un autre dossier, ou ↻ pour actualiser."
    }

    // ------------------------------------------------------------------
    // Recherche
    // ------------------------------------------------------------------

    private fun setupSearch() {
        b.btnSearch.setOnClickListener { openSearch() }
        b.btnSearchClose.setOnClickListener { closeSearch() }
        // On filtre à chaque lettre tapée
        b.searchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { query = e?.toString()?.trim() ?: ""; show() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {}
        })
        // Touche « Rechercher » du clavier : on range juste le clavier
        b.searchInput.setOnEditorActionListener { v, _, _ -> hideKeyboard(v); true }
        // Bouton retour du téléphone : ferme d'abord la recherche
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (b.searchBar.visibility == View.VISIBLE) closeSearch() else finish()
            }
        })
    }

    private fun openSearch() {
        b.searchBar.visibility = View.VISIBLE
        b.searchInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.showSoftInput(b.searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeSearch() {
        hideKeyboard(b.searchInput)
        b.searchInput.setText("")          // remet query à "" et réaffiche les onglets
        b.searchBar.visibility = View.GONE
    }

    private fun hideKeyboard(v: View) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(v.windowToken, 0)
    }

    /**
     * Livres dont le titre (affiché ou d'origine) ou un nom de fichier contient tous les mots cherchés.
     * Sans tenir compte des majuscules ni des accents : « eleve » trouve « Élève ».
     * Les correspondances dans le titre passent avant celles trouvées seulement dans les fichiers.
     */
    private fun search(q: String): List<Book> {
        val words = normalize(q).split(' ').filter { it.isNotBlank() }
        fun matches(text: String) = normalize(text).let { t -> words.all { it in t } }
        val inTitle = Library.books.filter { matches(it.displayTitle + " " + it.title) }
        val inFiles = Library.books.filter { it !in inTitle && it.tracks.any { t -> matches(t.name) } }
        return inTitle + inFiles
    }

    /** "Élève à l'École" → "eleve a l'ecole" (minuscules, sans accents). */
    private fun normalize(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")

    /** Analyse téléphone + NAS dans un fil séparé (pour ne pas figer l'écran). */
    private fun scan() {
        if (Store.rootUri(this) == null && Nas.config(this) == null) { pickFolder.launch(null); return }
        b.scanning.visibility = View.VISIBLE
        b.btnRefresh.isEnabled = false
        Thread {
            val result = runCatching { Library.scan(applicationContext) }
            runOnUiThread {
                b.scanning.visibility = View.GONE
                b.btnRefresh.isEnabled = true
                result.onSuccess { r ->
                    val msg = "${r.count} livre(s)" + (r.nasError?.let { "\nNAS non mis à jour : $it" } ?: "")
                    Toast.makeText(this, msg, if (r.nasError != null) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
                }
                result.onFailure { Toast.makeText(this, "Analyse impossible : ${it.message}", Toast.LENGTH_LONG).show() }
                show()
                computeDurations()
            }
        }.start()
    }

    private fun computeDurations() {
        Library.computeDurationsAsync(this) { runOnUiThread { if (!isFinishing) show() } }
    }

    private fun choose(book: Book, restart: Boolean) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_BOOK_ID, book.id).putExtra(EXTRA_RESTART, restart))
        finish()
    }

    /** Appui long : options rangées par groupes, séparés par un trait. */
    private fun showActions(book: Book) {
        val refresh = { show() }
        val groups = mutableListOf<Pair<String, List<Opt>>>()
        // Livre « à trier » : on décide d'abord s'il reste dans la bibliothèque
        if (inInbox(book, Store.inbox(this))) groups += "À trier" to inboxOptions(book)
        groups += listOf(
            "Écouter" to listOf(
                Opt("▶  Reprendre") { choose(book, restart = false) },
                Opt("⏮  Écouter depuis le début") { choose(book, restart = true) },
            ),
            "Présentation" to BookActions.presentation(this, book, refresh),
            "IA" to listOf(
                Opt("🎬  Donne-moi envie (pitch)") { BookActions.pitch(this, book) },
                Opt("💬  Poser une question  🎤") {
                    val p = Store.progress(this, book.id)
                    BookActions.askQuestion(this, book, p.index, p.position, dictation)
                },
                Opt("✨  Que écouter ensuite ?") { BookActions.recommend(this, book) },
            ),
            "Suivi" to BookActions.tracking(this, book, refresh),
        )
        if (book.isNas || book.parentId?.startsWith("nas:") == true) groups += "NAS" to nasOptions(book)
        groups += "Supprimer" to listOf(Opt("🗑  Supprimer ce livre…") { deleteBook(book) })
        OptionsSheet.show(this, book.displayTitle, groups)
    }

    /** Dossier du NAS d'origine (pour un spectacle découpé, c'est celui du dossier parent). */
    private fun nasFolderId(book: Book) = book.parentId ?: book.id

    /** Garder (dans sa rubrique ou une autre) ou retirer un livre fraîchement ajouté. */
    private fun inboxOptions(book: Book): List<Opt> {
        val folder = nasFolderId(book)
        val cat = Store.category(this, book)
        return listOf(
            Opt("✓  Garder dans « ${cat.label} »") { Store.setInbox(this, folder, false); show() },
            Opt("🗂  Garder dans une autre rubrique…") {
                val cats = Category.values()
                AlertDialog.Builder(this)
                    .setTitle("Ranger « ${book.displayTitle} » dans…")
                    .setItems(cats.map { it.label }.toTypedArray()) { _, which ->
                        Store.setCategory(this, folder, cats[which])
                        Store.setInbox(this, folder, false)
                        Library.rebuild(this)
                        show()
                    }
                    .show()
            },
            Opt("✕  Ne pas garder (retirer)") { confirmRemove(book) },
        )
    }

    /** Téléchargement sur le téléphone / suppression de la copie / retrait de la bibliothèque. */
    private fun nasOptions(book: Book): List<Opt> {
        val (ready, total) = Offline.progress(this, book)
        val list = mutableListOf<Opt>()
        if (ready < total) list += Opt(
            if (ready == 0) "⬇  Télécharger sur le téléphone ($total fichiers)"
            else "⬇  Finir le téléchargement ($ready/$total)"
        ) {
            val n = Offline.download(this, book)
            Toast.makeText(this,
                if (n > 0) "$n fichier(s) en téléchargement (voir la notification). Lecture hors ligne dès qu'ils sont prêts."
                else "Téléchargement déjà en cours", Toast.LENGTH_LONG).show()
        }
        if (ready > 0) list += Opt("🗑  Supprimer du téléphone (${Offline.sizeMb(this, book)} Mo)") {
            Offline.delete(this, book); show()
        }
        if (book.parentId == null || inInbox(book, Store.inbox(this)).not()) {
            list += Opt("✕  Retirer de la bibliothèque") { confirmRemove(book) }
        }
        return list
    }

    /**
     * Supprimer un livre :
     * - NAS : on le retire de la bibliothèque (les fichiers du NAS ne sont jamais touchés) ;
     * - téléphone : au choix, le retirer en gardant les fichiers, ou effacer les fichiers (définitif).
     */
    private fun deleteBook(book: Book) {
        if (book.isNas || book.parentId?.startsWith("nas:") == true) { confirmRemove(book); return }
        val size = "${book.tracks.size} fichier" + if (book.tracks.size > 1) "s" else ""
        AlertDialog.Builder(this)
            .setTitle("Supprimer « ${book.displayTitle} »")
            .setItems(arrayOf(
                "Retirer de la bibliothèque (garder les fichiers)",
                "Effacer les fichiers du téléphone ($size)",
            )) { _, which ->
                if (which == 0) removePhone(book, deleteFiles = false)
                else AlertDialog.Builder(this)
                    // Double confirmation : effacer des fichiers ne peut pas être annulé
                    .setTitle("Effacer définitivement ?")
                    .setMessage("Les $size de « ${book.displayTitle} » seront effacés du téléphone. " +
                        "Impossible d'annuler.")
                    .setPositiveButton("Effacer") { _, _ -> removePhone(book, deleteFiles = true) }
                    .setNegativeButton("Annuler", null)
                    .show()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    /** Retrait / effacement d'un livre du téléphone, hors du fil principal. */
    private fun removePhone(book: Book, deleteFiles: Boolean) {
        val app = applicationContext
        Thread {
            val r = runCatching { Library.removePhoneBook(app, book, deleteFiles) }
            runOnUiThread {
                r.onSuccess {
                    Toast.makeText(this, if (deleteFiles) "Livre effacé du téléphone." else "Livre retiré de la bibliothèque.", Toast.LENGTH_SHORT).show()
                }
                r.onFailure { e ->
                    // Cas typique : le dossier a été choisi avant cette version, en lecture seule
                    val msg = if (e is SecurityException)
                        "Android refuse l'effacement : l'appli n'a que le droit de lecture sur ce dossier.\n\n" +
                            "Touche 📁 → « Dossier du téléphone » et choisis à nouveau le même dossier pour autoriser l'écriture, puis réessaie."
                    else "Effacement impossible : ${e.message}"
                    AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show()
                }
                show()
            }
        }.start()
    }

    private fun confirmRemove(book: Book) {
        val folder = nasFolderId(book)
        AlertDialog.Builder(this)
            .setMessage("Retirer « ${folder.substringAfterLast('/')} » de la bibliothèque ?\n" +
                "(Seulement ce livre ; il ne reviendra pas à l'actualisation.)\n" +
                "Les fichiers du NAS ne sont pas touchés ; la copie téléchargée sur le téléphone est effacée.")
            .setPositiveButton("Retirer") { _, _ -> Library.removeNasBook(this, folder); show() }
            .setNegativeButton("Annuler", null)
            .show()
    }
}

/**
 * Fait le lien entre les livres de l'onglet et leur affichage :
 * carte en liste (item_book.xml) ou affiche en grille (item_book_grid.xml).
 */
class LibraryAdapter(
    val currentId: String?,
    private val onClick: (Book) -> Unit,
    private val onLongClick: (Book) -> Unit,
    private val onToggleDone: () -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** En-tête de la section « Lus » (nombre de livres terminés, repliée ou non). */
    data class DoneHeader(val count: Int, val folded: Boolean)

    /** Les lignes affichées : des livres (Book) et, éventuellement, l'en-tête DoneHeader. */
    var rows: List<Any> = emptyList()
    /** Seulement les livres (sans l'en-tête). */
    val items: List<Book> get() = rows.filterIsInstance<Book>()
    var grid = false

    fun isHeader(position: Int) = rows.getOrNull(position) is DoneHeader

    class HeaderVH(val t: android.widget.TextView) : RecyclerView.ViewHolder(t)

    class ListVH(val b: ItemBookBinding) : RecyclerView.ViewHolder(b.root)
    class GridVH(val b: ItemBookGridBinding) : RecyclerView.ViewHolder(b.root)

    override fun getItemCount() = rows.size
    override fun getItemViewType(position: Int) = if (isHeader(position)) 2 else if (grid) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        if (viewType == 2) {
            // Titre de section « ✓ Lus (3) ▾ » : texte teal, trait fin au-dessus, toute la largeur
            val ctx = parent.context
            val d = ctx.resources.displayMetrics.density
            val t = android.widget.TextView(ctx).apply {
                textSize = 15f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(ContextCompat.getColor(ctx, R.color.accent))
                setPadding((20 * d).toInt(), (22 * d).toInt(), (20 * d).toInt(), (10 * d).toInt())
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                val ripple = android.util.TypedValue().also {
                    ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
                }.resourceId
                setBackgroundResource(ripple)
            }
            return HeaderVH(t)
        }
        return if (viewType == 1) GridVH(ItemBookGridBinding.inflate(inf, parent, false))
        else ListVH(ItemBookBinding.inflate(inf, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is HeaderVH) {
            val h = rows[position] as DoneHeader
            holder.t.text = "✓  Lus (${h.count})   " + if (h.folded) "▸ afficher" else "▾"
            holder.t.setOnClickListener { onToggleDone() }
            return
        }
        val book = rows[position] as Book
        val ctx = holder.itemView.context
        val p = Store.progress(ctx, book.id)
        val f = book.fraction(p)
        val pct = (f * 100).roundToInt()
        val status = Store.status(ctx, book.id)
        val reads = Store.readCount(ctx, book.id)
        val isCurrent = book.id == currentId
        val left = book.remainingMs(p)
        val badges = listOfNotNull(
            if (isCurrent) "EN ÉCOUTE" else null,
            if (book.isNas || book.parentId?.startsWith("nas:") == true) Offline.progress(ctx, book).let { (r, t) ->
                when { r == t -> "⬇ HORS LIGNE"; r > 0 -> "⬇ $r/$t"; else -> "NAS" }
            } else null,
            if (reads > 0) "LU $reads×" else null,
        ).joinToString("  ·  ")
        val statusColor = ContextCompat.getColor(ctx, if (status == Status.IN_PROGRESS) R.color.accent else R.color.muted)

        // Éléments communs aux deux présentations
        val card: com.google.android.material.card.MaterialCardView
        when (holder) {
            is ListVH -> {
                val b = holder.b
                card = b.card
                b.badges.text = badges
                b.badges.visibility = if (badges.isEmpty()) View.GONE else View.VISIBLE
                b.title.text = book.displayTitle
                b.info.text = buildString {
                    append("${book.tracks.size} fichier")
                    if (book.tracks.size > 1) append("s")
                    if (book.totalMs > 0) append(" · ${book.hours(book.totalMs)}")
                }
                b.progress.progress = (f * 1000).toInt()
                b.status.text = when (status) {
                    Status.NEW -> "Pas encore commencé"
                    Status.DONE -> "Terminé ✓"
                    Status.IN_PROGRESS -> "$pct % écouté" + if (left >= 0) " · reste ${book.hours(left)}" else ""
                }
                b.status.setTextColor(statusColor)
                Covers.load(ctx, book.cover, b.cover, 300)
            }
            is GridVH -> {
                val b = holder.b
                card = b.card
                b.badges.text = badges
                b.badges.visibility = if (badges.isEmpty()) View.GONE else View.VISIBLE
                b.title.text = book.displayTitle
                b.progress.progress = (f * 1000).toInt()
                b.status.text = when (status) {
                    Status.NEW -> if (book.totalMs > 0) book.hours(book.totalMs) else "Nouveau"
                    Status.DONE -> "Terminé ✓"
                    Status.IN_PROGRESS -> "$pct %" + if (left >= 0) " · ${book.hours(left)}" else ""
                }
                b.status.setTextColor(statusColor)
                Covers.load(ctx, book.cover, b.cover, 500)
            }
            else -> return
        }

        // Livre en cours : contour teal et fond plus clair
        val d = ctx.resources.displayMetrics.density
        card.strokeWidth = if (isCurrent) (2 * d).toInt() else 0
        card.setCardBackgroundColor(ContextCompat.getColor(ctx, if (isCurrent) R.color.tealSoft else R.color.surface))
        card.setOnClickListener { onClick(book) }
        card.setOnLongClickListener { onLongClick(book); true }
    }
}
