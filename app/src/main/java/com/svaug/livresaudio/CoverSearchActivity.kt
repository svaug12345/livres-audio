package com.svaug.livresaudio

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.svaug.livresaudio.databinding.ActivityCoverBinding
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLEncoder

/**
 * Choix d'une couverture dans Google Images, DANS l'appli.
 *
 * Appui long sur une image : on repère l'image sous le doigt (petit script dans la page),
 * puis on la récupère de deux façons :
 *  1) capture de l'écran à l'emplacement exact de l'image → marche toujours ;
 *  2) téléchargement du fichier d'origine → meilleure qualité, mais certains sites refusent.
 * On garde la plus grande des deux.
 */
class CoverSearchActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "book_id"

        /** Script : trouve la plus grande image sous le point touché, renvoie sa position et son adresse. */
        private const val FIND_IMAGE_JS = """
            (function(px, py) {
              var d = window.devicePixelRatio || 1, x = px / d, y = py / d, best = null, area = 0;
              var imgs = document.images;
              for (var i = 0; i < imgs.length; i++) {
                var r = imgs[i].getBoundingClientRect();
                if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom && r.width * r.height > area) {
                  area = r.width * r.height;
                  best = {src: imgs[i].currentSrc || imgs[i].src, l: r.left, t: r.top, w: r.width, h: r.height, d: d};
                }
              }
              return best ? JSON.stringify(best) : '';
            })(%X%, %Y%)
        """
    }

    private lateinit var b: ActivityCoverBinding
    private lateinit var book: Book
    private var touchX = 0f
    private var touchY = 0f

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) Thread {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            runOnUiThread { save(bytes) }
        }.start()
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityCoverBinding.inflate(layoutInflater)
        setContentView(b.root)
        padForSystemBars(b.root)

        book = Library.find(this, intent.getStringExtra(EXTRA_BOOK_ID)) ?: run { finish(); return }

        b.web.settings.javaScriptEnabled = true
        b.web.settings.domStorageEnabled = true
        b.web.webViewClient = object : WebViewClient() {
            // À chaque changement de page : le retour « dans la page » n'est utile que s'il y a un historique
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                backInPage.isEnabled = view.canGoBack()
            }
        }
        b.web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                b.loading.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
            }
        }
        // On retient où le doigt s'est posé (pour savoir quelle image est visée)
        b.web.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) { touchX = e.x; touchY = e.y }
            false
        }
        b.web.setOnLongClickListener { findImageUnderFinger(); true }

        val category = Store.category(this, book)
        b.query.setText("${book.displayTitle} ${if (category == Category.BOOK) "couverture" else "affiche"}")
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
        onBackPressedDispatcher.addCallback(this, backInPage)
        search()
    }

    private fun search() {
        val q = URLEncoder.encode(b.query.text.toString(), "UTF-8")
        b.web.loadUrl("https://www.google.com/search?tbm=isch&q=$q")
    }

    /**
     * Bouton retour : on recule d'abord dans la page Google, puis on quitte l'écran.
     * Depuis Android 16 (« retour prédictif »), l'ancien onBackPressed() n'est plus appelé :
     * on passe donc par un « callback » enregistré auprès du dispatcher de retour.
     * Il n'est actif (isEnabled) que lorsque la page a un historique à remonter ;
     * sinon le système gère le retour lui-même (avec la jolie animation d'aperçu).
     */
    private val backInPage = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { b.web.goBack() }
    }

    /** Étape 1 : le script dit quelle image est sous le doigt et où elle est. */
    private fun findImageUnderFinger() {
        val js = FIND_IMAGE_JS.replace("%X%", touchX.toString()).replace("%Y%", touchY.toString())
        b.web.evaluateJavascript(js) { raw ->
            // Le résultat arrive "entre guillemets" (texte JSON) : on le décode
            val text = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
            if (text.isNullOrEmpty()) {
                Toast.makeText(this, "Pas d'image à cet endroit", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            val o = JSONObject(text)
            val d = o.getDouble("d")
            // Position de l'image en pixels de l'écran
            val loc = IntArray(2).also { b.web.getLocationInWindow(it) }
            val rect = Rect(
                (loc[0] + o.getDouble("l") * d).toInt(),
                (loc[1] + o.getDouble("t") * d).toInt(),
                (loc[0] + (o.getDouble("l") + o.getDouble("w")) * d).toInt(),
                (loc[1] + (o.getDouble("t") + o.getDouble("h")) * d).toInt(),
            )
            // On ne garde que la partie visible dans la WebView
            val visible = Rect(loc[0], loc[1], loc[0] + b.web.width, loc[1] + b.web.height)
            if (!rect.intersect(visible) || rect.width() < 20 || rect.height() < 20) {
                Toast.makeText(this, "Image trop petite ou hors écran", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            capture(rect) { shot -> confirm(shot, o.optString("src")) }
        }
    }

    /** Étape 2 : capture de l'écran à l'emplacement de l'image (PixelCopy = copie exacte des pixels). */
    private fun capture(rect: Rect, done: (Bitmap) -> Unit) {
        val bmp = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
        PixelCopy.request(window, rect, bmp, { result ->
            if (result == PixelCopy.SUCCESS) done(bmp)
            else Toast.makeText(this, "Capture impossible", Toast.LENGTH_SHORT).show()
        }, Handler(Looper.getMainLooper()))
    }

    /** Étape 3 : aperçu et confirmation. */
    private fun confirm(shot: Bitmap, src: String) {
        val preview = ImageView(this).apply {
            setImageBitmap(shot)
            adjustViewBounds = true
            setPadding(48, 32, 48, 0)
        }
        AlertDialog.Builder(this)
            .setTitle("Utiliser cette image ?")
            .setView(preview)
            .setPositiveButton("Oui") { _, _ -> chooseBest(shot, src) }
            .setNegativeButton("Non", null)
            .show()
    }

    /** Étape 4 : on tente le fichier d'origine ; s'il est plus grand que la capture, on le préfère. */
    private fun chooseBest(shot: Bitmap, src: String) {
        b.loading.visibility = View.VISIBLE
        Thread {
            val original = runCatching { download(src) }.getOrNull()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            original?.let { BitmapFactory.decodeByteArray(it, 0, it.size, bounds) }
            val bytes = if (original != null && bounds.outWidth > shot.width) original
            else ByteArrayOutputStream().also { shot.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
            runOnUiThread {
                b.loading.visibility = View.GONE
                save(bytes)
            }
        }.start()
    }

    /** Télécharge l'image d'origine (ou décode une image intégrée "data:"). */
    private fun download(src: String): ByteArray? {
        if (src.isBlank()) return null
        if (src.startsWith("data:")) return Base64.decode(src.substringAfter(","), Base64.DEFAULT)
        val req = Request.Builder().url(src)
            .header("User-Agent", b.web.settings.userAgentString)
            .header("Referer", "https://www.google.com/")
            .apply { CookieManager.getInstance().getCookie(src)?.let { header("Cookie", it) } }
            .build()
        return Nas.client.newCall(req).execute().use { if (it.isSuccessful) it.body?.bytes() else null }
    }

    /** Enregistre l'image sur le téléphone et l'applique au livre. */
    private fun save(bytes: ByteArray?) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size, bounds) }
        if (bytes == null || bounds.outWidth <= 0) {
            Toast.makeText(this, "Image illisible, essaie une autre", Toast.LENGTH_LONG).show()
            return
        }
        val dir = File(filesDir, "covers").apply { mkdirs() }
        // Supprime l'ancienne couverture choisie (seulement si c'est un fichier à nous)
        book.customCover?.let { old -> Uri.parse(old).path?.let { File(it) }?.takeIf { it.parentFile == dir }?.delete() }
        // Nom unique pour que l'ancienne image en mémoire ne réapparaisse pas
        val f = File(dir, "custom_${book.id.hashCode()}_${System.currentTimeMillis()}.jpg")
        f.writeBytes(bytes)
        Library.setCover(this, book.id, Uri.fromFile(f).toString())
        Toast.makeText(this, "Couverture mise à jour", Toast.LENGTH_SHORT).show()
        setResult(RESULT_OK)
        finish()
    }
}
