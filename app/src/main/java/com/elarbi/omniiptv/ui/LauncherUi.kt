package com.elarbi.omniiptv.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import com.elarbi.omniiptv.data.Launcher
import com.elarbi.omniiptv.data.TunerSource
import com.elarbi.omniiptv.model.Channel

/** Fenêtres communes du mode « écran d'accueil » (accueil TV et Réglages). */
object LauncherUi {

    /** Activité d'accueil en cours (pour la fermer quand on rend la main au lanceur d'origine). */
    var homeInstance: java.lang.ref.WeakReference<Activity>? = null

    /** Active l'écran d'accueil Omni puis laisse Android demander lequel utiliser. */
    fun makeHome(a: Activity, done: () -> Unit = {}) {
        Launcher.setEnabled(a, true)
        Launcher.asked = true
        AlertDialog.Builder(a).setTitle("Omni IPTV comme écran d'accueil")
            .setMessage(
                "Le téléviseur va demander quelle application utiliser comme écran d'accueil :\n\n" +
                    "   1. choisissez « Omni IPTV » ;\n   2. puis « Toujours ».\n\n" +
                    "Si aucune question n'apparaît, la page Android « Application d'accueil » s'ouvre : choisissez-y Omni IPTV. " +
                    "Sans cette page, ouvrez la fiche du lanceur actuel et touchez « Effacer les valeurs par défaut », puis appuyez sur la touche Accueil.\n\n" +
                    "Pour revenir en arrière : Réglages > Lanceur du téléviseur > Revenir à l'écran d'accueil d'origine."
            )
            .setPositiveButton("Continuer") { _, _ ->
                Launcher.setShowOnHome(true)
                Launcher.openHome(a)
                watch(a, System.currentTimeMillis(), done)
            }
            .setNegativeButton("Annuler") { _, _ -> Launcher.setEnabled(a, false); done() }
            .show()
    }

    /**
     * Après la demande : si l'utilisateur revient sur cet écran sans qu'Omni soit devenue l'écran d'accueil
     * (pas de question du système, ou « Une seule fois »), on propose le réglage Android.
     */
    private fun watch(a: Activity, since: Long, done: () -> Unit) {
        Handler(Looper.getMainLooper()).postDelayed({
            when {
                a.isFinishing -> done()
                Launcher.isDefault(a) -> {
                    done()
                    // L'accueil ouvert comme application devient inutile : une seule interface en mémoire.
                    if (a is TvHomeActivity && a !is HomeLauncherActivity) a.finish()
                }
                a.hasWindowFocus() -> { done(); askSettings(a) }
                System.currentTimeMillis() - since < 180_000L -> watch(a, since, done)
                else -> done()
            }
        }, 2500)
    }

    /**
     * Lanceur imposé par le fabricant : la touche Accueil ouvre Omni grâce au service d'accessibilité,
     * et Omni s'ouvre à l'allumage.
     */
    fun keyModeSetup(a: Activity, done: () -> Unit = {}) {
        Launcher.setKeyMode(a, true)
        Launcher.setReplaceStock(a, true)
        Launcher.setBootStart(a, true)
        Launcher.setShowOnHome(true)
        Launcher.askedKey = true
        if (Launcher.serviceEnabled(a)) {
            Ui.toast(a, "La touche Accueil ouvre maintenant Omni IPTV.")
            done(); return
        }
        AlertDialog.Builder(a).setTitle("Dernière étape : autoriser la touche Accueil")
            .setMessage(
                "La page Android « Accessibilité » va s'ouvrir :\n\n" +
                    "   1. choisissez « Omni IPTV – touche Accueil » ;\n" +
                    "   2. activez-le puis confirmez « OK » ;\n" +
                    "   3. revenez avec la touche Retour.\n\n" +
                    "Ce service ne lit ni le contenu de l'écran ni ce que vous tapez : il détecte seulement la touche Accueil " +
                    "et l'apparition du lanceur d'origine. On peut le désactiver au même endroit."
            )
            .setPositiveButton("Ouvrir Accessibilité") { _, _ -> Launcher.openAccessibilitySettings(a); done() }
            .setNegativeButton("Plus tard") { _, _ -> done() }
            .show()
    }

    private fun askSettings(a: Activity) {
        val cur = Launcher.defaultHome(a)
        AlertDialog.Builder(a).setTitle("Choisir l'écran d'accueil")
            .setMessage(
                "L'écran d'accueil actuel reste « ${Launcher.label(a, cur)} ».\n\n" +
                    "Ouvrez le réglage ci-dessous et choisissez Omni IPTV, puis appuyez sur la touche Accueil (maison) de la télécommande."
            )
            .setPositiveButton("Application d'accueil") { _, _ ->
                if (!Launcher.openHomeSettings(a)) {
                    if (cur != null && cur != "android") Launcher.openAppDetails(a, cur)
                    else Launcher.openSystemSettings(a)
                    Ui.toast(a, "Touchez « Effacer les valeurs par défaut », puis la touche Accueil.")
                }
            }
            .setNeutralButton("Autre méthode") { _, _ -> keyModeSetup(a) }
            .setNegativeButton("Fermer", null).show()
    }

