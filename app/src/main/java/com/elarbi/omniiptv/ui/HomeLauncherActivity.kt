package com.elarbi.omniiptv.ui

import android.content.Intent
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

    /**
     * Les écrans ouverts depuis l'accueil vont dans leur propre tâche (comme avec tout lanceur) :
     * la touche Accueil revient ici sans les détruire, et Retour depuis eux revient ici.
     * Les écrans d'Omni repartent à neuf pour ne pas réafficher un lecteur resté en arrière-plan.
     */
    override fun startActivity(intent: Intent?, options: Bundle?) {
        if (intent != null) {
            val own = intent.component?.packageName == packageName || intent.`package` == packageName
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (own && !intent.hasCategory(Intent.CATEGORY_HOME)) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        super.startActivity(intent, options)
    }
}
