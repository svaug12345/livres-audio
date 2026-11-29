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
import kotlin.math.roundToInt

/** Écran Bibliothèque : choix du dossier racine et liste des livres. */
class LibraryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "book_id"     // livre choisi (renvoyé au lecteur)
        const val EXTRA_RESTART = "restart"     // true = reprendre depuis le début
        const val EXTRA_CURRENT = "current"     // livre en cours (mis en surbrillance)
    }

    private lateinit var b: ActivityLibraryBinding
    private lateinit var adapter: BookAdapter

    /**
     * Sélecteur de dossier d'Android. On garde ensuite l'autorisation de lecture
     * de façon permanente (takePersistableUriPermission), même après redémarrage.
     */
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

        adapter = BookAdapter(
            currentId = intent.getStringExtra(EXTRA_CURRENT),
            onClick = { choose(it, restart = false) },
            onLongClick = { askRestart(it) },
        )
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter

        b.btnBack.setOnClickListener { finish() }
        b.btnFolder.setOnClickListener { pickFolder.launch(Store.rootUri(this)) }
        b.btnRefresh.setOnClickListener { scan() }
        b.txtEmpty.setOnClickListener { pickFolder.launch(Store.rootUri(this)) }

        Library.load(this)
        show()
        // Premier lancement : on propose directement de choisir le dossier
        if (Store.rootUri(this) == null) pickFolder.launch(null)
    }

    override fun onResume() {
        super.onResume()
        adapter.notifyDataSetChanged()   // les barres d'avancement ont pu bouger
    }

    /** Réanalyse le dossier racine dans un fil séparé (pour ne pas figer l'écran). */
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
            }
        }.start()
    }

    private fun show() {
        adapter.items = Library.books
        adapter.notifyDataSetChanged()
        val empty = Library.books.isEmpty()
        b.txtEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        b.txtEmpty.text = if (Store.rootUri(this) == null)
            "Touche ici pour choisir le dossier qui contient tes livres audio.\n\nChaque sous-dossier = un livre ou une série."
        else
            "Aucun fichier audio trouvé.\n\nTouche ici pour choisir un autre dossier, ou ↻ pour actualiser."
        // Fait défiler jusqu'au livre en cours
        val i = Library.books.indexOfFirst { it.id == adapter.currentId }
        if (i > 0) b.list.scrollToPosition(i)
    }

    private fun choose(book: Book, restart: Boolean) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_BOOK_ID, book.id).putExtra(EXTRA_RESTART, restart))
        finish()
    }

    /** Appui long : écouter depuis le début. */
    private fun askRestart(book: Book) {
        AlertDialog.Builder(this)
            .setTitle(book.title)
            .setItems(arrayOf("Reprendre où j'en étais", "Écouter depuis le début")) { _, which ->
                choose(book, restart = which == 1)
            }
            .show()
    }
}

/** Fait le lien entre la liste des livres et les lignes affichées (item_book.xml). */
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
        val f = p.fraction(book.tracks.size)

        h.b.title.text = book.title
        h.b.progress.progress = (f * 1000).toInt()
        h.b.subtitle.text = buildString {
            append("${book.tracks.size} fichier")
            if (book.tracks.size > 1) append("s")
            when {
                p.finished -> append(" · terminé ✓")
                f > 0f -> append(" · ${(f * 100).roundToInt()} %")
            }
        }
        Covers.load(ctx, book.cover, h.b.cover, 360)
        // Le livre en cours est légèrement surligné
        h.b.row.setBackgroundColor(
            if (book.id == currentId) ContextCompat.getColor(ctx, R.color.surface) else 0
        )
        h.b.row.setOnClickListener { onClick(book) }
        h.b.row.setOnLongClickListener { onLongClick(book); true }
    }
}
