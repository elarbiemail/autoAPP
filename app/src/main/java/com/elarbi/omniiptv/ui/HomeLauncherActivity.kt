package com.elarbi.omniiptv.ui

import android.os.Bundle

/**
 * Omni IPTV en écran d'accueil du téléviseur (touche Accueil / maison).
 * Même interface que l'accueil TV, dans sa propre tâche « accueil » ; désactivée tant que
 * l'utilisateur ne l'a pas choisie (Réglages > Lanceur du téléviseur).
 */
class HomeLauncherActivity : TvHomeActivity() {
    override val isHome: Boolean get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LauncherUi.homeInstance = java.lang.ref.WeakReference(this)
    }
}

/**
 * Accueil d'Omni ouvert par la touche Accueil (service « Omni IPTV – touche Accueil ») sur les
 * téléviseurs qui imposent leur lanceur : se comporte comme un écran d'accueil (Retour ne quitte pas).
 */
class HomeKeyActivity : TvHomeActivity() {
    override val isHome: Boolean get() = true
}
