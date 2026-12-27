package com.elarbi.omniiptv.ui

import android.app.Activity
import android.app.AlertDialog
import android.view.KeyEvent
import com.elarbi.omniiptv.data.RemoteKeys

/**
 * Réglage des touches de la télécommande : on appuie sur la touche, Omni la reconnaît,
 * puis on choisit son action dans le lecteur et à l'accueil.
 */
object RemoteKeysUi {
    fun open(a: Activity) {
        val seen = (RemoteKeys.seen() + listOf(
            KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_PROG_GREEN, KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_PROG_BLUE,
            KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_MEDIA_RECORD
        )).distinct()
        val summary = seen.joinToString("\n") { c ->
            "•  ${RemoteKeys.keyName(c)} : ${short(RemoteKeys.PLAYER, c)}  |  accueil : ${short(RemoteKeys.HOME, c)}"
        }
        val dlg = AlertDialog.Builder(a)
            .setTitle("🎮 Touches de la télécommande")
            .setMessage(
                "Appuyez maintenant sur la touche à régler (touches de couleur, INFO, ●, ꝏ/II, Guide…).\n\n" +
                    "Chaîne en lecture  |  accueil d'Omni :\n$summary\n\n" +
                    "☰ (Menu) pendant une chaîne : barre de raccourcis par-dessus l'image.\n" +
                    "Netflix, YouTube, prime video, Shahid, USB, la flèche bleue, Entrée, TV, Réglages et le micro " +
                    "sont gérés par le téléviseur lui-même : Omni ne les reçoit pas."
            )
            .setPositiveButton("Fermer", null)
            .setNeutralButton("Valeurs par défaut") { _, _ -> RemoteKeys.reset(); Ui.toast(a, "Touches remises par défaut.") }
            .create()
        dlg.setOnKeyListener { d, code, ev ->
            if (ev.action != KeyEvent.ACTION_DOWN || ev.repeatCount > 0 || RemoteKeys.reserved(code)) return@setOnKeyListener false
            d.dismiss()
            RemoteKeys.remember(code)
            key(a, code)
            true
        }
        dlg.show()
    }

    private fun short(screen: String, code: Int) = RemoteKeys.label(screen, RemoteKeys.action(screen, code))
        .substringBefore(" (").substringBefore(" ★")

    /** Une touche reconnue : ses deux actions, modifiables. */
    private fun key(a: Activity, code: Int) {
        val name = RemoteKeys.keyName(code)
        AlertDialog.Builder(a)
            .setTitle("Touche « $name »")
            .setMessage(
                "Pendant une chaîne : ${RemoteKeys.label(RemoteKeys.PLAYER, RemoteKeys.action(RemoteKeys.PLAYER, code))}\n" +
                    "À l'accueil d'Omni : ${RemoteKeys.label(RemoteKeys.HOME, RemoteKeys.action(RemoteKeys.HOME, code))}\n\n" +
                    "(code Android : ${KeyEvent.keyCodeToString(code)})"
            )
            .setPositiveButton("Pendant une chaîne…") { _, _ -> choose(a, code, RemoteKeys.PLAYER) }
            .setNeutralButton("À l'accueil…") { _, _ -> choose(a, code, RemoteKeys.HOME) }
            .setNegativeButton("Autre touche") { _, _ -> open(a) }
            .show()
    }

    private fun choose(a: Activity, code: Int, screen: String) {
        val opts = if (screen == RemoteKeys.PLAYER) RemoteKeys.playerActions else RemoteKeys.homeActions
        val cur = opts.indexOfFirst { it.first == (RemoteKeys.action(screen, code) ?: RemoteKeys.A_NONE) }
        AlertDialog.Builder(a)
            .setTitle("« ${RemoteKeys.keyName(code)} » " + if (screen == RemoteKeys.PLAYER) "pendant une chaîne" else "à l'accueil")
            .setSingleChoiceItems(opts.map { it.second }.toTypedArray(), cur) { d, w ->
                RemoteKeys.set(screen, code, opts[w].first)
                d.dismiss()
                key(a, code)
            }
            .setNegativeButton("Annuler") { _, _ -> key(a, code) }
            .show()
    }
}
