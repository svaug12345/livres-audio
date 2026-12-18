package com.svaug.livresaudio

import android.content.Context
import android.os.SystemClock
import java.util.Calendar

/**
 * « Livre de nuit » (option des Réglages, désactivée par défaut).
 *
 * Idée : le soir, on écoute un livre « pour s'endormir », différent du livre de la journée.
 * Quand l'option est active et qu'on RELANCE la lecture pendant les heures de nuit
 * (bouton du casque, notification, widget, bouton ▶ de l'appli…), c'est ce livre-là
 * qui repart, et pas le dernier livre écouté.
 *
 * « Relancer » = démarrer après une vraie pause (plus de 5 min) ou alors que rien ne jouait.
 * Une petite pause de quelques secondes (ou secouer le téléphone juste après la fin du
 * minuteur) continue le livre en cours, sans rien changer.
 *
 * Le matin (hors des heures de nuit), si c'est encore le livre de nuit qui est chargé,
 * la relance revient au livre de la journée.
 *
 * Le livre de nuit ne remplace jamais le « livre en cours » enregistré (Store.currentBookId) :
 * c'est grâce à ça qu'on sait à quel livre revenir le matin.
 */
object NightBook {

    /** Pause à partir de laquelle un « ▶ » est une relance (et peut donc changer de livre). */
    const val LONG_PAUSE_MS = 5 * 60_000L

    /** Un livre choisi à la main dans la bibliothèque est respecté pendant 30 min. */
    private const val USER_CHOICE_MS = 30 * 60_000L

    // Réglages rangés dans leur propre fichier de préférences
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("night_book", Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = prefs(ctx).getBoolean("on", false)
    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("on", on).apply()

    /** Identifiant du livre de nuit (null tant qu'aucun n'est choisi). */
    fun bookId(ctx: Context): String? = prefs(ctx).getString("book", null)
    fun setBookId(ctx: Context, id: String?) = prefs(ctx).edit().putString("book", id).apply()

    /** Heures de nuit : de [startHour] h à [endHour] h (par défaut 21 h → 7 h). */
    fun startHour(ctx: Context) = prefs(ctx).getInt("start", 21)
    fun endHour(ctx: Context) = prefs(ctx).getInt("end", 7)
    fun setHours(ctx: Context, start: Int, end: Int) =
        prefs(ctx).edit().putInt("start", start).putInt("end", end).apply()

    /** Est-on dans les heures de nuit ? Gère le passage de minuit (21 h → 7 h). */
    fun isNight(ctx: Context): Boolean {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val s = startHour(ctx)
        val e = endHour(ctx)
        return if (s <= e) h in s until e       // ex. 1 h → 6 h, le même jour
        else h >= s || h < e                     // ex. 21 h → 7 h, à cheval sur minuit
    }

    // ----- Choix fait à la main dans la bibliothèque (gardé en mémoire, pas enregistré) -----
    @Volatile private var chosenId: String? = null
    @Volatile private var chosenAt = 0L

    /** À appeler quand l'utilisateur choisit lui-même un livre : on ne le remplacera pas tout de suite. */
    fun userChose(id: String) {
        chosenId = id
        chosenAt = SystemClock.elapsedRealtime()
    }

    /**
     * Quel livre faut-il relancer, sachant que [loadedId] est chargé (ou était le dernier écouté) ?
     * Renvoie l'identifiant à jouer, ou null pour garder [loadedId].
     */
    fun bookToResume(ctx: Context, loadedId: String?): String? {
        if (!enabled(ctx)) return null
        val night = bookId(ctx) ?: return null
        // Livre choisi à la main il y a peu : on n'y touche pas
        if (loadedId != null && loadedId == chosenId &&
            SystemClock.elapsedRealtime() - chosenAt < USER_CHOICE_MS) return null
        val target = if (isNight(ctx)) night
            // Le jour, on quitte le livre de nuit pour revenir au livre de la journée
            else if (loadedId == night) Store.currentBookId(ctx)
            else null
        // On vérifie que ce livre existe toujours dans la bibliothèque
        return target?.takeIf { it != loadedId && Library.find(ctx, it) != null }
    }
}
