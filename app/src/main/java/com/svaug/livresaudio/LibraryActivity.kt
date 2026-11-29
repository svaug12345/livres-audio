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
import com.google.android.material.tabs.TabLayout
import kotlin.math.roundToInt

/**
 * Bibliothèque en onglets : Séries, Films, Stand-up, Livres, Autres (et Masqués).
 * Seuls les onglets qui contiennent quelque chose sont affichés.
 * Chaque livre peut être changé de rubrique par un appui long.
 */
class LibraryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "book_id"     // livre choisi (renvoyé au lecteur)
        const val EXTRA_RESTART = "restart"     // true = reprendre depuis le début
        const val EXTRA_CURRENT = "current"     // livre en cours (mis en avant)
        const val HIDDEN_KEY = "HIDDEN"         // clé de la rubrique "Masqués"
    }

    private lateinit var b: ActivityLibraryBinding
    private lateinit var adapter: LibraryAdapter
    private val dictation = Dictation(this)
    /** Clés des onglets affichés (nom de la rubrique, ou HIDDEN), dans l'ordre. */
    private var tabKeys = listOf<String>()
    private var currentTab: String? = null
    private var buildingTabs = false

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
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
        )
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter

        b.btnBack.setOnClickListener { finish() }
        b.btnFolder.setOnClickListener { pickFolder.launch(Store.rootUri(this)) }
        b.btnRefresh.setOnClickListener { scan() }
        b.btnSort.setOnClickListener {
            val m = 1 - Store.sortMode(this)
            Store.setSortMode(this, m)
            Toast.makeText(this, if (m == 0) "Tri : écoutés récemment" else "Tri : A → Z", Toast.LENGTH_SHORT).show()
            show()
        }
        b.txtEmpty.setOnClickListener { pickFolder.launch(Store.rootUri(this)) }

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

    /** Livres de chaque onglet (rubriques non vides, puis Masqués), triés selon le réglage. */
    private fun groups(): LinkedHashMap<String, List<Book>> {
        val hidden = Store.hidden(this)
        val sorted = if (Store.sortMode(this) == 0)
            Library.books.sortedByDescending { Store.lastPlayed(this, it.id) }   // tri stable : A→Z si jamais écouté
        else Library.books
        val out = LinkedHashMap<String, List<Book>>()
        for (cat in Category.values()) {
            val list = sorted.filter { it.id !in hidden && Store.category(this, it) == cat }
            if (list.isNotEmpty()) out[cat.name] = list
        }
        val hiddenBooks = sorted.filter { it.id in hidden }
        if (hiddenBooks.isNotEmpty()) out[HIDDEN_KEY] = hiddenBooks
        return out
    }

    private fun labelOf(key: String) =
        if (key == HIDDEN_KEY) "Masqués" else runCatching { Category.valueOf(key).label }.getOrDefault(key)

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

        adapter.items = groups[currentTab] ?: emptyList()
        adapter.notifyDataSetChanged()

        b.txtEmpty.visibility = if (Library.books.isEmpty()) View.VISIBLE else View.GONE
        b.txtEmpty.text = if (Store.rootUri(this) == null && Nas.config(this) == null)
            "Touche ici pour choisir le dossier qui contient tes livres audio.\n\nChaque sous-dossier = un livre, une série ou un film.\nLe NAS se règle dans ⋮ → Réglages."
        else
            "Aucun fichier audio trouvé.\n\nTouche ici pour choisir un autre dossier, ou ↻ pour actualiser."
    }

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
        OptionsSheet.show(this, book.displayTitle, listOf(
            "Écouter" to listOf(
                Opt("▶  Reprendre") { choose(book, restart = false) },
                Opt("⏮  Écouter depuis le début") { choose(book, restart = true) },
            ),
            "Présentation" to BookActions.presentation(this, book, refresh),
            "IA" to listOf(
                Opt("🎤  Poser une question à voix haute") {
                    val p = Store.progress(this, book.id)
                    BookActions.askByVoice(this, book, p.index, p.position, dictation)
                },
                Opt("💬  Poser une question écrite") {
                    val p = Store.progress(this, book.id)
                    BookActions.askQuestion(this, book, p.index, p.position, dictation)
                },
                Opt("✨  Que écouter ensuite ?") { BookActions.recommend(this, book) },
            ),
            "Suivi" to BookActions.tracking(this, book, refresh),
        ))
    }
}

/** Fait le lien entre les livres de l'onglet et les cartes affichées (item_book.xml). */
class LibraryAdapter(
    val currentId: String?,
    private val onClick: (Book) -> Unit,
    private val onLongClick: (Book) -> Unit,
) : RecyclerView.Adapter<LibraryAdapter.BookVH>() {

    var items: List<Book> = emptyList()

    class BookVH(val b: ItemBookBinding) : RecyclerView.ViewHolder(b.root)

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        BookVH(ItemBookBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(h: BookVH, position: Int) {
        val book = items[position]
        val ctx = h.itemView.context
        val p = Store.progress(ctx, book.id)
        val f = book.fraction(p)
        val status = Store.status(ctx, book.id)
        val reads = Store.readCount(ctx, book.id)
        val isCurrent = book.id == currentId

        h.b.badges.text = listOfNotNull(
            if (isCurrent) "EN ÉCOUTE" else null,
            if (book.isNas) "NAS" else null,
            if (reads > 0) "LU $reads×" else null,
        ).joinToString("  ·  ")
        h.b.badges.visibility = if (h.b.badges.text.isEmpty()) View.GONE else View.VISIBLE

        h.b.title.text = book.displayTitle
        h.b.info.text = buildString {
            append("${book.tracks.size} fichier")
            if (book.tracks.size > 1) append("s")
            if (book.totalMs > 0) append(" · ${formatHours(book.totalMs)}")
        }

        h.b.progress.progress = (f * 1000).toInt()
        h.b.status.text = when (status) {
            Status.NEW -> "Pas encore commencé"
            Status.DONE -> "Terminé ✓"
            Status.IN_PROGRESS -> {
                val left = book.remainingMs(p)
                "${(f * 100).roundToInt()} %" + if (left >= 0) " · reste ${formatHours(left)}" else ""
            }
        }
        h.b.status.setTextColor(
            ContextCompat.getColor(ctx, if (status == Status.IN_PROGRESS) R.color.accent else R.color.muted)
        )

        Covers.load(ctx, book.cover, h.b.cover, 300)

        val d = ctx.resources.displayMetrics.density
        h.b.card.strokeWidth = if (isCurrent) (2 * d).toInt() else 0
        h.b.card.setCardBackgroundColor(ContextCompat.getColor(ctx, if (isCurrent) R.color.tealSoft else R.color.surface))
        h.b.card.setOnClickListener { onClick(book) }
        h.b.card.setOnLongClickListener { onLongClick(book); true }
    }
}