    /** Rend la main au lanceur d'origine du téléviseur. */
    fun leaveHome(a: Activity) {
        AlertDialog.Builder(a).setTitle("Revenir à l'écran d'accueil d'origine ?")
            .setMessage("La touche Accueil (maison) ouvrira de nouveau le lanceur du téléviseur. Omni IPTV reste installée et s'ouvre depuis la liste des applications.")
            .setPositiveButton("Revenir") { _, _ ->
                Launcher.setEnabled(a, false)
                Launcher.setKeyMode(a, false)
                Launcher.setBootStart(a, false)
                Launcher.setShowOnHome(false)
                homeInstance?.get()?.let { if (it !== a) it.finish() }
                Launcher.openHome(a)
                if (a is HomeLauncherActivity) a.finish()
            }
            .setNegativeButton("Annuler", null).show()
    }

    /** Choix de l'application TV du fabricant (celle qui affiche HDMI, AV, antenne…). */
    fun chooseTvApp(a: Activity, done: () -> Unit = {}) {
        val apps = Launcher.apps(a)
        val likely = Launcher.tvLike(apps)
        val ordered = likely + (apps - likely.toSet())
        val labels = listOf("Automatique (détection)") + ordered.map { (if (it in likely) "📺 " else "") + it.label }
        val cur = ordered.indexOfFirst { it.pkg == Launcher.tvApp }.let { if (it < 0) 0 else it + 1 }
        AlertDialog.Builder(a).setTitle("Application TV (entrées HDMI, AV, antenne)")
            .setSingleChoiceItems(labels.toTypedArray(), cur) { d, w ->
                Launcher.tvApp = if (w == 0) "" else ordered[w - 1].pkg
                d.dismiss(); done()
            }
            .setNegativeButton("Annuler", null).show()
    }

    /** Touche « Source » / « Input » : entrées du téléviseur, application TV, lanceur d'origine. */
    fun inputs(a: Activity, play: (Channel) -> Unit) {
        val opts = ArrayList<Pair<String, () -> Unit>>()
        for (i in TunerSource.inputs(a)) {
            opts += "${i.label}  ·  ${i.kind}" to { openInput(a, i, play) }
        }
        opts += "📺 Application TV du téléviseur" to { openTv(a) }
        for (h in Launcher.otherHomes(a)) opts += "🏠 ${h.label} (écran d'accueil d'origine)" to {
            if (!Launcher.launchHome(a, h)) Ui.toast(a, "Impossible d'ouvrir ${h.label}.")
        }
        opts += "⚙ Paramètres du téléviseur" to { Launcher.openSystemSettings(a); Unit }
        AlertDialog.Builder(a).setTitle("Entrées et sources du téléviseur")
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .setNegativeButton("Fermer", null).show()
    }

    fun openInput(a: Activity, i: TunerSource.Input, play: (Channel) -> Unit) {
        if (i.passthrough) play(TunerSource.inputChannel(i))
        else AlertDialog.Builder(a).setTitle(i.label)
            .setMessage("Android réserve l'image de cette source à l'application TV du téléviseur. Omni IPTV l'ouvre pour vous.")
            .setPositiveButton("Ouvrir l'application TV") { _, _ -> openTv(a) }
            .setNegativeButton("Fermer", null).show()
    }

    /** Ouvre l'application TV ; si elle est introuvable, propose de la choisir. */
    fun openTv(a: Activity) {
        if (Launcher.openTv(a)) return
        AlertDialog.Builder(a).setTitle("Application TV introuvable")
            .setMessage("Choisissez l'application qui affiche les entrées HDMI, AV et l'antenne sur ce téléviseur (souvent « TV », « Live TV » ou « TvPlayer »). " +
                "Vous pouvez aussi ouvrir l'écran d'accueil d'origine, qui donne accès à ces entrées.")
            .setPositiveButton("Choisir") { _, _ -> chooseTvApp(a) { Launcher.openTv(a) } }
            .setNeutralButton("Accueil d'origine") { _, _ ->
                Launcher.otherHomes(a).firstOrNull()?.let { Launcher.launchHome(a, it) } ?: Ui.toast(a, "Aucun autre écran d'accueil trouvé.")
            }
            .setNegativeButton("Fermer", null).show()
    }
}
