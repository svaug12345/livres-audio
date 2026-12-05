package com.svaug.livresaudio

import android.content.Context
import android.os.Build
import okhttp3.Request
import org.json.JSONObject

/**
 * Vérification des mises à jour.
 * L'appli peut avoir été installée de deux façons, qui ne se mettent pas à jour pareil :
 * - depuis le Play Store → c'est Google Play qui fournit la mise à jour (API « In-App Updates ») ;
 * - avec l'APK de GitHub  → on compare avec la dernière version publiée sur GitHub.
 */
object Updates {

    const val RELEASES_URL = "https://github.com/svaug12345/livres-audio/releases/latest"

    /** true si l'appli a été installée par le Play Store. */
    fun fromPlayStore(ctx: Context): Boolean {
        val installer = try {
            if (Build.VERSION.SDK_INT >= 30) ctx.packageManager.getInstallSourceInfo(ctx.packageName).installingPackageName
            else @Suppress("DEPRECATION") ctx.packageManager.getInstallerPackageName(ctx.packageName)
        } catch (e: Exception) { null }
        return installer == "com.android.vending"
    }

    /** Dernière version publiée sur GitHub (ex. "1.11.10"), lue via l'API publique de GitHub. Réseau : hors fil principal. */
    fun latestOnGitHub(): String {
        val req = Request.Builder()
            .url("https://api.github.com/repos/svaug12345/livres-audio/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .build()
        Nas.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("GitHub répond ${r.code}")
            return JSONObject(r.body!!.string()).getString("tag_name").removePrefix("v")
        }
    }

    /**
     * Compare deux versions "1.11.10" et "1.11.9" nombre par nombre
     * (en texte, "1.11.10" serait plus petit que "1.11.9" : il faut comparer les nombres).
     * Renvoie > 0 si a est plus récente que b.
     */
    fun compare(a: String, b: String): Int {
        val x = a.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }
}
