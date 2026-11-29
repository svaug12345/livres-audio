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
import com.svaug.livresaudio.databinding.ItemHeaderBinding
import kotlin.math.roundToInt

/**
 * Bibliothèque rangée en rubriques : Séries, Films, Livres, Autres (puis Masqués).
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

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            Store.setRootUri(this, uri)
            scan()
        }
    }

    private val coverResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { show() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(b.root)
        padForSystemBars(b.root)

        adapter = LibraryAdapter(
            currentId = intent.getStringExtra(EXTRA_CURRENT),
            onClick = { choose(it, restart = false) },
            onLongClick = { showActions(it) },
            onHeader = { key -> Store.toggleCollapsed(this, key); show() },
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

        Library.load(this)
        show()
        if (Store.rootUri(this) == null && Nas.config(this) == null) pickFolder.launch(null)   // premier lancement
        computeDurations()
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    /** Construit la liste affichée : en-tête de rubrique, puis ses livres (si dépliée). */
    private fun show() {
        val hidden = Store.hidden(this)
        val collapsed = Store.collapsed(this)
        val sorted = if (Store.sortMode(this) == 0)
            Library.books.sortedByDescending { Store.lastPlayed(this, it.id) }   // tri stable : A→Z si jamais écouté
        else Library.books

        val rows = mutableListOf<Row>()
        for (cat in Category.values()) {
            val list = sorted.filter { it.id !in hidden && Store.category(this, it) == cat }
            if (list.isEmpty()) continue
            val folded = cat.name in collapsed
            rows += Row.Header(cat.name, cat.label, list.size, folded)
            if (!folded) list.forEach { rows += Row.Item(it) }
        }
        val hiddenBooks = sorted.filter { it.id in hidden }
        if (hiddenBooks.isNotEmpty()) {
            val folded = HIDDEN_KEY in collapsed
            rows += Row.Header(HIDDEN_KEY, "Masqués", hiddenBooks.size, folded)
            if (!folded) hiddenBooks.forEach { rows += Row.Item(it) }
        }
        adapter.rows = rows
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

    /** Appui long : toutes les actions possibles sur un livre. */
    private fun showActions(book: Book) {
        val status = Store.status(this, book.id)
        val hidden = book.id in Store.hidden(this)
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += "▶  Reprendre" to { choose(book, restart = false) }
        actions += "⏮  Écouter depuis le début" to { choose(book, restart = true) }
        actions += "🗂  Rubrique : ${Store.category(this, book).label}…" to { askCategory(book) }
        actions += "🖼  Changer la couverture" to {
            coverResult.launch(Intent(this, CoverSearchActivity::class.java).putExtra(CoverSearchActivity.EXTRA_BOOK_ID, book.id))
        }
        actions += "✨  Que écouter ensuite ? (Claude)" to { recommend(book) }
        if (status != Status.DONE) actions += "✓  Marquer comme terminé" to {
            val p = Store.progress(this, book.id)
            Store.saveProgress(this, book.id, p.copy(index = book.tracks.size - 1, finished = true))
            show()
        }
        if (status != Status.NEW) actions += "↺  Marquer comme non commencé" to {
            Store.resetProgress(this, book.id)
            show()
        }
        actions += (if (hidden) "👁  Ne plus masquer" else "🙈  Masquer") to {
            Store.setHidden(this, book.id, !hidden)
            show()
        }
        AlertDialog.Builder(this)
            .setTitle(book.displayTitle)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }

    /** Changer la rubrique d'un livre (Séries / Films / Livres / Autres). */
    private fun askCategory(book: Book) {
        val cats = Category.values()
        AlertDialog.Builder(this)
            .setTitle("Ranger « ${book.displayTitle} » dans…")
            .setSingleChoiceItems(cats.map { it.label }.toTypedArray(), cats.indexOf(Store.category(this, book))) { d, which ->
                Store.setCategory(this, book.id, cats[which])
                d.dismiss()
                show()
            }
            .show()
    }

    private fun recommend(book: Book) {
        val wait = AlertDialog.Builder(this).setMessage("Claude réfléchit…").setCancelable(false).show()
        Claude.async(this, { Claude.recommend(this, book) }) { r ->
            wait.dismiss()
            AlertDialog.Builder(this)
                .setTitle("Que écouter ensuite ?")
                .setMessage(r.getOrElse { "Impossible : ${it.message}" })
                .setPositiveButton("OK", null)
                .show()
        }
    }
}

/** Une ligne de la liste : soit un en-tête de rubrique, soit un livre. */
sealed class Row {
    data class Header(val key: String, val label: String, val count: Int, val collapsed: Boolean) : Row()
    data class Item(val book: Book) : Row()
}

/** Fait le lien entre les lignes et leur affichage (item_header.xml / item_book.xml). */
class LibraryAdapter(
    val currentId: String?,
    private val onClick: (Book) -> Unit,
    private val onLongClick: (Book) -> Unit,
    private val onHeader: (String) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var rows: List<Row> = emptyList()

    class HeaderVH(val b: ItemHeaderBinding) : RecyclerView.ViewHolder(b.root)
    class BookVH(val b: ItemBookBinding) : RecyclerView.ViewHolder(b.root)

    override fun getItemCount() = rows.size
    override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return if (viewType == 0) HeaderVH(ItemHeaderBinding.inflate(inf, parent, false))
        else BookVH(ItemBookBinding.inflate(inf, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.Header -> bindHeader(holder as HeaderVH, row)
            is Row.Item -> bindBook(holder as BookVH, row.book)
        }
    }

    private fun bindHeader(h: HeaderVH, row: Row.Header) {
        h.b.label.text = row.label
        h.b.count.text = row.count.toString()
        h.b.chevron.rotation = if (row.collapsed) -90f else 0f     // flèche vers la droite si replié
        h.b.header.setOnClickListener { onHeader(row.key) }
    }

    private fun bindBook(h: BookVH, book: Book) {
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
