package com.elarbi.omniiptv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.tvprovider.media.tv.TvContractCompat
import com.elarbi.omniiptv.home.HomeRows
import com.elarbi.omniiptv.home.HomeScreen
import com.elarbi.omniiptv.home.HomeSyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Rangées d'Omni IPTV sur l'accueil du téléviseur (Google TV / Android TV) : état, affichage, recréation. */
object HomeRowUi {
    private const val REQ = 4711

    /**
     * Demande au téléviseur d'afficher une rangée. La demande doit partir avec startActivityForResult :
     * le téléviseur vérifie l'application qui la fait (sinon il l'ignore).
     */
    fun requestShow(a: Activity, channelId: Long): Boolean = try {
        @Suppress("DEPRECATION")
        a.startActivityForResult(
            Intent(TvContractCompat.ACTION_REQUEST_CHANNEL_BROWSABLE).putExtra(TvContractCompat.EXTRA_CHANNEL_ID, channelId), REQ
        )
        true
    } catch (e: Exception) { false }

    fun state(a: Activity): String {
        if (!HomeScreen.supported) return "non disponible sur cet appareil (Android 8 minimum)"
        if (HomeScreen.disabled(a)) return "retirée (« Tout retirer du téléviseur »)"
        val first = HomeRows.rows(a).firstOrNull { it.enabled } ?: return "aucune rangée activée"
        val n = HomeScreen.firstCount(a).let { c ->
            val st = HomeScreen.storedCount(a)
            if (st >= 0 && c >= 0 && st != c) st else c
        }
        return when (HomeScreen.isBrowsable(a, first.id)) {
            true -> "« ${first.name} » affichée" + if (n >= 0) " ($n éléments)" else ""
            false -> if (HomeScreen.mainId(a) == null) "pas encore créée" else "« ${first.name} » créée mais pas affichée par le téléviseur"
            null -> "« ${first.name} »" + if (n >= 0) " ($n éléments)" else ""
        }
    }

    /** Menu « Accueil du téléviseur » (Accueil d'Omni et Réglages). */
    fun menu(a: FragmentActivity, openRowsSettings: (() -> Unit)?) {
        if (!HomeScreen.supported) { Ui.toast(a, "Cet appareil ne gère pas les rangées d'accueil (Android 8 minimum)."); return }
        val opts = ArrayList<Pair<String, () -> Unit>>()
        opts += "📺 Afficher la rangée Omni IPTV sur l'accueil" to { show(a, false) }
        opts += "♻ Recréer la rangée (si elle reste invisible)" to { show(a, true) }
        if (openRowsSettings != null) opts += "＋ Ajouter / régler les rangées (catégories, listes de favoris…)" to openRowsSettings
        opts += "↻ Mettre à jour son contenu maintenant" to {
            HomeScreen.setEnabled(a, true); HomeSyncWorker.runNow(a); Ui.toast(a, "Mise à jour de l'accueil du téléviseur…")
        }
        opts += "ℹ Où apparaît-elle ?" to { help(a) }
        AlertDialog.Builder(a).setTitle("Accueil du téléviseur — " + state(a))
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .setNegativeButton("Fermer", null).show()
    }

    fun help(a: Activity) {
        AlertDialog.Builder(a).setTitle("La rangée Omni IPTV sur l'accueil")
            .setMessage(
                "• Google TV montre une rangée par application, sous « Vos applications », pour les applications placées " +
                    "en tête : sur l'accueil, maintenez OK sur l'icône Omni IPTV > Déplacer, et mettez-la parmi les premières.\n\n" +
                    "• Les autres rangées d'Omni (catégories, listes de favoris) sont alors regroupées dans la rangée principale " +
                    "(Réglages > Écran d'accueil du TV).\n\n" +
                    "• Android TV classique : chaque rangée peut s'afficher ; le téléviseur demande votre accord pour chacune.\n\n" +
                    "• Depuis la 1.9.2, la rangée est publiée comme celle de CloudStream (rattachée à l'écran principal, " +
                    "cartes de type film, images en ligne).\n\n" +
                    "• Si la rangée n'apparaît toujours pas : « Recréer la rangée », puis redémarrez le téléviseur."
            )
            .setPositiveButton("OK", null).show()
    }

    /** Crée / met à jour les rangées puis demande l'affichage de la principale ([recreate] : on repart de zéro). */
    fun show(a: FragmentActivity, recreate: Boolean) {
        Ui.toast(a, if (recreate) "Recréation de la rangée…" else "Préparation de la rangée…")
        a.lifecycleScope.launch {
            val id = withContext(Dispatchers.IO) {
                HomeScreen.setEnabled(a, true)
                if (recreate) HomeScreen.recreate(a)
                else {
                    try { HomeScreen.sync(a) } catch (_: Throwable) {}
                    HomeScreen.mainId(a)
                }
            }
            if (a.isFinishing) return@launch
            when {
                id == null -> Ui.toast(a, "La rangée n'a pas pu être créée sur ce téléviseur.")
                HomeScreen.isBrowsable(a, HomeRows.rows(a).first { it.enabled }.id) == true ->
                    Ui.toast(a, "La rangée Omni IPTV est sur l'accueil (en tête de « Vos applications » sur Google TV).")
                !requestShow(a, id) -> help(a)
            }
        }
    }
}
