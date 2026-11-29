package com.svaug.livresaudio

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Base64
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.svaug.livresaudio.databinding.ActivityCoverBinding
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Choix d'une couverture : Google Images s'ouvre DANS l'appli (WebView).
 * On touche une image pour l'agrandir, puis appui long → l'image est téléchargée
 * et devient la couverture du livre. Aussi : choisir une photo de la galerie.
 */
class CoverSearchActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "book_id"
    }

    private lateinit var b: ActivityCoverBinding
    private lateinit var book: Book

    /** Sélecteur de photos d'Android (sans permission à demander). */
    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) saveInBackground { contentResolver.openInputStream(uri)?.use { it.readBytes() } }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityCoverBinding.inflate(layoutInflater)
        setContentView(b.root)
        padForSystemBars(b.root)

        book = Library.find(this, intent.getStringExtra(EXTRA_BOOK_ID)) ?: run { finish(); return }

        // Réglages du mini-navigateur
        b.web.settings.javaScriptEnabled = true      // nécessaire pour Google Images
        b.web.settings.domStorageEnabled = true
        b.web.webViewClient = WebViewClient()        // les liens restent dans l'appli
        b.web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                b.loading.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
            }
        }

        // Appui long sur une image → on récupère son adresse
        b.web.setOnLongClickListener {
            val hit = b.web.hitTestResult
            when (hit.type) {
                WebView.HitTestResult.IMAGE_TYPE -> { hit.extra?.let { confirm(it) }; true }
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    // Image cliquable : on demande à la WebView l'adresse de l'image elle-même
                    val msg = imageRefHandler.obtainMessage()
                    b.web.requestImageRef(msg)
                    true
                }
                else -> false
            }
        }

        // Recherche de départ : titre propre + "cover"
        b.query.setText("${book.displayTitle} ${if (book.kind != null) "affiche" else "couverture"}")
        b.btnSearch.setOnClickListener { search() }
        b.query.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { search(); true } else false
        }
        b.btnBack.setOnClickListener { finish() }
        b.btnGallery.setOnClickListener {
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        b.btnReset.setOnClickListener {
            Library.setCover(this, book.id, null)
            Toast.makeText(this, "Couverture d'origine rétablie", Toast.LENGTH_SHORT).show()
            setResult(RESULT_OK)
            finish()
        }
        search()
    }

    /** Réponse de requestImageRef : l'adresse de l'image est dans data["url"]. */
    private val imageRefHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            msg.data.getString("url")?.let { confirm(it) }
        }
    }

    private fun search() {
        val q = URLEncoder.encode(b.query.text.toString(), "UTF-8")
        b.web.loadUrl("https://www.google.com/search?tbm=isch&q=$q")
    }

    override fun onBackPressed() {
        // Le bouton retour navigue d'abord dans la page (fermer l'aperçu d'image…)
        if (b.web.canGoBack()) b.web.goBack() else super.onBackPressed()
    }

    private fun confirm(src: String) {
        AlertDialog.Builder(this)
            .setTitle("Utiliser cette image ?")
            .setMessage("Elle deviendra la couverture de « ${book.displayTitle} ».")
            .setPositiveButton("Oui") { _, _ -> saveInBackground { download(src) } }
            .setNegativeButton("Non", null)
            .show()
    }

    /**
     * Récupère les octets de l'image :
     * - "data:image/jpeg;base64,…" = miniature intégrée à la page (on décode)
     * - sinon on la télécharge depuis internet.
     */
    private fun download(src: String): ByteArray? {
        if (src.startsWith("data:")) return Base64.decode(src.substringAfter(","), Base64.DEFAULT)
        val c = URL(src).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", b.web.settings.userAgentString)   // certains sites refusent sinon
        return try {
            if (c.responseCode in 200..299) c.inputStream.use { it.readBytes() } else null
        } finally {
            c.disconnect()
        }
    }

    /** Récupère l'image (fil séparé), vérifie que c'en est bien une, l'enregistre et l'applique. */
    private fun saveInBackground(getBytes: () -> ByteArray?) {
        b.loading.visibility = View.VISIBLE
        Thread {
            val ok = try {
                val bytes = getBytes()
                // Vérifie que les octets sont bien une image lisible
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bytes == null || bounds.outWidth <= 0) false
                else {
                    val dir = File(filesDir, "covers").apply { mkdirs() }
                    // Supprime l'ancienne couverture choisie (fichier à nous uniquement)
                    book.customCover?.let { old -> Uri.parse(old).path?.let { File(it) }?.takeIf { it.parentFile == dir }?.delete() }
                    // Nom unique à chaque fois pour que l'ancienne image en cache ne réapparaisse pas
                    val f = File(dir, "custom_${book.id.hashCode()}_${System.currentTimeMillis()}.jpg")
                    f.writeBytes(bytes)
                    Library.setCover(this, book.id, Uri.fromFile(f).toString())
                    true
                }
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                b.loading.visibility = View.GONE
                if (ok) {
                    Toast.makeText(this, "Couverture mise à jour", Toast.LENGTH_SHORT).show()
                    setResult(RESULT_OK)
                    finish()
                } else {
                    Toast.makeText(
                        this,
                        "Image indisponible. Ouvre-la d'abord en grand, ou essaie une autre.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }.start()
    }
}
