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
import com.google.android.material.tabs.TabLayout
import com.svaug.livresaudio.databinding.ActivityLibraryBinding
import com.svaug.livresaudio.databinding.ItemBookBinding
import kotlin.math.roundToInt

/** Écran Bibliothèque : onglets par statut, cartes de livres, actions par appui long. */
class LibraryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "book_id"     // livre choisi (renvoyé au lecteur)
        const val EXTRA_RESTART = "restart"     // true = reprendre depuis le début
        const val EXTRA_CURRENT = "current"     // livre en cours (mis en avant)

        // Les onglets, dans l'ordre d'affichage
        private const val TAB_IN_PROGRESS = 0
        private const val TAB_NEW = 1
        private const val TAB_DONE = 2
        private const val TAB_ALL = 3
        private const val TAB_HIDDEN = 4
        private val TAB_NAMES = listOf("En cours", "Nouveaux", "Terminés", "Tous", "Masqués")
    }

    private lateinit var b: ActivityLibraryBinding
    private lateinit var adapter: BookAdapter
    private var tab = TAB_ALL

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            // On garde l'autorisation de lecture du dossier pour toujours (même après redémarrage)
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            Store.setRootUri(this, uri)
            scan()
        }
    }

    /** Retour de l'écran de couverture : on ré-affiche. */
    private val coverResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { show() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(b.root)
        padForSystemBars(b.root)

        adapter = BookAdapter(
            currentId = intent.getStringExtra(EXTRA_CURRENT),
            onClick = { choose(it, restart = false) },
            onLongClick = { showActions(it) },
        )
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter

        b.btnBack.setOnClickListener { finish() }
        b.btnFolder.setOnClickListener { pickFolder.launch(Store.rootUri(this)) }
        b.btnRefresh.setOnClickListener { scan() }
        b.txtEmpty.setOnClickListener { if (Library.books.isEmpty()) pickFolder.launch(Store.rootUri(this)) }

        Library.load(this)

        // Onglet de départ : le dernier utilisé, sinon "En cours" s'il y a des livres commencés
        TAB_NAMES.forEach { b.tabs.addTab(b.tabs.newTab().setText(it)) }
        tab = Store.libraryTab(this).takeIf { it >= 0 }
            ?: if (filtered(TAB_IN_PROGRESS).isNotEmpty()) TAB_IN_PROGRESS else TAB_ALL
        b.tabs.getTabAt(tab)?.select()
        b.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) {
                tab = t.position
                Store.setLibraryTab(this@LibraryActivity, tab)
                show()
            }
            override fun onTabUnselected(t: TabLayout.Tab) {}
            override fun onTabReselected(t: TabLayout.Tab) {}
        })

        show()
        if (Store.rootUri(this) == null) pickFolder.launch(null)   // premier lancement
        computeDurations()
    }

    override fun onResume() {
        super.onResume()
        show()   // les avancements ont pu bouger
    }

    /** Livres de l'onglet demandé. Les livres masqués n'apparaissent que dans "Masqués". */
    private fun filtered(t: Int): List<Book> {
        val hidden = Store.hidden(this)
        return Library.books.filter { bk ->
            val isHidden = bk.id in hidden
            when (t) {
                TAB_HIDDEN -> isHidden
                TAB_ALL -> !isHidden
                else -> !isHidden && Store.status(this, bk.id) == when (t) {
                    TAB_IN_PROGRESS -> Status.IN_PROGRESS
                    TAB_NEW -> Status.NEW
                    else -> Status.DONE
                }
            }
        }
    }

    private fun show() {
        // Compteurs dans les onglets : "En cours (3)"
        TAB_NAMES.forEachIndexed { i, name -> b.tabs.getTabAt(i)?.text = "$name (${filtered(i).size})" }

        val list = filtered(tab)
        adapter.items = list
        adapter.notifyDataSetChanged()
        b.txtEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        b.txtEmpty.text = when {
            Store.rootUri(this) == null ->
                "Touche ici pour choisir le dossier qui contient tes livres audio.\n\nChaque sous-dossier = un livre ou une série."
            Library.books.isEmpty() ->
                "Aucun fichier audio trouvé.\n\nTouche ici pour choisir un autre dossier, ou ↻ pour actualiser."
            tab == TAB_HIDDEN -> "Aucun livre masqué.\n\nAppui long sur un livre → Masquer."
            else -> "Rien dans cet onglet."
        }
    }

    /** Analyse le dossier dans un fil séparé (pour ne pas figer l'écran). */
    private fun scan() {
        val root = Store.rootUri(this) ?: run { pickFolder.launch(null); return }
        b.scanning.visibility = View.VISIBLE
        b.btnRefresh.isEnabled = false
        Thread {
            val result = runCatching { Library.scan(applicationContext, root) }
            runOnUiThread {
                b.scanning.visibility = View.GONE
                b.btnRefresh.isEnabled = true
                result.onSuccess { Toast.makeText(this, "${it.size} livre(s) trouvé(s)", Toast.LENGTH_SHORT).show() }
                result.onFailure {
                    Toast.makeText(this, "Impossible de lire le dossier : ${it.message}", Toast.LENGTH_LONG).show()
                }
                show()
                computeDurations()
            }
        }.start()
    }

    /** Durées des fichiers calculées en arrière-plan ; la liste se met à jour au fur et à mesure. */
    private fun computeDurations() {
        Library.computeDurationsAsync(this) { runOnUiThread { if (!isFinishing) show() } }
    }

    private fun choose(book: Book, restart: Boolean) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_BOOK_ID, book.id).putExtra(EXTRA_RESTART, restart))
        finish()
    }

    /** Appui long : toutes les actions possibles sur un livre. */
    private fun showActions(book: Book) {
        val status = Store.status(this, book.id)
        val hidden = book.id in Store.hidden(this)
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += "▶  Reprendre où j'en étais" to { choose(book, restart = false) }
        actions += "⏮  Écouter depuis le début" to { choose(book, restart = true) }
        actions += "🖼  Changer la couverture" to {
            coverResult.launch(Intent(this, CoverSearchActivity::class.java).putExtra(CoverSearchActivity.EXTRA_BOOK_ID, book.id))
        }
        if (status != Status.DONE) actions += "✓  Marquer comme terminé" to {
            val p = Store.progress(this, book.id)
            Store.saveProgress(this, book.id, p.copy(index = book.tracks.size - 1, finished = true))
            show()
        }
        if (status != Status.NEW) actions += "↺  Marquer comme nouveau" to {
            Store.resetProgress(this, book.id)
            show()
        }
        actions += (if (hidden) "👁  Ne plus masquer" else "🙈  Masquer ce livre") to {
            Store.setHidden(this, book.id, !hidden)
            Toast.makeText(this, if (hidden) "Livre de nouveau visible" else "Livre masqué (onglet « Masqués »)", Toast.LENGTH_SHORT).show()
            show()
        }
        AlertDialog.Builder(this)
            .setTitle(book.displayTitle)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }
}

