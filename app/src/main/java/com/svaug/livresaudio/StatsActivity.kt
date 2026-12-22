package com.svaug.livresaudio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Statistiques d'écoute : temps par période, graphique des 14 derniers jours, terminés, top. */
class StatsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra("sheet")?.let { m ->
            val long = "Résumé à 41 % du livre (fait le 22/12).\n\nL'histoire jusque-là :\n" +
                "Un paragraphe de démonstration assez long pour occuper plusieurs lignes à l'écran du téléphone.\n".repeat(if (m == "long") 14 else 1) +
                "À retenir :\n• Premier point\n• Dernier point du résumé"
            window.decorView.post { AiTextSheet.show(this, "Jusqu'ici", long, false, refresh = {}, keepOpen = true) }
        }
        val content = Ui.screen(this, "Statistiques")
        Library.load(this)

        // ----- Temps écouté par période -----
        val days = Store.listenDays(this)
        val today = LocalDate.now()
        fun sumSince(from: LocalDate): Long =
            days.keys().asSequence().filter { !LocalDate.parse(it).isBefore(from) }.sumOf { days.optLong(it) }
        val total = days.keys().asSequence().sumOf { days.optLong(it) }

        val tiles = listOf(
            "Aujourd'hui" to sumSince(today),
            "7 derniers jours" to sumSince(today.minusDays(6)),
            "Ce mois-ci" to sumSince(today.withDayOfMonth(1)),
            "Depuis le début" to total,
        )
        // Grille 2 × 2 de "tuiles"
        tiles.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { (label, ms) ->
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(ContextCompat.getColor(this@StatsActivity, R.color.surface))
                    val p = Ui.dp(this@StatsActivity, 14)
                    setPadding(p, p, p, p)
                }
                tile.addView(Ui.text(this, formatHours(ms), 24, R.color.accent, bold = true))
                tile.addView(Ui.text(this, label, 13, R.color.muted))
                row.addView(tile, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    val m = Ui.dp(this@StatsActivity, 4); setMargins(m, m, m, m)
                })
            }
            content.addView(row)
        }

        // ----- Graphique : minutes par jour sur 14 jours -----
        Ui.section(this, content, "14 derniers jours")
        val values = (13 downTo 0).map { days.optLong(today.minusDays(it.toLong()).toString()) / 60_000f }
        val labels = (13 downTo 0).map { today.minusDays(it.toLong()).dayOfMonth.toString() }
        content.addView(BarChartView(this, values, labels),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 170)))

        // ----- Terminés cette année -----
        val events = Store.doneEvents(this)
        val year = today.year
        val doneThisYear = (0 until events.length()).map { events.getJSONObject(it) }
            .filter { Instant.ofEpochMilli(it.optLong("t")).atZone(ZoneId.systemDefault()).year == year }
        Ui.section(this, content, "Terminés en $year : ${doneThisYear.size}")
        doneThisYear.reversed().take(30).forEach { e ->
            val title = Library.find(this, e.optString("id"))?.displayTitle ?: "(livre supprimé)"
            val date = Instant.ofEpochMilli(e.optLong("t")).atZone(ZoneId.systemDefault()).toLocalDate()
            content.addView(Ui.text(this, "✓ $title  ·  ${date.dayOfMonth}/${date.monthValue}", 15, R.color.text))
        }

        // ----- Les plus écoutés -----
        Ui.section(this, content, "Les plus écoutés")
        Library.books.map { it to Store.bookListenMs(this, it.id) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(5)
            .forEach { (bk, ms) -> content.addView(Ui.text(this, "${formatHours(ms)}  ·  ${bk.displayTitle}", 15, R.color.text)) }

        // ----- Recommandations -----
        content.addView(Ui.button(this, "✨  Que écouter ensuite ?", Ui.Btn.TONAL) { recommend() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@StatsActivity, 24)
        })
    }

    private fun recommend() {
        val wait = Ui.aiWait(this, "L'IA réfléchit…")
        val current = Library.find(this, Store.currentBookId(this))
        Claude.async(this, { Claude.recommend(this, current) }) { r ->
            wait.dismiss()
            AlertDialog.Builder(this)
                .setTitle("Que écouter ensuite ?")
                .setMessage(r.getOrElse { "Impossible : ${it.message}" })
                .setPositiveButton("OK", null)
                .show()
        }
    }
}

/** Petit graphique en barres dessiné à la main (minutes par jour). */
class BarChartView(ctx: Context, private val values: List<Float>, private val labels: List<String>) : View(ctx) {
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(ctx, R.color.accent) }
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(ctx, R.color.track) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(ctx, R.color.muted)
        textSize = 11 * ctx.resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        val max = (values.maxOrNull() ?: 0f).coerceAtLeast(1f)
        val labelH = text.textSize * 2.2f                    // place pour la valeur du max et les jours
        val chartH = height - labelH
        val slot = width / values.size.toFloat()
        val radius = slot * 0.12f
        values.forEachIndexed { i, v ->
            val cx = slot * i + slot / 2
            val h = if (v > 0) (v / max * (chartH - text.textSize)).coerceAtLeast(4f) else 4f
            val r = RectF(cx - slot * 0.32f, chartH - h, cx + slot * 0.32f, chartH)
            canvas.drawRoundRect(r, radius, radius, if (v > 0) bar else empty)
            if (v == max && v > 0) canvas.drawText("${v.toInt()} min", cx, r.top - 6, text)   // valeur du jour max
            canvas.drawText(labels[i], cx, height - text.textSize * 0.3f, text)
        }
    }
}