/** Fait le lien entre la liste des livres et les cartes affichées (item_book.xml). */
class BookAdapter(
    val currentId: String?,
    private val onClick: (Book) -> Unit,
    private val onLongClick: (Book) -> Unit,
) : RecyclerView.Adapter<BookAdapter.VH>() {

    var items: List<Book> = emptyList()

    class VH(val b: ItemBookBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemBookBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val book = items[position]
        val ctx = h.itemView.context
        val p = Store.progress(ctx, book.id)
        val f = book.fraction(p)
        val status = Store.status(ctx, book.id)
        val reads = Store.readCount(ctx, book.id)
        val isCurrent = book.id == currentId

        // Badges en capitales au-dessus du titre
        h.b.badges.text = listOfNotNull(
            if (isCurrent) "EN ÉCOUTE" else null,
            book.kind?.uppercase(),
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

        // Livre en cours : contour teal et fond plus clair
        val d = ctx.resources.displayMetrics.density
        h.b.card.strokeWidth = if (isCurrent) (2 * d).toInt() else 0
        h.b.card.setCardBackgroundColor(ContextCompat.getColor(ctx, if (isCurrent) R.color.tealSoft else R.color.surface))
        h.b.card.setOnClickListener { onClick(book) }
        h.b.card.setOnLongClickListener { onLongClick(book); true }
    }
}
